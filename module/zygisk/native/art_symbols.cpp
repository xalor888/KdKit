// ART 符号解析：先 dlsym，失败再手动走 ELF .dynsym。
//
// LSPlant 需要 libart.so 里的一批隐藏符号（PrettyMethod / ArtMethod::RegisterNative /
// Runtime::instance_ …）。Android 10+ 这些是 GLOBAL DEFAULT，正常 dlsym 就能拿到；
// 拿不到时退回读内存里的 ELF 动态段，按名字线性扫 .dynsym。
#include <android/log.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>
#include <cerrno>
#include <elf.h>
#include <link.h>
#include <cstring>
#include <cstdio>
#include <string>
#include <vector>
#include <dlfcn.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>
#include <cerrno>

namespace {
constexpr char kTag[] = "KdKitZygisk";

void *gArtHandle = nullptr;
uintptr_t gArtBase = 0;

// 从 /proc/self/maps 找 libart.so 的加载基址（offset==0 的那一段）。
uintptr_t findLibartBase() {
    FILE *f = fopen("/proc/self/maps", "re");
    if (!f) return 0;
    char line[512];
    uintptr_t base = 0;
    while (fgets(line, sizeof(line), f)) {
        if (!strstr(line, "libart.so")) continue;
        unsigned long start = 0, end = 0, off = 0;
        char perms[8] = {0};
        if (sscanf(line, "%lx-%lx %7s %lx", &start, &end, perms, &off) != 4) continue;
        // **只认 `r--p` + `off == 0`**。
        //
        // 实测这个 ROM 上 libart 有**两个** `off == 0` 的段：
        //   `70fd600000-70fe24b000 r--s 00000000`  ← APEX 的 dm-verity 共享映射，**不可执行**
        //   `7184000000-718418a000 r--p 00000000`  ← 真正的 PT_LOAD 基址
        // 取错第一个 ⇒ `base + st_value` 落在只读数据段 ⇒ 一调用就
        // `SEGV_ACCERR`（实测崩在 `art::Runtime::SetRuntimeDebugState`，
        // fault addr 正好等于算出来的符号地址）。
        if (off == 0 && perms[0] == 'r' && perms[3] == 'p') {
            base = start;
            break;
        }
    }
    fclose(f);
    return base;
}

// 某些 ART 符号在换版本时被**改名或拆分**，而 LSPlant 的预编译二进制里写死了旧名字。
// 这里维护一张"旧名 → 新名"的别名表，解析不到旧名时按表再试一次。
//
// 目前只有一条：Android 16 把 JitCodeCache::GarbageCollectCache 拆成了
// GetGarbageCollectCode + IncreaseCodeCacheCapacity。LSPlant 只是给这两个函数
// 挂钩子做 code cache 回收，用 GetGarbageCollectCode 的入口足够触发同一段逻辑。
struct AliasEntry {
    const char *oldName;
    const char *newName;
};

// 注意：**只放签名兼容的别名**。
// `JitCodeCache::GarbageCollectCache(JitCodeCache*, Thread*)` 在 Android 16 里
// 被拆成了 `GetGarbageCollectCode()`（返回 void*，无参数）等几个函数 —— 签名
// 完全不同。把后者当别名交给 LSPlant 去 hook，会在调用点 SIGSEGV（实测宿主
// 直接 signal 11）。所以 JIT 这条不做别名映射，让 LSPlant 自己判定跳过。
constexpr AliasEntry kAliases[] = {
    // 只是改了名字、签名一致：MarkVisiblyInitialized(Thread*) 的旧名。
    {"_ZN3art11ClassLinker26VisiblyInitializedCallback29AdjustThreadVisibilityCounterEPNS_6ThreadEl",
     "_ZN3art11ClassLinker26VisiblyInitializedCallback22MarkVisiblyInitializedEPNS_6ThreadE"},
    // 注意：**不要**给 SetEntryPointsToInterpreter 做别名。
    // 试过映射到 Instrumentation::GetOptimizedCodeFor(ArtMethod*) —— 签名看着一样，
    // 但语义完全不同（一个是"改成解释执行"，一个是"取优化代码"）。LSPlant 把 hook
    // 装上去之后，ART 正常流程一调用就 SIGSEGV（实测宿主崩溃 + zygote64 tombstone）。
    // 这条缺失由下面的 LSPlant 二进制补丁处理：整个 JIT/classlinker 可选化。
    // JIT code cache 的回收入口在 16 里被拆了；用同签名的
    // `Instrumentation::GetOptimizedCodeFor` 会错语义，所以留空 ——
    // 见下面 jitAliasAllowed()，LSPlant 对这条可以降级。
};

const char *aliasFor(const char *name) {
    for (const auto &a : kAliases) {
        if (strcmp(a.oldName, name) == 0) return a.newName;
    }
    return nullptr;
}

// 名字比较：允许 ART 的 `.__uniq.<hash>` 后缀。
bool nameMatches(const char *sym, const char *want) {
    const size_t wn = strlen(want);
    if (strncmp(sym, want, wn) != 0) return false;
    const char *tail = sym + wn;
    if (*tail == '\0') return true;
    static constexpr char kUniq[] = ".__uniq.";
    return strncmp(tail, kUniq, sizeof(kUniq) - 1) == 0;
}

// 在内存镜像里按名字扫 .dynsym。返回符号地址（已加基址）。
void *scanDynsym(uintptr_t base, const char *name) {
    if (!base) return nullptr;
    auto *eh = reinterpret_cast<Elf64_Ehdr *>(base);
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0) return nullptr;
    auto *ph = reinterpret_cast<Elf64_Phdr *>(base + eh->e_phoff);
    uintptr_t dyn = 0, dynsz = 0;
    for (int i = 0; i < eh->e_phnum; ++i) {
        if (ph[i].p_type == PT_DYNAMIC) {
            dyn = base + ph[i].p_vaddr;
            dynsz = ph[i].p_memsz;
        }
    }
    if (!dyn) return nullptr;
    uintptr_t symtab = 0, strtab = 0, hash = 0, gnuHash = 0;
    for (auto *d = reinterpret_cast<Elf64_Dyn *>(dyn); d->d_tag != DT_NULL; ++d) {
        switch (d->d_tag) {
            case DT_SYMTAB: symtab = base + d->d_un.d_ptr; break;
            case DT_STRTAB: strtab = base + d->d_un.d_ptr; break;
            case DT_HASH: hash = base + d->d_un.d_ptr; break;
            case DT_GNU_HASH: gnuHash = base + d->d_un.d_ptr; break;
        }
    }
    if (!symtab || !strtab) return nullptr;
    // 符号条数：DT_HASH 的第 2 个字就是 nchain。
    uint32_t count = 0;
    if (hash) {
        count = reinterpret_cast<uint32_t *>(hash)[1];
    } else if (gnuHash) {
        // GNU_HASH 没有直接的总数，按 bucket/chain 反推最大值。
        auto *gh = reinterpret_cast<uint32_t *>(gnuHash);
        uint32_t nbuckets = gh[0], symoff = gh[1], bloomSize = gh[2];
        auto *buckets = gh + 4 + bloomSize * 2;
        auto *chain = buckets + nbuckets;
        uint32_t maxSym = 0;
        for (uint32_t i = 0; i < nbuckets; ++i) {
            if (buckets[i] > maxSym) maxSym = buckets[i];
        }
        if (maxSym < symoff) return nullptr;
        uint32_t idx = maxSym;
        while (true) {
            uint32_t h = chain[idx - symoff];
            if (h & 1u) break;
            ++idx;
            if (idx > 400000) break;
        }
        count = idx + 1;
    }
    if (!count || count > 400000) return nullptr;
    auto *syms = reinterpret_cast<Elf64_Sym *>(symtab);
    const char *strs = reinterpret_cast<const char *>(strtab);
    for (uint32_t i = 0; i < count; ++i) {
        if (syms[i].st_name == 0) continue;
        const char *cur = strs + syms[i].st_name;
        // ART 开了 LTO，内部符号会带 `.__uniq.<hash>` 后缀（例：
        // `_ZN3artL15GetMethodShortyEP7_JNIEnvP10_jmethodID.__uniq.2240046...`）。
        // 按原名字精确比较会全部 miss，所以先剥掉这个后缀再比。
        if (!nameMatches(cur, name)) continue;
        if (syms[i].st_value == 0) continue;
        __android_log_print(ANDROID_LOG_INFO, kTag, "dynsym hit %s = 0x%lx", cur,
                            (unsigned long) (base + syms[i].st_value));
        return reinterpret_cast<void *>(base + syms[i].st_value);
    }
    return nullptr;
}
// libart 只导出 25 个符号（Android 16 起大幅收紧），但它在 `.gnu_debugdata`
// 里带了一份**压缩的 mini symtab**（.xz，约 1.9 MB，15000+ 个 FUNC）。
// LSPlant 需要的大部分 ART 内部符号只能从这份表里拿。
//
// 这里把它解压到内存，当作"第二本符号表"来查。
// liblzma 的最小 ABI 声明（只用到解压流）。
// 结构体布局必须与 <lzma/lzma12.h> 的 lzma_stream 一致 —— 前 6 个字段是
// next_in/avail_in/next_out/avail_out，其余是内部状态，保持指针大小的空洞即可。
struct LzmaStream {
    const uint8_t *next_in;
    size_t avail_in;
    uint64_t total_in;
    uint8_t *next_out;
    size_t avail_out;
    uint64_t total_out;
    const void *allocator;
    const void *internal;
    const void *reserved_ptr1;
    const void *reserved_ptr2;
    const void *reserved_ptr3;
    const void *reserved_ptr4;
    uint64_t reserved_int1;
    uint64_t reserved_int2;
    size_t reserved_int3;
    size_t reserved_int4;
    int reserved_enum1;
    int reserved_enum2;
};
constexpr int LZMA_OK = 0;
constexpr int LZMA_STREAM_END = 1;
constexpr int LZMA_FINISH = 3;
constexpr uint32_t LZMA_CONCATENATED = 0x08;
using LzmaStreamDecoder = int (*)(LzmaStream *, uint64_t, uint32_t);
using LzmaCode = int (*)(LzmaStream *, int);
using LzmaEnd = void (*)(LzmaStream *);

