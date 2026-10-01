package com.core.viewer.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.core.model.DocumentNode
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Production implementation of [TtsController] leveraging sherpa-onnx for on-device neural synthesis.
 * Supports both Piper (VITS) and Kokoro architectures.
 * - Thread-safe background synthesis on [Dispatchers.Default]
 * - Low-latency streaming playback via [AudioTrack]
 * - Graceful fallback on missing models or native failure without crashing
 */
class SherpaNeuralTtsController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val modelManager: TtsModelManager,
    var currentModelSpec: TtsModelSpec = TtsModelCatalog.PIPER_LESSAC
) : TtsController {

    companion object {
        private const val TAG = "SherpaNeuralTts"
    }

    private val _state = MutableStateFlow(
        TtsUiState(
            isAvailable = false,
            isEnabled = false,
            currentReadingIndex = -1,
            selectedVoiceName = currentModelSpec.id,
            availableVoices = listOf(
                TtsVoiceInfo(
                    name = currentModelSpec.id,
                    locale = "en-US",
                    displayName = currentModelSpec.displayName
                )
            )
        )
    )
    override val state: StateFlow<TtsUiState> = _state.asStateFlow()

    private var offlineTts: OfflineTts? = null
    private var audioTrack: AudioTrack? = null
    private var isInitialized = false

    private var currentNodes: List<DocumentNode> = emptyList()
    private val readableUnits = mutableListOf<Pair<Int, String>>()
    private var activeUnitIndex: Int = -1

    private var playbackJob: Job? = null
    private var isPlaying = false
    private var isPaused = false

    private var announceHeadings: Boolean = true
    private var announcePageBreaks: Boolean = true
    private var tableLinearizationMode: String = "ROW_WISE"

    init {
        initializeEngine(currentModelSpec)
    }

    /**
     * Initializes the native Sherpa ONNX engine for the provided model specification.
     */
    fun initializeEngine(spec: TtsModelSpec) {
        currentModelSpec = spec
        stop()

        try {
            offlineTts?.release()
        } catch (_: Exception) {}
        offlineTts = null
        isInitialized = false

        if (!modelManager.isModelDownloaded(spec)) {
            _state.value = _state.value.copy(
                isAvailable = false,
                errorMessage = "Neural voice model '${spec.displayName}' is not installed.",
                selectedVoiceName = spec.id,
                availableVoices = listOf(
                    TtsVoiceInfo(name = spec.id, locale = "en-US", displayName = spec.displayName)
                )
            )
            return
        }

        try {
            val modelFile = modelManager.findModelFile(spec)
                ?: throw IllegalStateException("Model .onnx file not found in ${spec.getModelDir(context).path}")
            val tokensFile = modelManager.findTokensFile(spec)
                ?: throw IllegalStateException("tokens.txt file not found in ${spec.getModelDir(context).path}")
            val dataDir = modelManager.findDataDir(spec)

            val modelConfig = when (spec.engineType) {
                TtsEngineType.NEURAL_KOKORO -> {
                    val actManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                    val memInfo = android.app.ActivityManager.MemoryInfo()
                    actManager?.getMemoryInfo(memInfo)
                    val availMb = memInfo.availMem / (1024 * 1024)
                    if (availMb < 350) {
                        throw IllegalStateException("Low device RAM (${availMb}MB free). Kokoro requires at least 350MB. Falling back to System TTS.")
                    }

                    val voicesFile = modelManager.findKokoroVoicesFile(spec)
                        ?: throw IllegalStateException("Kokoro voices.bin not found")
                    val lexiconFile = modelManager.findLexiconFile(spec)
                    OfflineTtsModelConfig(
                        kokoro = OfflineTtsKokoroModelConfig(
                            model = modelFile.absolutePath,
                            voices = voicesFile.absolutePath,
                            tokens = tokensFile.absolutePath,
                            dataDir = dataDir?.absolutePath ?: "",
                            dictDir = "",
                            lexicon = lexiconFile?.absolutePath ?: "",
                            lang = "en-us",
                            lengthScale = 1.0f / _state.value.rate
                        ),
                        numThreads = 2,
                        debug = false,
                        provider = "cpu"
                    )
                }
                else -> { // NEURAL_PIPER (VITS)
                    OfflineTtsModelConfig(
                        vits = OfflineTtsVitsModelConfig(
                            model = modelFile.absolutePath,
                            tokens = tokensFile.absolutePath,
                            dataDir = dataDir?.absolutePath ?: "",
                            lengthScale = 1.0f / _state.value.rate
                        ),
                        numThreads = 2,
                        debug = false,
                        provider = "cpu"
                    )
                }
            }

            val ttsConfig = OfflineTtsConfig(model = modelConfig)
            offlineTts = OfflineTts(assetManager = null, config = ttsConfig)
            isInitialized = true

            _state.value = _state.value.copy(
                isAvailable = true,
                errorMessage = null,
                selectedVoiceName = spec.id,
                availableVoices = listOf(
                    TtsVoiceInfo(
                        name = spec.id,
                        locale = "en-US",
                        displayName = spec.displayName,
                        languageCode = "en",
                        languageDisplayName = "English (On-Device Neural)"
                    )
                )
            )
            Log.i(TAG, "Initialized Sherpa ONNX TTS successfully with ${spec.id}")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load Sherpa ONNX native engine", t)
            isInitialized = false
            offlineTts = null
            _state.value = _state.value.copy(
                isAvailable = false,
                errorMessage = "Neural TTS engine unavailable: ${t.localizedMessage ?: "Native init failed"}"
            )
        }
    }

    override fun setEnabled(enabled: Boolean) {
        if (!enabled) {
            stop()
        }
        _state.value = _state.value.copy(isEnabled = enabled)
    }

    override fun play(nodes: List<DocumentNode>, startIndex: Int) {
        if (!_state.value.isAvailable || !isInitialized) return
        currentNodes = nodes
        populateReadableUnits(nodes)

        if (readableUnits.isEmpty()) {
            _state.value = _state.value.copy(isSpeaking = false, isPaused = false)
            return
        }

        val targetIndex = readableUnits.indexOfFirst { it.first >= startIndex }.let {
            if (it != -1) it else 0
        }

        activeUnitIndex = targetIndex
        startPlaybackLoop()
    }

    override fun pause() {
        if (isPlaying) {
            playbackJob?.cancel()
            playbackJob = null
            try {
                audioTrack?.pause()
                audioTrack?.flush()
            } catch (_: Exception) {}
            isPlaying = false
            isPaused = true
            _state.value = _state.value.copy(isSpeaking = false, isPaused = true)
        }
    }

    override fun resume() {
        if (isPaused && activeUnitIndex in readableUnits.indices) {
            startPlaybackLoop()
        } else if (readableUnits.isNotEmpty()) {
            activeUnitIndex = 0
            startPlaybackLoop()
        }
    }

    override fun stop() {
        playbackJob?.cancel()
        playbackJob = null
        try {
            audioTrack?.stop()
            audioTrack?.flush()
            audioTrack?.release()
        } catch (_: Exception) {}
        audioTrack = null
        isPlaying = false
        isPaused = false

        _state.value = _state.value.copy(
            isSpeaking = false,
            isPaused = false,
            currentReadingIndex = -1
        )
    }

    override fun nextUnit() {
        if (readableUnits.isEmpty()) return
        if (activeUnitIndex < readableUnits.size - 1) {
            activeUnitIndex++
            startPlaybackLoop()
        } else {
            stop()
        }
    }

    override fun previousUnit() {
        if (readableUnits.isEmpty()) return
        if (activeUnitIndex > 0) {
            activeUnitIndex--
            startPlaybackLoop()
        }
    }

    override fun rewind(step: Int) {
        if (readableUnits.isEmpty()) return
        activeUnitIndex = (activeUnitIndex - step).coerceAtLeast(0)
        startPlaybackLoop()
    }

    override fun fastForward(step: Int) {
        if (readableUnits.isEmpty()) return
        if (activeUnitIndex + step < readableUnits.size) {
            activeUnitIndex += step
            startPlaybackLoop()
        } else {
            stop()
        }
    }

    override fun setRate(rate: Float) {
        val clampedRate = rate.coerceIn(0.75f, 2.0f)
        _state.value = _state.value.copy(rate = clampedRate)
        // If engine is initialized, reload configuration with new rate
        if (isInitialized) {
            initializeEngine(currentModelSpec)
        }
    }

    override fun setPitch(pitch: Float) {
        // Honest label: Neural models use inherent natural pitch
        _state.value = _state.value.copy(pitch = pitch)
    }

    override fun setVoice(voiceName: String) {
        val spec = TtsModelCatalog.getModel(voiceName)
        if (spec != null && (spec.id != currentModelSpec.id || !isInitialized)) {
            initializeEngine(spec)
        }
    }

    override fun speakSample(sampleText: String) {
        if (!_state.value.isAvailable || !isInitialized) return
        stop()

        playbackJob = scope.launch(Dispatchers.Default) {
            try {
                _state.value = _state.value.copy(isSpeaking = true, isPaused = false)
                val tts = offlineTts ?: return@launch
                val generated = try {
                    tts.generate(sampleText, currentModelSpec.speakerId, _state.value.rate)
                } catch (t: Throwable) {
                    Log.e(TAG, "Sample speech generation failed", t)
                    null
                }
                if (generated != null && generated.samples.isNotEmpty()) {
                    playAudioSamples(generated.samples, generated.sampleRate, isPreview = true)
                }
            } catch (_: CancellationException) {
            } catch (t: Throwable) {
                Log.e(TAG, "Sample speech failed", t)
            } finally {
                _state.value = _state.value.copy(isSpeaking = false, isPaused = false)
            }
        }
    }


    override fun configureStructureAnnouncements(
        announceHeadings: Boolean,
        announcePageBreaks: Boolean,
        tableMode: String
    ) {
        this.announceHeadings = announceHeadings
        this.announcePageBreaks = announcePageBreaks
        this.tableLinearizationMode = tableMode
        if (currentNodes.isNotEmpty()) {
            val oldNodeIndex = if (activeUnitIndex in readableUnits.indices) readableUnits[activeUnitIndex].first else 0
            populateReadableUnits(currentNodes)
            activeUnitIndex = readableUnits.indexOfFirst { it.first >= oldNodeIndex }.coerceAtLeast(0)
        }
    }

    override fun release() {
        stop()
        try {
            offlineTts?.release()
        } catch (_: Exception) {}
        offlineTts = null
        isInitialized = false
    }

    private fun populateReadableUnits(nodes: List<DocumentNode>) {
        readableUnits.clear()
        readableUnits.addAll(
            AndroidTtsController.buildReadableUnits(
                nodes = nodes,
                announceHeadings = announceHeadings,
                announcePageBreaks = announcePageBreaks,
                tableLinearizationMode = tableLinearizationMode
            )
        )
    }

    private fun startPlaybackLoop() {
        playbackJob?.cancel()
        isPlaying = true
        isPaused = false

        playbackJob = scope.launch(Dispatchers.Default) {
            try {
                while (activeUnitIndex in readableUnits.indices && isPlaying) {
                    val unit = readableUnits[activeUnitIndex]
                    withContext(Dispatchers.Main) {
                        _state.value = _state.value.copy(
                            isSpeaking = true,
                            isPaused = false,
                            currentReadingIndex = unit.first
                        )
                    }

                    val tts = offlineTts ?: break
                    // Generate audio in background safely
                    val audio = try {
                        tts.generate(
                            text = unit.second,
                            sid = currentModelSpec.speakerId,
                            speed = _state.value.rate
                        )
                    } catch (t: Throwable) {
                        Log.e(TAG, "Audio generation failed for '${unit.second}'", t)
                        null
                    }

                    if (audio != null && audio.samples.isNotEmpty()) {
                        playAudioSamples(audio.samples, audio.sampleRate)
                    }

                    activeUnitIndex++
                }

                withContext(Dispatchers.Main) {
                    stop()
                }
            } catch (_: CancellationException) {
                // Playback cancelled or stopped
            } catch (t: Throwable) {
                Log.e(TAG, "Error in playback loop", t)
                withContext(Dispatchers.Main) {
                    stop()
                    _state.value = _state.value.copy(errorMessage = "Playback failed: ${t.localizedMessage}")
                }
            }
        }
    }

    private suspend fun playAudioSamples(
        samples: FloatArray,
        sampleRate: Int,
        isPreview: Boolean = false
    ) = withContext(Dispatchers.IO) {
        if (samples.isEmpty()) return@withContext

        val minBufSize = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        if (minBufSize <= 0) return@withContext

        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBufSize.coerceAtLeast(samples.size * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to build AudioTrack", e)
            return@withContext
        }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            try { track.release() } catch (_: Exception) {}
            return@withContext
        }

        audioTrack = track
        try {
            track.play()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start AudioTrack playback", e)
            try { track.release() } catch (_: Exception) {}
            return@withContext
        }

        // Write float samples
        var offset = 0
        while (offset < samples.size && (isPlaying || isPreview)) {
            val toWrite = minOf(4096, samples.size - offset)
            val written = track.write(samples, offset, toWrite, AudioTrack.WRITE_BLOCKING)
            if (written > 0) {
                offset += written
            } else {
                break
            }
        }

        // Crucial: Wait for the written audio buffer to actually finish playing through hardware speakers
        val playDurationMs = ((samples.size.toDouble() / sampleRate) * 1000).toLong()
        kotlinx.coroutines.delay(playDurationMs.coerceAtLeast(100L))

        // Wait for buffer to drain
        try {
            track.stop()
            track.release()
        } catch (_: Exception) {}
        if (audioTrack === track) {
            audioTrack = null
        }
    }
}
