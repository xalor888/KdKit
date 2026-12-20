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
// 安全前提（"不许把宿主搞崩"）：
//   1. 写之前查 /proc/self/maps，确认 ArtMethod 所在页真的可写，不可写就放弃；
//   2. 原 entry_point 必须是像样的代码指针（>0x1000），否则回滚；
//   3. 任何一步失败都只打日志，不改别的东西 —— 干净降级；
//   4. 模块 .so 不能 dlclose（桩在它里面），所以调用方跳过 DLCLOSE_MODULE_LIBRARY。
#include <android/log.h>
#include <jni.h>
#include <pthread.h>
#include <unistd.h>

#include <cstdio>
#include <cstring>

namespace {
constexpr char kTag[] = "KdKitZygisk";

// art::ArtMethod 的 ptr_sized_fields_ 起点。64 位上：
//   declaring_class_@0  access_flags_@4  dex_method_index_@8  method_index_@10
//   hotness_count_@12   ptr_sized_fields_@16
//     dex_cache_resolved_methods_@16
//     dex_cache_resolved_types_@24
//     entry_point_@32
//     data_@40
// 但 LTO 之后从 CopyFrom 反汇编里只能看出 memcpy 了 2 个指针字段，
// 所以偏移**不靠猜**：下面 scanEntryPoint 会实测扫一遍再决定。
constexpr size_t kPtrFieldsStart = 16;
constexpr size_t kScanLimit = 56;   // 扫到 48 就够，多留一点余量
constexpr size_t kEntryPointOff = 32;   // 文档值，实测会校验
constexpr size_t kDataOff = 40;

// 目标：视频讲解 VIP 遮罩的"要不要暂停"判定。
//   com.zybang.sdk.player.ui.component.mask.d#n(I)Z
//   返回 true => 暂停播放并弹 VIP 购买页；返回 false => 不拦。
constexpr char kTargetClass[] = "com.zybang.sdk.player.ui.component.mask.d";
constexpr char kTargetMethod[] = "n";
constexpr char kTargetSig[] = "(I)Z";

// 记录桩：art quick 调用约定下，实例方法的寄存器布局正好是
//   x0 = ArtMethod*, x1 = this, x2 = 第一个整型参数，返回值在 w0。
// 所以一个普通的 C 函数 `bool f(void*, void*, jint)` 就是 ABI 兼容的 ——
// 可以直接在桩里读参数、打日志，再返回 false。
//
// 这个日志就是"hook 真的生效"的证据：能打印出宿主每次调用时传进来的
// 播放进度（10% 门是 `currentTime >= 0.1 * videoTime`）。
extern "C" __attribute__((used)) jboolean kdkit_stub_ret_false(
    void *artMethod, void *self, jint arg) {
    (void) artMethod;
    (void) self;
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "HOOKED mask.d.n(I)Z arg=%d -> false", (int) arg);
    return JNI_FALSE;
}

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
bool swapEntryPoint(void *artMethod, void *newEntry, void **savedEntry) {
    dumpLayout(artMethod);
    const size_t off = findEntryPointOff(artMethod);
    if (off == 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag,
                            "没找到可执行的 entry_point_ 槽，放弃（不动内存就不会崩）");
        return false;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "entry_point_ 实测偏移 = %zu (文档值 %zu)", off, kEntryPointOff);

    auto *slot = reinterpret_cast<void **>(reinterpret_cast<char *>(artMethod) + off);
    const void *oldEntry = __atomic_load_n(slot, __ATOMIC_ACQUIRE);
    if (!pageWritable(slot)) {
        __android_log_print(ANDROID_LOG_ERROR, kTag,
                            "ArtMethod 页不可写（%p），放弃 —— 不动就不会崩", (void *) slot);
        return false;
    }
    __atomic_store_n(slot, newEntry, __ATOMIC_RELEASE);
    if (__atomic_load_n(slot, __ATOMIC_ACQUIRE) != newEntry) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "entry_point_ 写回不一致，回滚");
        __atomic_store_n(slot, const_cast<void *>(oldEntry), __ATOMIC_RELEASE);
        return false;
    }
    *savedEntry = const_cast<void *>(oldEntry);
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

void *hookPoller(void *raw) {
    auto *arg = static_cast<PollArg *>(raw);
    JNIEnv *env = nullptr;
    if (arg->vm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "poller: attach failed");
        delete arg;
        return nullptr;
    }

    // 最多等 60 秒（app 从 specialization 到 classloader 可用通常 <2 秒）。
    for (int i = 0; i < 300; ++i) {
        usleep(200 * 1000);

        jobject loader = appClassLoader(env);
        if (!loader) continue;

        jclass clCls = env->FindClass("java/lang/ClassLoader");
        jmethodID loadClass = clCls ? env->GetMethodID(
            clCls, "loadClass", "(Ljava/lang/String;)Ljava/lang/Class;") : nullptr;
        if (!loadClass) { env->ExceptionClear(); env->DeleteLocalRef(loader); continue; }

        jstring name = env->NewStringUTF(kTargetClass);
        auto cls = static_cast<jclass>(env->CallObjectMethod(loader, loadClass, name));
        env->DeleteLocalRef(name);
        env->DeleteLocalRef(loader);
        if (env->ExceptionCheck()) { env->ExceptionClear(); }
        if (!cls) continue;

        // GetMethodID 直接拿 jmethodID（ART 里就是 ArtMethod*），
        // 不需要走反射、不需要 Integer.TYPE、也不会触发类初始化。
        jmethodID mid = env->GetMethodID(cls, kTargetMethod, kTargetSig);
        if (env->ExceptionCheck()) { env->ExceptionClear(); }
        if (!mid) {
            __android_log_print(ANDROID_LOG_WARN, kTag,
                                "poller: class 到了但方法 %s%s 没找到", kTargetMethod,
                                kTargetSig);
            env->DeleteLocalRef(cls);
            break;  // 类已加载但方法名不对，再等也没用
        }
        __android_log_print(ANDROID_LOG_INFO, kTag,
                            "poller: %s#%s%s -> ArtMethod %p", kTargetClass, kTargetMethod,
                            kTargetSig, (void *) mid);
        void *saved = nullptr;
        if (mid && swapEntryPoint((void *) mid, (void *) &kdkit_stub_ret_false, &saved)) {
            __android_log_print(ANDROID_LOG_INFO, kTag,
                                "HOOK OK: %s#%s%s entry_point_ 0x%lx -> stub %p",
                                kTargetClass, kTargetMethod, kTargetSig,
                                (unsigned long) saved, (void *) &kdkit_stub_ret_false);
        } else {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "HOOK FAILED: %s#%s%s", kTargetClass,
                                kTargetMethod, kTargetSig);
        }
        env->DeleteLocalRef(cls);
        break;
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
        __android_log_print(ANDROID_LOG_ERROR, kTag, "auto-hook: no JavaVM");
        return;
    }
    auto *arg = new PollArg{vm};
    pthread_t th;
    if (pthread_create(&th, nullptr, hookPoller, arg) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "auto-hook: pthread_create failed");
        delete arg;
        return;
    }
    pthread_detach(th);
    __android_log_print(ANDROID_LOG_INFO, kTag, "auto-hook: poller started, stub=%p",
                        (void *) &kdkit_stub_ret_false);
}
