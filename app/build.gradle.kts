import java.text.SimpleDateFormat
import java.util.Date

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

fun gitOutput(vararg args: String): String? = try {
    providers.exec {
        commandLine(listOf("git") + args)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().ifEmpty { null }
} catch (e: Exception) {
    null
}

val gitHash = gitOutput("rev-parse", "--short", "HEAD") ?: "nogit"
val gitDirty = gitOutput("status", "--porcelain")?.isNotEmpty() ?: false
val buildIdentifier = gitHash + (if (gitDirty) "+" else "")
val buildTimestamp: String = SimpleDateFormat("MM-dd HH:mm").format(Date())

android {
    namespace = "fgobot.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "fgobot.app"
        minSdk = 30
        targetSdk = 36
        versionCode = 10
        versionName = "0.3.5"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "BUILD_ID", "\"$buildIdentifier\"")
        buildConfigField("String", "BUILD_TIME", "\"$buildTimestamp\"")

        resValue("string", "fgobot_build_id", buildIdentifier)

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // AGP 8 起 buildConfig 生成默认关闭，需要显式打开才能用 BuildConfig.BUILD_ID。
    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    // android.util.Log 等未打桩的 Android API 在纯 JVM 单测里默认直接抛
    // "Method ... not mocked"，这是 BattleLoop.runLoop 至今没有任何集成测试的
    // 真正技术原因（Task 7 审查 round 2 授权尝试）。开了这个开关之后它们改为
    // 返回默认值（0/false/null）而不是抛异常——只影响 app 模块的单测运行期，
    // 不影响 core-* 模块（它们本来就不该碰 Android API）。
    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    sourceSets {
        getByName("main").java.srcDirs("src/main/kotlin")
        // Android 用 AssetManager 加载视觉模板，与 JVM 读取同一套源文件。
        getByName("main").assets.srcDir(rootProject.file("core-vision/src/main/resources"))
        getByName("test").java.srcDirs("src/test/kotlin")
    }
    // core-vision.jar 还带有 JVM 用的同名资源，APK 只保留 assets 下的一份。
    packaging.resources.excludes += "fgobot/templates/**"
    packaging.resources.excludes += "fgobot/battle.json"
}

dependencies {
    implementation(project(":core-vision"))
    implementation(project(":core-input"))
    implementation(project(":core-script"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.mlkit.text.recognition.chinese)
    // RapidOCR 识别模型（assets/ocr/ch_PP-OCRv3_rec_infer.onnx）的推理运行时。
    implementation(libs.onnxruntime.android)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
