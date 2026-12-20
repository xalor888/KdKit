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
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <zlib.h>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>

#include "zygisk.hpp"

extern "C" jint kdkit_register_natives(JNIEnv *, jclass);
extern "C" void kdkit_set_module_dir(const char *dir);
extern "C" void kdkit_set_lib_dir(const char *dir);
extern "C" void kdkit_start_artmethod_hook(JNIEnv *env);

namespace {
constexpr char kTag[] = "KdKitZygisk";
constexpr char kPkg[] = "com.kuaiduizuoye.scan";
constexpr char kModPath[] = "/data/adb/modules/kdkit_zygisk_skel";

char *gApk = nullptr;
size_t gApkLen = 0;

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
        kdkit_set_module_dir(kModPath);
        __android_log_print(ANDROID_LOG_INFO, kTag, "preAppSpecialize hit: uid=%d moduleDir=%d",
                            (int) args->uid, modDir_);
        gApk = readAt(modDir_, "kdkit.apk", &gApkLen);
        __android_log_print(ANDROID_LOG_INFO, kTag, "pre read kdkit.apk: %d bytes",
                            gApk ? (int) gApkLen : -1);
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

        // ① 依赖库：从 APK 的 lib/arm64-v8a/ 解出来，落到 app 自己的 files 目录。
        char libDir[512];
        snprintf(libDir, sizeof(libDir), "%s/kdkit_libs", dataDir);
        mkdir(libDir, 0755);
        const char *libs[] = {"liblsplant.so", "libshadowhook.so", "libshadowhook_nothing.so"};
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
        jobjectArray arr = env_->NewObjectArray(4, bbClass, nullptr);
        int dn = 0;
        for (int i = 1; i <= 4; ++i) {
            char name[32];
            if (i == 1) snprintf(name, sizeof(name), "classes.dex");
            else snprintf(name, sizeof(name), "classes%d.dex", i);
            size_t dlen = 0;
            char *dbuf = zipEntry(gApk, gApkLen, name, &dlen);
            if (!dbuf) continue;
            jobject bb = env_->CallStaticObjectMethod(bbClass, alloc, (jint) dlen);
            void *addr = env_->GetDirectBufferAddress(bb);
            memcpy(addr, dbuf, dlen);
            env_->SetObjectArrayElement(arr, dn, bb);
            ++dn;
            free(dbuf);
        }
        __android_log_print(ANDROID_LOG_INFO, kTag, "dex count=%d", dn);
        if (dn == 0) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "no dex found");
            env_->ReleaseStringUTFChars(args->app_data_dir, dataDir);
            return;
        }
        env_->ReleaseStringUTFChars(args->app_data_dir, dataDir);

        jclass cl = env_->FindClass("java/lang/ClassLoader");
        jmethodID getSys = env_->GetStaticMethodID(cl, "getSystemClassLoader", "()Ljava/lang/ClassLoader;");
        jobject parent = env_->CallStaticObjectMethod(cl, getSys);
        jclass imdcl = env_->FindClass("dalvik/system/InMemoryDexClassLoader");
        jmethodID ctor = env_->GetMethodID(imdcl, "<init>",
                                          "([Ljava/nio/ByteBuffer;Ljava/lang/ClassLoader;)V");
        jobject loader = env_->NewObject(imdcl, ctor, arr, parent);
        if (!loader || env_->ExceptionCheck()) {
            env_->ExceptionDescribe();
            env_->ExceptionClear();
            return;
        }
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
        if (env_->ExceptionCheck()) {
            env_->ExceptionDescribe();
            env_->ExceptionClear();
        }
        __android_log_print(ANDROID_LOG_INFO, kTag, "attach done");

        // ArtMethod entry_point_ hook：不碰代码页，绕开 shadowhook 的 ±128MB 分支岛。
        // 起后台线程等目标类加载完再装（这个阶段 app 的类还没加载）。
        kdkit_start_artmethod_hook(env_);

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
