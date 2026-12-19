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

void *openFrom(const char *name) {
    std::string p = gModDir + "/" + name;
    void *h = dlopen(p.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!h) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "dlopen %s failed: %s", p.c_str(), dlerror());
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

extern "C" void kdkit_set_module_dir(const char *dir) {
    gModDir = dir ? dir : "";
    __android_log_print(ANDROID_LOG_INFO, kTag, "module dir = %s", gModDir.c_str());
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
    lsplant::InitInfo info{
        .inline_hooker = [](void *target, void *hooker) { return shadowhookInlineHook(target, hooker); },
        .inline_unhooker = [](void *func) { return sh_unhook(func) == 0; },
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

extern "C" jobject kdkit_lsplant_hook(JNIEnv *env, jobject target, jobject hooker, jobject callback) {
    if (!gInited) return nullptr;
    jobject backup = ls_hook(env, target, hooker, callback);
    return backup ? env->NewLocalRef(backup) : nullptr;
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
        {"nativeInitHook", "()Z", reinterpret_cast<void *>(
            +[](JNIEnv *e, jclass c) -> jboolean {
                return Java_dev_xalor_kdkit_zygisk_ZygiskEntry_nativeInitHook(e, c);
            })},
        {"nativeHook",
         "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
         reinterpret_cast<void *>(
             +[](JNIEnv *e, jclass, jobject t, jobject h, jobject cb) -> jobject {
                 return Java_dev_xalor_kdkit_zygisk_ZygiskEntry_nativeHook(e, nullptr, t, h, cb);
             })},
    };
    return env->RegisterNatives(cls, methods, 2);
}
}