// xz 5.6.3 的 liblzma（静态链接）导出的三个函数。
extern "C" {
int lzma_stream_decoder(LzmaStream *strm, uint64_t memlimit, uint32_t flags);
int lzma_code(LzmaStream *strm, int action);
void lzma_end(LzmaStream *strm);
}

struct MiniSymtab {
    bool tried = false;
    std::vector<uint8_t> image;   // 解压后的 ELF
    bool ok = false;

    // 解压 + 定位 .symtab / .strtab
    const Elf64_Sym *syms = nullptr;
    uint32_t symCount = 0;
    const char *strs = nullptr;
    size_t strSize = 0;
};

MiniSymtab gMini;

// 内存镜像里的 "文件偏移 → 虚拟地址" 换算。
//
// 关键坑：`.sh_offset` 是**文件偏移**，而我们是按 dlopen 后的基址映射的 ——
// 直接 `base + sh_offset` 会读到别的地方（第一版就是这么错的，日志里连
// "no .gnu_debugdata" 都没打出来，因为整个 section header 表都读歪了）。
// 正确做法：遍历 PT_LOAD，把文件偏移换算成 p_vaddr + (off - p_offset)。
uintptr_t fileOffToAddr(uintptr_t base, const Elf64_Ehdr *eh, uint64_t off) {
    auto *ph = reinterpret_cast<const Elf64_Phdr *>(base + eh->e_phoff);
    for (int i = 0; i < eh->e_phnum; ++i) {
        if (ph[i].p_type != PT_LOAD) continue;
        if (off >= ph[i].p_offset && off < ph[i].p_offset + ph[i].p_filesz) {
            return base + ph[i].p_vaddr + (off - ph[i].p_offset);
        }
    }
    return 0;
}

