package com.core.viewer.tts

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Production implementation of [TtsController] leveraging sherpa-onnx for on-device neural synthesis.
 * Supports both Piper (VITS) and Kokoro architectures.
 * - Thread-safe background synthesis on [Dispatchers.Default] synchronized with native lock
 * - Low-latency streaming playback via persistent [AudioTrack] with USAGE_MEDIA
 * - Audio focus management with transient ducking for seamless screen reader (TalkBack) coexistence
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

        internal fun sanitizeForSynthesis(raw: String): String {
            return raw
                // Strip non-printable ASCII / control characters that disrupt phonemizers
                .replace(Regex("[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F-\u009F]"), " ")
                .replace('\u00A0', ' ') // Non-breaking space
                .replace("\u00AD", "")  // Soft hyphen (strip completely so words are not fragmented)
                .replace("\u200B", "")  // Zero-width space
                .replace("\u200C", "")  // Zero-width non-joiner
                .replace("\u200D", "")  // Zero-width joiner
                .replace("\uFEFF", "")  // Zero-width no-break space
                .replace('“', '"')
                .replace('”', '"')
                .replace('„', '"')
                .replace('«', '"')
                .replace('»', '"')
                .replace('‘', '\'')
                .replace('’', '\'')
                .replace('‚', '\'')
                .replace('—', '-')
                .replace('–', '-')
                .replace('―', '-')
                .replace('\u2010', '-')
                .replace('\u2011', '-')
                .replace('\u2012', '-')
                .replace('\u2013', '-')
                .replace('\u2014', '-')
                .replace('\u2015', '-')
                .replace('\u2212', '-') // Minus sign
                .replace("…", "...")
                .replace('\t', ' ')
                .replace('\r', ' ')
                .replace('\n', ' ')
                // PDF Ligatures common in parsed documents
                .replace("\uFB00", "ff")
                .replace("\uFB01", "fi")
                .replace("\uFB02", "fl")
                .replace("\uFB03", "ffi")
                .replace("\uFB04", "ffl")
                .replace("\uFB05", "ft")
                .replace("\uFB06", "st")
                // Bullets and list markers
                .replace('•', ' ')
                .replace('·', ' ')
                .replace('▪', ' ')
                .replace('▫', ' ')
                .replace('‣', ' ')
                // Ampersand and symbol normalization for natural reading
                .replace("&", " and ")
                .replace("%", " percent ")
                .replace("$", " dollar ")
                .replace("€", " euro ")
                .replace("£", " pound ")
                .replace("@", " at ")
                .replace("#", " number ")
                .replace("/", " ")
                .replace("\\", " ")
                // Remove bracket characters and punctuation markers that break phonemizers
                .replace('[', ' ')
                .replace(']', ' ')
                .replace('{', ' ')
                .replace('}', ' ')
                .replace('<', ' ')
                .replace('>', ' ')
                .replace('^', ' ')
                .replace('~', ' ')
                .replace('*', ' ')
                .replace('_', ' ')
                .replace('|', ' ')
                // Collapse multiple whitespace
                .replace(Regex("[ \\t]+"), " ")
                .trim()
        }

        /**
         * On the OnePlus, a 61-character first piece took 1475 ms (Piper) and 1342 ms (Kokoro).
         * About 24 ms per character, so the opening piece stays at 28 characters and the
         * remainder is still packed up to [maxChunkSize] for playback.
         */
        internal const val FIRST_SYNTH_CHARS = 28

        internal fun splitIntoSynthesisChunks(
            text: String,
            maxChunkSize: Int = 120,
            firstChunkSize: Int = FIRST_SYNTH_CHARS
        ): List<String> {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return listOf(text)
            val leadLimit = firstChunkSize.coerceAtMost(maxChunkSize).coerceAtLeast(1)
            if (trimmed.length <= leadLimit) return listOf(trimmed)
            val lead = leadingWordsWithin(trimmed, leadLimit)
            val rest = trimmed.substring(lead.length).trim()
            if (rest.isEmpty()) return listOf(lead)
            return listOf(lead) + packSynthesisChunks(rest, maxChunkSize)
        }

        private fun leadingWordsWithin(text: String, limit: Int): String {
            if (text.length <= limit) return text
            val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (words.isEmpty()) return text.take(limit)
            val builder = StringBuilder()
            for (word in words) {
                val nextLength = if (builder.isEmpty()) word.length else builder.length + 1 + word.length
                if (builder.isNotEmpty() && nextLength > limit) break
                if (builder.isEmpty() && word.length > limit) return word
                if (builder.isNotEmpty()) builder.append(' ')
                builder.append(word)
            }
            return if (builder.isEmpty()) text.take(limit) else builder.toString()
        }

        private fun packSynthesisChunks(text: String, maxChunkSize: Int): List<String> {
            if (text.length <= maxChunkSize) return listOf(text)

            val sentences = text.split(Regex("(?<=[.!?;\n])\\s+"))
                .map { it.trim() }
                .filter { it.isNotBlank() }

            if (sentences.isEmpty()) return listOf(text)

            val chunks = mutableListOf<String>()
            var currentChunk = StringBuilder()

            for (sentence in sentences) {
                if (sentence.length > maxChunkSize) {
                    if (currentChunk.isNotEmpty()) {
                        chunks.add(currentChunk.toString().trim())
                        currentChunk = StringBuilder()
                    }
                    val subParts = sentence.split(Regex("(?<=[,:—–])\\s+"))
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                    for (part in subParts) {
                        if (part.length > maxChunkSize) {
                            val words = part.split(Regex("\\s+")).filter { it.isNotBlank() }
                            for (word in words) {
                                if (currentChunk.isNotEmpty() && currentChunk.length + word.length + 1 > maxChunkSize) {
                                    chunks.add(currentChunk.toString().trim())
                                    currentChunk = StringBuilder()
                                }
                                if (currentChunk.isNotEmpty()) currentChunk.append(" ")
                                currentChunk.append(word)
                            }
                        } else {
                            if (currentChunk.isNotEmpty() && currentChunk.length + part.length + 1 > maxChunkSize) {
                                chunks.add(currentChunk.toString().trim())
                                currentChunk = StringBuilder()
                            }
                            if (currentChunk.isNotEmpty()) currentChunk.append(" ")
                            currentChunk.append(part)
                        }
                    }
                } else {
                    if (currentChunk.isNotEmpty() && currentChunk.length + sentence.length + 1 > maxChunkSize) {
                        chunks.add(currentChunk.toString().trim())
                        currentChunk = StringBuilder()
                    }
                    if (currentChunk.isNotEmpty()) currentChunk.append(" ")
                    currentChunk.append(sentence)
                }
            }

            if (currentChunk.isNotEmpty()) {
                chunks.add(currentChunk.toString().trim())
            }

            return if (chunks.isNotEmpty()) chunks else listOf(text)
        }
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

    private val nativeLock = Any()
    private var offlineTts: OfflineTts? = null
    @Volatile private var released = false
    @Volatile private var isInitialized = false
    @Volatile private var isInitializing = false
    private var pendingPlayStartIndex: Int? = null

    private val audioTrackLock = Any()
    private var activeAudioTrack: AudioTrack? = null
    private var currentSampleRate: Int = 0

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null

    data class NeuralSpeechUnit(
        val unitIndex: Int,
        val nodeIndex: Int,
        val text: String,
        val pageNumber: Int
    )

    private var currentNodes: List<DocumentNode> = emptyList()
    private val readableUnits = mutableListOf<Pair<Int, String>>()
    private val speechUnits = mutableListOf<NeuralSpeechUnit>()
    private val audioQueues = java.util.concurrent.ConcurrentHashMap<Int, NeuralChunkQueue>()
    private var totalDocumentPages: Int = 1
    @Volatile private var activeUnitIndex: Int = -1
    private var pageUnitMap: Map<Int, List<Int>> = emptyMap()

    private var playbackJob: Job? = null
    private var synthesisJob: Job? = null
    @Volatile private var isPlaying = false
    @Volatile private var isPaused = false

    private var announceHeadings: Boolean = true
    private var announcePageBreaks: Boolean = true
    private var tableLinearizationMode: String = "ROW_WISE"

    private fun requestAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (audioFocusRequest == null) {
                    audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setOnAudioFocusChangeListener { focusChange ->
                            if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
                                stop()
                            }
                        }
                        .build()
                }
                audioFocusRequest?.let { audioManager?.requestAudioFocus(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager?.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to request audio focus", e)
        }
    }

    private fun abandonAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager?.abandonAudioFocus(null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to abandon audio focus", e)
        }
    }

    private fun nativeLibraryMatchesAbi(abi: String): Boolean {
        val apkPath = context.applicationInfo.sourceDir ?: return false
        return try {
            java.util.zip.ZipFile(apkPath).use { zip ->
                zip.getEntry("lib/$abi/libsherpa-onnx-jni.so") != null
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Initializes the native Sherpa ONNX engine for the provided model specification.
     * Executes non-blocking initialization on Dispatchers.Default.
     */
    fun initializeEngine(spec: TtsModelSpec, onComplete: (() -> Unit)? = null) {
        if (released) return
        currentModelSpec = spec
        stop()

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

        isInitializing = true
        scope.launch(Dispatchers.Default) {
            if (released) {
                isInitializing = false
                return@launch
            }
            SherpaNativeGate.withLock {
                synchronized(nativeLock) {
                    if (!released) {
                        releaseHeldEngineLocked()
                    }
                }
            }
            if (released) {
                isInitializing = false
                return@launch
            }

            try {
                val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
                if (primaryAbi.startsWith("x86") && !nativeLibraryMatchesAbi(primaryAbi)) {
                    withContext(Dispatchers.Main) {
                        _state.value = _state.value.copy(
                            isAvailable = false,
                            isBuffering = false,
                            errorMessage = "This voice needs a phone with an ARM processor."
                        )
                    }
                    return@launch
                }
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
                        if (availMb < 150) {
                            Log.w(TAG, "Low device RAM (${availMb}MB free). Attempting Kokoro initialization with caution.")
                        }

                        val voicesFile = modelManager.findKokoroVoicesFile(spec)
                            ?: throw IllegalStateException("Kokoro voices.bin not found")
                        val englishLexicon = modelManager.findLexiconFile(spec)
                        val lexiconPath = englishLexicon?.absolutePath ?: modelManager.findLexiconPath(spec)
                        // #region agent log
                        Log.i("CORE_A11Y_DBG", "kokoro lexicon=${englishLexicon?.name ?: "all"} dict=off")
                        // #endregion
                        OfflineTtsModelConfig(
                            kokoro = OfflineTtsKokoroModelConfig(
                                model = modelFile.absolutePath,
                                voices = voicesFile.absolutePath,
                                tokens = tokensFile.absolutePath,
                                dataDir = dataDir?.absolutePath ?: "",
                                dictDir = "",
                                lexicon = lexiconPath,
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

                val ttsConfig = OfflineTtsConfig(
                    model = modelConfig,
                    maxNumSentences = 1
                )
                var engineReady = false
                SherpaNativeGate.withLock {
                    synchronized(nativeLock) {
                        if (released) return@withLock
                        val created = OfflineTts(assetManager = null, config = ttsConfig)
                        offlineTts = created
                        isInitialized = true
                        if (released) return@withLock
                        val warmupStarted = SystemClock.elapsedRealtime()
                        created.generate(
                            text = "This is a short sentence used to prepare the voice before reading.",
                            sid = spec.speakerId,
                            speed = 1.0f
                        )
                        // #region agent log
                        Log.i("CORE_A11Y_DBG", "neural warmup ms=${SystemClock.elapsedRealtime() - warmupStarted}")
                        // #endregion
                        engineReady = true
                    }
                }
                if (!engineReady || released) {
                    return@launch
                }

                withContext(Dispatchers.Main) {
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
                }
                Log.i(TAG, "Initialized Sherpa ONNX TTS successfully with ${spec.id}")

                val pendingIdx = pendingPlayStartIndex
                if (pendingIdx != null && currentNodes.isNotEmpty()) {
                    pendingPlayStartIndex = null
                    withContext(Dispatchers.Main) {
                        play(currentNodes, pendingIdx)
                    }
                }
                onComplete?.invoke()
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to load Sherpa ONNX native engine", t)
                SherpaNativeGate.withLock {
                    synchronized(nativeLock) {
                        releaseHeldEngineLocked()
                    }
                }
                withContext(Dispatchers.Main) {
                    _state.value = _state.value.copy(
                        isAvailable = false,
                        isBuffering = false,
                        errorMessage = "This voice is not available on this phone."
                    )
                }
            } finally {
                isInitializing = false
            }
        }
    }

    override fun setEnabled(enabled: Boolean) {
        if (!enabled) {
            stop()
        }
        _state.value = _state.value.copy(isEnabled = enabled)
    }

    override fun prepare(nodes: List<DocumentNode>) {
        if (nodes.isEmpty()) return
        currentNodes = nodes
        if (speechUnits.isEmpty()) {
            populateReadableUnits(nodes)
            if (activeUnitIndex < 0 && speechUnits.isNotEmpty()) {
                activeUnitIndex = 0
            }
        }
    }

    override fun play(nodes: List<DocumentNode>, startIndex: Int) {
        currentNodes = nodes
        if (!_state.value.isAvailable || !isInitialized) {
            if (modelManager.isModelDownloaded(currentModelSpec)) {
                pendingPlayStartIndex = startIndex
                _state.value = _state.value.copy(
                    isBuffering = true,
                    bufferingProgressText = "Preparing neural voice..."
                )
                if (!isInitializing) {
                    initializeEngine(currentModelSpec)
                }
                return
            }
            throw IllegalStateException("Neural voice model '${currentModelSpec.displayName}' is not installed or available.")
        }
        val sameNodes = (currentNodes === nodes || currentNodes == nodes) && speechUnits.isNotEmpty()
        currentNodes = nodes
        isPlaying = false
        synthesisJob?.cancel()
        synthesisJob = null
        playbackJob?.cancel()
        playbackJob = null
        stopAudioTrack()

        if (!sameNodes) {
            populateReadableUnits(nodes)
        }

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
            if (it != -1) it else (speechUnits.size - 1).coerceAtLeast(0)
        }

        activeUnitIndex = targetIndex
        startPipelinedPlayback(targetIndex)
    }

    override fun pause() {
        if (isPlaying || _state.value.isBuffering) {
            synthesisJob?.cancel()
            synthesisJob = null
            playbackJob?.cancel()
            playbackJob = null
            stopAudioTrack()
            isPlaying = false
            isPaused = true
            _state.value = _state.value.copy(
                isSpeaking = false,
                isPaused = true,
                isBuffering = false,
                bufferingProgressText = null
            )
        }
    }

    override fun resume() {
        if (isPaused && activeUnitIndex in speechUnits.indices) {
            startPipelinedPlayback(activeUnitIndex)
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
        stopAudioTrack()
        abandonAudioFocus()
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
        if (speechUnits.isEmpty() && currentNodes.isNotEmpty()) {
            populateReadableUnits(currentNodes)
        }
        if (speechUnits.isEmpty()) return
        val newIndex = (activeUnitIndex - step.coerceAtLeast(1)).coerceAtLeast(0)
        activeUnitIndex = newIndex
        if (isPlaying || _state.value.isSpeaking) {
            stopAudioTrack()
            startPipelinedPlayback(newIndex)
        } else {
            val targetUnit = speechUnits.getOrNull(newIndex)
            if (targetUnit != null) {
                _state.value = _state.value.copy(currentReadingIndex = targetUnit.nodeIndex)
            }
        }
    }

    override fun fastForward(step: Int) {
        if (speechUnits.isEmpty() && currentNodes.isNotEmpty()) {
            populateReadableUnits(currentNodes)
        }
        if (speechUnits.isEmpty()) return
        val newIndex = (activeUnitIndex + step.coerceAtLeast(1)).coerceAtMost(speechUnits.size - 1)
        activeUnitIndex = newIndex
        if (isPlaying || _state.value.isSpeaking) {
            stopAudioTrack()
            startPipelinedPlayback(newIndex)
        } else {
            val targetUnit = speechUnits.getOrNull(newIndex)
            if (targetUnit != null) {
                _state.value = _state.value.copy(currentReadingIndex = targetUnit.nodeIndex)
            }
        }
    }

    override fun seekToNode(nodeIndex: Int) {
        if (speechUnits.isEmpty() && currentNodes.isNotEmpty()) {
            populateReadableUnits(currentNodes)
        }
        if (speechUnits.isEmpty()) return
        val targetIndex = speechUnits.indexOfFirst { it.nodeIndex >= nodeIndex }.let {
            if (it != -1) it else (speechUnits.size - 1).coerceAtLeast(0)
        }
        activeUnitIndex = targetIndex
        if (isPlaying || _state.value.isSpeaking) {
            stopAudioTrack()
            startPipelinedPlayback(targetIndex)
        } else {
            val targetUnit = speechUnits.getOrNull(targetIndex)
            if (targetUnit != null) {
                _state.value = _state.value.copy(currentReadingIndex = targetUnit.nodeIndex)
            }
        }
    }

    override fun setRate(rate: Float) {
        val clampedRate = rate.coerceIn(0.75f, 2.0f)
        _state.value = _state.value.copy(rate = clampedRate)
        audioQueues.clear()
    }

    override fun setPitch(pitch: Float) {
        // Honest label: Neural models use inherent natural pitch
        _state.value = _state.value.copy(pitch = pitch)
    }

    override fun setVoice(voiceName: String) {
        val spec = TtsModelCatalog.getModel(voiceName)
        if (spec != null && (spec.id != currentModelSpec.id || !isInitialized)) {
            audioQueues.clear()
            initializeEngine(spec)
        }
    }

    override fun speakSample(sampleText: String) {
        if (!_state.value.isAvailable || !isInitialized) return
        stop()
        requestAudioFocus()

        playbackJob = scope.launch(Dispatchers.Default) {
            try {
                _state.value = _state.value.copy(isSpeaking = true, isPaused = false, isBuffering = false)
                val generated = synchronized(nativeLock) {
                    val tts = offlineTts ?: return@synchronized null
                    try {
                        tts.generate(sampleText, currentModelSpec.speakerId, _state.value.rate)
                    } catch (t: Throwable) {
                        Log.e(TAG, "Sample speech generation failed", t)
                        null
                    }
                }
                if (generated != null && generated.samples.isNotEmpty()) {
                    playAudioSamples(generated.samples, generated.sampleRate, isPreview = true)
                }
            } catch (_: CancellationException) {
            } catch (t: Throwable) {
                Log.e(TAG, "Sample speech failed", t)
            } finally {
                _state.value = _state.value.copy(isSpeaking = false, isPaused = false)
                abandonAudioFocus()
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
        audioQueues.clear()
        if (currentNodes.isNotEmpty()) {
            val oldNodeIndex = if (activeUnitIndex in speechUnits.indices) speechUnits[activeUnitIndex].nodeIndex else 0
            populateReadableUnits(currentNodes)
            activeUnitIndex = speechUnits.indexOfFirst { it.nodeIndex >= oldNodeIndex }.coerceAtLeast(0)
        }
    }

    override fun release() {
        if (released) return
        released = true
        stop()
        audioQueues.clear()
        scheduleSherpaNativeRelease(
            nativeLock = nativeLock,
            releaseEngine = { releaseHeldEngineLocked() },
            afterNativeRelease = { releaseAudioTrack() }
        )
    }

    private fun releaseHeldEngineLocked() {
        val engine = offlineTts
        offlineTts = null
        isInitialized = false
        try {
            engine?.release()
        } catch (_: Exception) {}
    }

    private fun countProcessedPages(): Int {
        if (pageUnitMap.isEmpty()) return 0
        var count = 0
        for ((_, units) in pageUnitMap) {
            var allCached = true
            for (idx in units) {
                if (audioQueues[idx]?.isComplete() != true) {
                    allCached = false
                    break
                }
            }
            if (allCached) count++
        }
        return count
    }

    private fun populateReadableUnits(nodes: List<DocumentNode>) {
        readableUnits.clear()
        speechUnits.clear()
        audioQueues.clear()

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

            val speechTexts = AndroidTtsController.speechTextsFor(
                node = node,
                announceHeadings = announceHeadings,
                announcePageBreaks = announcePageBreaks,
                tableLinearizationMode = tableLinearizationMode
            )

            for (speechText in speechTexts) {
                if (speechText.isBlank()) continue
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
        foldPageAnnouncements()
        pageUnitMap = speechUnits.groupBy({ it.pageNumber }, { it.unitIndex })
    }

    private fun foldPageAnnouncements() {
        val foldedPairs = AndroidTtsController.foldPageAnnouncements(
            speechUnits.map { it.nodeIndex to it.text }
        )
        if (foldedPairs.size == speechUnits.size) return
        val byTextAndNode = speechUnits.associateBy { it.nodeIndex to it.text }
        speechUnits.clear()
        readableUnits.clear()
        foldedPairs.forEachIndexed { unitIndex, (nodeIndex, text) ->
            val source = byTextAndNode[nodeIndex to text.substringAfter(". ", text)]
            speechUnits.add(
                NeuralSpeechUnit(
                    unitIndex = unitIndex,
                    nodeIndex = nodeIndex,
                    text = text,
                    pageNumber = source?.pageNumber ?: 1
                )
            )
            readableUnits.add(nodeIndex to text)
        }
    }

    private fun startPipelinedPlayback(startUnitIndex: Int) {
        synthesisJob?.cancel()
        playbackJob?.cancel()
        stopAudioTrack()
        isPlaying = true
        isPaused = false
        activeUnitIndex = startUnitIndex
        requestAudioFocus()

        val currentUnit = speechUnits.getOrNull(startUnitIndex)
        if (currentUnit == null) {
            stop()
            return
        }

        val readyQueue = audioQueues[currentUnit.unitIndex]
        val isFirstUnitReady = readyQueue != null && (readyQueue.hasPending() || readyQueue.isComplete())

        _state.value = _state.value.copy(
            isBuffering = !isFirstUnitReady,
            isSpeaking = isFirstUnitReady,
            isPaused = false,
            currentReadingIndex = currentUnit.nodeIndex,
            processedPages = countProcessedPages(),
            totalPages = totalDocumentPages,
            bufferingProgressText = if (isFirstUnitReady) null else "Preparing speech..."
        )

        launchSynthesisWorker(startUnitIndex)
        launchPlaybackLoop()
    }


    private fun generateUnitAudio(unit: NeuralSpeechUnit) {
        if (audioQueues.containsKey(unit.unitIndex)) return
        val queue = NeuralChunkQueue()
        audioQueues[unit.unitIndex] = queue
        val cleanText = sanitizeForSynthesis(unit.text)
        if (cleanText.isBlank()) {
            queue.markComplete()
            return
        }
        synchronized(nativeLock) {
            val tts = offlineTts
            if (tts == null) {
                queue.markComplete()
                return
            }
            try {
                val chunks = splitIntoSynthesisChunks(cleanText)
                for (chunk in chunks) {
                    val startedAt = SystemClock.elapsedRealtime()
                    val gen = tts.generate(
                        text = chunk,
                        sid = currentModelSpec.speakerId,
                        speed = _state.value.rate
                    )
                    val elapsedMs = SystemClock.elapsedRealtime() - startedAt
                    val audioMs = if (gen.sampleRate > 0) gen.samples.size * 1000L / gen.sampleRate else 0L
                    // #region agent log
                    Log.i(
                        "CORE_A11Y_DBG",
                        "neural chunk chars=${chunk.length} samples=${gen.samples.size} rate=${gen.sampleRate} synthMs=$elapsedMs audioMs=$audioMs"
                    )
                    // #endregion
                    queue.publish(gen.samples, gen.sampleRate)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Synthesis failed for unit ${unit.unitIndex}", t)
            } finally {
                queue.markComplete()
            }
        }
    }

    private fun launchSynthesisWorker(fromUnitIndex: Int) {
        synthesisJob?.cancel()
        synthesisJob = scope.launch(Dispatchers.Default) {
            try {
                // Priority 1: Synthesize active reading position if not already in cache
                if (activeUnitIndex in speechUnits.indices) {
                    val targetUnit = speechUnits[activeUnitIndex]
                    if (!audioQueues.containsKey(targetUnit.unitIndex)) {
                        generateUnitAudio(targetUnit)
                    }
                }

                // Priority 2: Lookahead sliding window (6 units ahead of active reading position)
                var nextUnitIdx = fromUnitIndex
                while (isPlaying && nextUnitIdx < speechUnits.size) {
                    while (nextUnitIdx > activeUnitIndex + 6 && isPlaying) {
                        kotlinx.coroutines.delay(100)
                    }
                    if (!isPlaying) break

                    val unit = speechUnits[nextUnitIdx]
                    if (!audioQueues.containsKey(unit.unitIndex)) {
                        generateUnitAudio(unit)
                    }
                    nextUnitIdx++
                }
            } catch (_: CancellationException) {
            } catch (t: Throwable) {
                Log.e(TAG, "Synthesis worker error", t)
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
                    val unit = speechUnits.getOrNull(activeUnitIndex) ?: break

                    // Memory management: evict stale audio units far behind active reading position
                    if (audioQueues.size > 40) {
                        val staleKeys = audioQueues.keys.filter { it < activeUnitIndex - 5 }
                        staleKeys.forEach { audioQueues.remove(it) }
                    }

                    var queue = audioQueues[unit.unitIndex]
                    if (queue == null || (!queue.hasPending() && !queue.isComplete())) {
                        withContext(Dispatchers.Main) {
                            _state.value = _state.value.copy(
                                isBuffering = true,
                                isSpeaking = false,
                                currentReadingIndex = unit.nodeIndex,
                                bufferingProgressText = "Buffering page ${unit.pageNumber}..."
                            )
                        }
                        var waitCount = 0
                        while ((queue == null || (!queue.hasPending() && !queue.isComplete())) && isPlaying && (synthesisJob?.isActive == true || waitCount < 50) && waitCount < 450) {
                            kotlinx.coroutines.delay(20)
                            queue = audioQueues[unit.unitIndex]
                            waitCount++
                        }
                        if ((queue == null || (!queue.hasPending() && !queue.isComplete())) && isPlaying) {
                            generateUnitAudio(unit)
                            queue = audioQueues[unit.unitIndex]
                        }
                    }

                    if (!isPlaying || queue == null) break

                    val processed = countProcessedPages()
                    withContext(Dispatchers.Main) {
                        _state.value = _state.value.copy(
                            isSpeaking = true,
                            isPaused = false,
                            isBuffering = false,
                            currentReadingIndex = unit.nodeIndex,
                            processedPages = processed,
                            bufferingProgressText = null
                        )
                    }

                    val isLast = activeUnitIndex >= speechUnits.size - 1
                    while (isPlaying && !queue.isDrained()) {
                        val chunk = queue.poll()
                        if (chunk == null) {
                            if (queue.isComplete()) break
                            kotlinx.coroutines.delay(20)
                            continue
                        }
                        val lastChunk = isLast && queue.isComplete() && !queue.hasPending()
                        playAudioSamples(
                            chunk,
                            queue.sampleRate,
                            isLastUnit = lastChunk,
                            drainTail = lastChunk
                        )
                    }

                    if (isPlaying) {
                        activeUnitIndex++
                    }
                }

                if (isPlaying && activeUnitIndex >= speechUnits.size) {
                    withContext(Dispatchers.Main) {
                        stop()
                    }
                }
            } catch (_: CancellationException) {
            } catch (t: Throwable) {
                Log.e(TAG, "Error in playback loop", t)
                withContext(Dispatchers.Main) {
                    stop()
                    _state.value = _state.value.copy(errorMessage = "Playback failed. Try again.")
                }
            } finally {
                stopAudioTrack()
            }
        }
    }

    private fun getOrCreateAudioTrack(sampleRate: Int): AudioTrack? {
        synchronized(audioTrackLock) {
            if (activeAudioTrack != null && currentSampleRate == sampleRate && activeAudioTrack?.state == AudioTrack.STATE_INITIALIZED) {
                return activeAudioTrack
            }

            try {
                activeAudioTrack?.stop()
                activeAudioTrack?.release()
            } catch (_: Exception) {}
            activeAudioTrack = null

            val minBufSize = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT
            )
            if (minBufSize <= 0) return null

            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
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
                    .setBufferSizeInBytes(minBufSize.coerceAtLeast(32768))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to build AudioTrack", e)
                return null
            }

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                try { track.release() } catch (_: Exception) {}
                return null
            }

            try {
                track.play()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start AudioTrack", e)
                try { track.release() } catch (_: Exception) {}
                return null
            }

            activeAudioTrack = track
            currentSampleRate = sampleRate
            return track
        }
    }

    private fun stopAudioTrack() {
        synchronized(audioTrackLock) {
            try {
                activeAudioTrack?.pause()
                activeAudioTrack?.flush()
            } catch (_: Exception) {}
        }
    }

    private fun releaseAudioTrack() {
        synchronized(audioTrackLock) {
            try {
                activeAudioTrack?.stop()
                activeAudioTrack?.flush()
                activeAudioTrack?.release()
            } catch (_: Exception) {}
            activeAudioTrack = null
            currentSampleRate = 0
        }
    }

    private suspend fun playAudioSamples(
        samples: FloatArray,
        sampleRate: Int,
        isPreview: Boolean = false,
        isLastUnit: Boolean = false,
        drainTail: Boolean = true
    ) = withContext(Dispatchers.IO) {
        if (samples.isEmpty()) return@withContext

        val track = getOrCreateAudioTrack(sampleRate) ?: return@withContext

        try {
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                track.play()
            }
        } catch (_: Exception) {}

        try {
            var offset = 0
            while (offset < samples.size && (isPlaying || isPreview)) {
                val toWrite = minOf(4096, samples.size - offset)
                val written = try {
                    synchronized(audioTrackLock) {
                        if (activeAudioTrack === track && track.state == AudioTrack.STATE_INITIALIZED && (isPlaying || isPreview)) {
                            track.write(samples, offset, toWrite, AudioTrack.WRITE_NON_BLOCKING)
                        } else -1
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "AudioTrack write exception", e)
                    -1
                }
                if (written > 0) {
                    offset += written
                } else if (written == 0 && (isPlaying || isPreview)) {
                    kotlinx.coroutines.delay(10)
                } else {
                    break
                }
            }

            // Wait for buffer to drain to prevent activeUnitIndex and visual highlighting from racing ahead of audio output.
            if (drainTail && (isPlaying || isPreview)) {
                val remainingSamples = minOf(samples.size, 32768 / 4)
                val tailDrainMs = ((remainingSamples.toDouble() / sampleRate) * 1000).toLong().coerceIn(40L, 350L)
                kotlinx.coroutines.delay(tailDrainMs)
            }
        } finally {
            val isCancelled = !currentCoroutineContext().isActive
            if (isPreview || !isPlaying || isLastUnit || isCancelled) {
                stopAudioTrack()
            }
        }
    }
}
