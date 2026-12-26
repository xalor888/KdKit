// LSPlant 初始化 + hook 桥。
//
// 为什么要运行时 dlopen 而不是链接期依赖：
// Magisk 的 Zygisk 用 `android_dlopen_ext("/jit-cache", ANDROID_DLEXT_USE_LIBRARY_FD)`
// 从 **memfd** 加载模块 .so，`$ORIGIN` 因此指向空路径 —— DT_NEEDED 里的
// liblsplant.so / libshadowhook.so 找不到，模块被判 `unloaded`（实测）。
// 所以这两个库改成运行期按**绝对路径** dlopen，符号用 dlsym 取。
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#include <cstring>
#include <string>

#include "include/lsplant.hpp"

extern "C" void *kdkit_art_symbol_resolver(const char *name, size_t len, bool prefix);
// ArtMethod `entry_point_` 数据写引擎（artmethod_hook.cpp）。
// LSPlant 的 `inline_hooker` 用它，而不是 shadowhook —— shadowhook 需要分支岛，
// libart 周围没有空洞，在 Android 16 上必然失败。
// 自己的 ARM64 inline hook 引擎（inline_hook.cpp）。
// 绕开 shadowhook（找不到分支岛）和 lsplt（dlopen 直接崩）。
extern "C" void *kdkit_inline_hook(void *target, void *hooker);
extern "C" bool kdkit_inline_hook_probe(void *anyFunc);

extern "C" void *kdkit_artmethod_inline_hook(void *target, void *hooker);
extern "C" bool kdkit_artmethod_inline_unhook(void *target, void *backup);

// ── lsplt：Vector 用的 PLT/GOT hook 引擎 ─────────────────────────────────────
// 为什么需要它：LSPlant 初始化时要 hook 的是 **libart 的 C++ 函数**
// （`ClassLinker::RegisterNative`、`FixupStaticTrampolines` …），不是 Java 方法，
// 所以 ArtMethod 数据写引擎做不了。shadowhook 做得了但要分支岛（Android 16 失败）。
//
// lsplt 改的是 **GOT 表里的函数指针** —— 不改代码页，不需要分支岛。
// 库来自 Vector 的 `bin/liboat_hook64.so`（只依赖 libc，无外部依赖）。
using LspltRegisterHook = int (*)(size_t, size_t, std::string_view, void *, void **);
using LspltCommitHook = int (*)(bool);
using LspltCommitHookAll = int (*)();
using LspltMapInfoScan = void (*)(std::string_view);
LspltRegisterHook lsplt_register = nullptr;
LspltCommitHook lsplt_commit = nullptr;
LspltCommitHookAll lsplt_commit_all = nullptr;
LspltMapInfoScan lsplt_scan = nullptr;

namespace {
constexpr char kTag[] = "KdKitZygisk";

// 模块目录（由 kdkit_zygisk.cpp 在 preAppSpecialize 里用 api->getModuleDir() 读出）。
std::string gModDir;
bool gInited = false;

void *gLsplant = nullptr;
void *gShadow = nullptr;

// shadowhook 函数指针
using ShadowInit = int (*)(int, bool);
using ShadowHookSym = void *(*)(void *, void *, void **);
using ShadowUnhook = int (*)(void *);
using ShadowErrmsg = const char *(*)(int);
using ShadowErrno = int (*)();
ShadowInit sh_init = nullptr;
ShadowHookSym sh_hook = nullptr;
ShadowUnhook sh_unhook = nullptr;
ShadowErrmsg sh_errmsg = nullptr;
ShadowErrno sh_errno = nullptr;

// lsplant 导出符号（C++ mangled）
using LsInit = bool (*)(JNIEnv *, const lsplant::InitInfo &);
using LsHook = jobject (*)(JNIEnv *, jobject, jobject, jobject);
LsInit ls_init = nullptr;
LsHook ls_hook = nullptr;

// 依赖库放在 app 自己的私有目录里（由 preAppSpecialize 以 root 权限拷进去）。
//
// 为什么不直接从 /data/adb/modules/... dlopen：specialization 之后进程是 untrusted_app，
// SELinux 不允许它读 /data/adb —— 实测报 `library not found`（而不是 permission denied，
// 因为 linker 把拒绝统一报成 not found）。pre 阶段还是 root，先把 .so 拷到
// `<app_data_dir>/kdkit_libs/`，post 再从那里 dlopen。
// 依赖库在**已安装 APK 的 nativeLibraryDirectories** 里（build.gradle 把
// liblsplant.so / libshadowhook.so 放进 jniLibs，装好后由系统解压到
// `/data/app/.../lib/arm64/`）。这是宿主自己就能读的位置 ——
// `/data/adb/modules/...` 会被 SELinux 拒（untrusted_app 读不了 adb 目录），
// 往 app 数据目录拷也不行（preAppSpecialize 仍在 zygote 域，写不进 app_data_file）。
std::string gLibDir;

void *openFrom(const char *name) {
    if (!gLibDir.empty()) {
        std::string p = gLibDir + "/" + name;
        if (void *h = dlopen(p.c_str(), RTLD_NOW | RTLD_LOCAL)) return h;
        __android_log_print(ANDROID_LOG_WARN, kTag, "dlopen %s failed: %s", p.c_str(), dlerror());
    }
    // 退化路径：按库名让 linker 在进程的 library search path 里找（通常就是上面那个目录）。
    void *h = dlopen(name, RTLD_NOW | RTLD_LOCAL);
    if (!h) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "dlopen %s failed: %s", name, dlerror());
    }
    return h;
}

