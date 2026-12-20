// ArtMethod entry_point_ 数据写 hook —— 绕开 ±128MB 分支岛限制。
//
// 为什么不用 shadowhook / LSPlant：
//   arm64 的 inline hook 需要在目标函数 ±128MB 内放分支岛，libart 周围没有空洞，
//   shadowhook 报 `Alloc island for exit failed`。任何"想办法在 libart 旁边弄一块
//   可执行内存"的路线都要改代码页，实测会让宿主 SIGSEGV。
//
// 这里换一条路：**完全不碰代码页**。
//   ART 每个方法是一个 `art::ArtMethod` 对象（在 linear alloc / dex cache 里，
//   普通可写数据）。它有一个 `entry_point_` 字段，ART 调方法时读它跳转。
//   把那个指针改掉 = 改数据段的一个函数指针，和 PLT/GOT hook 同一个思路，
//   但目标更干净：不需要分支岛，因为**没有距离限制**。
//
// 偏移怎么来的（不是猜的）：
//   反汇编 libart.so 的 `art::ArtMethod::CopyFrom(ArtMethod*, PointerSize)`：
//     memcpy(dst, src, 4)                       ; declaring_class_ 0..3
//     x22 = align(ptr_size, ptr_size) = 16      ; 8 字节对齐后的字段起点
//     memcpy(dst, src, 16 + 2*8 = 32)           ; 4 个指针字段 16/24/32/40
//     ldr  x25, [dst, 16+8=24]                  ; 读 entry_point_
//   => declaring_class_@0, access_flags_@4, data_@16, entry_point_@24
//
// 桩函数放在**我们自己 .so 的 .text** 里（本来就 RX），不用 mmap、不用 mprotect、
// 不用 memfd。返回 false 的桩只需要 `eor w0,w0,w0; ret`，与调用约定无关
// （quick 编译码 / nterp / 解释器，布尔返回值都在 w0）。
//
// 2026-12-20：从「只钩 1 个方法」扩到一张目标表（gT，见下），并接上
//   video_explain_unlock 开关（HookCore 的等价物）：
//     * 开  → 桩拦截（返回 false / 跳过 / 强制改参数）；
//     * 关  → 桩「转发」：把保存的原 entry_point_ 原样调用（不是拦截）；
//     * 读不到配置 → 沿用 KdKit 的 defaultOn=false → 转发（不拦截）。
//   开关来自宿主 SharedPreferences("kdkit_host")（app_data_dir/shared_prefs/kdkit_host.xml），
//   也兼容 app_data_dir/shared_prefs/kdkit.xml。轮询线程每 200ms 重读一次（热开关）。
//
// 安全前提（"不许把宿主搞崩"）：
//   1. 写之前查 /proc/self/maps，确认 ArtMethod 所在页真的可写，不可写就放弃；
//   2. 原 entry_point 必须是像样的代码指针（>0x1000），否则回滚；
//   3. 任何一步失败都只打日志，不改别的东西 —— 干净降级；
//   4. 模块 .so 不能 dlclose（桩在它里面），所以调用方跳过 DLCLOSE_MODULE_LIBRARY；
//   5. 转发（开关关）走保存的原 entry_point_，参数原样：实例方法 x0=ArtMethod*, x1=this。
#include <android/log.h>
#include <jni.h>
#include <pthread.h>
#include <unistd.h>

#include <atomic>
#include <cstdio>
#include <cstring>

// asm 桩可读的全局：gate 的 C 侧镜像（refreshGate 里同步）+
// 每个 target 的原 entry_point_（asm 转发用），下标 = TargetId。
extern "C" {
__attribute__((visibility("hidden"))) volatile int kdkit_gate = 0;
__attribute__((visibility("hidden"))) void *kdkit_orig_ptrs[12] = {nullptr};
}

