package com.lexora.app

import com.lexora.app.voice.zonos.ZonosModelSpec
import com.lexora.app.voice.zonos.ZonosModelStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ZonosModelStorageUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun requiredModelsMatchVerifiedZonos3MiniManifest() {
        val names = ZonosModelSpec.REQUIRED_FILES.map { it.fileName }
        assertEquals(
            listOf("backbone-ptq.gguf", "zac-keep2.gguf", "spk-encoder.gguf"),
            names
        )
        assertTrue(
            ZonosModelSpec.REQUIRED_FILES.all {
                it.downloadUrl.startsWith("https://huggingface.co/Zyphra/ZONOS3-Mini/resolve/main/gguf/")
            }
        )
        assertEquals(44_100, ZonosModelSpec.SAMPLE_RATE_HZ)
        assertEquals(15, ZonosModelSpec.CODEC_FRAME_RATE_HZ)
        assertEquals(2_940, ZonosModelSpec.HOP_SAMPLES)
        assertEquals(10, ZonosModelSpec.CODEBOOK_COUNT)
        assertEquals(4_096, ZonosModelSpec.CODEBOOK_SIZE)
        assertEquals(192, ZonosModelSpec.SPEAKER_EMBEDDING_DIM)
    }

    @Test
    fun parseContentRangeHandlesValidAndInvalidHeaders() {
        assertEquals(123456L, ZonosModelStorage.parseContentRangeTotal("bytes 100-123455/123456"))
        assertEquals(-1L, ZonosModelStorage.parseContentRangeTotal("bytes 0-100/*"))
        assertEquals(-1L, ZonosModelStorage.parseContentRangeTotal("bytes */*"))
        assertEquals(500L, ZonosModelStorage.parseContentRangeTotal("bytes */500"))
        assertEquals(-1L, ZonosModelStorage.parseContentRangeTotal(null))
        assertEquals(-1L, ZonosModelStorage.parseContentRangeTotal(""))
    }

    @Test
    fun ggufMagicVerificationAcceptsValidAndRejectsCorruptFiles() {
        val valid = File(tempFolder.root, "valid.gguf")
        valid.writeBytes(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte(), 3, 0, 0, 0))
        assertTrue(ZonosModelStorage.hasGgufMagic(valid))
        assertTrue(ZonosModelStorage.isFileVerified(valid, minValidBytes = 4L, expectedBytes = 8L))
        assertFalse(ZonosModelStorage.isFileVerified(valid, minValidBytes = 4L, expectedBytes = 100L))
        assertFalse(ZonosModelStorage.isFileVerified(valid, minValidBytes = 64L, expectedBytes = 8L))

        val htmlError = File(tempFolder.root, "error.gguf")
        htmlError.writeText("<!DOCTYPE html><html>404</html>")
        assertFalse(ZonosModelStorage.hasGgufMagic(htmlError))
        assertFalse(ZonosModelStorage.isFileVerified(htmlError, minValidBytes = 4L))
    }

    @Test
    fun formatBytesProducesReadableLabels() {
        assertEquals("—", ZonosModelStorage.formatBytes(-1L))
        assertEquals("512 B", ZonosModelStorage.formatBytes(512L))
        assertEquals("45 MB", ZonosModelStorage.formatBytes(45L * 1024L * 1024L))
        assertTrue(ZonosModelStorage.formatBytes(ZonosModelSpec.TOTAL_APPROX_BYTES).endsWith("GB"))
    }
}
