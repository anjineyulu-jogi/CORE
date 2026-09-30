package com.core.viewer.tts

import android.content.Context
import java.io.File

/**
 * Supported TTS Engine types.
 */
object TtsEngineType {
    const val SYSTEM = "SYSTEM"
    const val NEURAL_PIPER = "NEURAL_PIPER"
    const val NEURAL_KOKORO = "NEURAL_KOKORO"
}

/**
 * Specification for a vetted on-demand neural voice model.
 */
data class TtsModelSpec(
    val id: String,
    val engineType: String,
    val displayName: String,
    val description: String,
    val sizeBytes: Long,
    val estimatedSizeText: String,
    val license: String,
    val downloadUrl: String,
    val speakerId: Int = 0
) {
    /**
     * Directory path where this model's unpacked files reside:
     * filesDir/tts_models/<id>/
     */
    fun getModelDir(context: Context): File {
        return File(File(context.filesDir, "tts_models"), id)
    }
}

/**
 * Hardcoded, vetted catalog of on-device neural voice models.
 * Licenses are explicitly documented next to each download URL.
 */
object TtsModelCatalog {
    val PIPER_LESSAC = TtsModelSpec(
        id = "piper-en-lessac",
        engineType = TtsEngineType.NEURAL_PIPER,
        displayName = "Piper English (Lessac)",
        description = "High-clarity on-device neural voice for English. 8-bit quantized for fast mobile inference.",
        sizeBytes = 20_969_179L,
        estimatedSizeText = "~21 MB",
        license = "Open Data Commons / MIT (Piper Voice lessac)",
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-lessac-medium-int8.tar.bz2",
        speakerId = 0
    )

    val PIPER_AMY = TtsModelSpec(
        id = "piper-en-amy",
        engineType = TtsEngineType.NEURAL_PIPER,
        displayName = "Piper English (Amy)",
        description = "Warm expressive on-device neural voice. 8-bit quantized for low memory usage.",
        sizeBytes = 21_028_122L,
        estimatedSizeText = "~21 MB",
        license = "Open Data Commons / MIT (Piper Voice amy)",
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-amy-medium-int8.tar.bz2",
        speakerId = 0
    )

    val KOKORO_MULTI = TtsModelSpec(
        id = "kokoro-multi",
        engineType = TtsEngineType.NEURAL_KOKORO,
        displayName = "Kokoro Neural (Multi-Lang)",
        description = "Premium high-fidelity 82M Kokoro neural model for expressive multilingual speech.",
        sizeBytes = 132_303_094L,
        estimatedSizeText = "~132 MB",
        license = "Apache 2.0 (Kokoro 82M)",
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2",
        speakerId = 0
    )

    val ALL_MODELS = listOf(PIPER_LESSAC, PIPER_AMY, KOKORO_MULTI)

    fun getModel(id: String): TtsModelSpec? = ALL_MODELS.find { it.id == id }

    fun getModelsForEngine(engine: String): List<TtsModelSpec> =
        ALL_MODELS.filter { it.engineType == engine }

    fun getDefaultModelForEngine(engine: String): TtsModelSpec? = when (engine) {
        TtsEngineType.NEURAL_PIPER -> PIPER_LESSAC
        TtsEngineType.NEURAL_KOKORO -> KOKORO_MULTI
        else -> null
    }
}