namespace kdkit {
constexpr char kTag[] = "KdKitZygisk";

// art::ArtMethod 的 ptr_sized_fields_ 起点。64 位上：
//   declaring_class_@0  access_flags_@4  dex_method_index_@8  method_index_@10
//   hotness_count_@12   ptr_sized_fields_@16
//     dex_cache_resolved_methods_@16
//     dex_cache_resolved_types_@24
//     entry_point_@32
//     data_@40
// 但 LTO 之后从 CopyFrom 反汇编里只能看出 memcpy 了 2 个指针字段，
// 所以偏移**不靠猜**：下面 findEntryPointOff 会实测扫一遍再决定。
constexpr size_t kPtrFieldsStart = 16;
constexpr size_t kScanLimit = 56;   // 扫到 48 就够，多留一点余量
constexpr size_t kEntryPointOff = 32;   // 文档值，实测会校验

// ============================================================================
// 目标表
// ============================================================================
// gated=true 的目标受 video_explain_unlock 开关控制：开 → 桩的拦截动作，
// 关 → 调原 entry_point_（转发）。gated=false 的只观察+原样转发（没有拦截动作）。
enum TargetId : int {
    T_N = 0,          // mask.d#n(I)Z        布尔门：false = 不拦
    T_M,              // mask.d#m()V          盖会员蒙层
    T_H,              // mask.d#h()V          完成态（「重新播放」）
    T_SHOWUPDATE,     // MaskVipNormalView#showUpdateUIData()V
    T_GETURL,         // MultipleVideoBean#getUrl()Ljava/lang/String;
    T_SETHASBUY,      // MultipleVideoBean#setHasBuy(I)V  强制 1
    T_ADBTN_VIP,      // MaskVipNormalView#setAdBtnShow(Z)V
    T_ADBTN_SVIP,     // MaskSVipNormalView#setAdBtnShow(Z)V
    T_ADBTN_SVIPWEB,  // MaskSVipWebViewYinLiuView#setAdBtnShow(Z)V
    // ── 去截屏限制（AllowScreenshot）────────────────────────────────────────
    // 这三条是"改参数 + 转发"：`Window.setFlags(int flags, int mask)` 要同时
    // 清掉 flags 和 mask 里的 FLAG_SECURE(0x2000)，否则 `flags & ~mask` 会把别的位也改掉。
    T_SETFLAGS,       // android.view.Window#setFlags(II)V
    T_ADD_FLAGS,      // android.view.Window#addFlags(I)V
    T_SET_FLAGS_VIEW, // android.view.SurfaceView / TextureView 上的同义调用（见下）
    T_COUNT
};

struct Target {
    const char *cls;
    const char *method;
    const char *sig;
    void *stub;
    const char *label;
    bool gated;
    void *orig;       // 原 entry_point_（转发用）
    void *artMethod;  // 该方法的 ArtMethod*（= jmethodID）
    size_t off;       // entry_point_ 实测偏移（装的时候记下来，drift 检查用）
    bool installed;
};

// 桩函数原型（定义在下面）
extern "C" {
jboolean kdkit_stub_n(void *, void *, jint);
void kdkit_stub_m(void *, void *);
void kdkit_stub_h(void *, void *);
void kdkit_stub_showupdate(void *, void *);
jstring kdkit_stub_geturl(void *, void *);
void kdkit_stub_sethasbuy(void *, void *, jint);
void kdkit_stub_setadbtn_vip(void *, void *, jint);
void kdkit_stub_setadbtn_svip(void *, void *, jint);
void kdkit_stub_setadbtn_svipweb(void *, void *, jint);
void kdkit_stub_setflags(void *, void *, jint, jint);
void kdkit_stub_addflags(void *, void *, jint);
void kdkit_stub_clearflags(void *, void *, jint);
}

static Target gT[T_COUNT] = {
    {"com.zybang.sdk.player.ui.component.mask.d", "n", "(I)Z", (void *) &kdkit_stub_n,
     "mask.d.n(I)Z", true},
    {"com.zybang.sdk.player.ui.component.mask.d", "m", "()V", (void *) &kdkit_stub_m,
     "mask.d.m()V", true},
    {"com.zybang.sdk.player.ui.component.mask.d", "h", "()V", (void *) &kdkit_stub_h,
     "mask.d.h()V", true},
    {"com.zybang.sdk.player.ui.component.mask.MaskVipNormalView", "showUpdateUIData", "()V",
     (void *) &kdkit_stub_showupdate, "MaskVipNormalView.showUpdateUIData()V", true},
    {"com.zybang.sdk.player.ui.model.MultipleVideoBean", "getUrl", "()Ljava/lang/String;",
     (void *) &kdkit_stub_geturl, "MultipleVideoBean.getUrl()Ljava/lang/String;", false},
    {"com.zybang.sdk.player.ui.model.MultipleVideoBean", "setHasBuy", "(I)V",
     (void *) &kdkit_stub_sethasbuy, "MultipleVideoBean.setHasBuy(I)V", true},
    {"com.zybang.sdk.player.ui.component.mask.MaskVipNormalView", "setAdBtnShow", "(Z)V",
     (void *) &kdkit_stub_setadbtn_vip, "MaskVipNormalView.setAdBtnShow(Z)V", true},
    {"com.zybang.sdk.player.ui.component.mask.MaskSVipNormalView", "setAdBtnShow", "(Z)V",
     (void *) &kdkit_stub_setadbtn_svip, "MaskSVipNormalView.setAdBtnShow(Z)V", true},
    {"com.zybang.sdk.player.ui.component.mask.MaskSVipWebViewYinLiuView", "setAdBtnShow", "(Z)V",
     (void *) &kdkit_stub_setadbtn_svipweb, "MaskSVipWebViewYinLiuView.setAdBtnShow(Z)V", true},
    // 去截屏限制：平台类，不走 gate（去截屏不该跟视频开关联动）。
    {"android.view.Window", "setFlags", "(II)V",
     (void *) &kdkit_stub_setflags, "Window.setFlags(II)V", false},
    {"android.view.Window", "addFlags", "(I)V",
     (void *) &kdkit_stub_addflags, "Window.addFlags(I)V", false},
    {"android.view.Window", "clearFlags", "(I)V",
     (void *) &kdkit_stub_clearflags, "Window.clearFlags(I)V", false},
};

// ============================================================================
// 开关：video_explain_unlock（HookCore 等价）
// ============================================================================
// 来源（按优先级）：
//   1. <app_data_dir>/shared_prefs/kdkit_host.xml  （宿主 SharedPreferences("kdkit_host")）
//   2. <app_data_dir>/shared_prefs/kdkit.xml       （模块名同款 prefs）
// 都读不到 → 取 KdKit 的 defaultOn=false：不拦截（转发）。
static std::atomic<int> gGate{-1};   // -1 未知/未读，0 关，1 开
static char gDataDir[512] = {0};
static JavaVM *g_vm = nullptr;

static bool gateOn() { return gGate.load(std::memory_order_acquire) == 1; }

// 在一个 SharedPreferences XML 里找 <boolean name="video_explain_unlock" value="true" />。
// 返回 1=true, 0=false, -1=没有这个 key。
static int parseGateFile(const char *path, const char **why) {
    FILE *f = fopen(path, "re");
    if (!f) return -1;
    char buf[65536];
    size_t n = fread(buf, 1, sizeof(buf) - 1, f);
    fclose(f);
    buf[n] = '\0';
    const char *p = strstr(buf, "video_explain_unlock");
    if (!p) return -1;
    const char *v = strstr(p, "value=\"");
    if (!v) return -1;
    v += 7;
    if (strncmp(v, "true", 4) == 0) { *why = path; return 1; }
    if (strncmp(v, "false", 5) == 0) { *why = path; return 0; }
    if (*v == '1') { *why = path; return 1; }
    if (*v == '0') { *why = path; return 0; }
    return -1;
}

static void refreshGate() {
    if (!gDataDir[0]) return;
    char p1[600], p2[600];
    snprintf(p1, sizeof(p1), "%s/shared_prefs/kdkit_host.xml", gDataDir);
    snprintf(p2, sizeof(p2), "%s/shared_prefs/kdkit.xml", gDataDir);
    const char *why = "";
    int v = parseGateFile(p1, &why);
    if (v < 0) v = parseGateFile(p2, &why);
    if (v < 0) { v = 0; why = "defaultOn=false (no key)"; }
    int prev = gGate.exchange(v, std::memory_order_acq_rel);
    kdkit_gate = (v == 1) ? 1 : 0;
    if (prev != v) {
        __android_log_print(ANDROID_LOG_INFO, kTag,
                            "gate video_explain_unlock=%d (%s) prev=%d", v, why, prev);
    }
}

// 由 kdkit_zygisk.cpp 在 postAppSpecialize 里调用（args->app_data_dir）。
extern "C" void kdkit_set_data_dir(const char *dir) {
    if (!dir) return;
    snprintf(gDataDir, sizeof(gDataDir), "%s", dir);
    refreshGate();
}

// ============================================================================
// 桩函数：**必须是汇编尾跳**（不能从 C 里 call 原 entry_point_）
// ============================================================================
// 2026-12-20 实测：C 函数里 `fn(artMethod, self, arg)` 直接调原 entry_point_
// 会 SIGSEGV（gate 切 0 后第一次 n() ⇒ Process died: signal 11）。
// 原因：ART arm64 quick 调用约定把 Thread* 放在 x19（rSELF）；C 编译器会把
// callee-saved 的 x19 拿去当局部变量，原方法一读 rSELF 就崩。
// 所以转发路径用汇编写：**一个寄存器都不碰**，直接 `br x16` 到原 entry_point_。
// gate=开 的分支才 `b` 进 C 处理函数（它只读参数/打日志/返回常量，不调原方法）。
//
// 每个桩的布局都相同：
//   adrp x16, kdkit_gate ; ldr w16,[x16] ; cbnz w16, 1f
//   adrp x16, kdkit_orig_ptrs ; ldr x16,[x16,#IDX*8] ; br x16   ← 转发（不动寄存器）
// 1: b kdkit_h_<name>                                              ← 拦截（C 处理函数）
extern "C" {

// ---- C 处理函数（gate=开 的拦截动作）----
static int g_logN = 0, g_logM = 0, g_logH = 0, g_logShow = 0, g_logUrl = 0;

static bool shouldLog(int *cnt) {
    int n = __atomic_add_fetch(cnt, 1, __ATOMIC_RELAXED);
    return n <= 3 || (n % 50) == 0;
}

__attribute__((used)) jboolean kdkit_h_n(void *artMethod, void *self, jint arg) {
    (void) artMethod; (void) self;
    if (shouldLog(&g_logN))
        __android_log_print(ANDROID_LOG_INFO, kTag, "HOOKED mask.d.n(I)Z arg=%d -> false",
                            (int) arg);
    return JNI_FALSE;
}

__attribute__((used)) void kdkit_h_m(void *artMethod, void *self) {
    (void) artMethod; (void) self;
    if (shouldLog(&g_logM))
        __android_log_print(ANDROID_LOG_INFO, kTag, "HOOKED mask.d.m()V -> skipped (#%d)",
                            g_logM);
}

__attribute__((used)) void kdkit_h_h(void *artMethod, void *self) {
    (void) artMethod; (void) self;
    if (shouldLog(&g_logH))
        __android_log_print(ANDROID_LOG_INFO, kTag, "HOOKED mask.d.h()V -> skipped (#%d)",
                            g_logH);
}

__attribute__((used)) void kdkit_h_showupdate(void *artMethod, void *self) {
    (void) artMethod; (void) self;
    if (shouldLog(&g_logShow))
        __android_log_print(ANDROID_LOG_INFO, kTag,
                            "HOOKED MaskVipNormalView.showUpdateUIData()V -> skipped (#%d)",
                            g_logShow);
}

// getUrl：调用原方法后打日志（asm 里 blr 原 entry_point_，结果留在 x20）。
// 这个 C 函数只做日志，不碰 ART 调用约定。
__attribute__((used)) void kdkit_log_geturl(jobject r) {
    if (!kdkit_gate) return;
    if (!shouldLog(&g_logUrl)) return;
    JNIEnv *env = nullptr;
    if (g_vm && g_vm->GetEnv((void **) &env, JNI_VERSION_1_6) == JNI_OK && env && r) {
        const char *s = env->GetStringUTFChars(static_cast<jstring>(r), nullptr);
        if (s) {
            __android_log_print(ANDROID_LOG_INFO, kTag,
                                "HOOKED MultipleVideoBean.getUrl() -> %s (#%d)", s, g_logUrl);
            env->ReleaseStringUTFChars(static_cast<jstring>(r), s);
        }
        if (env->ExceptionCheck()) env->ExceptionClear();
    } else {
        __android_log_print(ANDROID_LOG_INFO, kTag,
                            "HOOKED MultipleVideoBean.getUrl() -> %p (#%d)", (void *) r,
                            g_logUrl);
    }
}

// setHasBuy 的 gate=开 日志（asm 调，参数是原 arg）
__attribute__((used)) void kdkit_log_sethasbuy(jint arg) {
    if (arg != 1)
        __android_log_print(ANDROID_LOG_INFO, kTag,
                            "HOOKED MultipleVideoBean.setHasBuy(I)V arg=%d -> forced 1",
                            (int) arg);
}

__attribute__((used)) void kdkit_log_setadbtn(const char *label, jint arg) {
    if (!arg)
        __android_log_print(ANDROID_LOG_INFO, kTag, "HOOKED %s arg=0 -> forced true", label);
}

// gate=关 的「转发」也要有日志（证明桩真的被调用到了、走了转发）：用普通 C 函数，
// 但它不调原方法（asm 负责跳）。
__attribute__((used)) void kdkit_log_forward(const char *label) {
    static int n = 0;
    if (shouldLog(&n)) __android_log_print(ANDROID_LOG_INFO, kTag, "HOOKED %s -> forward orig", label);
}

}  // extern "C"

#define KD_GATE_HEAD                                                    \
    "  adrp x16, kdkit_gate\n"                                          \
    "  add  x16, x16, :lo12:kdkit_gate\n"                                \
    "  ldr  w16, [x16]\n"                                                \
    "  cbnz w16, 1f\n"                                                   \
    "  adrp x16, kdkit_orig_ptrs\n"                                      \
    "  add  x16, x16, :lo12:kdkit_orig_ptrs\n"

#define KD_ASM_GATE_STUB(sym, idx, handler)                              \
    __asm__(".text\n" ".p2align 4\n"                                     \
            ".global " sym "\n" ".type " sym ", %function\n"             \
            sym ":\n" KD_GATE_HEAD                                   \
            "  ldr  x16, [x16, #" #idx "]\n"                             \
            "  br   x16\n"                                                \
            "1:\n"                                                        \
            "  b    " handler "\n");

KD_ASM_GATE_STUB("kdkit_stub_n", 0, "kdkit_h_n")
KD_ASM_GATE_STUB("kdkit_stub_m", 8, "kdkit_h_m")
KD_ASM_GATE_STUB("kdkit_stub_h", 16, "kdkit_h_h")
KD_ASM_GATE_STUB("kdkit_stub_showupdate", 24, "kdkit_h_showupdate")

// setHasBuy(I)V：gate=开 → 参数改成 1 再转发；gate=关 → 原参数转发。
__asm__(".text\n" ".p2align 4\n"
        ".global kdkit_stub_sethasbuy\n" ".type kdkit_stub_sethasbuy, %function\n"
        "kdkit_stub_sethasbuy:\n" KD_GATE_HEAD
        "  ldr  x16, [x16, #40]\n"        // T_SETHASBUY = 5
        "  br   x16\n"
        "1:\n"
        "  stp x29, x30, [sp, #-16]!\n"
        "  stp x0, x1, [sp, #-16]!\n"
        "  stp x2, x3, [sp, #-16]!\n"
        "  mov w0, w2\n"
        "  bl  kdkit_log_sethasbuy\n"
        "  ldp x2, x3, [sp], #16\n"
        "  ldp x0, x1, [sp], #16\n"
        "  ldp x29, x30, [sp], #16\n"
        "  mov w2, #1\n"
        "  adrp x16, kdkit_orig_ptrs\n"
        "  add  x16, x16, :lo12:kdkit_orig_ptrs\n"
        "  ldr  x16, [x16, #40]\n"
        "  br   x16\n");

// ── 去截屏限制：清 FLAG_SECURE(0x2000) 再转发 ───────────────────────────────
//
// `Window.setFlags(int flags, int mask)`：两个都要清，否则 `flags & ~mask` 的
// 语义会把别的位一起改掉（Kotlin 侧的 `AllowScreenshot` 注释里写了同一条）。
// `addFlags(int)` / `clearFlags(int)`：只清一个。
//
// 这三个**不受 gate 控制**（去截屏跟视频开关没关系），所以没有 KD_GATE_HEAD。
#define FLAG_SECURE_BIC 0xffffdfff   // ~0x2000，arm64 立即数编码要求

__asm__(".text\n" ".p2align 4\n"
        ".global kdkit_stub_setflags\n" ".type kdkit_stub_setflags, %function\n"
        "kdkit_stub_setflags:\n"
        "  and  w2, w2, #0xffffdfff\n"   // flags &= ~FLAG_SECURE
        "  and  w3, w3, #0xffffdfff\n"   // mask  &= ~FLAG_SECURE
        "  adrp x16, kdkit_orig_ptrs\n"
        "  add  x16, x16, :lo12:kdkit_orig_ptrs\n"
        "  ldr  x16, [x16, #72]\n"       // T_SETFLAGS = 9
        "  br   x16\n");

__asm__(".text\n" ".p2align 4\n"
        ".global kdkit_stub_addflags\n" ".type kdkit_stub_addflags, %function\n"
        "kdkit_stub_addflags:\n"
        "  and  w2, w2, #0xffffdfff\n"
        "  adrp x16, kdkit_orig_ptrs\n"
        "  add  x16, x16, :lo12:kdkit_orig_ptrs\n"
        "  ldr  x16, [x16, #80]\n"       // T_ADD_FLAGS = 10
        "  br   x16\n");

__asm__(".text\n" ".p2align 4\n"
        ".global kdkit_stub_clearflags\n" ".type kdkit_stub_clearflags, %function\n"
        "kdkit_stub_clearflags:\n"
        "  and  w2, w2, #0xffffdfff\n"
        "  adrp x16, kdkit_orig_ptrs\n"
        "  add  x16, x16, :lo12:kdkit_orig_ptrs\n"
        "  ldr  x16, [x16, #88]\n"       // T_SET_FLAGS_VIEW = 11
        "  br   x16\n");

// setAdBtnShow(Z)V x3：gate=开 → 参数改成 1 再转发。
#define KD_ASM_ADBTN(sym, idx, loglabel)                                  \
    __asm__(".text\n" ".p2align 4\n"                                      \
            ".global " sym "\n" ".type " sym ", %function\n"              \
            sym ":\n" KD_GATE_HEAD                                    \
            "  ldr  x16, [x16, #" #idx "]\n"                              \
            "  br   x16\n"                                                \
            "1:\n"                                                        \
            "  stp x29, x30, [sp, #-16]!\n"                               \
            "  stp x0, x1, [sp, #-16]!\n"                                 \
            "  stp x2, x3, [sp, #-16]!\n"                                 \
            "  adrp x0, " loglabel "\n"                                   \
            "  add  x0, x0, :lo12:" loglabel "\n"                         \
            "  mov w1, w2\n"                                              \
            "  bl  kdkit_log_setadbtn\n"                                  \
            "  ldp x2, x3, [sp], #16\n"                                   \
            "  ldp x0, x1, [sp], #16\n"                                   \
            "  ldp x29, x30, [sp], #16\n"                                 \
            "  mov w2, #1\n"                                              \
            "  adrp x16, kdkit_orig_ptrs\n"                               \
            "  add  x16, x16, :lo12:kdkit_orig_ptrs\n"                    \
            "  ldr  x16, [x16, #" #idx "]\n"                              \
            "  br   x16\n");

#define KD_ADBTN_LABEL(lbl) ".rodata\n" lbl ":\n .asciz \"" 
// 简化：给每个 setAdBtnShow 用同一段 label 文本（直接内联字符串）
__asm__(".section .rodata\n"
        ".Ladbtn_vip_lbl: .asciz \"MaskVipNormalView.setAdBtnShow(Z)V\"\n"
        ".Ladbtn_svip_lbl: .asciz \"MaskSVipNormalView.setAdBtnShow(Z)V\"\n"
        ".Ladbtn_svipweb_lbl: .asciz \"MaskSVipWebViewYinLiuView.setAdBtnShow(Z)V\"\n"
        ".text\n");

KD_ASM_ADBTN("kdkit_stub_setadbtn_vip", 48, ".Ladbtn_vip_lbl")
KD_ASM_ADBTN("kdkit_stub_setadbtn_svip", 56, ".Ladbtn_svip_lbl")
KD_ASM_ADBTN("kdkit_stub_setadbtn_svipweb", 64, ".Ladbtn_svipweb_lbl")

// getUrl：先 blr 原 entry_point_（x19 原封不动，安全）再进 C 日志函数。
__asm__(
    ".text\n" ".p2align 4\n"
    ".global kdkit_stub_geturl\n" ".type kdkit_stub_geturl, %function\n"
    "kdkit_stub_geturl:\n"
    "  stp x29, x30, [sp, #-32]!\n"
    "  stp x19, x20, [sp, #16]\n"
    "  adrp x16, kdkit_orig_ptrs\n"
    "  add  x16, x16, :lo12:kdkit_orig_ptrs\n"
    "  ldr  x16, [x16, #32]\n"      // T_GETURL = 4
    "  blr  x16\n"
    "  mov  x20, x0\n"
    "  mov  x0, x20\n"
    "  bl   kdkit_log_geturl\n"
    "  mov  x0, x20\n"
    "  ldp x19, x20, [sp, #16]\n"
    "  ldp x29, x30, [sp], #32\n"
    "  ret\n");

// ============================================================================
// 安全校验 / 布局实测
// ============================================================================
// 查 /proc/self/maps 里 p 所在映射的权限位。perm[0]=r perm[1]=w perm[2]=x
bool pagePerm(const void *p, int idx) {
    FILE *f = fopen("/proc/self/maps", "re");
    if (!f) return false;
    char line[512];
    const unsigned long addr = reinterpret_cast<unsigned long>(p);
    bool ok = false;
    while (fgets(line, sizeof line, f)) {
        unsigned long lo = 0, hi = 0;
        char perm[8] = {0};
        if (sscanf(line, "%lx-%lx %7s", &lo, &hi, perm) != 3) continue;
        if (addr >= lo && addr < hi) {
            ok = (perm[idx] == (idx == 1 ? 'w' : 'x'));
            break;
        }
    }
    fclose(f);
    return ok;
}
bool pageWritable(const void *p) { return pagePerm(p, 1); }
bool pageExecutable(const void *p) { return pagePerm(p, 2); }

// 实测 ArtMethod 布局：把 ptr_sized_fields_ 区间里每个 8 字节槽都读一遍，
// 打印值 + 是否可执行 + 是否在堆/映射里。
//
// 为什么要实测而不是硬编码：Android 16 的 libart 经过 LTO，
// CopyFrom 的常量折叠掉了，看不出 entry_point_ 到底在 24 还是 32。
// 靠"哪个槽是可执行指针"就能唯一确定 —— 其余槽都是堆指针（data_ 可能指向
// 解释器/JIT 元数据，但只有 entry_point_ 会稳定指向 libart 的 .text）。
void dumpLayout(void *artMethod) {
    auto *base = reinterpret_cast<char *>(artMethod);
    __android_log_print(ANDROID_LOG_INFO, kTag, "--- ArtMethod %p layout ---", artMethod);
    for (size_t off = kPtrFieldsStart; off < kScanLimit; off += 8) {
        auto *slot = reinterpret_cast<void **>(base + off);
        if (!pageWritable(slot)) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "  +%2zu: <page not writable>", off);
            break;
        }
        void *v = __atomic_load_n(slot, __ATOMIC_ACQUIRE);
        __android_log_print(ANDROID_LOG_INFO, kTag, "  +%2zu: %p%s", off, v,
                            pageExecutable(v) ? "   <== EXEC" : "");
    }
}

