// KdKit Zygisk loader.
//
// 链路（每一步都有真机日志可查）：
//   1. onLoad                      —— Magisk 把 .so dlopen 进每个新进程；
//   2. preAppSpecialize            —— 命中 com.kuaiduizuoye.scan 时，用 getModuleDir() 的 fd
//                                     读走 kdkit.apk（此时还是 root，能读 /data/adb）；
//   3. postAppSpecialize           —— 已经是 app uid：
//                                     a. 从内存里的 APK 解出 lib/arm64-v8a/*.so，写到 app 自己的
//                                        files 目录（SELinux 允许 app 写自己的数据目录）；
//                                     b. 把同一份 APK 写进 app 目录；
//                                     c. 自写 zip 解析取出 classes*.dex → InMemoryDexClassLoader；
//                                     d. RegisterNatives + 调 ZygiskEntry.attach。
//
// 为什么依赖库要走"从 APK 解出来再落盘"：
//   * 从 /data/adb/modules/... dlopen → untrusted_app 读不了 adb 目录（报 not found）；
//   * preAppSpecialize 阶段往 app 数据目录写 → 仍在 zygote 域，EACCES；
//   * 反射拿 ApplicationInfo.nativeLibraryDir → 实测返回 null。
// 只有"post 阶段、自己解、写自己目录"这三条同时满足。
#include <jni.h>
#include <android/log.h>
#include <dirent.h>
#include <fcntl.h>
#include <limits.h>
#include <sys/stat.h>
#include <unistd.h>
#include <zlib.h>
#include <cerrno>
#include <vector>
#include <cstdio>
#include <cstdlib>
#include <cstring>

#include "zygisk.hpp"

extern "C" jint kdkit_register_natives(JNIEnv *, jclass);
extern "C" void kdkit_set_module_dir(const char *dir);
extern "C" void kdkit_set_lib_dir(const char *dir);
extern "C" void kdkit_start_artmethod_hook(JNIEnv *env);
extern "C" bool kdkit_lsplant_ready();
extern "C" void kdkit_set_data_dir(const char *dir);

namespace {
constexpr char kTag[] = "KdKitZygisk";
constexpr char kPkg[] = "com.kuaiduizuoye.scan";
constexpr char kModPath[] = "/data/adb/modules/kdkit_zygisk";

char *gApk = nullptr;
size_t gApkLen = 0;
// 我们 APK 的 nativeLibraryDir，pre 阶段扫出来后给 post 用。
char gLibDir[512] = {0};

uint32_t rd32(const unsigned char *p) {
    return (uint32_t) p[0] | ((uint32_t) p[1] << 8) | ((uint32_t) p[2] << 16) | ((uint32_t) p[3] << 24);
}

bool isTarget(JNIEnv *env, jstring name) {
    if (name == nullptr) return false;
    const char *s = env->GetStringUTFChars(name, nullptr);
    if (s == nullptr) return false;
    const size_t n = strlen(kPkg);
    bool hit = strncmp(s, kPkg, n) == 0 && (s[n] == '\0' || s[n] == ':');
    env->ReleaseStringUTFChars(name, s);
    return hit;
}

// 放宽 hidden API 限制：Zygisk 注入的模块 dex 不属于框架，反射
// `Process.killProcessQuiet` 这类 hidden 方法会被拦（ExitGuard 从 5 条变 4 条，
// 2026-12-27 实测）。LSPosed 框架会自动给模块豁免；Zygisk 路径要自己设。
void exemptHiddenApi(JNIEnv *env) {
    jclass vm = env->FindClass("dalvik/system/VMRuntime");
    if (!vm) { env->ExceptionClear(); return; }
    jmethodID get = env->GetStaticMethodID(vm, "getRuntime", "()Ldalvik/system/VMRuntime;");
    jmethodID set = env->GetMethodID(vm, "setHiddenApiExemptions", "([Ljava/lang/String;)V");
    if (!get || !set) { env->ExceptionClear(); return; }
    jobject rt = env->CallStaticObjectMethod(vm, get);
    jclass str = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(1, str, env->NewStringUTF("L"));
    env->CallVoidMethod(rt, set, arr);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        __android_log_print(ANDROID_LOG_WARN, kTag, "hidden api exemption failed");
    } else {
        __android_log_print(ANDROID_LOG_INFO, kTag, "hidden api exemptions set");
    }
}