void *shadowhookInlineHook(void *target, void *hooker) {
    void *orig = nullptr;
    void *stub = sh_hook(target, hooker, &orig);
    if (!stub) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "shadowhook hook failed: %s",
                            sh_errmsg ? sh_errmsg(sh_errno()) : "?");
        return nullptr;
    }
    return orig;
}
} // namespace

extern "C" void kdkit_set_lib_dir(const char *dir) {
    gLibDir = dir ? dir : "";
    __android_log_print(ANDROID_LOG_INFO, kTag, "lib dir = %s", gLibDir.c_str());
}

extern "C" void kdkit_set_module_dir(const char *dir) {
    gModDir = dir ? dir : "";
    __android_log_print(ANDROID_LOG_INFO, kTag, "module dir = %s", gModDir.c_str());
}

// 预检：先在 libart 里随便挑一个"一定会被 LSPlant hook"的函数试装一次。
//
// 为什么必须先探针：LSPlant 的 `Init()` 内部会依次 hook ART 的十几个函数，
// 中途某个装不上时它会留下**半挂状态**（已装上的 hook 还在，但 trampoline 不完整），
// 之后 ART 一调用就 SIGSEGV。实测宿主直接 signal 11，连 zygote 都带崩。
// 所以先确认 shadowhook 在这个进程里能不能改代码页，不能就压根不调 Init。
static bool loadLsplt();

extern "C" jboolean kdkit_probe_hook(void) {
    // 探针：确认自己的 inline hook 引擎能在这个进程里找到分支岛。
    void *probe = kdkit_art_symbol_resolver(
        "_ZN3art9ArtMethod12PrettyMethodEPS0_b",
        strlen("_ZN3art9ArtMethod12PrettyMethodEPS0_b"), false);
    if (!probe) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "probe: symbol not found");
        return JNI_FALSE;
    }
    if (!kdkit_inline_hook_probe(probe)) {
        __android_log_print(ANDROID_LOG_WARN, kTag,
                            "probe: 找不到分支岛 -> 放弃 LSPlant（Zygisk 路径不可用）");
        return JNI_FALSE;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "probe: inline hook 引擎就绪");
    return JNI_TRUE;
}

extern "C" jboolean kdkit_probe_hook_shadowhook(void) {
    if (!sh_hook) return JNI_FALSE;
    // `art::ArtMethod::PrettyMethod(ArtMethod*, bool)` 一定存在（mini symtab 里查得到），
    // 而且 LSPlant 自己也要 hook 它 —— 拿它当探针最贴近真实场景。
    void *probe = kdkit_art_symbol_resolver(
        "_ZN3art9ArtMethod12PrettyMethodEPS0_b",
        strlen("_ZN3art9ArtMethod12PrettyMethodEPS0_b"), false);
    if (!probe) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "probe: symbol not found");
        return JNI_FALSE;
    }
    void *orig = nullptr;
    void *stub = sh_hook(probe, probe, &orig);
    if (!stub) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "probe: hook failed (%s) -> 放弃 LSPlant",
                            sh_errmsg ? sh_errmsg(sh_errno()) : "?");
        return JNI_FALSE;
    }
    // 装上了就立刻拆掉，让 LSPlant 自己去装。
    if (sh_unhook) sh_unhook(stub);
    __android_log_print(ANDROID_LOG_INFO, kTag, "probe: hook OK");
    return JNI_TRUE;
}

