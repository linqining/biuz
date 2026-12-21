import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release 签名从本机 keystore.properties 或环境变量读取；keystore.properties 不入库。
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.isFile) {
    FileInputStream(keystorePropertiesFile).use { keystoreProperties.load(it) }
}

val releaseStoreFilePath = keystoreProperties.getProperty("storeFile")
    ?: System.getenv("ZHUPI_UPLOAD_STORE_FILE")
val releaseStorePassword = keystoreProperties.getProperty("storePassword")
    ?: System.getenv("ZHUPI_UPLOAD_STORE_PASSWORD")
val releaseKeyAlias = keystoreProperties.getProperty("keyAlias")
    ?: System.getenv("ZHUPI_UPLOAD_KEY_ALIAS")
    ?: "zhupi-upload"
val releaseKeyPassword = keystoreProperties.getProperty("keyPassword")
    ?: System.getenv("ZHUPI_UPLOAD_KEY_PASSWORD")
    ?: releaseStorePassword
val releaseStoreType = keystoreProperties.getProperty("storeType")
    ?: System.getenv("ZHUPI_UPLOAD_STORE_TYPE")
    ?: "PKCS12"
val releaseSigningEnabled = !releaseStoreFilePath.isNullOrBlank() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "cn.zhupi.android.app"
    compileSdk = 36

    defaultConfig {
        // 上架名 朱批 / Seal；Google Play 包名按用户 2026-12-21 裁决使用 com.zhupi。
        // namespace（代码/R 类）与 Kotlin 源码包仍为 cn.zhupi.android.app，不影响 Play applicationId。
        applicationId = "com.zhupi"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    signingConfigs {
        create("release") {
            if (releaseSigningEnabled) {
                storeFile = rootProject.file(checkNotNull(releaseStoreFilePath))
                storePassword = checkNotNull(releaseStorePassword)
                keyAlias = releaseKeyAlias
                keyPassword = checkNotNull(releaseKeyPassword)
                storeType = releaseStoreType
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseSigningEnabled) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // BuildConfig.DEBUG 承接开发者模式调试开关（交接 §5-17：手动输入/指引/令牌说明收进
        // 开发者模式；正式包默认关闭，连点手势预留见 ConnectScreen 品牌行）
        buildConfig = true
    }

    testOptions {
        // 占位：JVM 单测平台切换统一走文件尾 tasks.withType<Test>（与 store/connection 模块同口径）
    }
}

dependencies {
    // 工程内分层（docs/Android开发交接.md §8.1）：UI 只触达 store/protocol 面，
    // 一切 RPC 经 connection 的唯一出口（红线 §0；M2 起逐步接线）。
    implementation(project(":protocol"))
    implementation(project(":connection"))
    implementation(project(":store"))
    implementation(project(":relay"))

    // Compose：BOM 统一口径（ui/material3 等免版本号）。
    // 选 2025.06.01 而非更新 BOM：本工程 Kotlin 固定 2.2.0，过新 BOM 的制品可能用更高
    // Kotlin 编译（metadata 版本超出 2.2.0 可读范围）。BOM 不覆盖 activity/navigation/lifecycle，需显式版本。
    implementation(platform("androidx.compose:compose-bom:2025.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    // 描边矢量图标（真机反馈 2026-11-26「icon 图标自作主张风格不一」：emoji 字形
    // 与 iOS SF Symbols 单色描边风格不一致——统一 Material Outlined 单色系）
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.navigation:navigation-compose:2.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.3")

    // 扫码链路（M2 界面轮）：CameraX 分析帧取景（PreviewView 互操作 + ImageAnalysis Y 平面）
    // + zxing core 纯解码（无 javase/Android 扩展；分析与解码全在分析线程，主线程零阻塞）。
    // CameraX 选 1.4.2 稳定线（compileSdk 36 兼容；bind/unbind 契约要求主线程，禁同步等待见 ScanScreen）。
    val cameraxVersion = "1.4.2"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    implementation("com.google.zxing:core:3.5.3")

    // JVM 单测：QR 识别链（zxing QRCodeWriter 编码回灌）+ 会话列表分组纯函数
    // + 替身服务器活体（StubLiveServerTest：真机/模拟器链路验证时在宿主机起替身）
    // + 聊天 VM/渲染层解析（kotlinx-coroutines-test 虚拟时钟驱动投影/重绑/延迟面板）
    testImplementation(kotlin("test-junit5"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation(project(":teststub"))
}

// 与 protocol 等纯 JVM 模块的工具链（jvmToolchain(17)）保持同一字节码层级。
tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// JVM 单测平台（testDebugUnitTest/testReleaseUnitTest）：与 store/connection 模块同口径。
tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // 替身活体宿主开关（StubLiveServerTest 文档口径 `gradle -D… -Dzhupi.stubLive=true`）：
    // gradle -D 落在 daemon JVM，不自动透传 fork 的 test worker——显式转发
    System.getProperty("zhupi.stubLive")?.let { systemProperty("zhupi.stubLive", it) }
    System.getProperty("zhupi.stubLiveMinutes")?.let { systemProperty("zhupi.stubLiveMinutes", it) }
}
