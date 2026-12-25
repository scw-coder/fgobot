import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    // 只给单测用：拿真模型跑 TextRecognizer 与 Python 版逐字对拍；主代码只认 RecModel 接口，不依赖它。
    testImplementation(libs.onnxruntime)
}

tasks.test {
    testLogging {
        events("passed", "failed", "skipped")
    }
}