// 从**磁盘上的 libart.so** 读 section header 表。
//
// 为什么不能只用内存镜像：Android 的 linker 按 PT_LOAD 映射，section header 表
// 不在任何 PT_LOAD 里（e_shoff 指向文件末尾附近），内存里读不到 —— 实测
// `no .gnu_debugdata`。所以把文件头 + section header 表单独读出来用。
// 文件路径由 /proc/self/maps 里 libart.so 那一行给出（app 能读 /apex，只是
// 不能写）。只读 4KB 头 + section 表，不整份读 12 MB。
struct DiskSections {
    bool tried = false;
    bool ok = false;
    std::vector<Elf64_Shdr> sh;
    std::vector<char> shstr;
    std::string path;
};

DiskSections gDisk;
int gDiskFd = -1;

// 按名字找节（**连续镜像**：我们自己解压出来的 mini ELF，base+offset 直接可用）。
const Elf64_Shdr *findSectionDirect(uintptr_t base, const Elf64_Ehdr *eh, const char *name) {
    if (eh->e_shoff == 0 || eh->e_shstrndx >= eh->e_shnum) return nullptr;
    auto *sh = reinterpret_cast<const Elf64_Shdr *>(base + eh->e_shoff);
    const Elf64_Shdr &shstr = sh[eh->e_shstrndx];
    const char *names = reinterpret_cast<const char *>(base + shstr.sh_offset);
    for (int i = 0; i < eh->e_shnum; ++i) {
        if (sh[i].sh_name >= shstr.sh_size) continue;
        if (strcmp(names + sh[i].sh_name, name) == 0) return &sh[i];
    }
    return nullptr;
}

