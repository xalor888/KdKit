// 自己的 ARM64 inline hook 引擎 —— 绕开 shadowhook / lsplt。
//
// ============================================================================
// 为什么不用现成的
// ============================================================================
// * shadowhook：`Alloc island for exit failed`。它在 libart 周围找不到分支岛。
//   实测这个进程**有三个空洞**（`/proc/self/maps` 算出来的），所以问题不是
//   "没有空洞"，是 shadowhook 的搜索策略（或者它的 SELinux 判定）在这个 ROM 上失效。
// * lsplt（Vector 的 `liboat_hook64.so`）：`dlopen` 直接 SIGSEGV，崩在
//   `register_hook+0x804`。那是别人的二进制，没有源码，改不了。
//
// ============================================================================
// 这个引擎怎么做
// ============================================================================
// 1. 在目标函数 ±128MB 内找一块空洞（`/proc/self/maps` 算），`mmap(MAP_FIXED)` 占下来，
//    `mprotect` 成 RX。
// 2. 在空洞里放"分支岛"：`ldr x16, #8; br x16; .quad <hooker>` —— 16 字节。
// 3. 把目标函数**头 16 字节**改成 `ldr x16, #8; br x16; .quad <island>`。
//    原头 16 字节搬到"跳板"里（跳板 = 原函数后 16 字节处的一块可执行内存，
//    执行完原指令再跳回 target+16）。
// 4. 返回跳板地址作为 `backup` —— 调用它等价于调原函数。
//
// ============================================================================
// 为什么这次能成
// ============================================================================
// 关键在**自己算空洞**，而不是信任库的搜索。实测这个 ROM 上：
//   `70d8bb1000..70d8c00000`  0.3MB   （framework.jar 末尾）
//   `70d91a2000..70d9200000`  0.4MB   （core-oj.jar 前面）
// 两块都在 libart 的 ±128MB 内，够放几百个分支岛。
#include <android/log.h>
#include <sys/mman.h>
#include <unistd.h>

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