// 扫出 entry_point_ 所在偏移：第一个落在可执行页里的指针槽。
// 返回 0 表示没找到（此时放弃，绝不动内存）。
size_t findEntryPointOff(void *artMethod) {
    auto *base = reinterpret_cast<char *>(artMethod);
    for (size_t off = kPtrFieldsStart; off < kScanLimit; off += 8) {
        auto *slot = reinterpret_cast<void **>(base + off);
        if (!pageWritable(slot)) break;
        void *v = __atomic_load_n(slot, __ATOMIC_ACQUIRE);
        if (reinterpret_cast<uintptr_t>(v) >= 0x1000 && pageExecutable(v)) return off;
    }
    return 0;
}

// 把 ArtMethod 的 entry_point_ 换成我们的桩。成功返回 true 并回填原值。
// 注意：*savedEntry 在 __atomic_store_n 之前写入 —— 一旦桩开始被调用，
// 它读 gT[id].orig 时一定已经是有效值。
bool swapEntryPoint(void *artMethod, void *newEntry, void **savedEntry, size_t *outOff = nullptr) {
    dumpLayout(artMethod);
    const size_t off = findEntryPointOff(artMethod);
    if (off == 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag,
                            "没找到可执行的 entry_point_ 槽，放弃（不动内存就不会崩）");
        return false;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "entry_point_ 实测偏移 = %zu (文档值 %zu)", off, kEntryPointOff);
    if (outOff) *outOff = off;

    auto *slot = reinterpret_cast<void **>(reinterpret_cast<char *>(artMethod) + off);
    const void *oldEntry = __atomic_load_n(slot, __ATOMIC_ACQUIRE);
    if (!pageWritable(slot)) {
        __android_log_print(ANDROID_LOG_ERROR, kTag,
                            "ArtMethod 页不可写（%p），放弃 —— 不动就不会崩", (void *) slot);
        return false;
    }
    *savedEntry = const_cast<void *>(oldEntry);
    __atomic_store_n(slot, newEntry, __ATOMIC_RELEASE);
    if (__atomic_load_n(slot, __ATOMIC_ACQUIRE) != newEntry) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "entry_point_ 写回不一致，回滚");
        __atomic_store_n(slot, const_cast<void *>(oldEntry), __ATOMIC_RELEASE);
        return false;
    }
    return true;
}

