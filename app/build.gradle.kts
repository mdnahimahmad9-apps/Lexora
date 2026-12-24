import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

fun sha256Hex(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(16 * 1024)
        while (true) {
            val r = input.read(buf)
            if (r <= 0) break
            md.update(buf, 0, r)
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

fun downloadFileSafe(urlStr: String, target: File, minBytes: Long = 1024L) {
    if (target.exists() && target.length() >= minBytes) return
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, "${target.name}.tmp")
    var lastErr: Throwable? = null

    for (attempt in 1..3) {
        try {
            var currentUrl = urlStr
            var conn: HttpURLConnection? = null
            for (hop in 0..6) {
                val c = (URI(currentUrl).toURL().openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 30_000
                    readTimeout = 150_000
                    setRequestProperty("User-Agent", "Lexora-Singularity-Builder/11.0")
                }
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrBlank()) throw GradleException("Redirect without Location from $currentUrl")
                    currentUrl = URI(currentUrl).resolve(loc).toString()
                    continue
                }
                if (code !in 200..299) {
                    c.disconnect()
                    throw GradleException("HTTP $code downloading $currentUrl")
                }
                conn = c
                break
            }
            val activeConn = conn ?: throw GradleException("Too many redirects for $urlStr")
            activeConn.inputStream.use { input ->
                tmp.outputStream().use { out -> input.copyTo(out) }
            }
            activeConn.disconnect()
            if (tmp.length() < minBytes) {
                throw GradleException("Downloaded file too small (${tmp.length()} bytes) for $urlStr")
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            return
        } catch (t: Throwable) {
            lastErr = t
            tmp.delete()
            if (attempt < 3) Thread.sleep(1500L)
        }
    }
    throw GradleException("Failed to download $urlStr", lastErr)
}

fun extractTarBz2(archive: File, destDir: File) {
    if (destDir.exists()) destDir.deleteRecursively()
    destDir.mkdirs()
    val proc = ProcessBuilder("tar", "-xjf", archive.absolutePath, "-C", destDir.absolutePath)
        .redirectErrorStream(true)
        .start()
    val output = proc.inputStream.bufferedReader().readText()
    val exit = proc.waitFor()
    if (exit != 0) throw GradleException("tar failed ($exit) on ${archive.name}: $output")
}

val sherpaAarFile = file("libs/sherpa-onnx-1.13.8.aar")
val hasReleaseSigning = file("nahim-release.jks").exists() &&
    !System.getenv("KEYSTORE_PASS").isNullOrBlank() &&
    !System.getenv("KEY_PASS").isNullOrBlank()

