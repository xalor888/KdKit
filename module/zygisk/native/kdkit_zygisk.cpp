// KdKit Zygisk loader — stage 2.
//
// stage 1 (verified): zygisk ModuleBase loads, preAppSpecialize sees com.kuaiduizuoye.scan.
// stage 2 (this):     in postAppSpecialize, read <module>/kdkit.apk's classes.dex into a
//                     ByteBuffer, load with InMemoryDexClassLoader, call
//                     dev.xalor.kdkit.zygisk.ZygiskEntry.attach(processName).
// Hook engine: not wired (see docs/WEKIT-PORT.md §1.7 step 3).
#include <jni.h>
#include <android/log.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cstdio>
#include <cstring>
#include <cstdlib>
#include <cerrno>
#include <zlib.h>
#include "zygisk.hpp"

extern "C" jint kdkit_register_natives(JNIEnv *, jclass);
extern "C" void kdkit_set_module_dir(const char *dir);

namespace {
constexpr char kTag[] = "KdKitZygisk";
char *gApk = nullptr;
size_t gApkLen = 0;
constexpr char kPkg[] = "com.kuaiduizuoye.scan";

bool isTarget(JNIEnv *env, jstring name) {
    if (name == nullptr) return false;
    const char *s = env->GetStringUTFChars(name, nullptr);
    if (s == nullptr) return false;
    const size_t n = strlen(kPkg);
    bool hit = strncmp(s, kPkg, n) == 0 && (s[n] == '\0' || s[n] == ':');
    env->ReleaseStringUTFChars(name, s);
    return hit;
}

// Read the whole file via a path built from the module dir fd. Returns malloc'd buffer.
char *readAll(int dirfd, const char *name, size_t *outLen) {
    int fd = openat(dirfd, name, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "openat(%d,%s) errno=%d %s", dirfd, name, errno, strerror(errno));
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


void logThrow(JNIEnv *env, const char *where) {
    if (!env->ExceptionCheck()) return;
    jthrowable t = env->ExceptionOccurred();
    env->ExceptionClear();
    if (t) {
        jclass oc = env->FindClass("java/lang/Object");
        jmethodID ts = env->GetMethodID(oc, "toString", "()Ljava/lang/String;");
        jstring js = (jstring) env->CallObjectMethod(t, ts);
        const char *cs = js ? env->GetStringUTFChars(js, nullptr) : "?";
        __android_log_print(ANDROID_LOG_ERROR, kTag, "%s exception: %s", where, cs ? cs : "?");
        if (cs) env->ReleaseStringUTFChars(js, cs);
        env->DeleteLocalRef(t);
    } else {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "%s exception (null)", where);
    }
}


// Minimal zip reader: pull classes.dex out of the APK in memory (stored or deflate).
static uint32_t rd32(const unsigned char *p) {
    return (uint32_t) p[0] | ((uint32_t) p[1] << 8) | ((uint32_t) p[2] << 16) | ((uint32_t) p[3] << 24);
}
int extractAllDexes(const char *apk, size_t len, char *out[], size_t outLen[], int maxOut) {
    const unsigned char *p = (const unsigned char *) apk;
    if (len < 22) return 0;
    size_t eocd = 0; bool found = false;
    size_t start = len > 65557 ? len - 65557 : 0;
    for (size_t i = len - 22; i >= start; --i) {
        if (rd32(p + i) == 0x06054b50) { eocd = i; found = true; break; }
        if (i == 0) break;
    }
    if (!found) return 0;
    uint32_t n = (uint16_t) rd32(p + eocd + 10), cdOff = rd32(p + eocd + 16);
    __android_log_print(ANDROID_LOG_INFO, kTag, "zip: eocd=%zu n=%u cd=%u first=%x", eocd, n, cdOff, rd32(p + cdOff));
    size_t q = cdOff; int foundCount = 0;
    for (uint32_t k = 0; k < n; ++k) {
        if (q + 46 > len || rd32(p + q) != 0x02014b50) return 0;
        uint32_t method = (uint16_t) rd32(p + q + 10);
        uint32_t csize = rd32(p + q + 20), usize = rd32(p + q + 24);
        uint32_t nl = (uint16_t) rd32(p + q + 28), el = (uint16_t) rd32(p + q + 30), cl = (uint16_t) rd32(p + q + 32);
        uint32_t lo = rd32(p + q + 42);
        bool isDex = nl > 7 && memcmp(p + q + 46, "classes", 7) == 0 &&
                     memcmp(p + q + 46 + nl - 4, ".dex", 4) == 0;
        if (isDex && foundCount < maxOut) {
            uint32_t lnl = (uint16_t) rd32(p + lo + 26), lel = (uint16_t) rd32(p + lo + 28);
            const unsigned char *data = p + lo + 30 + lnl + lel;
            char *obuf = (char *) malloc(usize);
            if (!obuf) return 0;
            if (method == 0) {
                memcpy(obuf, data, usize);
            } else if (method == 8) {
                z_stream zs{};
                zs.next_in = (Bytef *) data; zs.avail_in = csize;
                zs.next_out = (Bytef *) obuf; zs.avail_out = usize;
                if (inflateInit2(&zs, -15) != Z_OK) { free(obuf); return 0; }
                int rc = inflate(&zs, Z_FINISH);
                inflateEnd(&zs);
                if (rc != Z_STREAM_END) { free(obuf); return 0; }
            } else { free(obuf); return 0; }
            outLen[foundCount] = usize; out[foundCount] = obuf; foundCount++;
        }
        q += 46 + nl + el + cl;
    }
    return foundCount;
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
        // Magisk 的 getModuleDir() 返回的是模块目录 fd，这里还要拿到**绝对路径**给 dlopen 用。
        // 模块名固定，直接拼（Zygisk 不给路径 API）。
        kdkit_set_module_dir("/data/adb/modules/kdkit_zygisk_skel");
        __android_log_print(ANDROID_LOG_INFO, kTag,
                            "preAppSpecialize hit: uid=%d moduleDir=%d", (int) args->uid, modDir_);
        gApk = readAll(modDir_, "kdkit.apk", &gApkLen);
        __android_log_print(ANDROID_LOG_INFO, kTag, "pre read kdkit.apk: %d bytes", gApk ? (int) gApkLen : -1);
    }

