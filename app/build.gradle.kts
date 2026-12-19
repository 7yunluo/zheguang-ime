// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

plugins {
    id("com.android.application")
}

/**
 * 版本号与版本名统一写在根目录 version.properties。
 *
 * 构建版通道：`assembleRelease` 先把交付序号 +1 再构建，打完自动发到服务器，版本名带 `-dev.<序号>`；
 * 正式版通道：`publishStable` 同样 +1，但用文件里原来的版本名。`-PnoPublish` 两者都不做，只出一个本地包。
 */
val editionFile = rootProject.file("private/edition.properties")
val usePrivateEdition = !project.hasProperty("openSource") && editionFile.isFile
val editionProps = Properties().apply {
    if (usePrivateEdition) editionFile.inputStream().use { load(it) }
}
val publishScriptPath = if (usePrivateEdition) editionProps.getProperty("publishScript", "").trim() else ""
val canPublishPrivate = usePrivateEdition && publishScriptPath.isNotEmpty() && rootProject.file(publishScriptPath).isFile

val versionFile = rootProject.file("version.properties")
val versionProps = Properties().apply {
    if (versionFile.isFile) versionFile.inputStream().use { load(it) }
}
val requestedTasks = gradle.startParameter.taskNames.map { it.substringAfterLast(':') }
// --dry-run 只看任务图，不做 +1 也不上传
val dryRun = gradle.startParameter.isDryRun
// ARM64 单独输出，避免覆盖通用包或被通用版发布脚本误发。
val arm64Only = providers.gradleProperty("arm64Only").orNull.toBoolean()
if (arm64Only) layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("app-arm64"))
val noPublish = project.hasProperty("noPublish") || arm64Only
val wantsStable = requestedTasks.any { it == "publishStable" }
val wantsBuild = requestedTasks.any { it == "assembleRelease" }
if (wantsStable && wantsBuild && canPublishPrivate) {
    logger.warn("同时要了 assembleRelease 与 publishStable：这次只发正式版通道")
}
val publishingStable = canPublishPrivate && !dryRun && !noPublish && wantsStable
val publishingBuild = canPublishPrivate && !dryRun && !noPublish && !wantsStable && wantsBuild
val baseVersionName = versionProps.getProperty("versionName", "0.0.0")
val publishVersionCode = versionProps.getProperty("versionCode", "1").toInt() + if (publishingStable || publishingBuild) 1 else 0
val publishVersionName = if (publishingBuild) "$baseVersionName-dev.$publishVersionCode" else baseVersionName
if (publishingStable || publishingBuild) {
    // 只改交付序号那一行，其余内容原样保留；先写临时文件再原子替换，别让并行配置读到半截文件
    val lines = versionFile.readLines().toMutableList()
    val index = lines.indexOfFirst { it.trimStart().startsWith("versionCode=") }
    if (index >= 0) lines[index] = "versionCode=$publishVersionCode"
    else lines.add(0, "versionCode=$publishVersionCode")
    val temp = File(versionFile.parentFile, "version.properties.tmp")
    temp.writeText(lines.joinToString("\n") + "\n")
    Files.move(
        temp.toPath(),
        versionFile.toPath(),
        StandardCopyOption.REPLACE_EXISTING,
        StandardCopyOption.ATOMIC_MOVE,
    )
}

fun expandUserHome(raw: String): File {
    val trimmed = raw.trim()
    return if (trimmed.startsWith("~/")) {
        File(System.getProperty("user.home"), trimmed.removePrefix("~/"))
    } else {
        rootProject.file(trimmed)
    }
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) keystorePropsFile.inputStream().use { load(it) }
}
val envKeystorePath = System.getenv("ZG_KEYSTORE_PATH")?.trim().orEmpty()
val propKeystorePath = keystoreProps.getProperty("storeFile", "").trim()
val privateKeystorePath = if (usePrivateEdition) editionProps.getProperty("releaseKeystore", "").trim() else ""

var resolvedReleaseStoreFile: File? = null
var resolvedStorePassword: String? = null
var resolvedKeyAlias: String? = null
var resolvedKeyPassword: String? = null
when {
    envKeystorePath.isNotEmpty() -> {
        resolvedReleaseStoreFile = expandUserHome(envKeystorePath)
        resolvedStorePassword = System.getenv("ZG_KEYSTORE_PASSWORD")
        resolvedKeyAlias = System.getenv("ZG_KEY_ALIAS")
        resolvedKeyPassword = System.getenv("ZG_KEY_PASSWORD")
    }
    propKeystorePath.isNotEmpty() -> {
        resolvedReleaseStoreFile = expandUserHome(propKeystorePath)
        resolvedStorePassword = keystoreProps.getProperty("storePassword")
        resolvedKeyAlias = keystoreProps.getProperty("keyAlias")
        resolvedKeyPassword = keystoreProps.getProperty("keyPassword")
    }
    privateKeystorePath.isNotEmpty() -> {
        resolvedReleaseStoreFile = expandUserHome(privateKeystorePath)
        resolvedStorePassword = editionProps.getProperty("releaseStorePassword")
        resolvedKeyAlias = editionProps.getProperty("releaseKeyAlias")
        resolvedKeyPassword = editionProps.getProperty("releaseKeyPassword")
    }
}
val hasReleaseSigning = resolvedReleaseStoreFile?.isFile == true &&
    !resolvedStorePassword.isNullOrEmpty() &&
    !resolvedKeyAlias.isNullOrEmpty() &&
    !resolvedKeyPassword.isNullOrEmpty()