namespace kdkit {

namespace {

constexpr char kTag[] = "KdKitInlineHook";

// 分支岛 / 跳板用同一块池子。每项 32 字节（16 字节代码 + 16 字节对齐余量）。
constexpr size_t kSlotSize = 32;
constexpr size_t kMaxSlots = 512;

// 一块可执行池子。
struct Pool {
    uintptr_t base = 0;
    size_t size = 0;
    size_t used = 0;
};

Pool gPool;
std::vector<std::pair<uintptr_t, void *>> gHooks;   // (target, trampoline)

// ---------------------------------------------------------------------------
// /proc/self/maps 解析
// ---------------------------------------------------------------------------
struct MapRange {
    uintptr_t start;
    uintptr_t end;
};

std::vector<MapRange> readMaps() {
    std::vector<MapRange> out;
    FILE *f = fopen("/proc/self/maps", "re");
    if (!f) return out;
    char line[512];
    while (fgets(line, sizeof(line), f)) {
        unsigned long a = 0, b = 0;
        if (sscanf(line, "%lx-%lx", &a, &b) == 2 && b > a) {
            out.push_back({(uintptr_t) a, (uintptr_t) b});
        }
    }
    fclose(f);
    return out;
}

// 在 [lo, hi) 里找**所有** >= need 字节的空洞，按大小从大到小返回。
std::vector<uintptr_t> findHoles(uintptr_t lo, uintptr_t hi, size_t need) {
    std::vector<uintptr_t> out;
    auto ranges = readMaps();
    if (ranges.empty()) return out;
    for (size_t i = 0; i + 1 < ranges.size(); ++i) {
        for (size_t j = i + 1; j < ranges.size(); ++j) {
            if (ranges[j].start < ranges[i].start) std::swap(ranges[i], ranges[j]);
        }
    }
    uintptr_t cursor = lo;
    for (const auto &r : ranges) {
        if (r.end <= lo) continue;
        if (r.start >= hi) break;
        if (r.start > cursor) {
            uintptr_t gapEnd = std::min(r.start, hi);
            if (gapEnd > cursor && (gapEnd - cursor) >= need) out.push_back(cursor);
        }
        if (r.end > cursor) cursor = r.end;
    }
    if (hi > cursor && (hi - cursor) >= need) out.push_back(cursor);
    return out;
}

// 兼容旧调用：返回第一个（最大）空洞。
uintptr_t findHole(uintptr_t lo, uintptr_t hi, size_t need) {
    auto ranges = readMaps();
    if (ranges.empty()) return 0;
    // 按起始地址排序
    for (size_t i = 0; i + 1 < ranges.size(); ++i) {
        for (size_t j = i + 1; j < ranges.size(); ++j) {
            if (ranges[j].start < ranges[i].start) std::swap(ranges[i], ranges[j]);
        }
    }
    uintptr_t cursor = lo;
    for (const auto &r : ranges) {
        if (r.end <= lo) continue;
        if (r.start >= hi) break;
        if (r.start > cursor) {
            uintptr_t gapEnd = std::min(r.start, hi);
            if (gapEnd > cursor && (gapEnd - cursor) >= need) {
                return cursor;
            }
        }
        if (r.end > cursor) cursor = r.end;
    }
    if (hi > cursor && (hi - cursor) >= need) return cursor;
    return 0;
}

// ---------------------------------------------------------------------------
// 分支岛：`ldr x16, #8 ; br x16 ; .quad target`
// ---------------------------------------------------------------------------
void emitBranch(void *at, void *target) {
    auto *p = static_cast<uint32_t *>(at);
    // ldr x16, #8   => 0x58000050
    p[0] = 0x58000050u;
    // br x16        => 0xd61f0200
    p[1] = 0xd61f0200u;
    // 8 字节字面量
    std::memcpy(reinterpret_cast<char *>(at) + 8, &target, sizeof(target));
    __builtin___clear_cache(static_cast<char *>(at), static_cast<char *>(at) + 16);
}

// 找一块池子：目标函数 ±128MB 内的空洞，mmap 下来，改成 RX。
bool ensurePool(uintptr_t near) {
    if (gPool.base) return true;
    constexpr uintptr_t kReach = 0x7ffffff;   // ±128MB 内（留一点余量）
    uintptr_t lo = near > kReach ? near - kReach : 0x1000;
    uintptr_t hi = near + kReach;
    const size_t need = kSlotSize * kMaxSlots;

    auto holes = findHoles(lo, hi, need);
    if (holes.empty()) {
        __android_log_print(ANDROID_LOG_WARN, kTag,
                            "±128MB 内没有 %zu 字节的空洞（near=%p）", need, (void *) near);
        return false;
    }
    // **遍历所有候选**，第一个失败就试下一个 —— 地址随机化之后每次启动的空洞不同，
    // 只试一个会时灵时不灵（实测：同一份代码第一次成功、第二次 `找不到分支岛`）。
    void *m = MAP_FAILED;
    for (size_t i = 0; i < holes.size(); ++i) {
        uintptr_t hole = holes[i];
        m = mmap(reinterpret_cast<void *>(hole), need,
                 PROT_READ | PROT_WRITE,
                 MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
        if (m != MAP_FAILED) {
            __android_log_print(ANDROID_LOG_INFO, kTag,
                                "用第 %zu/%zu 个候选空洞 %p", i + 1,
                                holes.size(), (void *) hole);
            break;
        }
    }
    if (m == MAP_FAILED) {
        __android_log_print(ANDROID_LOG_WARN, kTag,
                            "%zu 个候选全部 mmap 失败: %s", holes.size(), strerror(errno));
        return false;
    }
    // **保持 RW**：分支岛是先写后执行的，mprotect 成 RX 之后再写会 SEGV_ACCERR
    // （实测：`Fatal signal 11, code 2 (SEGV_ACCERR), fault addr 0x6e80000000`）。
    // 写完由 `flushPool()` 统一改成 RX。
    gPool.base = reinterpret_cast<uintptr_t>(m);
    gPool.size = need;
    gPool.used = 0;
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "分支岛池 %p (%zu 字节)，距目标 %+ld",
                        m, need, (long) ((intptr_t) m - (intptr_t) near));
    return true;
}

// 把池子从 RW 改成 RX。**所有** emitBranch 之后必须调一次。
bool flushPool() {
    if (!gPool.base) return false;
    if (mprotect(reinterpret_cast<void *>(gPool.base), gPool.size,
                 PROT_READ | PROT_EXEC) != 0) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "flushPool mprotect RX 失败: %s",
                            strerror(errno));
        return false;
    }
    __builtin___clear_cache(reinterpret_cast<char *>(gPool.base),
                            reinterpret_cast<char *>(gPool.base + gPool.size));
    return true;
}

