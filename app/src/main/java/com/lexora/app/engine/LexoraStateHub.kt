package com.lexora.app.engine

import androidx.compose.runtime.Immutable
import com.lexora.app.data.OtpEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

@Immutable
data class LexoraTelemetry(
    val batteryPct: Int = 100,
    val batteryTempC: Int = 30,
    val isCharging: Boolean = false,
    val audioRoute: String = "Speaker",
    val networkLabel: String = "Offline",
    val engineState: EngineState = EngineState.IDLE,
    val lastGForce: Float = 0f,
    val isFaceDown: Boolean = false,
    val isInPocket: Boolean = false,
    val shakeDetectedAtMs: Long = 0L,
    val ttsEnginePkg: String = "System TTS",
    val banglaSupported: Boolean = false,
    val ttsReady: Boolean = false,
    val spokenCount: Int = 0,
    val diagMsg: String = "Ready",
    val activeOtps: List<OtpEntry> = emptyList()
)

object LexoraStateHub {
    private val _telemetry = MutableStateFlow(LexoraTelemetry())
    val telemetry: StateFlow<LexoraTelemetry> = _telemetry.asStateFlow()

    private val _audioAmplitude = MutableStateFlow(0f)
    val audioAmplitude: StateFlow<Float> = _audioAmplitude.asStateFlow()

    private val _spectrumBands = MutableStateFlow(FloatArray(8))
    val spectrumBands: StateFlow<FloatArray> = _spectrumBands.asStateFlow()

    fun updateTelemetry(transform: (LexoraTelemetry) -> LexoraTelemetry) {
        _telemetry.update(transform)
    }

    fun updateAudioAmplitude(rmsNormalized: Float) {
        _audioAmplitude.value = rmsNormalized.coerceIn(0f, 1f)
    }

    fun updateSpectrumBands(bands8: FloatArray) {
        if (bands8.size >= 8) {
            _spectrumBands.value = bands8.copyOf(8)
        }
    }

    fun clearSpectrum() {
        _audioAmplitude.value = 0f
        _spectrumBands.value = FloatArray(8)
    }
}