android {
    namespace = "com.lexora.app"
    ndkVersion = "30.0.16248370"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.lexora.os"
        minSdk = 30
        targetSdk = 37
        versionCode = 11
        versionName = "1.5.0-PRISM"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20", "-O3", "-fno-math-errno")
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = false
        }
    }

    @Suppress("UnstableApiUsage")
    androidResources {
        localeFilters += listOf("en", "bn")
        noCompress += listOf("onnx", "ort", "traineddata", "fst", "far", "bin", "model", "tflite", "txt")
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("nahimRelease") {
                storeFile = file("nahim-release.jks")
                storePassword = System.getenv("KEYSTORE_PASS")
                keyAlias = System.getenv("KEY_ALIAS") ?: "lexora_nahim"
                keyPassword = System.getenv("KEY_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("nahimRelease")
            } else {
                // No release keystore set: sign with the debug key so the APK still installs on a phone.
                signingConfig = signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        prefab = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }

    lint {
        // Do not stop the APK build on lint warnings/errors.
        abortOnError = false
        checkReleaseBuilds = false
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            pickFirsts += "**/libc++_shared.so"
        }
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*"
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

ksp {
    arg("room.generateKotlin", "true")
}

val prepareOfflineAiModels by tasks.registering {
    val assetsRoot = file("src/main/assets")
    val marker = file("src/main/assets/.lexora_models_v12.marker")
    val tmpRoot = layout.buildDirectory.dir("tmp/offline_ai_models").get().asFile

    outputs.file(marker)

    doLast {
        downloadFileSafe(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.8/sherpa-onnx-1.13.8.aar",
            sherpaAarFile,
            minBytes = 5_000_000L
        )

        // Arabic neural TTS (Piper VITS, Jordanian Arabic). Its own guarded
        // block, so adding it never re-downloads the other assets.
        val arOut = File(assetsRoot, "tts_ar")
        if (!File(arOut, "model.onnx").exists() || !File(arOut, "tokens.txt").exists()) {
            val arArc = File(tmpRoot, "vits-piper-ar_JO-kareem-low.tar.bz2")
            val arExt = File(tmpRoot, "ext_tts_ar")
            downloadFileSafe(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-ar_JO-kareem-low.tar.bz2",
                arArc,
                minBytes = 5_000_000L
            )
            extractTarBz2(arArc, arExt)
            arOut.deleteRecursively()
            arOut.mkdirs()
            arExt.walkTopDown().first { it.isFile && it.name.endsWith(".onnx") }
                .copyTo(File(arOut, "model.onnx"), overwrite = true)
            arExt.walkTopDown().first { it.isFile && it.name == "tokens.txt" }
                .copyTo(File(arOut, "tokens.txt"), overwrite = true)
            arExt.walkTopDown().firstOrNull { it.isDirectory && it.name == "espeak-ng-data" }
                ?.copyRecursively(File(arOut, "espeak-ng-data"), overwrite = true)
            arArc.delete()
            arExt.deleteRecursively()
        }

        if (marker.exists() &&
            sherpaAarFile.exists() &&
            File(assetsRoot, "tessdata/ben.traineddata").exists() &&
            File(assetsRoot, "tts_bn/model.onnx").exists() &&
            File(assetsRoot, "tts_en/model.onnx").exists() &&
            File(assetsRoot, "kws/encoder.onnx").exists() &&
            File(assetsRoot, "asr_bn/encoder.onnx").exists() &&
            File(assetsRoot, "vad/silero_vad.onnx").exists() &&
            File(assetsRoot, "speaker/speaker_embed.onnx").exists()
        ) {
            return@doLast
        }

        val tessDir = File(assetsRoot, "tessdata").apply { mkdirs() }
        downloadFileSafe("https://github.com/tesseract-ocr/tessdata_best/raw/main/ben.traineddata", File(tessDir, "ben.traineddata"))
        downloadFileSafe("https://github.com/tesseract-ocr/tessdata_best/raw/main/ara.traineddata", File(tessDir, "ara.traineddata"))
        downloadFileSafe("https://github.com/tesseract-ocr/tessdata_fast/raw/main/eng.traineddata", File(tessDir, "eng.traineddata"))

        val vadDir = File(assetsRoot, "vad").apply { mkdirs() }
        downloadFileSafe("https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx", File(vadDir, "silero_vad.onnx"))

        val spkDir = File(assetsRoot, "speaker").apply { mkdirs() }
        downloadFileSafe(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx",
            File(spkDir, "speaker_embed.onnx"),
            minBytes = 10_000_000L
        )

        val bnTtsArc = File(tmpRoot, "vits-mimic3-bn-multi_low.tar.bz2")
        val bnTtsExt = File(tmpRoot, "ext_tts_bn")
        downloadFileSafe("https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-mimic3-bn-multi_low.tar.bz2", bnTtsArc)
        extractTarBz2(bnTtsArc, bnTtsExt)
        val bnOut = File(assetsRoot, "tts_bn").apply { deleteRecursively(); mkdirs() }
        bnTtsExt.walkTopDown().first { it.isFile && it.name.endsWith(".onnx") }.copyTo(File(bnOut, "model.onnx"), overwrite = true)
        bnTtsExt.walkTopDown().first { it.isFile && it.name == "tokens.txt" }.copyTo(File(bnOut, "tokens.txt"), overwrite = true)
        bnTtsExt.walkTopDown().firstOrNull { it.isFile && it.name == "lexicon.txt" }?.copyTo(File(bnOut, "lexicon.txt"), overwrite = true)
        bnTtsExt.walkTopDown().firstOrNull { it.isDirectory && it.name == "espeak-ng-data" }?.copyRecursively(File(bnOut, "espeak-ng-data"), overwrite = true)

        val enTtsArc = File(tmpRoot, "vits-piper-en_US-amy-low.tar.bz2")
        val enTtsExt = File(tmpRoot, "ext_tts_en")
        downloadFileSafe("https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-amy-low.tar.bz2", enTtsArc)
        extractTarBz2(enTtsArc, enTtsExt)
        val enOut = File(assetsRoot, "tts_en").apply { deleteRecursively(); mkdirs() }
        enTtsExt.walkTopDown().first { it.isFile && it.name.endsWith(".onnx") }.copyTo(File(enOut, "model.onnx"), overwrite = true)
        enTtsExt.walkTopDown().first { it.isFile && it.name == "tokens.txt" }.copyTo(File(enOut, "tokens.txt"), overwrite = true)
        enTtsExt.walkTopDown().firstOrNull { it.isDirectory && it.name == "espeak-ng-data" }?.copyRecursively(File(enOut, "espeak-ng-data"), overwrite = true)

        val kwsArc = File(tmpRoot, "kws_en.tar.bz2")
        val kwsExt = File(tmpRoot, "ext_kws")
        downloadFileSafe("https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2", kwsArc)
        extractTarBz2(kwsArc, kwsExt)
        val kwsOut = File(assetsRoot, "kws").apply { deleteRecursively(); mkdirs() }
        val kwsFiles = kwsExt.walkTopDown().filter { it.isFile }.toList()
        val kwsEnc = kwsFiles.firstOrNull { it.name.contains("encoder") && it.name.contains("chunk-16") && it.name.endsWith(".int8.onnx") }
            ?: kwsFiles.first { it.name.contains("encoder") && it.endsWith(".onnx") }
        val kwsDec = kwsFiles.firstOrNull { it.name.contains("decoder") && it.name.contains("chunk-16") && it.name.endsWith(".int8.onnx") }
            ?: kwsFiles.firstOrNull { it.name.contains("decoder") && it.name.contains("chunk-16") && it.name.endsWith(".onnx") }
            ?: kwsFiles.first { it.name.contains("decoder") && it.endsWith(".onnx") }
        val kwsJoi = kwsFiles.firstOrNull { it.name.contains("joiner") && it.name.contains("chunk-16") && it.name.endsWith(".int8.onnx") }
            ?: kwsFiles.first { it.name.contains("joiner") && it.endsWith(".onnx") }
        kwsEnc.copyTo(File(kwsOut, "encoder.onnx"), overwrite = true)
        kwsDec.copyTo(File(kwsOut, "decoder.onnx"), overwrite = true)
        kwsJoi.copyTo(File(kwsOut, "joiner.onnx"), overwrite = true)
        kwsFiles.first { it.name == "tokens.txt" }.copyTo(File(kwsOut, "tokens.txt"), overwrite = true)
        kwsFiles.firstOrNull { it.name == "bpe.model" }?.copyTo(File(kwsOut, "bpe.model"), overwrite = true)

        val bnAsrArc = File(tmpRoot, "asr_bn.tar.bz2")
        val bnAsrExt = File(tmpRoot, "ext_asr_bn")
        downloadFileSafe("https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-bn-vosk-2026-02-09.tar.bz2", bnAsrArc)
        extractTarBz2(bnAsrArc, bnAsrExt)
        val asrOut = File(assetsRoot, "asr_bn").apply { deleteRecursively(); mkdirs() }
        val asrFiles = bnAsrExt.walkTopDown().filter { it.isFile && !it.absolutePath.contains("test_wavs") }.toList()
        asrFiles.first { it.name == "encoder.onnx" }.copyTo(File(asrOut, "encoder.onnx"), overwrite = true)
        asrFiles.first { it.name == "decoder.onnx" }.copyTo(File(asrOut, "decoder.onnx"), overwrite = true)
        asrFiles.first { it.name == "joiner.onnx" }.copyTo(File(asrOut, "joiner.onnx"), overwrite = true)
        asrFiles.first { it.name == "tokens.txt" }.copyTo(File(asrOut, "tokens.txt"), overwrite = true)
        asrFiles.firstOrNull { it.name == "bpe.model" }?.copyTo(File(asrOut, "bpe.model"), overwrite = true)

        tmpRoot.deleteRecursively()
        marker.writeText(
            buildString {
                appendLine("LEXORA_SINGULARITY_MODELS_V11")
                appendLine("speaker=${sha256Hex(File(spkDir, "speaker_embed.onnx"))}")
                appendLine("vad=${sha256Hex(File(vadDir, "silero_vad.onnx"))}")
            }
        )
    }
}

fun extractTarGz(archive: File, destDir: File) {
    if (destDir.exists()) destDir.deleteRecursively()
    destDir.mkdirs()
    val proc = ProcessBuilder(
        "tar", "-xzf", archive.absolutePath, "-C", destDir.absolutePath, "--strip-components=1"
    )
        .redirectErrorStream(true)
        .start()
    val output = proc.inputStream.bufferedReader().readText()
    val exit = proc.waitFor()
    if (exit != 0) throw GradleException("tar failed ($exit) on ${archive.name}: $output")
}

val zonosMiniCommit = "afa8e4b23138a195817116ac0ae2dc572f5e0131"
val ggmlCommit = "a05c9922613c6a2230dbb1d0de679519ecafb4f0"

val prepareZonosSources by tasks.registering {
    val vendorRoot = file(".zonos-vendor")
    val zonosDir = File(vendorRoot, "zonos3-mini")
    val ggmlDir = File(vendorRoot, "ggml")
    val marker = File(vendorRoot, ".zonos_sources.marker")
    val expectedMarker = "zonos3=$zonosMiniCommit\nggml=$ggmlCommit\n"
    val tmpRoot = layout.buildDirectory.dir("tmp/zonos_sources").get().asFile

    outputs.file(marker)
    onlyIf {
        !(marker.exists() &&
            marker.readText() == expectedMarker &&
            File(zonosDir, "servers/ggml/src/zonos3.cpp").exists() &&
            File(zonosDir, "model/src/zonos3/registries/generation.json").exists() &&
            File(ggmlDir, "CMakeLists.txt").exists())
    }

    doLast {
        vendorRoot.mkdirs()
        tmpRoot.mkdirs()

        val zonosReady = File(zonosDir, "servers/ggml/src/zonos3.cpp").exists() &&
            File(zonosDir, "model/src/zonos3/registries/generation.json").exists() &&
            marker.exists() && marker.readText().contains("zonos3=$zonosMiniCommit")
        if (!zonosReady) {
            val zonosTar = File(tmpRoot, "zonos3-mini-$zonosMiniCommit.tar.gz")
            downloadFileSafe(
                "https://github.com/Zyphra/ZONOS3-Mini/archive/$zonosMiniCommit.tar.gz",
                zonosTar,
                minBytes = 100_000L
            )
            extractTarGz(zonosTar, zonosDir)
            zonosTar.delete()
        }

        val ggmlReady = File(ggmlDir, "CMakeLists.txt").exists() &&
            marker.exists() && marker.readText().contains("ggml=$ggmlCommit")
        if (!ggmlReady) {
            val ggmlTar = File(tmpRoot, "ggml-$ggmlCommit.tar.gz")
            downloadFileSafe(
                "https://github.com/ggml-org/ggml/archive/$ggmlCommit.tar.gz",
                ggmlTar,
                minBytes = 100_000L
            )
            extractTarGz(ggmlTar, ggmlDir)
            ggmlTar.delete()
        }

        tmpRoot.deleteRecursively()
        marker.writeText(expectedMarker)
    }
}

tasks.named("preBuild") {
    dependsOn(prepareOfflineAiModels)
    dependsOn(prepareZonosSources)
}

tasks.configureEach {
    if (name.startsWith("configureCMake") || name.startsWith("buildCMake")) {
        dependsOn(prepareZonosSources)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.material3.adaptive:adaptive:1.3.0")
    implementation("androidx.compose.material3.adaptive:adaptive-layout:1.3.0")
    implementation("androidx.compose.material3.adaptive:adaptive-navigation:1.3.0")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.core:core:1.19.1")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.biometric:biometric:1.4.0")
    implementation("androidx.biometric:biometric-compose:1.4.0")
    implementation("androidx.work:work-runtime:2.12.0")
    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("androidx.graphics:graphics-shapes:1.1.0")

    implementation("com.google.crypto.tink:tink-android:1.24.0")
    implementation("androidx.navigation3:navigation3-runtime:1.2.2")
    implementation("androidx.navigation3:navigation3-ui:1.2.2")

    implementation("com.google.mlkit:genai-prompt:1.0.0")
    implementation("com.google.ai.edge.litert:litert:2.3.0")

    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation(files("libs/sherpa-onnx-1.13.8.aar"))

    implementation("androidx.appfunctions:appfunctions:1.0.0")
    ksp("androidx.appfunctions:appfunctions-compiler:1.0.0")
    implementation("com.google.oboe:oboe:1.11.2")

    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("net.zetetic:sqlcipher-android:4.21.0")
    implementation("androidx.sqlite:sqlite:2.7.1")
    implementation("androidx.sqlite:sqlite-ktx:2.7.1")

    implementation("androidx.camera:camera-core:1.6.1")
    implementation("androidx.camera:camera-camera2:1.6.1")
    implementation("androidx.camera:camera-lifecycle:1.6.1")

    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.glance:glance-appwidget:1.2.0")
    implementation("androidx.glance:glance-material3:1.2.0")

    // Lexora (master prompt) additions:
    implementation("com.ibm.icu:icu4j:77.1")
    implementation("net.timelegend.mupdf:fitz:1.27.1.13")
    implementation("org.opencv:opencv:4.14.0")
    implementation("io.objectbox:objectbox-android:5.4.2")
    annotationProcessor("io.objectbox:objectbox-processor:5.4.2")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")
    implementation(files("libs/sherpa-onnx-1.13.8.aar"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:core:1.7.0")
}