// 把 Java 侧挂起的异常打成一行日志。`ExceptionDescribe()` 在 app 进程里写
// stdout/stderr，logcat 里看不到 —— attach 里任何一步失败都会变成静默空转。
void logPendingException(JNIEnv *env, const char *where) {
    if (!env->ExceptionCheck()) return;
    jthrowable ex = env->ExceptionOccurred();
    env->ExceptionClear();
    jclass tc = env->FindClass("java/lang/Throwable");
    jmethodID ts = tc ? env->GetMethodID(tc, "toString", "()Ljava/lang/String;") : nullptr;
    jstring js = (ts && ex) ? static_cast<jstring>(env->CallObjectMethod(ex, ts)) : nullptr;
    const char *cs = js ? env->GetStringUTFChars(js, nullptr) : nullptr;
    __android_log_print(ANDROID_LOG_ERROR, kTag, "%s threw: %s", where, cs ? cs : "?");
    if (cs) env->ReleaseStringUTFChars(js, cs);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// 按 dirfd + 名字读整个文件。pre 阶段用（root 权限，能读 /data/adb）。
char *readAt(int dirfd, const char *name, size_t *outLen) {
    int fd = openat(dirfd, name, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "openat(%d,%s) errno=%d %s", dirfd, name, errno,
                            strerror(errno));
        return nullptr;
    }
    struct stat st{};
    if (fstat(fd, &st) != 0 || st.st_size <= 0 || st.st_size > 64 * 1024 * 1024) {
        close(fd);
        return nullptr;
    }
    char *buf = static_cast<char *>(malloc(static_cast<size_t>(st.st_size)));
    if (!buf) { close(fd); return nullptr; }
    ssize_t got = read(fd, buf, static_cast<size_t>(st.st_size));
    close(fd);
    if (got != st.st_size) { free(buf); return nullptr; }
    *outLen = static_cast<size_t>(got);
    return buf;
}

// 中央目录里按名字找一个条目，返回解压后的字节（stored / deflate）。
char *zipEntry(const char *apk, size_t len, const char *want, size_t *outLen) {
    const unsigned char *p = (const unsigned char *) apk;
    if (len < 22) return nullptr;
    size_t eocd = 0;
    bool found = false;
    size_t floor = len > 65557 ? len - 65557 : 0;
    for (size_t i = len - 22;; --i) {
        if (rd32(p + i) == 0x06054b50) { eocd = i; found = true; break; }
        if (i == floor) break;
    }
    if (!found) return nullptr;
    uint32_t n = (uint16_t) rd32(p + eocd + 10), cdOff = rd32(p + eocd + 16);
    size_t q = cdOff;
    const size_t wantLen = strlen(want);
    for (uint32_t k = 0; k < n; ++k) {
        if (q + 46 > len || rd32(p + q) != 0x02014b50) return nullptr;
        uint32_t method = (uint16_t) rd32(p + q + 10);
        uint32_t csize = rd32(p + q + 20), usize = rd32(p + q + 24);
        uint32_t nl = (uint16_t) rd32(p + q + 28), el = (uint16_t) rd32(p + q + 30),
                 cl = (uint16_t) rd32(p + q + 32);
        uint32_t lo = rd32(p + q + 42);
        bool nameHit = (nl == wantLen && memcmp(p + q + 46, want, wantLen) == 0);
        if (nameHit) {
            uint32_t lnl = (uint16_t) rd32(p + lo + 26), lel = (uint16_t) rd32(p + lo + 28);
            const unsigned char *data = p + lo + 30 + lnl + lel;
            char *obuf = static_cast<char *>(malloc(usize));
            if (!obuf) return nullptr;
            if (method == 0) {
                memcpy(obuf, data, usize);
            } else if (method == 8) {
                z_stream zs{};
                zs.next_in = (Bytef *) data;
                zs.avail_in = csize;
                zs.next_out = (Bytef *) obuf;
                zs.avail_out = usize;
                if (inflateInit2(&zs, -15) != Z_OK) { free(obuf); return nullptr; }
                int rc = inflate(&zs, Z_FINISH);
                inflateEnd(&zs);
                if (rc != Z_STREAM_END) { free(obuf); return nullptr; }
            } else {
                free(obuf);
                return nullptr;
            }
            *outLen = usize;
            return obuf;
        }
        q += 46 + nl + el + cl;
    }
    return nullptr;
}