// 在 native 线程里取 app 的 ClassLoader。
//
// 不能直接用 env->FindClass：我们是从 native 线程进来的，没有 Java 栈帧，
// FindClass 会走 boot class loader，找不到 app 的类。
// `android.app.AppGlobals.getInitialApplication()` 返回已创建的 Application，
// 它的 getClassLoader() 就是 app 的 PathClassLoader。
jobject appClassLoader(JNIEnv *env) {
    jclass ag = env->FindClass("android/app/AppGlobals");
    if (!ag) { env->ExceptionClear(); return nullptr; }
    jmethodID get = env->GetStaticMethodID(
        ag, "getInitialApplication", "()Landroid/app/Application;");
    if (!get) { env->ExceptionClear(); env->DeleteLocalRef(ag); return nullptr; }
    jobject app = env->CallStaticObjectMethod(ag, get);
    env->DeleteLocalRef(ag);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return nullptr; }
    if (!app) return nullptr;
    jclass ctx = env->FindClass("android/content/Context");
    jmethodID gl = ctx ? env->GetMethodID(ctx, "getClassLoader",
                                          "()Ljava/lang/ClassLoader;")
                       : nullptr;
    if (!gl) { env->ExceptionClear(); env->DeleteLocalRef(app); return nullptr; }
    jobject loader = env->CallObjectMethod(app, gl);
    env->DeleteLocalRef(ctx);
    env->DeleteLocalRef(app);
    if (env->ExceptionCheck()) { env->ExceptionClear(); return nullptr; }
    return loader;
}

