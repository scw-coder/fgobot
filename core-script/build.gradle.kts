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
    // 注意：不依赖 :core-input。本模块只回答「该点哪里」，不发点击，
    // 这样它能和 :core-vision 一样整体离线单测（spec §3）。
    //
    // 对 :core-vision 用 api 而非 implementation：本模块后续任务会在公开 API 里
    // 暴露 core-vision 的类型（Expect.LeaveScene(Scene)、Cursor.snapshot、
    // Engine.decide(scene: Scene, ...)），implementation 会让下游模块拿不到
    // 这些类型的编译期可见性。
    api(project(":core-vision"))
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

tasks.test {
    testLogging {
        events("passed", "failed", "skipped")
    }
}
