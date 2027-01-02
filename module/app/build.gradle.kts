import java.io.File
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// ── 发布签名 ────────────────────────────────────────────────────────────────
// signing/local.properties 只在本地与 CI 临时工作区存在：仓库是 public，keystore 和密码都不进 git。
// 该文件缺失或字段不全时回退 debug 签名并打印警告，保证普通构建不会因为签名缺失而中断。
val repoRootDir: File = rootProject.projectDir.parentFile
val signingPropsFile: File = repoRootDir.resolve("signing/local.properties")
val zygiskApiProp: Boolean = (project.findProperty("kdkit.zygiskApi") as String?)?.toBoolean() == true

val releaseSigning: Properties? = signingPropsFile
    .takeIf { it.isFile }
    ?.let { file -> Properties().apply { file.inputStream().use { load(it) } } }
    ?.takeIf { props ->
        listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
            .all { !props.getProperty(it).isNullOrBlank() }
    }

android {
    namespace = "dev.xalor.kdkit"
    compileSdk = 37

    defaultConfig {
        // 官方 LSPosed 仓库要求仓库名 = 包名，且只接受两种可验证的命名空间：
        // `io.github.<用户名>.*`（免域名）或自持域名的根域 TXT 记录。
        // `dev.xalor.kdkit` 的根域 `xalor.dev` 未注册 ⇒ 机器人判 invalid。
        // 这里只改**安装包名**，Kotlin 包/入口类仍是 `dev.xalor.kdkit.*`，
        // 因此 java_init.list、provider authority 与源码目录都不动。
        applicationId = "io.github.xalor888.kdkit"
        minSdk = 26
        targetSdk = 36
        versionCode = 80
        versionName = "2.0.8"
    }

    buildFeatures {
        compose = true
        // `BuildConfig.VERSION_NAME` —— 单包模式下没有「模块包」这个包，
        // `getPackageInfo("io.github.xalor888.kdkit")` 必然 NameNotFound；
        // `ctx.packageName` 又是宿主包名（快对）。所以版本号只能编译期定死。
        buildConfig = true
    }

    // Zygisk 路径要用的两个预编译库（LSPlant 6.4 + shadowhook 1.1.1）。
    // 放进 APK 的 jniLibs 而不是模块目录：装好后系统会解压到
    // `/data/app/.../lib/arm64/`，那是宿主自己能读的位置；从
    // `/data/adb/modules/...` dlopen 会被 SELinux 拒（untrusted_app 读不了 adb 目录）。
    sourceSets["main"].jniLibs.srcDir("src/main/jniLibs")
    packaging {
        jniLibs.useLegacyPackaging = false
    }

    signingConfigs {
        if (releaseSigning != null) {
            create("release") {
                val rawStorePath = releaseSigning.getProperty("storeFile").trim()
                // storeFile 支持绝对路径，也支持相对仓库根目录的路径（CI 里写成 signing/kdkit-release.jks）
                storeFile = if (rawStorePath.startsWith("/")) {
                    File(rawStorePath)
                } else {
                    repoRootDir.resolve(rawStorePath)
                }
                storePassword = releaseSigning.getProperty("storePassword")
                keyAlias = releaseSigning.getProperty("keyAlias")
                keyPassword = releaseSigning.getProperty("keyPassword")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // 把 -Pkdkit.zygiskApi 写进 BuildConfig，强制成为编译任务的输入键。
            // 否则切换 -P 参数时 Gradle 增量/构建缓存会把「内嵌 Xposed API 的 Zygisk 版 APK」
            // 当缓存直接返回给普通 assembleRelease（2.0.7 本地实测命中缓存后 classes3.dex
            // 里带了 XposedInterface，LSPatch/LSPosed 会拒绝加载）。
            buildConfigField("boolean", "EMBED_XPOSED_API", zygiskApiProp.toString())
            if (releaseSigning != null) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                logger.warn(
                    "WARN: 未找到可用的 ${signingPropsFile.relativeTo(repoRootDir)}（需要 storeFile/storePassword/keyAlias/keyPassword），" +
                        "release 构建回退 debug 签名的 APK —— 不是正式发布产物。"
                )
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    packaging {
        // 只排掉签名/许可这类会冲突的文件，**不能整目录排除 META-INF** ——
        // LSPosed 的模块元数据（META-INF/xposed/*）就在这个目录下，
        // 整目录排除会让模块装上去但识别不到新式元数据（2026-11-15 踩到）。
        resources.excludes += setOf(
            "META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA", "META-INF/*.EC",
            "META-INF/MANIFEST.MF", "META-INF/LICENSE*", "META-INF/NOTICE*",
            "META-INF/versions/**", "META-INF/*.kotlin_module",
            "META-INF/*.version", "META-INF/com/**", "META-INF/services/**",
        )
    }
    lint {
        abortOnError = false
    }
    testOptions {
        unitTests {
            // Robolectric 需要合并后的资源表（ResolveInfo/ActivityInfo 的包名解析会读它）。
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    // libxposed：现代模块 API（102 = LSPosed 当前 API 等级）。
    //
    // 默认 compileOnly：类由框架在运行时提供。**不能**无条件打进发布 APK ——
    // LSPatch / Vector / LSPosed 检测到模块自带 Xposed API 类会拒绝加载
    // （`The Xposed API classes are compiled into io.github.xalor888.kdkit`，2026-12-27 实测）。
    //
    // Zygisk 自给自足路径没有框架提供这些类，所以打 Zygisk 模块 zip 时用
    // `-Pkdkit.zygiskApi=true` 单独构建一份内嵌 API 的 APK（只放进 zip 里的 kdkit.apk，
    // 不作为 Release 的 KdKit-<版本>.apk 发布）。
    if ((project.findProperty("kdkit.zygiskApi") as String?)?.toBoolean() == true) {
        implementation("io.github.libxposed:api:102.0.0")
    } else {
        compileOnly("io.github.libxposed:api:102.0.0")
    }

    // libxposed service：**设置应用侧**写远程配置的官方通道。
    // 它是普通 implementation（不是 compileOnly）：`XposedServiceHelper` / `RemotePreferences`
    // 与 `XposedProvider` 必须真的在 APK 里，守护进程会在模块 uid 启动时通过
    // `io.github.xalor888.kdkit.XposedService` 这个 ContentProvider 把 IXposedService binder 推进来。
    // 宿主侧的读取不走它，走 `XposedInterface.getRemotePreferences()`。
    implementation("io.github.libxposed:service:102.0.0")

    testImplementation("junit:junit:4.13.2")
    // `getPackageInfo` / `queryIntentActivities` 的过滤必须在真实 `PackageManager` 上验证，
    // 不能只测"自己解析字符串"的分支。Robolectric 提供 `ApplicationPackageManager`
    // 实现，`@Config(sdk = [34])` 才能拿到 Android 14（API 34）里的 `VersionedPackage` 重载。
    testImplementation("org.robolectric:robolectric:4.18.1")
    // 纯 JVM 单测里 `org.json` 是 android.jar 的桩（方法体全抛异常），
    // `VideoExplainUnlock.sanitize` 这类"只改 JSON 字段"的逻辑因此没法测。
    // 显式换成真实实现：只进单元测试 classpath，不进 APK。
    testImplementation("org.json:json:20240303")

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")

    // Mochi：整套 UI（iOS 26 分组列表 / 开关 / 分段控件 / 弹窗 / 大标题页 / 悬浮玻璃标签栏）。
    // 它**不依赖 material3**，主题、字体、控件配色全部自己提供。
    // 液态玻璃本身由它传递依赖的 Kyant `backdrop` 渲染（MochiGlass），不需要我们直接引入。
    implementation("io.github.feice11:mochi-compose:0.3.0")

    // Miuix：MIUIX / HyperOS 那套控件（Card + SmallTitle + SwitchPreference + FloatingNavigationBar）。
    // 只用于「界面引擎 = MIUIX」这一档；默认引擎仍是 Mochi，两条路互不影响。
    implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-preference:0.9.3")

    // Material 3：给「界面引擎 = Material 3」那一档用（纯 Compose，不引第三方皮肤）。
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
}

// ── HostMap 指纹表的编译期哈希 ──────────────────────────────────────────────
//
// 借鉴 WeKit `GenerateMethodHashesTask`：把"映射解析逻辑"的指纹编译进产物，
// 而不是靠人手维护版本号。`HostMap.kt` 的任何一个字节变化（新增 Rename、
// 改指纹、改 candidates 顺序）都会改变 `TABLE_SHA256`，运行期日志/缓存据此失效。
abstract class GenerateHostMapHashes : DefaultTask() {
    @get:InputFile
    abstract val sourceFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val text = sourceFile.get().asFile.readText()
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val out = outputDir.get().file("dev/xalor/kdkit/GeneratedHostMapHashes.kt").asFile
        out.parentFile.mkdirs()
        out.writeText(
            """
            package dev.xalor.kdkit

            /**
             * 由 `generateHostMapHashes` 在编译期生成，不要手改。
             * `TABLE_SHA256` = 生成时 `HostMap.kt` 的 SHA-256。
             */
            internal object GeneratedHostMapHashes {
                const val TABLE_SHA256 = "$hash"
            }
            """.trimIndent() + "\n",
        )
    }
}

val generateHostMapHashes = tasks.register<GenerateHostMapHashes>("generateHostMapHashes") {
    sourceFile.set(layout.projectDirectory.file("src/main/java/dev/xalor/kdkit/HostMap.kt"))
    outputDir.set(layout.buildDirectory.dir("generated/hostmap"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.java?.addGeneratedSourceDirectory(
            generateHostMapHashes,
            GenerateHostMapHashes::outputDir,
        )
    }
}
