package com.core.viewer.tts

import android.content.Context
import android.util.Log
import com.core.model.DocumentNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Composite controller managing both System and On-Device Neural TTS engines.
 * Adheres strictly to the [TtsController] contract.
 * Automatically falls back to [AndroidTtsController] if the requested neural model is missing or fails.
 */
class CompositeTtsController(
    private val context: Context,
    private val scope: CoroutineScope,
    val modelManager: TtsModelManager,
    val systemController: AndroidTtsController,
    val neuralController: SherpaNeuralTtsController
) : TtsController {

    companion object {
        private const val TAG = "CompositeTtsController"
    }

    private var activeEngine: String = TtsEngineType.SYSTEM
    private var requestedEngine: String = TtsEngineType.SYSTEM
    private var activeController: TtsController = systemController
    private var stateObservationJob: Job? = null
    private var downloadObservationJob: Job? = null

    private val _state = MutableStateFlow(
        TtsUiState(currentEngine = TtsEngineType.SYSTEM)
    )
    override val state: StateFlow<TtsUiState> = _state.asStateFlow()

    init {
        observeActiveControllerState()
        observeModelDownloads()
    }

    private fun observeModelDownloads() {
        downloadObservationJob?.cancel()
        downloadObservationJob = scope.launch {
            modelManager.downloadStates.collect { states ->
                val targetEngine = requestedEngine
                if (targetEngine == TtsEngineType.NEURAL_PIPER || targetEngine == TtsEngineType.NEURAL_KOKORO) {
                    val spec = TtsModelCatalog.getDefaultModelForEngine(targetEngine)
                    if (spec != null && states[spec.id] is ModelDownloadState.Downloaded && (activeController !== neuralController || activeEngine != targetEngine)) {
                        Log.i(TAG, "Model ${spec.id} download completed. Auto-activating $targetEngine.")
                        setEngine(targetEngine, force = true)
                    }
                }
            }
        }
    }

    /**
     * Selects and activates the desired TTS engine.
     * If neural engine model files are missing or initialization fails, falls back cleanly to System.
     */
    fun setEngine(engine: String, force: Boolean = false) {
        requestedEngine = engine
        if (!force && activeEngine == engine && activeController === neuralController && activeController.state.value.isAvailable) return

        // Stop current engine cleanly before switching
        activeController.stop()

        when (engine) {
            TtsEngineType.NEURAL_PIPER -> {
                val spec = TtsModelCatalog.PIPER_LESSAC
                if (modelManager.isModelDownloaded(spec)) {
                    neuralController.initializeEngine(spec)
                    if (neuralController.state.value.isAvailable) {
                        activeEngine = TtsEngineType.NEURAL_PIPER
                        activeController = neuralController
                        Log.i(TAG, "Switched to Neural Piper engine")
                    } else {
                        fallbackToSystem("Neural Piper engine failed to initialize. Using System TTS.", keepEngine = TtsEngineType.NEURAL_PIPER)
                    }
                } else {
                    fallbackToSystem("Piper neural voice is not downloaded. Download it in Settings to use on-device neural voice.", keepEngine = TtsEngineType.NEURAL_PIPER)
                }
            }
            TtsEngineType.NEURAL_KOKORO -> {
                val spec = TtsModelCatalog.KOKORO_MULTI
                if (modelManager.isModelDownloaded(spec)) {
                    neuralController.initializeEngine(spec)
                    if (neuralController.state.value.isAvailable) {
                        activeEngine = TtsEngineType.NEURAL_KOKORO
                        activeController = neuralController
                        Log.i(TAG, "Switched to Neural Kokoro engine")
                    } else {
                        fallbackToSystem("Neural Kokoro engine failed to initialize. Using System TTS.", keepEngine = TtsEngineType.NEURAL_KOKORO)
                    }
                } else {
                    fallbackToSystem("Kokoro neural voice is not downloaded. Download it in Settings to use on-device neural voice.", keepEngine = TtsEngineType.NEURAL_KOKORO)
                }
            }
            else -> {
                activeEngine = TtsEngineType.SYSTEM
                activeController = systemController
                Log.i(TAG, "Switched to System TTS engine")
            }
        }

        observeActiveControllerState()
    }

    private fun fallbackToSystem(reason: String, keepEngine: String? = null) {
        Log.w(TAG, "Falling back to System TTS: $reason")
        activeEngine = keepEngine ?: TtsEngineType.SYSTEM
        activeController = systemController
        _state.value = systemController.state.value.copy(
            errorMessage = reason,
            currentEngine = activeEngine
        )
    }

    private fun observeActiveControllerState() {
        stateObservationJob?.cancel()
        stateObservationJob = scope.launch {
            activeController.state.collect { childState ->
                _state.value = childState.copy(currentEngine = activeEngine)
            }
        }
    }

    override fun setEnabled(enabled: Boolean) {
        activeController.setEnabled(enabled)
    }

    override fun play(nodes: List<DocumentNode>, startIndex: Int) {
        try {
            activeController.play(nodes, startIndex)
        } catch (t: Throwable) {
            Log.e(TAG, "Active controller playback failed. Falling back to System TTS.", t)
            fallbackToSystem("Playback failed with active engine. Switched to System TTS.")
            systemController.play(nodes, startIndex)
        }
    }

    override fun pause() {
        activeController.pause()
    }

    override fun resume() {
        activeController.resume()
    }

    override fun stop() {
        activeController.stop()
    }

    override fun nextUnit() {
        activeController.nextUnit()
    }

    override fun previousUnit() {
        activeController.previousUnit()
    }

    override fun rewind(step: Int) {
        activeController.rewind(step)
    }

    override fun fastForward(step: Int) {
        activeController.fastForward(step)
    }

    override fun setRate(rate: Float) {
        systemController.setRate(rate)
        neuralController.setRate(rate)
    }

    override fun setPitch(pitch: Float) {
        systemController.setPitch(pitch)
        neuralController.setPitch(pitch)
    }

    override fun setVoice(voiceName: String) {
        activeController.setVoice(voiceName)
    }

    override fun speakSample(sampleText: String) {
        try {
            activeController.speakSample(sampleText)
        } catch (t: Throwable) {
            Log.e(TAG, "Active controller speakSample failed. Falling back to System TTS.", t)
            fallbackToSystem("Voice preview failed with active engine. Switched to System TTS.")
            systemController.speakSample(sampleText)
        }
    }

    override fun configureStructureAnnouncements(
        announceHeadings: Boolean,
        announcePageBreaks: Boolean,
        tableMode: String
    ) {
        systemController.configureStructureAnnouncements(announceHeadings, announcePageBreaks, tableMode)
        neuralController.configureStructureAnnouncements(announceHeadings, announcePageBreaks, tableMode)
    }

    override fun release() {
        downloadObservationJob?.cancel()
        stateObservationJob?.cancel()
        systemController.release()
        neuralController.release()
    }
}