// 改池子里某个槽之前调它（把池子改回 RW）。
bool unfreezePool() {
    if (!gPool.base) return false;
    return mprotect(reinterpret_cast<void *>(gPool.base), gPool.size,
                    PROT_READ | PROT_WRITE) == 0;
}

void *allocSlot() {
    if (!gPool.base || gPool.used + kSlotSize > gPool.size) return nullptr;
    void *p = reinterpret_cast<void *>(gPool.base + gPool.used);
    gPool.used += kSlotSize;
    return p;
}

// 把一段可执行内存改成可写（改完再改回来）。
bool makeWritable(void *addr, size_t len) {
    uintptr_t page = reinterpret_cast<uintptr_t>(addr) & ~(uintptr_t) (getpagesize() - 1);
    uintptr_t end = (reinterpret_cast<uintptr_t>(addr) + len + getpagesize() - 1)
                    & ~(uintptr_t) (getpagesize() - 1);
    return mprotect(reinterpret_cast<void *>(page), end - page,
                    PROT_READ | PROT_WRITE | PROT_EXEC) == 0;
}

}  // namespace

// ---------------------------------------------------------------------------
// 公开接口
// ---------------------------------------------------------------------------

/**
 * hook 一个函数。返回跳板地址（调用它 = 调原函数），失败返回 nullptr。
 *
 * `target` 是函数入口，`hooker` 是替换函数。两者签名必须兼容。
 */