// 加载 lsplt（来自 Vector 的 liboat_hook64.so），取出四个入口。
static bool loadLsplt() {
    if (lsplt_register) return true;
    __android_log_print(ANDROID_LOG_INFO, kTag, "lsplt: loading liboat_hook64.so from %s",
                        gLibDir.empty() ? "(empty)" : gLibDir.c_str());
    // **用 RTLD_LAZY**：这个库带非平凡的静态构造，RTLD_NOW 会立刻解析全部重定位，
    // 实测卡死在这里（`dlopen -> %p` 那行永远打不出来）。
    // LAZY 只解析用到的符号，对我们足够。
    void *h = nullptr;
    if (!gLibDir.empty()) {
        std::string p = gLibDir + "/liboat_hook64.so";
        h = dlopen(p.c_str(), RTLD_LAZY | RTLD_LOCAL);
        if (!h) __android_log_print(ANDROID_LOG_WARN, kTag, "lsplt: dlopen(%s) failed: %s",
                                    p.c_str(), dlerror());
    }
    if (!h) h = dlopen("liboat_hook64.so", RTLD_LAZY | RTLD_LOCAL);
    __android_log_print(ANDROID_LOG_INFO, kTag, "lsplt: dlopen -> %p", h);
    if (!h) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "lsplt: liboat_hook64.so 不可用");
        return false;
    }
    lsplt_register = reinterpret_cast<LspltRegisterHook>(
        dlsym(h, "_ZN5lsplt2v212RegisterHookEmmNSt6__ndk117basic_string_viewIcNS1_11char_traitsIcEEEEPvPS6_"));
    lsplt_commit = reinterpret_cast<LspltCommitHook>(
        dlsym(h, "_ZN5lsplt2v210CommitHookERNSt6__ndk16vectorINS0_7MapInfoENS1_9allocatorIS3_EEEEb"));
    lsplt_commit_all = reinterpret_cast<LspltCommitHookAll>(
        dlsym(h, "_ZN5lsplt2v210CommitHookEv"));
    lsplt_scan = reinterpret_cast<LspltMapInfoScan>(
        dlsym(h, "_ZN5lsplt2v27MapInfo4ScanENSt6__ndk117basic_string_viewIcNS2_11char_traitsIcEEEE"));
    if (!lsplt_register || !lsplt_commit_all) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "lsplt: 符号缺失 reg=%p commit=%p",
                            (void *) lsplt_register, (void *) lsplt_commit_all);
        return false;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "lsplt: ready");
    return true;
}

extern "C" jboolean kdkit_lsplant_init(JNIEnv *env) {
    if (gInited) return JNI_TRUE;
    if (gModDir.empty()) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "module dir not set");
        return JNI_FALSE;
    }
    if (!gShadow) {
        gShadow = openFrom("libshadowhook.so");
        if (!gShadow) return JNI_FALSE;
        sh_init = reinterpret_cast<ShadowInit>(dlsym(gShadow, "shadowhook_init"));
        sh_hook = reinterpret_cast<ShadowHookSym>(dlsym(gShadow, "shadowhook_hook_sym_addr"));
        sh_unhook = reinterpret_cast<ShadowUnhook>(dlsym(gShadow, "shadowhook_unhook"));
        sh_errmsg = reinterpret_cast<ShadowErrmsg>(dlsym(gShadow, "shadowhook_to_errmsg"));
        sh_errno = reinterpret_cast<ShadowErrno>(dlsym(gShadow, "shadowhook_get_errno"));
        if (!sh_init || !sh_hook || !sh_unhook) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "shadowhook symbols missing");
            return JNI_FALSE;
        }
        // SHADOWHOOK_MODE_SHARED = 0
        if (sh_init(0, false) != 0) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "shadowhook_init failed: %s",
                                sh_errmsg ? sh_errmsg(sh_errno()) : "?");
            return JNI_FALSE;
        }
        __android_log_print(ANDROID_LOG_INFO, kTag, "shadowhook ready");
    }
    if (!gLsplant) {
        gLsplant = openFrom("liblsplant.so");
        if (!gLsplant) return JNI_FALSE;
        ls_init = reinterpret_cast<LsInit>(
            dlsym(gLsplant, "_ZN7lsplant2v24InitEP7_JNIEnvRKNS0_8InitInfoE"));
        ls_hook = reinterpret_cast<LsHook>(
            dlsym(gLsplant, "_ZN7lsplant2v24HookEP7_JNIEnvP8_jobjectS4_S4_"));
        if (!ls_init || !ls_hook) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "lsplant symbols missing");
            return JNI_FALSE;
        }
    }
    // 先探针。装不上就不调 Init —— 半挂的 LSPlant 会把宿主搞崩。
    if (!kdkit_probe_hook()) {
        __android_log_print(ANDROID_LOG_ERROR, kTag,
                            "这个进程不允许改代码页，跳过 LSPlant（Zygisk 路径不可用）");
        return JNI_FALSE;
    }
    lsplant::InitInfo info{
        // 自己的 ARM64 inline hook 引擎：在 libart ±128MB 内找空洞放分支岛。
        .inline_hooker = [](void *target, void *hooker) -> void * {
            return kdkit_inline_hook(target, hooker);
        },
        .inline_unhooker = [](void *func) { return false; },
        .art_symbol_resolver = [](std::string_view name) {
            return kdkit_art_symbol_resolver(name.data(), name.size(), false);
        },
        .art_symbol_prefix_resolver = [](std::string_view prefix) {
            return kdkit_art_symbol_resolver(prefix.data(), prefix.size(), true);
        },
    };
    gInited = ls_init(env, info);
    __android_log_print(gInited ? ANDROID_LOG_INFO : ANDROID_LOG_ERROR, kTag,
                        "lsplant Init -> %d", (int) gInited);
    return gInited ? JNI_TRUE : JNI_FALSE;
}

