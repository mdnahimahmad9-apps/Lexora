import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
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
                    setRequestProperty("User-Agent", "Lexora-Builder/1.0")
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
            activeConn.inputStream.use { input -> tmp.outputStream().use { out -> input.copyTo(out) } }
            activeConn.disconnect()
            if (tmp.length() < minBytes) throw GradleException("Downloaded file too small for $urlStr")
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

val hasReleaseSigning = file("lexora-release.jks").exists() &&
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
        applicationId = "com.lexora.app"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20", "-O3", "-fno-math-errno")
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    androidResources {
        localeFilters += listOf("en", "bn", "ar")
        noCompress += listOf("traineddata", "db", "bin", "idx", "onnx", "zst")
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("lexoraRelease") {
                storeFile = file("lexora-release.jks")
                storePassword = System.getenv("KEYSTORE_PASS")
                keyAlias = System.getenv("KEY_ALIAS") ?: "lexora"
                keyPassword = System.getenv("KEY_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("lexoraRelease")
            } else {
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

// Bundles the offline OCR language data next to the APK so calendar scans work with no internet.
val prepareOcrAssets by tasks.registering {
    val tessDir = file("src/main/assets/tessdata")
    val marker = File(tessDir, ".ready")
    outputs.file(marker)
    doLast {
        tessDir.mkdirs()
        downloadFileSafe(
            "https://github.com/tesseract-ocr/tessdata_fast/raw/main/eng.traineddata",
            File(tessDir, "eng.traineddata"),
            minBytes = 1_000_000L
        )
        downloadFileSafe(
            "https://github.com/tesseract-ocr/tessdata_fast/raw/main/ben.traineddata",
            File(tessDir, "ben.traineddata"),
            minBytes = 500_000L
        )
        downloadFileSafe(
            "https://github.com/tesseract-ocr/tessdata_fast/raw/main/ara.traineddata",
            File(tessDir, "ara.traineddata"),
            minBytes = 1_000_000L
        )
        marker.writeText("lexora-ocr-v1")
    }
}

tasks.named("preBuild") {
    dependsOn(prepareOcrAssets)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.core:core:1.19.1")

    // Unicode normalization, BiDi isolation and the Bangla / Hijri calendar tables.
    implementation("com.ibm.icu:icu4j:77.1")

    // 100% offline document parsing: MuPDF renders calendar PDF pages and extracts book text.
    implementation("net.timelegend.mupdf:fitz:1.27.1.13")
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")

    // OpenCV: deskew, HSV red-ink mask and grid cell detection for calendar pages.
    implementation("org.opencv:opencv:4.14.0")

    // ObjectBox vector database with HNSW index for book chunk embeddings.
    implementation("io.objectbox:objectbox-android:5.4.2")
    annotationProcessor("io.objectbox:objectbox-processor:5.4.2")

    // Sherpa-ONNX: Silero VAD + streaming ASR (Bangla / Arabic / English), 100% offline.
    implementation(files("libs/sherpa-onnx-1.13.8.aar"))

    // LiteRT-LM: optional Tier-2 LLM for natural query planning / intent splitting
    // and complex multimodal calendar reading. Disabled by default; never generates facts.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}