extern "C" void *kdkit_inline_hook(void *target, void *hooker) {
    if (!target || !hooker) return nullptr;

    const uintptr_t t = reinterpret_cast<uintptr_t>(target);
    if (!ensurePool(t)) return nullptr;

    for (auto &h : gHooks) {
        if (h.first == t) return h.second;
    }

    // ── 跳板：原函数头 16 字节 + 跳回 target+16 ──────────────────────────────
    //
    // 布局（连续 32 字节，allocSlot 保证）：
    //   +0   原函数头 16 字节（2 条指令）
    //   +16  `ldr x16,#8 ; br x16 ; .quad target+16`   ← 跳回
    //
    // **前提**：这 2 条指令不能是 PC 相对的（`adrp` / `ldr literal` / `b` / `bl`）。
    // ARM64 的函数序言几乎都是 `stp x29, x30, [sp, #-N]!` + `mov x29, sp`，
    // 不涉及 PC 相对寻址，所以搬移是安全的。如果碰上不是这种的，直接放弃 ——
    // 宁可 hook 不上，也不能把宿主搞崩。
    unfreezePool();   // 池子可能已经是 RX（上一个 hook 之后），先改回 RW
    void *slot = allocSlot();
    if (!slot) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "跳板槽用完");
        return nullptr;
    }
    const uint32_t *src = static_cast<const uint32_t *>(target);
    // **长度检查**：这个函数必须至少有 16 字节可改。
    // 实测踩过的坑：`art::Runtime::SetRuntimeDebugState` 只有 8 字节
    // （`str w1,[x0,#0x3d4]` + `ret`），硬改 16 字节会**覆盖下一个函数**，
    // 而且跳板搬走的 16 字节里有一半是别人的代码 —— 跳回去执行必崩
    // （`SEGV_ACCERR` 崩在 `libart+0x8a2188`）。
    //
    // 判据：前 4 条指令里如果出现 `ret`（0xd65f03c0）且位置 < 16 字节，
    // 说明函数太短，放弃。
    for (int i = 0; i < 4; ++i) {
        if (src[i] == 0xd65f03c0u && (i + 1) * 4 < 16) {
            __android_log_print(ANDROID_LOG_WARN, kTag,
                                "目标 %p 只有 %d 字节（太短，改了会覆盖相邻函数），放弃",
                                target, (i + 1) * 4);
            return nullptr;
        }
    }
    for (int i = 0; i < 2; ++i) {
        uint32_t insn = src[i];
        // PC 相对指令的高位特征：
        //   ADRP  1xx10000 ...
        //   B/BL  000101xx / 100101xx
        //   LDR literal 01x11000 / 01111000
        bool pcRel = ((insn & 0x9F000000u) == 0x90000000u) ||   // adrp
                     ((insn & 0x7C000000u) == 0x14000000u) ||   // b / bl
                     ((insn & 0x3B000000u) == 0x18000000u);     // ldr/ldrsw literal
        if (pcRel) {
            __android_log_print(ANDROID_LOG_WARN, kTag,
                                "目标 %p 第 %d 条指令是 PC 相对的（%#x），放弃 hook",
                                target, i, insn);
            return nullptr;
        }
    }
    std::memcpy(slot, target, 16);
    emitBranch(static_cast<char *>(slot) + 16, reinterpret_cast<void *>(t + 16));
    __builtin___clear_cache(static_cast<char *>(slot), static_cast<char *>(slot) + 32);

    // ── 分支岛：跳到 hooker ──────────────────────────────────────────────────
    void *island = allocSlot();
    if (!island) return nullptr;
    emitBranch(island, hooker);

    // ── 改目标函数头，跳到分支岛 ─────────────────────────────────────────────
    // 记下原来的权限，改完要恢复 —— 把 libart 的代码页永久改成 RWX 是最蠢的做法。
    uintptr_t tpage = t & ~(uintptr_t) (getpagesize() - 1);
    int origProt = PROT_READ | PROT_EXEC;
    {
        FILE *f = fopen("/proc/self/maps", "re");
        if (f) {
            char line[512];
            while (fgets(line, sizeof(line), f)) {
                unsigned long a = 0, b = 0;
                char perms[8] = {0};
                if (sscanf(line, "%lx-%lx %7s", &a, &b, perms) == 3
                    && tpage >= a && tpage < b) {
                    origProt = 0;
                    if (perms[0] == 'r') origProt |= PROT_READ;
                    if (perms[1] == 'w') origProt |= PROT_WRITE;
                    if (perms[2] == 'x') origProt |= PROT_EXEC;
                    break;
                }
            }
            fclose(f);
        }
    }
    if (!makeWritable(target, 16)) {
        __android_log_print(ANDROID_LOG_WARN, kTag,
                            "target 页不可写（%p）: %s", target, strerror(errno));
        return nullptr;
    }
    // **顺序至关重要**：必须先把池子改成 RX，再改目标函数。
    // 反过来会崩 —— 目标一被调用就跳到池子，而池子那时还是 RW，
    // 执行没有 X 权限的页 ⇒ `SEGV_ACCERR`（实测崩在
    // `art::Runtime::SetRuntimeDebugState` 里，就是被 hook 的那个函数）。
    flushPool();

    emitBranch(target, island);

    // 恢复目标页原权限（只读+可执行），别把 libart 代码页留成 RWX。
    mprotect(reinterpret_cast<void *>(tpage), getpagesize(), origProt);

    gHooks.emplace_back(t, slot);
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "hooked %p -> island %p (trampoline %p)", target, island, slot);
    return slot;
}

/** 这个进程能不能做 inline hook（探针用）。 */
extern "C" bool kdkit_inline_hook_probe(void *anyFunc) {
    if (!anyFunc) return false;
    return ensurePool(reinterpret_cast<uintptr_t>(anyFunc));
}

}  // namespace kdkit