// 按名字找节（用磁盘上的 section 表）。
const Elf64_Shdr *findDiskSection(const char *name) {
    for (size_t i = 0; i < gDisk.sh.size(); ++i) {
        const Elf64_Shdr &s = gDisk.sh[i];
        if (s.sh_name >= gDisk.shstr.size()) continue;
        if (strcmp(gDisk.shstr.data() + s.sh_name, name) == 0) return &s;
    }
    return nullptr;
}

bool loadDiskSections(uintptr_t base) {
    if (gDisk.tried) return gDisk.ok;
    gDisk.tried = true;

    // 1) 从 /proc/self/maps 找 libart.so 的路径
    FILE *f = fopen("/proc/self/maps", "re");
    if (!f) return false;
    char line[512];
    while (fgets(line, sizeof(line), f)) {
        if (!strstr(line, "libart.so")) continue;
        char *slash = strchr(line, '/');
        if (!slash) continue;
        char *nl = strchr(slash, '\n');
        if (nl) *nl = '\0';
        gDisk.path = slash;
        break;
    }
    fclose(f);
    if (gDisk.path.empty()) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "libart path not found in maps");
        return false;
    }

    int fd = open(gDisk.path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "open %s errno=%d", gDisk.path.c_str(), errno);
        return false;
    }
    Elf64_Ehdr eh{};
    if (pread(fd, &eh, sizeof(eh), 0) != (ssize_t) sizeof(eh) ||
        memcmp(eh.e_ident, ELFMAG, SELFMAG) != 0 || eh.e_shoff == 0 || eh.e_shnum == 0) {
        close(fd);
        return false;
    }
    gDisk.sh.resize(eh.e_shnum);
    ssize_t got = pread(fd, gDisk.sh.data(), sizeof(Elf64_Shdr) * eh.e_shnum, (off_t) eh.e_shoff);
    if (got != (ssize_t)(sizeof(Elf64_Shdr) * eh.e_shnum)) {
        close(fd);
        return false;
    }
    if (eh.e_shstrndx >= eh.e_shnum) {
        close(fd);
        return false;
    }
    const Elf64_Shdr &shstr = gDisk.sh[eh.e_shstrndx];
    __android_log_print(ANDROID_LOG_INFO, kTag, "shstrndx=%d off=%llu size=%llu",
                        (int) eh.e_shstrndx, (unsigned long long) shstr.sh_offset,
                        (unsigned long long) shstr.sh_size);
    gDisk.shstr.resize(shstr.sh_size);
    if (pread(fd, gDisk.shstr.data(), shstr.sh_size, (off_t) shstr.sh_offset) !=
        (ssize_t) shstr.sh_size) {
        close(fd);
        return false;
    }
    gDisk.ok = true;
    __android_log_print(ANDROID_LOG_INFO, kTag, "disk sections: %d from %s", (int) eh.e_shnum,
                        gDisk.path.c_str());
    // 文件描述符要留着：后面读 .gnu_debugdata 的压缩块。
    gDiskFd = fd;
    return true;
}

