// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

plugins {
    id("com.android.library")
}

// 保留方案配置、许可证和小表。大词典仅作为独立测试包的离线夹具。
val optionalDictionaries = listOf(
    "rime-ja/jaroomaji.jmdict.dict.yaml",
    "rime-ja/jaroomaji.inflection.dict.yaml",
    "rime-ja/jaroomaji.kanjidic2.dict.yaml",
    "rime-yue/zheguang_jyutping.dict.yaml",
    "rime-yue/essay-cantonese.txt",
    "rime-yue/predict_yue.db",
)
// 桌面端专用五笔资产，不打进 Android APK 与 androidTest 夹具。
val desktopOnlyAssets = listOf(
    "rime-wubi/**",
)
val baseAssets = layout.buildDirectory.dir("generated/base-assets")
val testDictionaries = layout.buildDirectory.dir("generated/test-dictionaries")
val prepareBaseAssets = tasks.register<Sync>("prepareBaseAssets") {
    from("src/main/assets") { exclude(optionalDictionaries + desktopOnlyAssets) }
    into(baseAssets)
}
val prepareTestDictionaries = tasks.register<Sync>("prepareTestDictionaries") {
    from("src/main/assets") { include(optionalDictionaries) }
    into(testDictionaries)
}

android {
    namespace = "dev.yunluo.zheguang.rimengine"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += setOf("arm64-v8a", "x86_64")
        }

        externalNativeBuild {
            cmake {
                targets("zheguang_rime", "zheguang_core_jni")
                arguments += "-DANDROID_STL=c++_static"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    sourceSets {
        getByName("main").assets.setSrcDirs(listOf(baseAssets.get().asFile))
        getByName("main").assets.directories.add(
            project(":engine").layout.buildDirectory.dir("generated/mixed-assets").get().asFile.absolutePath,
        )
        // 评测回放的夹具直接读仓库里的 eval/fixtures，不再拷一份
        getByName("androidTest").assets.srcDirs(rootProject.file("eval/fixtures"), testDictionaries.get().asFile)
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":engine"))
    androidTestImplementation(project(":engine-handwriting"))
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

tasks.named("preBuild").configure {
    dependsOn(":engine:generateMixedTables", prepareBaseAssets)
}

tasks.matching { it.name == "preDebugAndroidTestBuild" }.configureEach {
    dependsOn(prepareTestDictionaries)
}
