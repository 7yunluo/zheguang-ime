import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

plugins {
    id("com.android.library")
}

val speechAar = layout.buildDirectory.file("speech-runtime/sherpa-onnx-1.13.8.aar")
val speechAssets = layout.buildDirectory.dir("generated/speech-assets")

val prepareSpeechRuntime = tasks.register("prepareSpeechRuntime") {
    outputs.file(speechAar)
    outputs.dir(speechAssets)
    doLast {
        fun fetch(url: String, file: File, sha256: String) {
            fun digest(): String = MessageDigest.getInstance("SHA-256")
                .digest(file.readBytes())
                .joinToString("") { "%02x".format(it) }
            if (file.isFile && digest() == sha256) return
            file.parentFile.mkdirs()
            val conn = URI(url).toURL().openConnection().apply {
                connectTimeout = 30_000
                readTimeout = 300_000
            }
            conn.getInputStream().use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            check(digest() == sha256) { "Checksum mismatch for ${file.name}" }
        }

        val original = layout.buildDirectory.file("speech-runtime/original.aar").get().asFile
        fetch(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.8/sherpa-onnx-static-link-onnxruntime-1.13.8.aar",
            original,
            "b22c3fc1b6a45666d28892bb2f7694beeb77a8362d7ebd77c1a5431ec9435471",
        )
        val outAar = speechAar.get().asFile
        outAar.parentFile.mkdirs()
        ZipInputStream(original.inputStream()).use { input ->
            ZipOutputStream(outAar.outputStream()).use { output ->
                var entry = input.nextEntry
                while (entry != null) {
                    // 避免与 :engine-handwriting 的 onnxruntime-android 冲突
                    if (entry.name != "jni/x86/libonnxruntime.so") {
                        output.putNextEntry(ZipEntry(entry.name).apply { time = 0 })
                        input.copyTo(output)
                        output.closeEntry()
                    }
                    entry = input.nextEntry
                }
            }
        }

        fetch(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
            File(speechAssets.get().asFile, "speech/silero_vad.onnx"),
            "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6",
        )
        fetch(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models/gtcrn_simple.onnx",
            File(speechAssets.get().asFile, "speech/gtcrn_simple.onnx"),
            "e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534",
        )
    }
}

android {
    namespace = "dev.yunluo.zheguang.speech"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    buildFeatures {
        aidl = true
    }

    sourceSets {
        named("main") {
            assets.directories.add(speechAssets.get().asFile.absolutePath)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(files(speechAar).builtBy(prepareSpeechRuntime))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.apache.commons:commons-compress:1.27.1")
}

tasks.named("preBuild").configure {
    dependsOn(prepareSpeechRuntime)
}
