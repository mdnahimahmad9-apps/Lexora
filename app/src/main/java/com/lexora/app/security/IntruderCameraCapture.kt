package com.lexora.app.security

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.lexora.app.data.LexoraPrefs
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object IntruderCameraCapture {

    private val isCapturing = AtomicBoolean(false)
    private val cryptoExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LexoraIntruderCrypto").apply { isDaemon = true }
    }

    private class HeadlessLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun start() {
            registry.currentState = Lifecycle.State.CREATED
            registry.currentState = Lifecycle.State.STARTED
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() {
            runCatching {
                registry.currentState = Lifecycle.State.DESTROYED
            }
        }
    }

    fun getIntruderDir(context: Context): File =
        File(context.applicationContext.filesDir, "intruders").apply { mkdirs() }

    fun getSavedPhotos(context: Context): List<File> {
        val dir = getIntruderDir(context)
        val files = dir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".enc") || it.name.endsWith(".jpg")) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        return files
    }

    fun loadDecryptedBitmap(context: Context, file: File, sampleSize: Int = 1): Bitmap? {
        if (!file.exists()) return null
        val appCtx = context.applicationContext
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize.coerceAtLeast(1)
        }

        if (file.name.endsWith(".jpg")) {
            val raw = runCatching { file.readBytes() }.getOrNull() ?: return null
            return try {
                // Auto-upgrade legacy unencrypted file to AES-256-GCM .enc
                val enc = LexoraHardwareCrypto.encryptBytes(appCtx, raw)
                if (enc != null) {
                    val encFile = File(file.parentFile, file.nameWithoutExtension + ".enc")
                    runCatching {
                        encFile.writeBytes(enc)
                        secureShred(file)
                    }
                }
                BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
            } finally {
                LexoraHardwareCrypto.zeroize(raw)
            }
        }

        val blob = runCatching { file.readBytes() }.getOrNull() ?: return null
        val plain = LexoraHardwareCrypto.decryptBytes(appCtx, blob) ?: return null
        return try {
            BitmapFactory.decodeByteArray(plain, 0, plain.size, opts)
        } finally {
            LexoraHardwareCrypto.zeroize(plain)
        }
    }

    fun secureDeletePhoto(file: File): Boolean = secureShred(file)

    fun clearSavedPhotos(context: Context) {
        runCatching {
            getIntruderDir(context).listFiles()?.forEach { secureShred(it) }
        }
    }

    fun captureSilentFrontPhoto(context: Context, reason: String) {
        val appCtx = context.applicationContext
        if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        if (!isCapturing.compareAndSet(false, true)) return

        val mainHandler = Handler(Looper.getMainLooper())
        val mainExecutor = ContextCompat.getMainExecutor(appCtx)

        mainHandler.post {
            val owner = HeadlessLifecycleOwner()
            var provider: ProcessCameraProvider? = null
            val cleaned = AtomicBoolean(false)

            val cleanup: () -> Unit = {
                if (cleaned.compareAndSet(false, true)) {
                    mainHandler.post {
                        runCatching { provider?.unbindAll() }
                        owner.destroy()
                        isCapturing.set(false)
                    }
                }
            }

            // Hard safety timeout so camera hardware is never held open
            mainHandler.postDelayed({ cleanup() }, 8500L)

            val future = ProcessCameraProvider.getInstance(appCtx)
            future.addListener({
                runCatching {
                    val camProvider = future.get()
                    provider = camProvider
                    owner.start()

                    val imageCapture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build()

                    val selector = if (camProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }

                    camProvider.unbindAll()
                    camProvider.bindToLifecycle(owner, selector, imageCapture)

                    val dir = getIntruderDir(appCtx)
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ENGLISH).format(Date())
                    val outFile = File(dir, "intruder_$stamp.enc")
                    val inMemoryBaos = ByteArrayOutputStream(256 * 1024)
                    val opts = ImageCapture.OutputFileOptions.Builder(inMemoryBaos).build()

                    mainHandler.postDelayed({
                        if (cleaned.get()) return@postDelayed
                        imageCapture.takePicture(
                            opts,
                            cryptoExecutor,
                            object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                    val plainBytes = inMemoryBaos.toByteArray()
                                    inMemoryBaos.reset()
                                    try {
                                        val encrypted = LexoraHardwareCrypto.encryptBytes(appCtx, plainBytes)
                                        if (encrypted != null) {
                                            outFile.writeBytes(encrypted)
                                            LexoraPrefs(appCtx).appendSecurityEvent(
                                                "INTRUDER_PHOTO",
                                                "Encrypted AES-256 (${outFile.name}) • $reason"
                                            )
                                            pruneOldPhotos(dir)
                                        }
                                    } finally {
                                        LexoraHardwareCrypto.zeroize(plainBytes)
                                        cleanup()
                                    }
                                }

                                override fun onError(exception: ImageCaptureException) {
                                    inMemoryBaos.reset()
                                    cleanup()
                                }
                            }
                        )
                    }, 450L)
                }.onFailure {
                    cleanup()
                }
            }, mainExecutor)
        }
    }

    private fun secureShred(file: File): Boolean = runCatching {
        if (file.exists() && file.isFile) {
            val len = file.length().coerceAtMost(8L * 1024L * 1024L).toInt()
            if (len > 0) {
                file.writeBytes(ByteArray(len))
            }
            file.delete()
        } else {
            false
        }
    }.getOrDefault(false)

    private fun pruneOldPhotos(dir: File) {
        runCatching {
            val files = dir.listFiles()
                ?.filter { it.isFile && (it.name.endsWith(".enc") || it.name.endsWith(".jpg")) }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            if (files.size > 20) {
                files.drop(20).forEach { secureShred(it) }
            }
        }
    }
}