// 从内存镜像的 section header 里找某个名字的节。
const Elf64_Shdr *findSection(uintptr_t base, const Elf64_Ehdr *eh, const char *name) {
    if (eh->e_shoff == 0 || eh->e_shstrndx >= eh->e_shnum) return nullptr;
    uintptr_t shAddr = fileOffToAddr(base, eh, eh->e_shoff);
    if (!shAddr) return nullptr;
    auto *sh = reinterpret_cast<const Elf64_Shdr *>(shAddr);
    const Elf64_Shdr &shstr = sh[eh->e_shstrndx];
    uintptr_t namesAddr = fileOffToAddr(base, eh, shstr.sh_offset);
    if (!namesAddr) return nullptr;
    const char *names = reinterpret_cast<const char *>(namesAddr);
    for (int i = 0; i < eh->e_shnum; ++i) {
        if (sh[i].sh_name >= shstr.sh_size) continue;
        if (strcmp(names + sh[i].sh_name, name) == 0) return &sh[i];
    }
    return nullptr;
}

// 解压 .gnu_debugdata 并解析出 symtab。
void loadMiniSymtab(uintptr_t base) {
    if (gMini.tried) return;
    gMini.tried = true;
    if (!loadDiskSections(base)) return;
    // 列出前几个 section 名字，排障用。
    for (size_t i = 0; i < gDisk.sh.size() && i < 8; ++i) {
        if (gDisk.sh[i].sh_name < gDisk.shstr.size()) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "sec[%zu]=%s", i, gDisk.shstr.data() + gDisk.sh[i].sh_name);
        }
    }
    const Elf64_Shdr *sec = findDiskSection(".gnu_debugdata");
    if (!sec || sec->sh_size == 0) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "no .gnu_debugdata");
        return;
    }
    const size_t srcLen = sec->sh_size;
    __android_log_print(ANDROID_LOG_INFO, kTag, "gnu_debugdata: off=%llu size=%zu",
                        (unsigned long long) sec->sh_offset, srcLen);
    std::vector<uint8_t> src(srcLen);
    if (pread(gDiskFd, src.data(), srcLen, (off_t) sec->sh_offset) != (ssize_t) srcLen) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "read .gnu_debugdata failed");
        return;
    }
    // xz 压缩比约 6.5x，给 8 倍上限。
    size_t cap = srcLen * 8 + (1 << 20);
    gMini.image.resize(cap);
    // NDK 不带 lzma 头，运行时从系统的 liblzma.so 取（Android 一直有这个库）。
    // 用**静态链进来**的 liblzma（xz 5.6.3，见 module/zygisk/native/third_party）。
    // 不能用系统的 /system/lib64/liblzma.so —— 那个其实是 7-Zip 的 LZMA SDK
    // （只导出 SzArEx_* / XzUnpacker_*），没有 lzma_stream_decoder。
    LzmaStream strm{};
    if (lzma_stream_decoder(&strm, UINT64_MAX, LZMA_CONCATENATED) != LZMA_OK) {
        gMini.image.clear();
        return;
    }
    strm.next_in = src.data();
    strm.avail_in = srcLen;
    strm.next_out = gMini.image.data();
    strm.avail_out = cap;
    int rc = lzma_code(&strm, LZMA_FINISH);
    size_t outPos = cap - strm.avail_out;
    lzma_end(&strm);
    if (rc != LZMA_STREAM_END && rc != LZMA_OK) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "lzma rc=%d", (int) rc);
        gMini.image.clear();
        return;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "lzma out=%zu rc=%d", outPos, rc);
    gMini.image.resize(outPos);
    auto *meh = reinterpret_cast<const Elf64_Ehdr *>(gMini.image.data());
    if (memcmp(meh->e_ident, ELFMAG, SELFMAG) != 0) {
        gMini.image.clear();
        return;
    }
    // mini 镜像是**整份连续文件**（我们自己解压的），所以 base+offset 直接可用。
    uintptr_t mb = reinterpret_cast<uintptr_t>(gMini.image.data());
    // mini 镜像是连续文件（我们自己解压的），用直接映射查，不能走 PT_LOAD 换算。
    const Elf64_Shdr *symSec = findSectionDirect(mb, meh, ".symtab");
    const Elf64_Shdr *strSec = findSectionDirect(mb, meh, ".strtab");
    __android_log_print(ANDROID_LOG_INFO, kTag, "mini shoff=%llu shnum=%d sym=%p str=%p",
                        (unsigned long long) meh->e_shoff, (int) meh->e_shnum, (void *) symSec,
                        (void *) strSec);
    if (!symSec || !strSec) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "mini symtab missing sections");
        gMini.image.clear();
        return;
    }
    gMini.syms = reinterpret_cast<const Elf64_Sym *>(mb + symSec->sh_offset);
    gMini.symCount = static_cast<uint32_t>(symSec->sh_size / sizeof(Elf64_Sym));
    gMini.strs = reinterpret_cast<const char *>(mb + strSec->sh_offset);
    gMini.strSize = strSec->sh_size;
    gMini.ok = true;
    __android_log_print(ANDROID_LOG_INFO, kTag, "mini symtab: %u symbols, %zu bytes", gMini.symCount,
                        gMini.image.size());
}