class KdKitZygisk : public zygisk::ModuleBase {
public:
    void onLoad(zygisk::Api *api, JNIEnv *env) override {
        api_ = api;
        env_ = env;
        __android_log_print(ANDROID_LOG_INFO, kTag, "onLoad");
    }

    void preAppSpecialize(zygisk::AppSpecializeArgs *args) override {
        if (!isTarget(env_, args->nice_name)) {
            api_->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }
        target_ = true;
        modDir_ = api_->getModuleDir();
        {
            char fdpath[64];
            char resolved[PATH_MAX];
            snprintf(fdpath, sizeof(fdpath), "/proc/self/fd/%d", modDir_);
            ssize_t n = readlink(fdpath, resolved, sizeof(resolved) - 1);
            if (n > 0) {
                resolved[n] = '\0';
                kdkit_set_module_dir(resolved);
            } else {
                kdkit_set_module_dir(kModPath);
            }
        }
        __android_log_print(ANDROID_LOG_INFO, kTag, "preAppSpecialize hit: uid=%d moduleDir=%d",
                            (int) args->uid, modDir_);
        gApk = readAt(modDir_, "kdkit.apk", &gApkLen);
        __android_log_print(ANDROID_LOG_INFO, kTag, "pre read kdkit.apk: %d bytes",
                            gApk ? (int) gApkLen : -1);

        // 在 **pre 阶段**（还是 root）扫出我们 APK 的 nativeLibraryDir。
        // post 阶段是 untrusted_app，`/data/app` 读不了 —— Kotlin 侧用
        // `File.listFiles()` 试过，返回 null（实测）。
        // 结构：`/data/app/~~<hash>==/io.github.xalor888.kdkit-<hash>==/lib/arm64`
        {
            const char *modPkg = "io.github.xalor888.kdkit";
            DIR *d1 = opendir("/data/app");
            if (d1) {
                struct dirent *e1;
                while (!gLibDir[0] && (e1 = readdir(d1))) {
                    if (e1->d_name[0] == '.') continue;
                    char lvl1[512];
                    snprintf(lvl1, sizeof(lvl1), "/data/app/%s", e1->d_name);
                    DIR *d2 = opendir(lvl1);
                    if (!d2) continue;
                    struct dirent *e2;
                    while ((e2 = readdir(d2))) {
                        if (strncmp(e2->d_name, modPkg, strlen(modPkg)) != 0) continue;
                        snprintf(gLibDir, sizeof(gLibDir), "%s/%s/lib/arm64", lvl1, e2->d_name);
                        break;
                    }
                    closedir(d2);
                }
                closedir(d1);
            }
            __android_log_print(gLibDir[0] ? ANDROID_LOG_INFO : ANDROID_LOG_WARN, kTag,
                                "pre nativeLibraryDir=%s", gLibDir[0] ? gLibDir : "(not found)");
            // 诊断：看看 opendir 到底成没成、扫到了什么
            DIR *dbg = opendir("/data/app");
            if (!dbg) {
                __android_log_print(ANDROID_LOG_WARN, kTag, "pre: opendir(/data/app) errno=%d", errno);
            } else {
                struct dirent *de; int n = 0;
                while ((de = readdir(dbg)) && n < 3) {
                    if (de->d_name[0] == '.') continue;
                    __android_log_print(ANDROID_LOG_INFO, kTag, "pre: /data/app/%s", de->d_name);
                    n++;
                }
                closedir(dbg);
            }
        }
    }