struct PollArg {
    JavaVM *vm;
};

// 在 poller 线程里：等一个目标类加载完 → GetMethodID → 换 entry_point_。
// 返回 true 表示这个目标已经装上了（或本来就已经装上）。
bool tryInstall(JNIEnv *env, jobject loader, jmethodID loadClass, int i) {
    Target &t = gT[i];
    if (t.installed) return true;

    jstring name = env->NewStringUTF(t.cls);
    auto cls = static_cast<jclass>(env->CallObjectMethod(loader, loadClass, name));
    env->DeleteLocalRef(name);
    if (env->ExceptionCheck()) { env->ExceptionClear(); }
    if (!cls) return false;   // 类还没加载/不存在，下一轮再试

    jmethodID mid = env->GetMethodID(cls, t.method, t.sig);
    if (env->ExceptionCheck()) { env->ExceptionClear(); }
    if (!mid) {
        __android_log_print(ANDROID_LOG_WARN, kTag,
                            "poller: 类 %s 到了但方法 %s%s 没找到", t.cls, t.method, t.sig);
        env->DeleteLocalRef(cls);
        t.installed = true;   // 类在但方法不对：再等也没用，不重试
        return true;
    }

    __android_log_print(ANDROID_LOG_INFO, kTag, "poller: %s#%s%s -> ArtMethod %p", t.cls,
                        t.method, t.sig, (void *) mid);

    void *saved = nullptr;
    size_t off = 0;
    if (swapEntryPoint((void *) mid, t.stub, &saved, &off)) {
        t.orig = saved;
        kdkit_orig_ptrs[i] = saved;
        t.artMethod = (void *) mid;
        t.off = off;
        t.installed = true;
        __android_log_print(ANDROID_LOG_INFO, kTag,
                            "HOOK OK: %s#%s%s entry_point_ 0x%lx -> stub %p",
                            t.cls, t.method, t.sig, (unsigned long) saved, t.stub);
    } else {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "HOOK FAILED: %s#%s%s", t.cls,
                            t.method, t.sig);
        t.installed = true;   // 失败不重试（不反复动内存）
    }
    env->DeleteLocalRef(cls);
    return true;
}