// 在 mini symtab 里按名字查。
void *scanMini(const char *name) {
    if (!gMini.ok) return nullptr;
    for (uint32_t i = 0; i < gMini.symCount; ++i) {
        const Elf64_Sym &sym = gMini.syms[i];
        if (sym.st_name == 0 || sym.st_name >= gMini.strSize) continue;
        if (sym.st_value == 0) continue;
        if (!nameMatches(gMini.strs + sym.st_name, name)) continue;
        // mini symtab 的 st_value 是相对 libart 基址的 vaddr（落在 .text 节
        // 0x200000.. 的范围内，实测 0x86dc58 对应 GetMethodShorty）。
        __android_log_print(ANDROID_LOG_INFO, kTag, "mini hit %s = 0x%lx",
                            gMini.strs + sym.st_name,
                            (unsigned long) (gArtBase + sym.st_value));
        return reinterpret_cast<void *>(gArtBase + sym.st_value);
    }
    return nullptr;
}

} // namespace

// 给 LSPlant 用的解析器：先 dlsym，再手动扫。
//
// **必须 extern "C"**：`lsplant_bridge.cpp` 里的声明是 `extern "C"`，两边名字不一致时
// 链接期不会报错（弱引用），运行时 dlopen 才炸：
//   `cannot locate symbol "kdkit_art_symbol_resolver" referenced by "/memfd:jit-cache"`
extern "C" void *kdkit_art_symbol_resolver(const char *name, size_t len, bool prefix) {
    std::string n(name, len);
    if (!gArtHandle) {
        gArtHandle = dlopen("libart.so", RTLD_NOW | RTLD_NOLOAD);
        if (!gArtHandle) gArtHandle = dlopen("libart.so", RTLD_NOW);
        gArtBase = findLibartBase();
        __android_log_print(ANDROID_LOG_INFO, kTag, "libart handle=%p base=0x%lx",
                            gArtHandle, (unsigned long) gArtBase);
    }
    if (!prefix && gArtHandle) {
        if (void *p = dlsym(gArtHandle, n.c_str())) return p;
    }
    if (!prefix) {
        if (void *p = scanDynsym(gArtBase, n.c_str())) return p;
        loadMiniSymtab(gArtBase);
        if (void *p = scanMini(n.c_str())) return p;
    } else {
        // 前缀解析：扫 .dynstr，找第一个以该前缀开头的名字。
        if (gArtBase) {
            auto *eh = reinterpret_cast<Elf64_Ehdr *>(gArtBase);
            if (memcmp(eh->e_ident, ELFMAG, SELFMAG) == 0) {
                auto *ph = reinterpret_cast<Elf64_Phdr *>(gArtBase + eh->e_phoff);
                uintptr_t dyn = 0;
                for (int i = 0; i < eh->e_phnum; ++i) {
                    if (ph[i].p_type == PT_DYNAMIC) dyn = gArtBase + ph[i].p_vaddr;
                }
                uintptr_t strtab = 0;
                size_t strsz = 0;
                if (dyn) {
                    for (auto *d = reinterpret_cast<Elf64_Dyn *>(dyn); d->d_tag != DT_NULL; ++d) {
                        if (d->d_tag == DT_STRTAB) strtab = gArtBase + d->d_un.d_ptr;
                        if (d->d_tag == DT_STRSZ) strsz = d->d_un.d_val;
                    }
                }
                if (strtab && strsz) {
                    const char *s = reinterpret_cast<const char *>(strtab);
                    size_t off = 0;
                    while (off + n.size() < strsz) {
                        const char *cur = s + off;
                        size_t l = strlen(cur);
                        if (l >= n.size() && n.compare(0, n.size(), cur, n.size()) == 0) {
                            // 去掉 __uniq 后缀后再走一次精确查找
                            std::string base_name(cur, l);
                            size_t up = base_name.find(".__uniq.");
                            if (up != std::string::npos) base_name.resize(up);
                            if (void *p = scanDynsym(gArtBase, base_name.c_str())) return p;
                            if (void *p = scanDynsym(gArtBase, cur)) return p;
                        }
                        off += l + 1;
                    }
                }
            }
        }
    }
    // 最后一步：查别名表。某些符号在 ART 换版本时被改名/拆分，
    // 而 LSPlant 的预编译二进制里写死了旧名字。
    if (!prefix) {
        if (const char *alt = aliasFor(n.c_str())) {
            if (void *p = scanDynsym(gArtBase, alt)) {
                __android_log_print(ANDROID_LOG_INFO, kTag, "alias %s -> %s", n.c_str(), alt);
                return p;
            }
            if (void *p = scanMini(alt)) {
                __android_log_print(ANDROID_LOG_INFO, kTag, "alias(mini) %s -> %s", n.c_str(), alt);
                return p;
            }
        }
    }
    __android_log_print(ANDROID_LOG_WARN, kTag, "art symbol miss: %s%s", prefix ? "prefix:" : "", n.c_str());
    return nullptr;
}