    void postAppSpecialize(const zygisk::AppSpecializeArgs *args) override {
        if (!target_) return;
        __android_log_print(ANDROID_LOG_INFO, kTag, "postAppSpecialize: loading kdkit.apk dex");
        if (modDir_ < 0) { __android_log_print(ANDROID_LOG_ERROR, kTag, "no module dir"); return; }
        if (!gApk) { __android_log_print(ANDROID_LOG_ERROR, kTag, "no apk buffer from pre"); return; }
        const char *dataDir = env_->GetStringUTFChars(args->app_data_dir, nullptr);
        char dest[512];
        snprintf(dest, sizeof(dest), "%s/kdkit_zygisk.apk", dataDir ? dataDir : "/data/local/tmp");
        if (dataDir) env_->ReleaseStringUTFChars(args->app_data_dir, dataDir);
        int out = open(dest, O_CREAT | O_WRONLY | O_TRUNC, 0600);
        if (out < 0) { __android_log_print(ANDROID_LOG_ERROR, kTag, "write open %s errno=%d", dest, errno); return; }
        ssize_t wr = write(out, gApk, gApkLen);
        close(out);
        __android_log_print(ANDROID_LOG_INFO, kTag, "wrote %zd bytes to %s", wr, dest);
        // The whole APK is a zip; InMemoryDexClassLoader accepts a ByteBuffer holding a dex file,
        // not the zip. We instead point it at the zip path via PathClassLoader? Simplest for
        // this stage: use the standard DexClassLoader with the APK path (public API since API 26).
        char *dbuf[8]; size_t dlen[8];
        int dn = extractAllDexes(gApk, gApkLen, dbuf, dlen, 8);
        __android_log_print(ANDROID_LOG_INFO, kTag, "dex count=%d", dn);
        if (dn <= 0) { __android_log_print(ANDROID_LOG_ERROR, kTag, "extract dex failed"); return; }
        jclass bbClass = env_->FindClass("java/nio/ByteBuffer");
        jmethodID alloc = env_->GetStaticMethodID(bbClass, "allocateDirect", "(I)Ljava/nio/ByteBuffer;");
        jobjectArray arr = env_->NewObjectArray(dn, bbClass, nullptr);
        for (int di = 0; di < dn; ++di) {
            jobject bb = env_->CallStaticObjectMethod(bbClass, alloc, (jint) dlen[di]);
            void *addr = env_->GetDirectBufferAddress(bb);
            memcpy(addr, dbuf[di], dlen[di]);
            env_->SetObjectArrayElement(arr, di, bb);
        }
        jclass cl = env_->FindClass("java/lang/ClassLoader");
        jmethodID getSys = env_->GetStaticMethodID(cl, "getSystemClassLoader", "()Ljava/lang/ClassLoader;");
        jobject parent = env_->CallStaticObjectMethod(cl, getSys);
        jclass imdcl = env_->FindClass("dalvik/system/InMemoryDexClassLoader");
        jmethodID ctor = env_->GetMethodID(imdcl, "<init>", "([Ljava/nio/ByteBuffer;Ljava/lang/ClassLoader;)V");
        jobject loader = env_->NewObject(imdcl, ctor, arr, parent);
        if (!loader || env_->ExceptionCheck()) {
            logThrow(env_, "InMemoryDexClassLoader");
            __android_log_print(ANDROID_LOG_ERROR, kTag, "InMemoryDexClassLoader failed");
            return;
        }
        jmethodID load = env_->GetMethodID(cl, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");
        jstring cname = env_->NewStringUTF("dev.xalor.kdkit.zygisk.ZygiskEntry");
        jobject entry = env_->CallObjectMethod(loader, load, cname);
        logThrow(env_, "loadClass");
        if (env_->ExceptionCheck()) entry = nullptr;
        if (!entry) { __android_log_print(ANDROID_LOG_ERROR, kTag, "ZygiskEntry not found"); return; }
        jclass ec = static_cast<jclass>(entry);
        jint rn = kdkit_register_natives(env_, ec);
        __android_log_print(ANDROID_LOG_INFO, kTag, "RegisterNatives -> %d", (int) rn);
        jmethodID attach = env_->GetStaticMethodID(ec, "attach", "(Ljava/lang/String;)V");
        if (!attach) { env_->ExceptionClear(); __android_log_print(ANDROID_LOG_ERROR, kTag, "attach not found"); return; }
        jstring pname = env_->NewStringUTF("com.kuaiduizuoye.scan");
        env_->CallStaticVoidMethod(ec, attach, pname);
        if (env_->ExceptionCheck()) { env_->ExceptionDescribe(); env_->ExceptionClear(); }
        __android_log_print(ANDROID_LOG_INFO, kTag, "ZygiskEntry.attach called");
        api_->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
    }

private:
    zygisk::Api *api_ = nullptr;
    JNIEnv *env_ = nullptr;
    bool target_ = false;
    int modDir_ = -1;
};
} // namespace

REGISTER_ZYGISK_MODULE(KdKitZygisk)