android {
    namespace = "dev.yunluo.zheguang.app"
    compileSdk = 37

    defaultConfig {
        applicationId = editionProps.getProperty("applicationId", "").trim().ifEmpty { "ime.yunluo7.zheguang" }
        if (arm64Only) ndk.abiFilters.add("arm64-v8a")
        minSdk = 26
        targetSdk = 37
        versionCode = publishVersionCode
        versionName = publishVersionName
        buildConfigField("boolean", "TRACE", "false")
    }

    if (hasReleaseSigning) {
        signingConfigs {
            create("releaseSigning") {
                storeFile = resolvedReleaseStoreFile
                storePassword = resolvedStorePassword
                keyAlias = resolvedKeyAlias
                keyPassword = resolvedKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "TRACE", "true")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("releaseSigning")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // .so 压进 APK，安装时解压到 /data：手写运行时的库有 28MB，不压的话安装包直接涨两倍
            useLegacyPackaging = true
            // 手写运行时只随包 arm64：x86_64 上加载失败即视为手写不可用，入口自己收起
            excludes += listOf(
                "lib/x86_64/libonnxruntime.so",
                "lib/x86_64/libonnxruntime4j_jni.so",
                "lib/armeabi-v7a/libonnxruntime.so",
                "lib/armeabi-v7a/libonnxruntime4j_jni.so",
                "lib/x86/libonnxruntime.so",
                "lib/x86/libonnxruntime4j_jni.so",
            )
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":ime-view"))
    implementation(project(":engine"))
    implementation(project(":engine-rime"))
    implementation(project(":engine-handwriting"))
    implementation(project(":engine-speech"))
    implementation(project(":engine-translate"))
    implementation(project(":settings"))
    implementation("androidx.window:window:1.5.1")
    // :settings 的引导页与设置页都继承 ComponentActivity，入口路由要能引用它们的类型
    implementation("androidx.activity:activity:1.12.4")
    implementation("androidx.core:core-ktx:1.17.0")
    // 内联填充气泡的样式包（UiVersions / InlineSuggestionUi），让密码管理器按我们的配色渲染
    implementation("androidx.autofill:autofill:1.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}

val releaseApkPath = layout.buildDirectory.file("outputs/apk/release/app-release.apk").get().asFile.absolutePath

if (canPublishPrivate) {
    val isWindowsHost = System.getProperty("os.name").lowercase().contains("win")
    val pythonCmd = if (isWindowsHost) "python" else "python3"
    val notesFile = (project.findProperty("notesFile") as String?)?.let { rootProject.file(it) }
    val notesArgs: List<String> = notesFile?.takeIf { it.isFile }?.let { listOf("--notes", it.readText(Charsets.UTF_8).trim()) }
        ?: run {
            if (notesFile != null && publishingStable) logger.warn("找不到更新说明文件 ${notesFile.path}，这次用最后一条提交标题")
            emptyList()
        }

    // 构建版：assembleRelease 打完顺带发一份。当成 finalizer 而不是 dependsOn，否则与 finalizedBy 成环
    if (publishingBuild) {
        val publishBuildChannel = tasks.register<Exec>("publishBuildChannel") {
            group = "publishing"
            description = "把这次构建发到构建版通道"
            workingDir = rootDir
            environment("PYTHONUTF8", "1")
            commandLine(
                listOf(
                    pythonCmd, publishScriptPath,
                    "--channel", "build",
                    "--apk", releaseApkPath,
                    "--version-name", publishVersionName,
                    "--version-code", publishVersionCode.toString(),
                    "--notes", "",
                ),
            )
        }
        tasks.matching { it.name == "assembleRelease" }.configureEach { finalizedBy(publishBuildChannel) }
    } else if (!dryRun && !noPublish && !publishingStable) {
        // 任务缩写（aR）或 `assemble` / `build` 也会跑到 assembleRelease，但那时不算发布
        tasks.matching { it.name == "assembleRelease" }.configureEach {
            doFirst {
                logger.warn("这次 assembleRelease 没有 +1、也没有发到构建版通道；要发请跑 ./gradlew :app:assembleRelease")
            }
        }
    }

    // 正式版：./gradlew publishStable
    tasks.register<Exec>("publishStable") {
        group = "publishing"
        description = "把这次构建发到正式版通道"
        dependsOn("assembleRelease")
        workingDir = rootDir
        environment("PYTHONUTF8", "1")
        commandLine(
            listOf(
                pythonCmd, publishScriptPath,
                "--channel", "stable",
                "--apk", releaseApkPath,
                "--version-name", publishVersionName,
                "--version-code", publishVersionCode.toString(),
            ) + notesArgs,
        )
    }
}