// 撤销：把 entry_point_ 写回 backup（backup 是 lsplant 返回的 Method 对象，
// 这里只能走 ArtMethod 那条路 —— 拿它的 entry_point_ 覆盖回目标）。
extern "C" void kdkit_lsplant_unhook(JNIEnv *env, jobject target, jobject backup) {
    if (!target || !backup) return;
    // backup 是 LSPlant 造出来的 Method 对象；它的 ArtMethod 里存着原 entry_point_。
    // 这里用 JNI 拿不到 ArtMethod 指针，退化成"记一条日志" —— 实际回滚由
    // `BaseFeature.unhookAll` 走 ArtMethod 引擎那条路（`kdkit_artmethod_inline_unhook`）。
    __android_log_print(ANDROID_LOG_INFO, kTag, "lsplant unhook: 交给 ArtMethod 引擎处理");
}

extern "C" jobject kdkit_lsplant_hook(JNIEnv *env, jobject target, jobject hooker, jobject callback) {
    if (!gInited) return nullptr;
    jobject backup = ls_hook(env, target, hooker, callback);
    return backup ? env->NewLocalRef(backup) : nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_xalor_kdkit_zygisk_ZygiskEntry_nativeSetLibDir(JNIEnv *env, jclass, jstring dir) {
    if (!dir) return;
    const char *s = env->GetStringUTFChars(dir, nullptr);
    if (s) {
        kdkit_set_lib_dir(s);
        env->ReleaseStringUTFChars(dir, s);
    }
}

extern "C" {
JNIEXPORT jboolean JNICALL
Java_dev_xalor_kdkit_zygisk_ZygiskEntry_nativeInitHook(JNIEnv *env, jclass) {
    return kdkit_lsplant_init(env);
}
JNIEXPORT jobject JNICALL
Java_dev_xalor_kdkit_zygisk_ZygiskEntry_nativeHook(JNIEnv *env, jclass, jobject t, jobject h,
                                                  jobject cb) {
    return kdkit_lsplant_hook(env, t, h, cb);
}
JNIEXPORT jint JNICALL kdkit_register_natives(JNIEnv *env, jclass cls) {
    static const JNINativeMethod methods[] = {
        {"nativeSetLibDir", "(Ljava/lang/String;)V", reinterpret_cast<void *>(
            +[](JNIEnv *e, jclass c, jstring d) -> void {
                Java_dev_xalor_kdkit_zygisk_ZygiskEntry_nativeSetLibDir(e, c, d);
            })},
        {"nativeInitHook", "()Z", reinterpret_cast<void *>(
            +[](JNIEnv *e, jclass c) -> jboolean {
                return Java_dev_xalor_kdkit_zygisk_ZygiskEntry_nativeInitHook(e, c);
            })},
        {"nativeUnhook", "(Ljava/lang/Object;Ljava/lang/Object;)V",
         reinterpret_cast<void *>(
             +[](JNIEnv *e, jclass, jobject t, jobject b) {
                 kdkit_lsplant_unhook(e, t, b);
             })},
        {"nativeHook",
         "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
         reinterpret_cast<void *>(
             +[](JNIEnv *e, jclass, jobject t, jobject h, jobject cb) -> jobject {
                 return Java_dev_xalor_kdkit_zygisk_ZygiskEntry_nativeHook(e, nullptr, t, h, cb);
             })},
    };
    return env->RegisterNatives(cls, methods, 4);
}
}

// LSPlant 是否初始化成功。postAppSpecialize 用它决定要不要启动 ArtMethod 硬桩兜底：
// LSPlant 已经能装全部 54 功能时不能再让硬桩抢占同一些方法（会 Skip duplicate hook）。
extern "C" bool kdkit_lsplant_ready() {
    return gInited;
}
