// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("com.android.library")
}

android {
    namespace = "dev.yunluo.zheguang.handwriting"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    buildFeatures {
        // 手写推理跑在 :inference 进程，主进程只通过接口调用它
        aidl = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":engine"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // 离线手写推理运行时（CPU EP，动态形状模型的 NNAPI 后端会崩，默认不用）
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.28.0")
}
