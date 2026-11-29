import java.io.File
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
        versionCode = 16
        versionName = "1.5.3"
    }

    buildFeatures {
        compose = true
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
}

dependencies {
    // libxposed：现代模块 API（102 = LSPosed 当前 API 等级）。
    // compileOnly：类由框架在运行时提供，不进 APK。
    compileOnly("io.github.libxposed:api:102.0.0")

    // libxposed service：**设置应用侧**写远程配置的官方通道。
    // 它是普通 implementation（不是 compileOnly）：`XposedServiceHelper` / `RemotePreferences`
    // 与 `XposedProvider` 必须真的在 APK 里，守护进程会在模块 uid 启动时通过
    // `io.github.xalor888.kdkit.XposedService` 这个 ContentProvider 把 IXposedService binder 推进来。
    // 宿主侧的读取不走它，走 `XposedInterface.getRemotePreferences()`。
    implementation("io.github.libxposed:service:102.0.0")

    testImplementation("junit:junit:4.13.2")

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Miuix：整套设置页（标题 / 分组 / 卡片 / 开关行 / 下拉 / 弹窗）都用它
    implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-preference:0.9.3")

    // 液态玻璃（与本地 murexide-plus 同版本）：Kyant 的 backdrop + 连续曲率形状
    implementation("io.github.kyant0:backdrop:2.0.1")
    implementation("io.github.kyant0:shapes:1.2.1")

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
}