void *hookPoller(void *raw) {
    auto *arg = static_cast<PollArg *>(raw);
    JNIEnv *env = nullptr;
    if (arg->vm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "poller: attach failed");
        delete arg;
        return nullptr;
    }

    // 最多 10 分钟：app 从 specialization 到「用户点开视频页」可能隔很久。
    // 每 200ms 一轮；所有目标都装上后转入「维护」：只刷开关、查漂移。
    const int kMaxRounds = 3000;
    jclass clCls = env->FindClass("java/lang/ClassLoader");
    jmethodID loadClass =
        clCls ? env->GetMethodID(clCls, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;")
              : nullptr;

    for (int i = 0; i < kMaxRounds; ++i) {
        usleep(200 * 1000);
        refreshGate();

        int done = 0;
        for (int j = 0; j < T_COUNT; ++j) done += gT[j].installed ? 1 : 0;
        if (done == T_COUNT) {
            // 全装完：只维护开关（refreshGate 已在上面），看看 entry_point_ 有没有被 ART 改回去
            // （JIT 重编译/去优化会把 entry_point_ 重写）。发现漂移就重装。
            for (int j = 0; j < T_COUNT; ++j) {
                if (!gT[j].artMethod) continue;
                auto **slot = reinterpret_cast<void **>(reinterpret_cast<char *>(gT[j].artMethod) + gT[j].off);
                if (*slot != gT[j].stub && *slot != gT[j].orig) {
                    __android_log_print(ANDROID_LOG_WARN, kTag,
                                        "drift: %s entry_point_ -> %p（重装）", gT[j].label,
                                        (void *) *slot);
                    void *saved2 = nullptr;
                    size_t off2 = 0;
                    if (swapEntryPoint(gT[j].artMethod, gT[j].stub, &saved2, &off2)) { gT[j].orig = saved2; kdkit_orig_ptrs[j] = saved2; }
                }
            }
            continue;
        }
        if (!loadClass) continue;

        jobject loader = appClassLoader(env);
        if (!loader) continue;
        for (int j = 0; j < T_COUNT; ++j) {
            if (!gT[j].installed) tryInstall(env, loader, loadClass, j);
        }
        env->DeleteLocalRef(loader);
    }

    arg->vm->DetachCurrentThread();
    delete arg;
    return nullptr;
}
} // namespace