    void postAppSpecialize(const zygisk::AppSpecializeArgs *args) override {
        if (!target_) return;
        if (!gApk) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "no apk buffer from pre");
            return;
        }
        const char *dataDir = env_->GetStringUTFChars(args->app_data_dir, nullptr);
        if (!dataDir) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "no app_data_dir");
            return;
        }
        __android_log_print(ANDROID_LOG_INFO, kTag, "post: dataDir=%s", dataDir);
        kdkit_set_data_dir(dataDir);   // video_explain_unlock 开关 prefs 的目录
        exemptHiddenApi(env_);

        // ① 依赖库：从 APK 的 lib/arm64-v8a/ 解出来，落到 app 自己的 files 目录。
        char libDir[512];
        snprintf(libDir, sizeof(libDir), "%s/kdkit_libs", dataDir);
        mkdir(libDir, 0755);
        const char *libs[] = {"liblsplant.so", "liboat_hook64.so", "libshadowhook.so", "libshadowhook_nothing.so"};
        for (const char *n : libs) {
            char entry[128];
            snprintf(entry, sizeof(entry), "lib/arm64-v8a/%s", n);
            size_t slen = 0;
            char *sbuf = zipEntry(gApk, gApkLen, entry, &slen);
            if (!sbuf) {
                __android_log_print(ANDROID_LOG_ERROR, kTag, "extract %s failed", entry);
                continue;
            }
            char dst[600];
            snprintf(dst, sizeof(dst), "%s/%s", libDir, n);
            int fd = open(dst, O_CREAT | O_WRONLY | O_TRUNC, 0755);
            if (fd >= 0) {
                ssize_t wr = write(fd, sbuf, slen);
                close(fd);
                __android_log_print(ANDROID_LOG_INFO, kTag, "staged %s (%zd bytes)", dst, wr);
            } else {
                __android_log_print(ANDROID_LOG_ERROR, kTag, "stage open %s errno=%d", dst, errno);
            }
            free(sbuf);
        }
        // 优先用 pre 阶段扫出来的（root 权限扫的，最准）。
        // post 阶段自己算的那个 libDir 是 app 私有目录（kdkit_libs），
        // 用来放**从 APK 解出来的**依赖库；pre 扫的是 APK 原生的 lib/arm64，
        // 两个都要 —— 先设 pre 的作为「找不到时的回退」，再用 app 目录覆盖。
        if (gLibDir[0]) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "post: pre-scanned libDir=%s", gLibDir);
        }
        kdkit_set_lib_dir(libDir);

        // ② 模块 APK 本身（dex 从内存读，这份落盘只是留档 / 排障用）。
        char apkPath[512];
        snprintf(apkPath, sizeof(apkPath), "%s/kdkit_zygisk.apk", dataDir);
        int out = open(apkPath, O_CREAT | O_WRONLY | O_TRUNC, 0600);
        if (out >= 0) {
            ssize_t wr = write(out, gApk, gApkLen);
            close(out);
            __android_log_print(ANDROID_LOG_INFO, kTag, "wrote apk %zd bytes", wr);
        }

        // ③ 所有 classes*.dex 一起塞进 InMemoryDexClassLoader。
        jclass bbClass = env_->FindClass("java/nio/ByteBuffer");
        jmethodID alloc = env_->GetStaticMethodID(bbClass, "allocateDirect", "(I)Ljava/nio/ByteBuffer;");
        // 先读全部 dex 到内存，**按实际数量**建数组。
        // 旧代码写死 `NewObjectArray(4, ...)` 再用 `dn` 计数 —— 如果 APK 里
        // 的 dex 不是正好 4 个，数组里会留 null 槽，`InMemoryDexClassLoader`
        // 遇到 null 就**静默跳过后面所有 dex**（实测：`classes3.dex` 里的
        // `XposedInterface` 因此加载不到，报 `NoClassDefFoundError`）。
        struct DexBuf { char *buf; size_t len; };
        std::vector<DexBuf> allDexes;
        for (int i = 1; i <= 8; ++i) {
            char name[32];
            if (i == 1) snprintf(name, sizeof(name), "classes.dex");
            else snprintf(name, sizeof(name), "classes%d.dex", i);
            size_t dlen = 0;
            char *dbuf = zipEntry(gApk, gApkLen, name, &dlen);
            __android_log_print(ANDROID_LOG_INFO, kTag, "  dex %s -> %p (%zu)", name,
                                (void *) dbuf, dlen);
            if (!dbuf) continue;
            allDexes.push_back({dbuf, dlen});
        }
        // **含有 ZygiskEntry 的 dex 必须最后加载**（成为最终 loader）。
        //
        // 实测 2.0.4（未开 R8）：KdKit 自己的类在 classes3.dex，而它依赖的
        // `kotlin.jvm.internal.Intrinsics` 在 classes4.dex。我们逐个 dex 建
        // InMemoryDexClassLoader 父子链，后加载的能看到先加载的；若按原顺序
        // classes3 在 classes4 之前，ZygiskEntry 的 defining loader 看不到 Kotlin
        // 标准库 ⇒ `CallStaticVoidMethod(attach)` 静默抛 NoClassDefFoundError。
        // 把 ZygiskEntry 所在 dex 挪到最后，让它继承前面所有 dex（Kotlin/AndroidX/
        // libxposed 都在父链上），同时它自己仍然能被 loadClass 直接找到。
        auto hasZygiskEntry = [](const DexBuf &d) -> bool {
            static const char kMarker[] = "Ldev/xalor/kdkit/zygisk/ZygiskEntry;";
            const size_t m = sizeof(kMarker) - 1;
            if (d.len < m) return false;
            for (size_t i = 0; i + m <= d.len; ++i) {
                if (memcmp(d.buf + i, kMarker, m) == 0) return true;
            }
            return false;
        };
        for (size_t di = 0; di < allDexes.size(); ++di) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "  dex[%zu] size=%zu marker=%d",
                                di, allDexes[di].len, hasZygiskEntry(allDexes[di]) ? 1 : 0);
        }
        std::vector<DexBuf> dexes;
        for (const auto &d : allDexes) if (!hasZygiskEntry(d)) dexes.push_back(d);
        for (const auto &d : allDexes) if (hasZygiskEntry(d)) dexes.push_back(d);
        __android_log_print(ANDROID_LOG_INFO, kTag, "dex count=%zu order=%p,%p,%p,%p", dexes.size(),
                            dexes.size() > 0 ? (void *) dexes[0].buf : nullptr,
                            dexes.size() > 1 ? (void *) dexes[1].buf : nullptr,
                            dexes.size() > 2 ? (void *) dexes[2].buf : nullptr,
                            dexes.size() > 3 ? (void *) dexes[3].buf : nullptr);
        if (dexes.empty()) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "no dex in apk");
            return;
        }
        // **一次性把全部 dex 传给 InMemoryDexClassLoader**。
        //
        // 不能逐个 dex 串父子链：实际 APK（未 minify）的 dex 布局里，KdKit 自己的类
        // （classes3.dex）依赖 kotlin stdlib（classes4.dex），但 kotlin/Function 又被
        // 分到了 classes3.dex —— 两个 dex 互相依赖，父子链无论谁在前都有一个方向看不见
        // （实测 Function1 找不到 superinterface → NoClassDefFoundError）。
        // 单个 InMemoryDexClassLoader(ByteBuffer[], parent) 内部是一个 DexPathList，
        // 所有 dex 互相可见，和正常安装的 PathClassLoader 多 dex 行为一致。
        jobjectArray bufs = env_->NewObjectArray(static_cast<jsize>(dexes.size()), bbClass, nullptr);
        for (size_t i = 0; i < dexes.size(); ++i) {
            jobject bb = env_->CallStaticObjectMethod(bbClass, alloc, (jint) dexes[i].len);
            void *addr = env_->GetDirectBufferAddress(bb);
            if (addr) memcpy(addr, dexes[i].buf, dexes[i].len);
            env_->SetObjectArrayElement(bufs, i, bb);
            env_->DeleteLocalRef(bb);
            free(dexes[i].buf);
        }
        jobject loader = env_->CallStaticObjectMethod(
            env_->FindClass("java/lang/ClassLoader"),
            env_->GetStaticMethodID(env_->FindClass("java/lang/ClassLoader"),
                                    "getSystemClassLoader", "()Ljava/lang/ClassLoader;"));
        jclass imdcl = env_->FindClass("dalvik/system/InMemoryDexClassLoader");
        jmethodID ctor = env_->GetMethodID(imdcl, "<init>",
                                          "([Ljava/nio/ByteBuffer;Ljava/lang/ClassLoader;)V");
        jobject combined = env_->NewObject(imdcl, ctor, bufs, loader);
        if (combined && !env_->ExceptionCheck()) {
            loader = combined;
            __android_log_print(ANDROID_LOG_INFO, kTag, "combined InMemoryDexClassLoader: %zu dexes", dexes.size());
        } else {
            env_->ExceptionDescribe();
            env_->ExceptionClear();
            __android_log_print(ANDROID_LOG_ERROR, kTag, "combined InMemoryDexClassLoader failed");
        }
        env_->ReleaseStringUTFChars(args->app_data_dir, dataDir);

        jclass cl = env_->FindClass("java/lang/ClassLoader");
        jmethodID load = env_->GetMethodID(cl, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");
        jstring cname = env_->NewStringUTF("dev.xalor.kdkit.zygisk.ZygiskEntry");
        jobject entry = env_->CallObjectMethod(loader, load, cname);
        if (env_->ExceptionCheck() || !entry) {
            env_->ExceptionDescribe();
            env_->ExceptionClear();
            __android_log_print(ANDROID_LOG_ERROR, kTag, "ZygiskEntry not found");
            return;
        }
        jclass ec = static_cast<jclass>(entry);
        jint rn = kdkit_register_natives(env_, ec);
        __android_log_print(ANDROID_LOG_INFO, kTag, "RegisterNatives -> %d", (int) rn);
        jmethodID attach = env_->GetStaticMethodID(ec, "attach", "(Ljava/lang/String;)V");
        if (!attach) {
            env_->ExceptionClear();
            return;
        }
        env_->CallStaticVoidMethod(ec, attach, env_->NewStringUTF(kPkg));
        logPendingException(env_, "ZygiskEntry.attach");
        __android_log_print(ANDROID_LOG_INFO, kTag, "attach done");

        // ArtMethod entry_point_ 硬桩是 LSPlant 不可用时的兜底（只覆盖视频讲解门控）。
        // LSPlant 初始化成功时 HookCore 会装全部 54 个功能；硬桩再抢同一些方法会让
        // LSPlant 后续 Hook 返回 null（Skip duplicate hook），必须跳过。
        if (kdkit_lsplant_ready()) {
            __android_log_print(ANDROID_LOG_INFO, kTag, "LSPlant ready: skip ArtMethod fallback (full HookCore path)");
        } else {
            __android_log_print(ANDROID_LOG_WARN, kTag, "LSPlant not ready: start ArtMethod fallback (video gate only)");
            kdkit_start_artmethod_hook(env_);
        }

        // 注意：这里**不**设 DLCLOSE_MODULE_LIBRARY。
        // 桩函数 kdkit_stub_ret_false 就在本模块 .so 的 .text 里，dlclose 之后
        // entry_point_ 会指向已卸载的内存 —— 一调用就 SIGSEGV。留着（几 MB 而已）。
        __android_log_print(ANDROID_LOG_INFO, kTag, "keep module lib loaded (stub lives here)");
    }

private:
    zygisk::Api *api_ = nullptr;
    JNIEnv *env_ = nullptr;
    bool target_ = false;
    int modDir_ = -1;
};
} // namespace

REGISTER_ZYGISK_MODULE(KdKitZygisk)
