// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":core"))
    testImplementation(kotlin("test"))
    // 单测里用 runBlocking 跑挂起的分段函数
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}

val hostOsName = System.getProperty("os.name").lowercase()
val hostJniLibName = when {
    hostOsName.contains("win") -> "zheguang_core_jni.dll"
    hostOsName.contains("mac") -> "libzheguang_core_jni.dylib"
    else -> "libzheguang_core_jni.so"
}
val hostCoreJniLib = project(":core").layout.buildDirectory.file("host-core-jni/$hostJniLibName")

tasks.test {
    dependsOn(":core:buildHostCoreJni")
    useJUnitPlatform()
    doFirst {
        systemProperty("zheguang.core.jni.path", hostCoreJniLib.get().asFile.absolutePath)
    }
}

// 在构建机运行现有编码器，省去首次弹键盘时解析、补全和排序数万条英文词。
val rimeAssets = rootProject.file("engine-rime/src/main/assets/rime")
val mixedTables = layout.buildDirectory.dir("generated/mixed-assets/mixed-tables")
tasks.register<JavaExec>("generateMixedTables") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("dev.yunluo.zheguang.engine.MixedTables")
    inputs.files(rimeAssets.resolve("mixed/en.txt"), rimeAssets.resolve("mixed/cn_en.txt"))
    outputs.dir(mixedTables)
    args(rimeAssets.absolutePath, mixedTables.get().asFile.absolutePath)
}
