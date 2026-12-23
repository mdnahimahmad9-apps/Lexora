package com.lexora.app.voice.zonos

/**
 * Verified upstream Zyphra ZONOS3-Mini GGUF model manifest (Apache 2.0).
 *
 * Source repository: https://huggingface.co/Zyphra/ZONOS3-Mini/tree/main/gguf
 * Runtime reference: https://github.com/Zyphra/ZONOS3-Mini (servers/ggml)
 *
 * Weights are NEVER bundled inside the APK. They are downloaded on demand to
 * `context.filesDir/zonos_models/` and verified for size + GGUF magic header.
 */
data class ZonosModelFileSpec(
    val id: String,
    val fileName: String,
    val remotePath: String,
    val approxSizeBytes: Long,
    val minValidBytes: Long,
    val roleEn: String,
    val roleBn: String
) {
    val downloadUrl: String
        get() = "${ZonosModelSpec.HF_BASE_URL}$remotePath"
}

object ZonosModelSpec {
    const val MODEL_DIR_NAME = "zonos_models"
    const val HF_REPO_ID = "Zyphra/ZONOS3-Mini"
    const val HF_BASE_URL = "https://huggingface.co/Zyphra/ZONOS3-Mini/resolve/main/"
    const val HF_LICENSE = "Apache 2.0"

    // Verified ZONOS3-Mini audio format constants (used in Phase 3/4).
    const val SAMPLE_RATE_HZ = 44_100
    const val CODEC_FRAME_RATE_HZ = 15
    const val HOP_SAMPLES = 2_940
    const val CODEBOOK_COUNT = 10
    const val CODEBOOK_SIZE = 4_096
    const val SPEAKER_EMBEDDING_DIM = 192

    // Storage safety margin required beyond remaining model bytes.
    const val FREE_SPACE_MARGIN_BYTES = 256L * 1024L * 1024L

    // GGUF binary header magic ("GGUF").
    val GGUF_MAGIC = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte())

    val REQUIRED_FILES: List<ZonosModelFileSpec> = listOf(
        ZonosModelFileSpec(
            id = "backbone",
            fileName = "backbone-ptq.gguf",
            remotePath = "gguf/backbone-ptq.gguf",
            approxSizeBytes = 663L * 1024L * 1024L,
            minValidBytes = 500L * 1024L * 1024L,
            roleEn = "886M latent MoE backbone (100M active, Q4_0/Q8_0)",
            roleBn = "৮৮৬M ল্যাটেন্ট MoE ব্যাকবোন (১০০M সক্রিয়, Q4_0/Q8_0)"
        ),
        ZonosModelFileSpec(
            id = "decoder",
            fileName = "zac-keep2.gguf",
            remotePath = "gguf/zac-keep2.gguf",
            approxSizeBytes = 450L * 1024L * 1024L,
            minValidBytes = 350L * 1024L * 1024L,
            roleEn = "ZAC-1 causal keep2_plain iSTFT decoder (44.1 kHz)",
            roleBn = "ZAC-1 কজাল keep2_plain iSTFT ডিকোডার (৪৪.১ kHz)"
        ),
        ZonosModelFileSpec(
            id = "speaker",
            fileName = "spk-encoder.gguf",
            remotePath = "gguf/spk-encoder.gguf",
            approxSizeBytes = 45L * 1024L * 1024L,
            minValidBytes = 30L * 1024L * 1024L,
            roleEn = "MECT-B2 speaker encoder (192-d embedding)",
            roleBn = "MECT-B2 স্পিকার এনকোডার (১৯২-d এমবেডিং)"
        )
    )

    val TOTAL_APPROX_BYTES: Long = REQUIRED_FILES.sumOf { it.approxSizeBytes }
}
