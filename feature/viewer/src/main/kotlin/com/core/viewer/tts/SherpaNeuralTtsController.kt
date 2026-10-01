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

    data class NeuralSpeechUnit(
        val unitIndex: Int,
        val nodeIndex: Int,
        val text: String,
        val pageNumber: Int
    )

    data class GeneratedAudio(
        val samples: FloatArray,
        val sampleRate: Int
    )

    private var currentNodes: List<DocumentNode> = emptyList()
    private val readableUnits = mutableListOf<Pair<Int, String>>()
    private val speechUnits = mutableListOf<NeuralSpeechUnit>()
    private val audioCache = java.util.concurrent.ConcurrentHashMap<Int, GeneratedAudio>()
    private var totalDocumentPages: Int = 1
    private var activeUnitIndex: Int = -1

    private var playbackJob: Job? = null
    private var synthesisJob: Job? = null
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

        if (speechUnits.isEmpty()) {
            _state.value = _state.value.copy(
                isSpeaking = false,
                isPaused = false,
                isBuffering = false,
                processedPages = 0,
                totalPages = 0,
                bufferingProgressText = null
            )
            return
        }

        val targetIndex = speechUnits.indexOfFirst { it.nodeIndex >= startIndex }.let {
            if (it != -1) it else 0
        }

        activeUnitIndex = targetIndex
        startPipelinedPlayback(targetIndex)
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
            _state.value = _state.value.copy(isSpeaking = false, isPaused = true, isBuffering = false)
        }
    }

    override fun resume() {
        if (isPaused && activeUnitIndex in speechUnits.indices) {
            isPlaying = true
            isPaused = false
            launchPlaybackLoop()
            launchBackgroundSynthesis(fromUnitIndex = activeUnitIndex + 1)
        } else if (speechUnits.isNotEmpty()) {
            activeUnitIndex = 0
            startPipelinedPlayback(0)
        }
    }

    override fun stop() {
        synthesisJob?.cancel()
        synthesisJob = null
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
            isBuffering = false,
            currentReadingIndex = -1,
            bufferingProgressText = null
        )
    }

    override fun nextUnit() {
        if (speechUnits.isEmpty()) return
        if (activeUnitIndex < speechUnits.size - 1) {
            activeUnitIndex++
            startPipelinedPlayback(activeUnitIndex)
        } else {
            stop()
        }
    }

    override fun previousUnit() {
        if (speechUnits.isEmpty()) return
        if (activeUnitIndex > 0) {
            activeUnitIndex--
            startPipelinedPlayback(activeUnitIndex)
        }
    }

    override fun rewind(step: Int) {
        if (speechUnits.isEmpty()) return
        activeUnitIndex = (activeUnitIndex - step).coerceAtLeast(0)
        startPipelinedPlayback(activeUnitIndex)
    }

    override fun fastForward(step: Int) {
        if (speechUnits.isEmpty()) return
        if (activeUnitIndex + step < speechUnits.size) {
            activeUnitIndex += step
            startPipelinedPlayback(activeUnitIndex)
        } else {
            stop()
        }
    }

    override fun setRate(rate: Float) {
        val clampedRate = rate.coerceIn(0.75f, 2.0f)
        _state.value = _state.value.copy(rate = clampedRate)
        audioCache.clear()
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
            audioCache.clear()
            initializeEngine(spec)
        }
    }

    override fun speakSample(sampleText: String) {
        if (!_state.value.isAvailable || !isInitialized) return
        stop()

        playbackJob = scope.launch(Dispatchers.Default) {
            try {
                _state.value = _state.value.copy(isSpeaking = true, isPaused = false, isBuffering = false)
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
        audioCache.clear()
        if (currentNodes.isNotEmpty()) {
            val oldNodeIndex = if (activeUnitIndex in speechUnits.indices) speechUnits[activeUnitIndex].nodeIndex else 0
            populateReadableUnits(currentNodes)
            activeUnitIndex = speechUnits.indexOfFirst { it.nodeIndex >= oldNodeIndex }.coerceAtLeast(0)
        }
    }

    override fun release() {
        stop()
        try {
            offlineTts?.release()
        } catch (_: Exception) {}
        offlineTts = null
        isInitialized = false
        audioCache.clear()
    }

    private fun countProcessedPages(): Int {
        if (speechUnits.isEmpty()) return 0
        return speechUnits
            .groupBy { it.pageNumber }
            .filter { (_, units) -> units.all { audioCache.containsKey(it.unitIndex) } }
            .keys
            .size
    }

    private fun populateReadableUnits(nodes: List<DocumentNode>) {
        readableUnits.clear()
        speechUnits.clear()
        audioCache.clear()

        var maxPages = 1
        nodes.forEach { node ->
            if (node is DocumentNode.PageBreak && node.totalPages > maxPages) {
                maxPages = node.totalPages
            }
        }
        totalDocumentPages = maxPages

        var currentPage = 1
        var unitCounter = 0
        nodes.forEachIndexed { index, node ->
            if (node is DocumentNode.PageBreak && node.pageNumber > 0) {
                currentPage = node.pageNumber
            }

            val speechText = when (node) {
                is DocumentNode.Heading -> {
                    if (announceHeadings) "Heading Level ${node.level}: ${node.text}" else node.text
                }
                is DocumentNode.Paragraph -> node.text.takeIf { it.isNotBlank() }
                is DocumentNode.ListItem -> "Item ${node.itemIndex}. ${node.text}"
                is DocumentNode.Link -> "Link: ${node.text}"
                is DocumentNode.Image -> "Image: ${node.contentDescription}"
                is DocumentNode.Table -> {
                    when (tableLinearizationMode) {
                        "ROW_WISE" -> AndroidTtsController.linearizeTableRowWise(node)
                        "COLUMN_WISE" -> AndroidTtsController.linearizeTableColumnWise(node)
                        else -> "Table with ${node.rows.size} rows"
                    }
                }
                is DocumentNode.PageBreak -> {
                    if (announcePageBreaks) "Page ${node.pageNumber} of ${node.totalPages}" else null
                }
            }

            if (!speechText.isNullOrBlank()) {
                val unit = NeuralSpeechUnit(
                    unitIndex = unitCounter++,
                    nodeIndex = index,
                    text = speechText,
                    pageNumber = currentPage
                )
                speechUnits.add(unit)
                readableUnits.add(Pair(index, speechText))
            }
        }
    }

    private fun startPipelinedPlayback(startUnitIndex: Int) {
        synthesisJob?.cancel()
        playbackJob?.cancel()
        isPlaying = true
        isPaused = false

        val startPage = speechUnits.getOrNull(startUnitIndex)?.pageNumber ?: 1
        val bufferTargetPages = minOf(5, totalDocumentPages - startPage + 1).coerceAtLeast(1)
        val targetReadyPage = startPage + bufferTargetPages - 1

        val initialUnitsRequired = speechUnits.filter { it.pageNumber in startPage..targetReadyPage }
        val alreadyBuffered = initialUnitsRequired.isNotEmpty() && initialUnitsRequired.all { audioCache.containsKey(it.unitIndex) }

        if (alreadyBuffered) {
            _state.value = _state.value.copy(
                isBuffering = false,
                isSpeaking = true,
                isPaused = false,
                processedPages = countProcessedPages(),
                totalPages = totalDocumentPages,
                bufferingProgressText = if (countProcessedPages() < totalDocumentPages) {
                    "Buffered ${countProcessedPages()} of $totalDocumentPages pages"
                } else null
            )
            launchPlaybackLoop()
            launchBackgroundSynthesis(fromUnitIndex = (initialUnitsRequired.lastOrNull()?.unitIndex ?: startUnitIndex) + 1)
        } else {
            _state.value = _state.value.copy(
                isBuffering = true,
                isSpeaking = false,
                isPaused = false,
                processedPages = countProcessedPages(),
                totalPages = totalDocumentPages,
                bufferingProgressText = "Processing audio (${countProcessedPages()} of $bufferTargetPages pages ready)..."
            )

            synthesisJob = scope.launch(Dispatchers.Default) {
                try {
                    // Phase 1: Synthesize up to targetReadyPage (5 pages threshold)
                    var currentSynthesizedPage = -1
                    for (unit in speechUnits) {
                        if (!isPlaying) break
                        if (unit.pageNumber > targetReadyPage) break

                        if (!audioCache.containsKey(unit.unitIndex)) {
                            val tts = offlineTts ?: break
                            val audio = try {
                                tts.generate(
                                    text = unit.text,
                                    sid = currentModelSpec.speakerId,
                                    speed = _state.value.rate
                                )
                            } catch (t: Throwable) {
                                Log.e(TAG, "Synthesis failed for unit ${unit.unitIndex}", t)
                                null
                            }
                            if (audio != null && audio.samples.isNotEmpty()) {
                                audioCache[unit.unitIndex] = GeneratedAudio(audio.samples, audio.sampleRate)
                            }
                        }

                        if (unit.pageNumber != currentSynthesizedPage) {
                            currentSynthesizedPage = unit.pageNumber
                            val readyCount = countProcessedPages()
                            withContext(Dispatchers.Main) {
                                if (_state.value.isBuffering) {
                                    _state.value = _state.value.copy(
                                        processedPages = readyCount,
                                        totalPages = totalDocumentPages,
                                        bufferingProgressText = "Processing audio ($readyCount of $bufferTargetPages pages ready)..."
                                    )
                                }
                            }
                        }
                    }

                    // Phase 1 complete: 5 pages ready! Start audio playback immediately!
                    withContext(Dispatchers.Main) {
                        if (isPlaying) {
                            val readyCount = countProcessedPages()
                            _state.value = _state.value.copy(
                                isBuffering = false,
                                isSpeaking = true,
                                isPaused = false,
                                processedPages = readyCount,
                                totalPages = totalDocumentPages,
                                bufferingProgressText = if (readyCount < totalDocumentPages) {
                                    "Playing • $readyCount of $totalDocumentPages pages buffered"
                                } else null
                            )
                            launchPlaybackLoop()
                        }
                    }

                    // Phase 2: In background, continue synthesizing the rest of the document!
                    val remainingUnits = speechUnits.filter { it.pageNumber > targetReadyPage }
                    for (unit in remainingUnits) {
                        if (!isPlaying && !isPaused) break
                        if (!audioCache.containsKey(unit.unitIndex)) {
                            val tts = offlineTts ?: break
                            val audio = try {
                                tts.generate(
                                    text = unit.text,
                                    sid = currentModelSpec.speakerId,
                                    speed = _state.value.rate
                                )
                            } catch (t: Throwable) {
                                Log.e(TAG, "Background synthesis failed for unit ${unit.unitIndex}", t)
                                null
                            }
                            if (audio != null && audio.samples.isNotEmpty()) {
                                audioCache[unit.unitIndex] = GeneratedAudio(audio.samples, audio.sampleRate)
                            }
                        }

                        if (unit.pageNumber != currentSynthesizedPage) {
                            currentSynthesizedPage = unit.pageNumber
                            val totalReady = countProcessedPages()
                            withContext(Dispatchers.Main) {
                                _state.value = _state.value.copy(
                                    processedPages = totalReady,
                                    totalPages = totalDocumentPages,
                                    bufferingProgressText = if (totalReady < totalDocumentPages) {
                                        "Buffered $totalReady of $totalDocumentPages pages"
                                    } else null
                                )
                            }
                        }
                    }

                    withContext(Dispatchers.Main) {
                        _state.value = _state.value.copy(
                            processedPages = totalDocumentPages,
                            totalPages = totalDocumentPages,
                            bufferingProgressText = null
                        )
                    }
                } catch (_: CancellationException) {
                } catch (t: Throwable) {
                    Log.e(TAG, "Error in pipelined synthesis", t)
                    withContext(Dispatchers.Main) {
                        _state.value = _state.value.copy(isBuffering = false)
                    }
                }
            }
        }
    }

    private fun launchBackgroundSynthesis(fromUnitIndex: Int) {
        if (fromUnitIndex >= speechUnits.size) return
        synthesisJob?.cancel()
        synthesisJob = scope.launch(Dispatchers.Default) {
            try {
                var currentSynthesizedPage = -1
                for (i in fromUnitIndex until speechUnits.size) {
                    if (!isPlaying && !isPaused) break
                    val unit = speechUnits[i]
                    if (!audioCache.containsKey(unit.unitIndex)) {
                        val tts = offlineTts ?: break
                        val audio = try {
                            tts.generate(
                                text = unit.text,
                                sid = currentModelSpec.speakerId,
                                speed = _state.value.rate
                            )
                        } catch (t: Throwable) {
                            Log.e(TAG, "Background synthesis error", t)
                            null
                        }
                        if (audio != null && audio.samples.isNotEmpty()) {
                            audioCache[unit.unitIndex] = GeneratedAudio(audio.samples, audio.sampleRate)
                        }
                    }

                    if (unit.pageNumber != currentSynthesizedPage) {
                        currentSynthesizedPage = unit.pageNumber
                        val totalReady = countProcessedPages()
                        withContext(Dispatchers.Main) {
                            _state.value = _state.value.copy(
                                processedPages = totalReady,
                                totalPages = totalDocumentPages,
                                bufferingProgressText = if (totalReady < totalDocumentPages) {
                                    "Buffered $totalReady of $totalDocumentPages pages"
                                } else null
                            )
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    _state.value = _state.value.copy(
                        processedPages = totalDocumentPages,
                        totalPages = totalDocumentPages,
                        bufferingProgressText = null
                    )
                }
            } catch (_: CancellationException) {
            } catch (t: Throwable) {
                Log.e(TAG, "Background synthesis exception", t)
            }
        }
    }

    private fun launchPlaybackLoop() {
        playbackJob?.cancel()
        isPlaying = true
        isPaused = false

        playbackJob = scope.launch(Dispatchers.Default) {
            try {
                while (activeUnitIndex in speechUnits.indices && isPlaying) {
                    val unit = speechUnits[activeUnitIndex]
                    withContext(Dispatchers.Main) {
                        _state.value = _state.value.copy(
                            isSpeaking = true,
                            isPaused = false,
                            isBuffering = false,
                            currentReadingIndex = unit.nodeIndex
                        )
                    }

                    // Memory management: evict stale audio units far behind active unit
                    if (audioCache.size > 150) {
                        val staleKeys = audioCache.keys.filter { it < activeUnitIndex - 15 }
                        staleKeys.forEach { audioCache.remove(it) }
                    }

                    // Retrieve from pre-synthesized cache
                    var cached = audioCache[unit.unitIndex]
                    if (cached == null) {
                        withContext(Dispatchers.Main) {
                            _state.value = _state.value.copy(
                                isBuffering = true,
                                bufferingProgressText = "Buffering page ${unit.pageNumber}..."
                            )
                        }
                        val tts = offlineTts ?: break
                        val audio = try {
                            tts.generate(
                                text = unit.text,
                                sid = currentModelSpec.speakerId,
                                speed = _state.value.rate
                            )
                        } catch (t: Throwable) {
                            Log.e(TAG, "On-demand synthesis failed", t)
                            null
                        }
                        if (audio != null && audio.samples.isNotEmpty()) {
                            cached = GeneratedAudio(audio.samples, audio.sampleRate)
                            audioCache[unit.unitIndex] = cached
                        }
                        withContext(Dispatchers.Main) {
                            _state.value = _state.value.copy(isBuffering = false)
                        }
                    }

                    if (cached != null && cached.samples.isNotEmpty()) {
                        playAudioSamples(cached.samples, cached.sampleRate)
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