// 由 kdkit_zygisk.cpp 在 postAppSpecialize 末尾调用。
// 起一个后台线程等目标类加载完再装 hook —— 这个阶段 app 的类还没加载。
extern "C" void kdkit_start_artmethod_hook(JNIEnv *env) {
    JavaVM *vm = nullptr;
    if (env->GetJavaVM(&vm) != JNI_OK || !vm) {
        __android_log_print(ANDROID_LOG_ERROR, kdkit::kTag, "auto-hook: no JavaVM");
        return;
    }
    kdkit::g_vm = vm;
    auto *arg = new kdkit::PollArg{vm};
    pthread_t th;
    if (pthread_create(&th, nullptr, kdkit::hookPoller, arg) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kdkit::kTag, "auto-hook: pthread_create failed");
        delete arg;
        return;
    }
    pthread_detach(th);
    __android_log_print(ANDROID_LOG_INFO, kdkit::kTag, "auto-hook: poller started, targets=%d",
                        kdkit::T_COUNT);
}

// ============================================================================
// 给 LSPlant 用的 `inline_hooker`
// ============================================================================
// LSPlant 的 `InitInfo.inline_hooker` 签名是 `void*(void* target, void* hooker)`，
// 返回 backup（原 entry_point_）。语义上等价于"把 target 的入口换成 hooker"。
//
// 我们不走 inline patch（那需要分支岛，libart 周围没空洞），而是直接改
// `ArtMethod::entry_point_` 这个**数据指针** —— 对 LSPlant 来说完全透明，
// 它只知道"hook 成功了，backup 是这个指针"。
//
// 这就是为什么 LSPlant 能在 Android 16 上跑起来：它不再需要 shadowhook 去
// 找可执行内存。
extern "C" void *kdkit_artmethod_inline_hook(void *target, void *hooker) {
    if (!target || !hooker) return nullptr;
    void *saved = nullptr;
    if (!kdkit::swapEntryPoint(target, hooker, &saved)) {
        __android_log_print(ANDROID_LOG_WARN, kdkit::kTag,
                            "lsplant inline_hooker: swap failed for %p", target);
        return nullptr;
    }
    __android_log_print(ANDROID_LOG_INFO, kdkit::kTag,
                        "lsplant inline_hooker: %p entry -> %p (backup %p)",
                        target, hooker, saved);
    return saved;
}

extern "C" bool kdkit_artmethod_inline_unhook(void *target, void *backup) {
    if (!target || !backup) return false;
    void *cur = nullptr;
    // 把 entry_point_ 写回 backup。swapEntryPoint 会把当前值存进 cur。
    if (!kdkit::swapEntryPoint(target, backup, &cur)) return false;
    return true;
}
