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
    private val failedNeuralSpecs = mutableSetOf<String>()
    private val autoActivatedSpecs = mutableSetOf<String>()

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
                TtsModelCatalog.ALL_MODELS.forEach { spec ->
                    val downloadState = states[spec.id]
                    if (downloadState is ModelDownloadState.Downloading ||
                        downloadState is ModelDownloadState.Extracting ||
                        downloadState is ModelDownloadState.NotDownloaded
                    ) {
                        failedNeuralSpecs.remove(spec.id)
                        autoActivatedSpecs.remove(spec.id)
                    }
                }
                val targetEngine = requestedEngine
                if (targetEngine == TtsEngineType.NEURAL_PIPER || targetEngine == TtsEngineType.NEURAL_KOKORO) {
                    val spec = TtsModelCatalog.getDefaultModelForEngine(targetEngine)
                    if (spec != null &&
                        states[spec.id] is ModelDownloadState.Downloaded &&
                        spec.id !in failedNeuralSpecs &&
                        spec.id !in autoActivatedSpecs &&
                        (activeController !== neuralController || activeEngine != targetEngine)
                    ) {
                        autoActivatedSpecs.add(spec.id)
                        Log.i(TAG, "Model ${spec.id} download completed. Auto-activating $targetEngine.")
                        activateEngine(targetEngine, force = true, fromAutoDownload = true)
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
        activateEngine(engine, force = force, fromAutoDownload = false)
    }

    private fun activateEngine(engine: String, force: Boolean, fromAutoDownload: Boolean) {
        requestedEngine = engine
        if (!force && activeEngine == engine) {
            if (activeController === neuralController && activeController.state.value.isAvailable) return
            if (activeController === systemController && engine == TtsEngineType.SYSTEM) return
        }

        val keepEnabled = _state.value.isEnabled
        val previousVoice = _state.value.selectedVoiceName

        // Stop current engine cleanly before switching
        activeController.stop()

        when (engine) {
            TtsEngineType.NEURAL_PIPER, TtsEngineType.NEURAL_KOKORO -> {
                val matchingPreviousSpec = TtsModelCatalog.getModel(previousVoice)
                    ?.takeIf { it.engineType == engine && modelManager.isModelDownloaded(it) }
                val spec = matchingPreviousSpec ?: TtsModelCatalog.getDefaultModelForEngine(engine)!!
                if (!fromAutoDownload) {
                    failedNeuralSpecs.remove(spec.id)
                    autoActivatedSpecs.remove(spec.id)
                }
                if (modelManager.isModelDownloaded(spec)) {
                    activeEngine = engine
                    activeController = neuralController
                    neuralController.setEnabled(keepEnabled)
                    neuralController.initializeEngine(spec)
                    Log.i(TAG, "Switched to $engine engine (voice=${spec.id}, enabled=$keepEnabled)")
                } else {
                    val label = if (engine == TtsEngineType.NEURAL_KOKORO) "Kokoro" else "Piper"
                    fallbackToSystem(
                        "$label neural voice is not downloaded. Download it in Settings to use on-device neural voice.",
                        keepEngine = engine
                    )
                }
            }
            else -> {
                activeEngine = TtsEngineType.SYSTEM
                activeController = systemController
                systemController.setEnabled(keepEnabled)
                if (previousVoice.isNotBlank() &&
                    systemController.state.value.availableVoices.any { it.name == previousVoice }
                ) {
                    systemController.setVoice(previousVoice)
                }
                Log.i(TAG, "Switched to System TTS engine (enabled=$keepEnabled)")
            }
        }

        observeActiveControllerState()
    }

    private fun fallbackToSystem(reason: String, keepEngine: String? = null) {
        Log.w(TAG, "Falling back to System TTS: $reason")
        val keepEnabled = _state.value.isEnabled
        if (keepEngine == null) {
            requestedEngine = TtsEngineType.SYSTEM
        }
        activeEngine = keepEngine ?: TtsEngineType.SYSTEM
        activeController = systemController
        systemController.setEnabled(keepEnabled)
        observeActiveControllerState()
    }

    private fun observeActiveControllerState() {
        stateObservationJob?.cancel()
        val controller = activeController
        stateObservationJob = scope.launch {
            controller.state.collect { childState ->
                val neuralError = childState.errorMessage
                if (controller === neuralController && !childState.isAvailable && neuralError != null && !childState.isBuffering) {
                    failedNeuralSpecs.add(neuralController.currentModelSpec.id)
                    Log.w(TAG, "Neural engine unavailable ($neuralError). Falling back to System TTS.")
                    fallbackToSystem(neuralError)
                } else {
                    _state.value = childState.copy(currentEngine = activeEngine)
                }
            }
        }
    }

    override fun prepare(nodes: List<DocumentNode>) {
        systemController.prepare(nodes)
        neuralController.prepare(nodes)
    }

    override fun setEnabled(enabled: Boolean) {
        activeController.setEnabled(enabled)
    }

    override fun play(nodes: List<DocumentNode>, startIndex: Int) {
        if (activeController === neuralController) {
            val spec = TtsModelCatalog.getDefaultModelForEngine(activeEngine) ?: TtsModelCatalog.KOKORO_MULTI
            if (!modelManager.isModelDownloaded(spec) && !neuralController.state.value.isAvailable) {
                Log.w(TAG, "Neural voice not downloaded for $activeEngine. Falling back to System TTS.")
                fallbackToSystem("Selected neural voice is not installed. Reading with System speech.")
                systemController.play(nodes, startIndex)
                return
            }
        }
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
        if (activeController === neuralController) {
            val spec = TtsModelCatalog.getDefaultModelForEngine(activeEngine) ?: TtsModelCatalog.KOKORO_MULTI
            if (!modelManager.isModelDownloaded(spec) && !neuralController.state.value.isAvailable) {
                fallbackToSystem("Selected neural voice is not installed. Reading with System speech.")
                systemController.resume()
                return
            }
        }
        try {
            activeController.resume()
        } catch (t: Throwable) {
            Log.e(TAG, "Resume failed with active engine. Falling back to System TTS.", t)
            fallbackToSystem("Resume failed. Switched to System TTS.")
            systemController.resume()
        }
    }

    override fun onOpenDocumentChanged() {
        systemController.onOpenDocumentChanged()
        neuralController.onOpenDocumentChanged()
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

    override fun seekToNode(nodeIndex: Int) {
        activeController.seekToNode(nodeIndex)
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
