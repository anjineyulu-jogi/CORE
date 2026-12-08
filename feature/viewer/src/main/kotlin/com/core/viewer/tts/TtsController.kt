package com.core.viewer.tts

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.core.model.DocumentNode
import com.core.model.TableSpeech
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

data class TtsVoiceInfo(
    val name: String,
    val locale: String,
    val displayName: String,
    val languageCode: String = "",
    val languageDisplayName: String = "",
    val isDefault: Boolean = false
)

/**
 * UI State for the TextToSpeech engine and Reader controls.
 */
data class TtsUiState(
    val isAvailable: Boolean = true,
    val isEnabled: Boolean = false,
    val isSpeaking: Boolean = false,
    val isPaused: Boolean = false,
    val currentReadingIndex: Int = -1,
    val rate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val selectedVoiceName: String = "",
    val availableVoices: List<TtsVoiceInfo> = emptyList(),
    val errorMessage: String? = null,
    val currentEngine: String = "SYSTEM",
    val isBuffering: Boolean = false,
    val processedPages: Int = 0,
    val totalPages: Int = 0,
    val bufferingProgressText: String? = null
)

/**
 * Contract for Reader Text-To-Speech engine.
 */
interface TtsController {
    val state: StateFlow<TtsUiState>

    fun prepare(nodes: List<DocumentNode>) {}

    /**
     * The open document changed. Queued and in-progress speech from the previous
     * document must be dropped before anything from the new document is spoken.
     */
    fun onOpenDocumentChanged() {}

    fun setEnabled(enabled: Boolean)
    fun play(nodes: List<DocumentNode>, startIndex: Int = 0)
    fun pause()
    fun resume()
    fun stop()
    fun nextUnit()
    fun previousUnit()
    fun rewind(step: Int = 1)
    fun fastForward(step: Int = 1)
    fun seekToNode(nodeIndex: Int) {}
    fun setRate(rate: Float)
    fun setPitch(pitch: Float)
    fun setVoice(voiceName: String)
    fun speakSample(sampleText: String = "This is a test of the selected English voice.")
    fun configureStructureAnnouncements(announceHeadings: Boolean, announcePageBreaks: Boolean, tableMode: String = "ROW_WISE")
    fun release()
}

/**
 * Production implementation of [TtsController] wrapping [TextToSpeech].
 * Fully lifecycle-safe, handles speech advancement across [DocumentNode] units,
 * and adheres to TalkBack coexistence policies (opt-in, immediate silence on leave/disable).
 */
class AndroidTtsController(
    context: Context,
    private val scope: CoroutineScope
) : TtsController, TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private var textToSpeech: TextToSpeech? = null
    private var isInitialized = false

    private val _state = MutableStateFlow(TtsUiState())
    override val state: StateFlow<TtsUiState> = _state.asStateFlow()

    private var currentNodes: List<DocumentNode> = emptyList()
    private val openDocument = OpenDocumentSpeech()
    private val readableUnits = mutableListOf<Pair<Int, String>>() // (nodeIndex, textToSpeak)
    private var activeUnitIndex: Int = -1
    private var queuedThrough: Int = -1
    private var isPreviewingSample: Boolean = false
    private var isDocumentPlaying: Boolean = false
    private var isSeeking: Boolean = false
    private var isPausing: Boolean = false
    private var currentUtteranceId: String? = null
    @Volatile
    private var cachedVoicesByName: Map<String, Voice> = emptyMap()

    init {
        try {
            textToSpeech = TextToSpeech(appContext, this)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to instantiate TextToSpeech", e)
            _state.value = _state.value.copy(
                isAvailable = false,
                errorMessage = "Speech is not available on this phone."
            )
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val tts = textToSpeech
            if (tts == null) {
                _state.value = _state.value.copy(isAvailable = false)
                return
            }

            val langResult = tts.setLanguage(Locale.getDefault())
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                Log.w(TAG, "Default language not supported by TTS. Attempting Locale.US fallback.")
                val usResult = tts.setLanguage(Locale.US)
                if (usResult == TextToSpeech.LANG_MISSING_DATA || usResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                    _state.value = _state.value.copy(
                        isAvailable = false,
                        errorMessage = "Voice data is missing. Add a voice in the phone's settings."
                    )
                    return
                }
            }

            tts.setSpeechRate(_state.value.rate)
            tts.setPitch(_state.value.pitch)

            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (isStaleDocumentUtterance(utteranceId)) return
                    val isDocumentUtterance = openDocument.acceptsUtterance(utteranceId)
                    if (isDocumentUtterance) {
                        currentUtteranceId = utteranceId
                    } else if (utteranceId != currentUtteranceId && utteranceId != "sample_preview") {
                        return
                    }
                    isSeeking = false
                    isPausing = false
                    scope.launch(Dispatchers.Main) {
                        if (utteranceId == "sample_preview") {
                            _state.value = _state.value.copy(isSpeaking = true, isPaused = false)
                        } else if (openDocument.acceptsUtterance(utteranceId)) {
                            val unitIdx = utteranceId?.let { openDocument.unitIndexFromUtterance(it) }
                            val nodeIdx = unitIdx?.let { readableUnits.getOrNull(it)?.first }
                                ?: nodeIndexFromUtterance(utteranceId)
                                ?: readableUnits.getOrNull(activeUnitIndex)?.first
                                ?: activeUnitIndex
                            _state.value = _state.value.copy(
                                isSpeaking = true,
                                isPaused = false,
                                currentReadingIndex = nodeIdx
                            )
                        }
                    }
                }

                override fun onDone(utteranceId: String?) {
                    if (isStaleDocumentUtterance(utteranceId)) return
                    val isDocumentUtterance = openDocument.acceptsUtterance(utteranceId)
                    if (!isDocumentUtterance && utteranceId != currentUtteranceId && utteranceId != "sample_preview") return
                    scope.launch(Dispatchers.Main) {
                        if (utteranceId == "sample_preview") {
                            isPreviewingSample = false
                            _state.value = _state.value.copy(isSpeaking = false, isPaused = false)
                        } else if (openDocument.acceptsUtterance(utteranceId)) {
                            if (!isPreviewingSample && isDocumentPlaying) {
                                continueQueuedUnit(utteranceId!!)
                            }
                        }
                    }
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (isStaleDocumentUtterance(utteranceId)) return
                    if (utteranceId != currentUtteranceId && utteranceId != "sample_preview") return
                    scope.launch(Dispatchers.Main) {
                        if (isStaleDocumentUtterance(utteranceId)) return@launch
                        if (utteranceId == "sample_preview") {
                            isPreviewingSample = false
                        }
                        if (!isSeeking && !isPausing) {
                            isDocumentPlaying = false
                            _state.value = _state.value.copy(isSpeaking = false, isPaused = false)
                        }
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (isStaleDocumentUtterance(utteranceId)) return
                    if (utteranceId != currentUtteranceId && utteranceId != "sample_preview") return
                    scope.launch(Dispatchers.Main) {
                        if (isStaleDocumentUtterance(utteranceId)) return@launch
                        if (utteranceId == "sample_preview") {
                            isPreviewingSample = false
                        }
                        if (!isSeeking) {
                            _state.value = _state.value.copy(isSpeaking = false, isPaused = false)
                        }
                    }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (isStaleDocumentUtterance(utteranceId)) return
                    if (utteranceId != currentUtteranceId && utteranceId != "sample_preview") return
                    Log.w(TAG, "TTS utterance error: $errorCode for $utteranceId")
                    scope.launch(Dispatchers.Main) {
                        if (isStaleDocumentUtterance(utteranceId)) return@launch
                        if (utteranceId == "sample_preview") {
                            isPreviewingSample = false
                        }
                        if (!isSeeking) {
                            _state.value = _state.value.copy(isSpeaking = false, isPaused = false)
                        }
                    }
                }
            })

            val defaultVoiceObj = try { tts.defaultVoice ?: tts.voice } catch (_: Exception) { null }
            val defaultLocale = try { defaultVoiceObj?.locale ?: tts.language ?: Locale.getDefault() } catch (_: Exception) { Locale.getDefault() }
            val defaultVoiceName = defaultVoiceObj?.name ?: ""
            val currentRate = _state.value.rate
            val currentPitch = _state.value.pitch

            isInitialized = true
            tts.setSpeechRate(currentRate)
            tts.setPitch(currentPitch)

            // Map and sort potentially hundreds of system voices off the Main Thread so Activity
            // recreation / rotation never blocks FocusEvent or input dispatching.
            scope.launch(Dispatchers.Default) {
                val rawVoices = try {
                    tts.voices?.toList().orEmpty()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to load voices from engine", e)
                    emptyList()
                }
                val displayLocale = Locale.getDefault()
                val byName = HashMap<String, Voice>(rawVoices.size)
                val systemVoices = rawVoices.map { voice ->
                    byName[voice.name] = voice
                    val loc = voice.locale ?: displayLocale
                    val langTag = loc.toLanguageTag()
                    val langDisplay = loc.getDisplayName(displayLocale).ifBlank { loc.displayLanguage }
                    val country = loc.displayCountry.ifBlank { loc.country.ifBlank { "Standard" } }
                    val variant = voice.name.substringAfterLast("-", voice.name)
                    val isDef = voice.name == defaultVoiceName || (defaultVoiceName.isBlank() && loc.language.equals(defaultLocale.language, ignoreCase = true) && loc.country.equals(defaultLocale.country, ignoreCase = true))
                    TtsVoiceInfo(
                        name = voice.name,
                        locale = langTag,
                        displayName = if (isDef) "$country ($variant) [System Default]" else "$country ($variant)",
                        languageCode = loc.language,
                        languageDisplayName = langDisplay,
                        isDefault = isDef
                    )
                }.sortedWith(
                    compareByDescending<TtsVoiceInfo> { it.isDefault }
                        .thenByDescending { it.languageCode.equals(defaultLocale.language, ignoreCase = true) }
                        .thenBy { it.languageDisplayName }
                        .thenBy { it.displayName }
                )

                val finalVoices = if (systemVoices.isNotEmpty()) {
                    systemVoices
                } else {
                    listOf(
                        TtsVoiceInfo(
                            name = "",
                            locale = defaultLocale.toLanguageTag(),
                            displayName = "Default System Voice",
                            languageCode = defaultLocale.language,
                            languageDisplayName = defaultLocale.getDisplayName(displayLocale),
                            isDefault = true
                        )
                    )
                }

                withContext(Dispatchers.Main) {
                    if (!isInitialized || textToSpeech !== tts) return@withContext
                    cachedVoicesByName = byName
                    val initialVoice = if (_state.value.selectedVoiceName.isNotBlank() && finalVoices.any { it.name == _state.value.selectedVoiceName }) {
                        _state.value.selectedVoiceName
                    } else {
                        defaultVoiceName.ifBlank { finalVoices.firstOrNull()?.name ?: "" }
                    }
                    if (initialVoice.isNotBlank()) {
                        byName[initialVoice]?.let { v ->
                            try {
                                tts.voice = v
                                tts.language = v.locale
                            } catch (_: Exception) {}
                        }
                    }
                    _state.value = _state.value.copy(
                        isAvailable = true,
                        availableVoices = finalVoices,
                        selectedVoiceName = initialVoice
                    )
                    Log.i(TAG, "TextToSpeech engine initialized successfully with ${finalVoices.size} voices (default: $initialVoice).")
                }
            }
        } else {
            Log.e(TAG, "TextToSpeech initialization failed with status: $status")
            _state.value = _state.value.copy(
                isAvailable = false,
                errorMessage = "Speech could not start."
            )

        }
    }

    override fun setEnabled(enabled: Boolean) {
        if (!enabled) {
            stop()
        }
        _state.value = _state.value.copy(isEnabled = enabled)
    }

    override fun onOpenDocumentChanged() {
        openDocument.onDocumentChanged()
        stop()
        readableUnits.clear()
        currentNodes = emptyList()
        activeUnitIndex = -1
        queuedThrough = -1
    }

    override fun prepare(nodes: List<DocumentNode>) {
        if (nodes.isEmpty()) return
        if (isDifferentDocument(nodes)) {
            onOpenDocumentChanged()
        }
        bindReadableUnits(nodes)
        if (activeUnitIndex < 0 && readableUnits.isNotEmpty()) {
            activeUnitIndex = 0
        }
    }

    override fun play(nodes: List<DocumentNode>, startIndex: Int) {
        if (!_state.value.isAvailable) return
        if (isDifferentDocument(nodes)) {
            onOpenDocumentChanged()
        }
        isDocumentPlaying = true
        isPreviewingSample = false
        isPausing = false
        bindReadableUnits(nodes)

        if (readableUnits.isEmpty()) {
            _state.value = _state.value.copy(
                isSpeaking = false,
                isPaused = false,
                isBuffering = false,
                processedPages = 0,
                totalPages = 0,
                bufferingProgressText = null
            )
            isDocumentPlaying = false
            return
        }

        val calculatedTotalPages = nodes.filterIsInstance<DocumentNode.PageBreak>()
            .maxOfOrNull { it.totalPages } ?: 1

        _state.value = _state.value.copy(
            isBuffering = false,
            processedPages = calculatedTotalPages,
            totalPages = calculatedTotalPages,
            bufferingProgressText = null
        )

        // Determine starting unit index based on node startIndex
        val targetIndex = readableUnits.indexOfFirst { it.first >= startIndex }.let {
            if (it != -1) it else (readableUnits.size - 1).coerceAtLeast(0)
        }

        activeUnitIndex = targetIndex
        queuedThrough = -1
        isSeeking = true
        try {
            textToSpeech?.stop()
        } catch (_: Exception) {}
        speakCurrentUnit(TextToSpeech.QUEUE_FLUSH)
    }

    override fun pause() {
        isDocumentPlaying = false
        if (_state.value.isSpeaking) {
            isPausing = true
            isSeeking = false
            try {
                textToSpeech?.stop()
            } catch (_: Exception) {}
            _state.value = _state.value.copy(isSpeaking = false, isPaused = true, isBuffering = false)
        }
    }

    override fun resume() {
        isDocumentPlaying = true
        isPreviewingSample = false
        isPausing = false
        if (_state.value.isPaused && activeUnitIndex in readableUnits.indices) {
            speakCurrentUnit()
        } else if (readableUnits.isNotEmpty()) {
            activeUnitIndex = 0
            speakCurrentUnit()
        }
    }

    override fun stop() {
        isDocumentPlaying = false
        isPreviewingSample = false
        isSeeking = false
        isPausing = false
        currentUtteranceId = null
        queuedThrough = -1
        try {
            textToSpeech?.stop()
        } catch (_: Exception) {}
        _state.value = _state.value.copy(
            isSpeaking = false,
            isPaused = false,
            currentReadingIndex = -1,
            isBuffering = false,
            bufferingProgressText = null
        )
    }

    override fun nextUnit() {
        advanceToNextUnit(autoPlay = true)
    }

    override fun previousUnit() {
        if (readableUnits.isEmpty()) return
        isSeeking = true
        isPausing = false
        queuedThrough = -1
        try {
            textToSpeech?.stop()
        } catch (_: Exception) {}
        activeUnitIndex = (activeUnitIndex - 1).coerceAtLeast(0)
        speakCurrentUnit()
    }

    override fun rewind(step: Int) {
        if (readableUnits.isEmpty() && currentNodes.isNotEmpty()) {
            populateReadableUnits(currentNodes)
        }
        if (readableUnits.isEmpty()) return
        val newIndex = (activeUnitIndex - step.coerceAtLeast(1)).coerceAtLeast(0)
        activeUnitIndex = newIndex
        val nodeIdx = readableUnits.getOrNull(activeUnitIndex)?.first ?: 0
        if (_state.value.isSpeaking) {
            isSeeking = true
            isDocumentPlaying = true
            speakCurrentUnit()
        } else {
            _state.value = _state.value.copy(currentReadingIndex = nodeIdx)
        }
    }

    override fun fastForward(step: Int) {
        if (readableUnits.isEmpty() && currentNodes.isNotEmpty()) {
            populateReadableUnits(currentNodes)
        }
        if (readableUnits.isEmpty()) return
        val newIndex = (activeUnitIndex + step.coerceAtLeast(1)).coerceAtMost(readableUnits.size - 1)
        activeUnitIndex = newIndex
        val nodeIdx = readableUnits.getOrNull(activeUnitIndex)?.first ?: 0
        if (_state.value.isSpeaking) {
            isSeeking = true
            isDocumentPlaying = true
            speakCurrentUnit()
        } else {
            _state.value = _state.value.copy(currentReadingIndex = nodeIdx)
        }
    }

    override fun seekToNode(nodeIndex: Int) {
        if (readableUnits.isEmpty() && currentNodes.isNotEmpty()) {
            populateReadableUnits(currentNodes)
        }
        if (readableUnits.isEmpty()) return
        val targetIndex = readableUnits.indexOfFirst { it.first >= nodeIndex }.let {
            if (it != -1) it else (readableUnits.size - 1).coerceAtLeast(0)
        }
        activeUnitIndex = targetIndex
        if (_state.value.isSpeaking) {
            isSeeking = true
            isDocumentPlaying = true
            speakCurrentUnit()
        } else {
            _state.value = _state.value.copy(currentReadingIndex = nodeIndex)
        }
    }

    override fun setVoice(voiceName: String) {
        _state.value = _state.value.copy(selectedVoiceName = voiceName)
        if (isInitialized && voiceName.isNotBlank()) {
            try {
                val voice = cachedVoicesByName[voiceName] ?: textToSpeech?.voices?.firstOrNull { it.name == voiceName }
                if (voice != null) {
                    textToSpeech?.voice = voice
                    textToSpeech?.language = voice.locale
                    Log.i(TAG, "TTS voice set to: ${voice.name} (${voice.locale})")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to set TTS voice: $voiceName", e)
            }
        }
    }

    override fun speakSample(sampleText: String) {
        if (!isInitialized) return
        isDocumentPlaying = false
        isPreviewingSample = true
        isPausing = false
        isSeeking = false
        try {
            textToSpeech?.stop()
        } catch (_: Exception) {}
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        textToSpeech?.speak(sampleText, TextToSpeech.QUEUE_FLUSH, params, "sample_preview")
    }


    override fun setRate(rate: Float) {
        val safeRate = rate.coerceIn(0.75f, 2.0f)
        _state.value = _state.value.copy(rate = safeRate)
        if (isInitialized) {
            textToSpeech?.setSpeechRate(safeRate)
        }
    }

    override fun setPitch(pitch: Float) {
        val safePitch = pitch.coerceIn(0.8f, 1.5f)
        _state.value = _state.value.copy(pitch = safePitch)
        if (isInitialized) {
            textToSpeech?.setPitch(safePitch)
        }
    }

    override fun release() {
        stop()
        try {
            textToSpeech?.shutdown()
        } catch (_: Exception) {}
        textToSpeech = null
        isInitialized = false
    }

    private fun speakCurrentUnit(queueMode: Int = TextToSpeech.QUEUE_FLUSH) {
        if (!isInitialized || activeUnitIndex !in readableUnits.indices) {
            _state.value = _state.value.copy(isSpeaking = false, isPaused = false)
            return
        }
        if (queueMode == TextToSpeech.QUEUE_ADD && activeUnitIndex <= queuedThrough) return

        val (nodeIdx, text) = readableUnits[activeUnitIndex]
        val chunks = splitUtteranceChunks(text, maxSpeechInputLimit())
        if (chunks.isEmpty()) {
            _state.value = _state.value.copy(isSpeaking = false, isPaused = false)
            return
        }

        val baseUtteranceId = openDocument.utteranceId(activeUnitIndex, nodeIdx)
        val firstChunkId = chunkUtteranceId(baseUtteranceId, 0, chunks.size)
        if (queueMode == TextToSpeech.QUEUE_FLUSH) {
            currentUtteranceId = firstChunkId
            queuedThrough = activeUnitIndex
        }

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }

        var firstResult: Int? = null
        chunks.forEachIndexed { chunkIndex, chunkText ->
            val chunkId = chunkUtteranceId(baseUtteranceId, chunkIndex, chunks.size)
            val chunkQueueMode = if (chunkIndex == 0) queueMode else TextToSpeech.QUEUE_ADD
            val result = textToSpeech?.speak(
                chunkText,
                chunkQueueMode,
                params,
                chunkId
            )
            if (chunkIndex == 0) {
                firstResult = result
            }
        }

        if (firstResult == TextToSpeech.SUCCESS) {
            if (queueMode == TextToSpeech.QUEUE_ADD) {
                queuedThrough = activeUnitIndex
            } else {
                _state.value = _state.value.copy(
                    isSpeaking = true,
                    isPaused = false,
                    currentReadingIndex = nodeIdx
                )
            }
            if (queueMode == TextToSpeech.QUEUE_FLUSH && isDocumentPlaying) {
                val upcoming = activeUnitIndex + 1
                if (upcoming in readableUnits.indices && upcoming > queuedThrough) {
                    val saved = activeUnitIndex
                    activeUnitIndex = upcoming
                    speakCurrentUnit(TextToSpeech.QUEUE_ADD)
                    activeUnitIndex = saved
                }
            }
        } else {
            Log.w(TAG, "speak() call returned error code: $firstResult")
            _state.value = _state.value.copy(isSpeaking = false, isPaused = false)
        }
    }

    private fun continueQueuedUnit(finishedUtteranceId: String) {
        val finishedUnit = openDocument.unitIndexFromUtterance(finishedUtteranceId) ?: return
        if (finishedUnit < activeUnitIndex) return
        val (chunkIndex, totalChunks) = chunkInfoFromUtterance(finishedUtteranceId)
        if (chunkIndex < totalChunks - 1) {
            // More chunks of this same unit are still queued; keep active node highlight synced.
            val nodeIdx = readableUnits.getOrNull(finishedUnit)?.first ?: return
            _state.value = _state.value.copy(
                isSpeaking = true,
                isPaused = false,
                currentReadingIndex = nodeIdx
            )
            return
        }
        if (finishedUnit < readableUnits.lastIndex) {
            activeUnitIndex = finishedUnit + 1
            _state.value = _state.value.copy(
                isSpeaking = true,
                isPaused = false,
                currentReadingIndex = readableUnits[activeUnitIndex].first
            )
            val upcoming = activeUnitIndex + 1
            if (upcoming in readableUnits.indices && upcoming > queuedThrough) {
                val saved = activeUnitIndex
                activeUnitIndex = upcoming
                speakCurrentUnit(TextToSpeech.QUEUE_ADD)
                activeUnitIndex = saved
            }
        } else {
            isDocumentPlaying = false
            _state.value = _state.value.copy(
                isSpeaking = false,
                isPaused = false,
                currentReadingIndex = -1
            )
        }
    }

    private fun advanceToNextUnit(autoPlay: Boolean) {
        if (readableUnits.isEmpty()) return
        queuedThrough = -1
        isSeeking = autoPlay
        isPausing = !autoPlay
        try {
            textToSpeech?.stop()
        } catch (_: Exception) {}

        if (activeUnitIndex < readableUnits.size - 1) {
            activeUnitIndex++
            if (autoPlay) {
                speakCurrentUnit()
            } else {
                _state.value = _state.value.copy(
                    isSpeaking = false,
                    isPaused = true,
                    currentReadingIndex = readableUnits[activeUnitIndex].first
                )
            }
        } else {
            // Reached end of document
            isSeeking = false
            isPausing = false
            isDocumentPlaying = false
            _state.value = _state.value.copy(
                isSpeaking = false,
                isPaused = false,
                currentReadingIndex = -1
            )
        }
    }

    private var announceHeadings: Boolean = true
    private var announcePageBreaks: Boolean = true
    private var tableLinearizationMode: String = "ROW_WISE"

    override fun configureStructureAnnouncements(announceHeadings: Boolean, announcePageBreaks: Boolean, tableMode: String) {
        this.announceHeadings = announceHeadings
        this.announcePageBreaks = announcePageBreaks
        this.tableLinearizationMode = tableMode
        if (currentNodes.isNotEmpty()) {
            val oldNodeIndex = if (activeUnitIndex in readableUnits.indices) readableUnits[activeUnitIndex].first else 0
            val units = openDocument.rebind(currentNodes) { nodes ->
                buildReadableUnits(
                    nodes = nodes,
                    announceHeadings = announceHeadings,
                    announcePageBreaks = announcePageBreaks,
                    tableLinearizationMode = tableLinearizationMode
                )
            }
            readableUnits.clear()
            readableUnits.addAll(units)
            activeUnitIndex = readableUnits.indexOfFirst { it.first >= oldNodeIndex }.coerceAtLeast(0)
        }
    }

    private fun isDifferentDocument(nodes: List<DocumentNode>): Boolean {
        return currentNodes.isNotEmpty() && currentNodes !== nodes && currentNodes != nodes
    }

    private fun isStaleDocumentUtterance(utteranceId: String?): Boolean {
        return utteranceId?.startsWith(OpenDocumentSpeech.UTTERANCE_PREFIX) == true &&
            !openDocument.acceptsUtterance(utteranceId)
    }

    private fun bindReadableUnits(nodes: List<DocumentNode>) {
        val units = openDocument.unitsFor(nodes) { requested ->
            buildReadableUnits(
                nodes = requested,
                announceHeadings = announceHeadings,
                announcePageBreaks = announcePageBreaks,
                tableLinearizationMode = tableLinearizationMode
            )
        }
        currentNodes = nodes
        readableUnits.clear()
        readableUnits.addAll(units)
    }

    private fun populateReadableUnits(nodes: List<DocumentNode>) {
        readableUnits.clear()
        readableUnits.addAll(
            buildReadableUnits(
                nodes = nodes,
                announceHeadings = announceHeadings,
                announcePageBreaks = announcePageBreaks,
                tableLinearizationMode = tableLinearizationMode
            )
        )
    }

    companion object {
        private const val TAG = "AndroidTtsController"
        const val MAX_UTTERANCE_CHARS = 3500

        fun maxSpeechInputLimit(): Int {
            val platformLimit = try {
                TextToSpeech.getMaxSpeechInputLength()
            } catch (_: Throwable) {
                MAX_UTTERANCE_CHARS
            }
            return if (platformLimit > 0) minOf(platformLimit, MAX_UTTERANCE_CHARS) else MAX_UTTERANCE_CHARS
        }

        fun splitUtteranceChunks(text: String, maxChars: Int = MAX_UTTERANCE_CHARS): List<String> {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return emptyList()
            val limit = maxChars.coerceAtLeast(1)
            if (trimmed.length <= limit) return listOf(trimmed)

            val chunks = mutableListOf<String>()
            var start = 0
            while (start < trimmed.length) {
                while (start < trimmed.length && trimmed[start].isWhitespace()) start++
                if (start >= trimmed.length) break
                val remaining = trimmed.length - start
                if (remaining <= limit) {
                    chunks.add(trimmed.substring(start).trim())
                    break
                }
                val windowEnd = start + limit
                val splitEnd = findCleanSplitIndex(trimmed, start, windowEnd)
                val chunk = trimmed.substring(start, splitEnd).trim()
                if (chunk.isNotEmpty()) {
                    chunks.add(chunk)
                }
                start = splitEnd
            }
            return chunks
        }

        private fun findCleanSplitIndex(text: String, start: Int, windowEnd: Int): Int {
            for (i in (windowEnd - 1) downTo (start + 1)) {
                val c = text[i]
                if (c == '\n') {
                    return i + 1
                }
                if ((c == '.' || c == '!' || c == '?') && i + 1 < text.length && text[i + 1].isWhitespace()) {
                    return i + 1
                }
            }
            for (i in (windowEnd - 1) downTo (start + 1)) {
                if (text[i].isWhitespace()) {
                    return i
                }
            }
            return windowEnd
        }

        internal fun chunkUtteranceId(baseUtteranceId: String, chunkIndex: Int, totalChunks: Int): String {
            return if (totalChunks <= 1) baseUtteranceId else "${baseUtteranceId}_c_${chunkIndex}_$totalChunks"
        }

        internal fun chunkInfoFromUtterance(utteranceId: String?): Pair<Int, Int> {
            if (utteranceId == null) return 0 to 1
            val marker = "_c_"
            val idx = utteranceId.lastIndexOf(marker)
            if (idx == -1) return 0 to 1
            val parts = utteranceId.substring(idx + marker.length).split('_')
            val chunkIndex = parts.getOrNull(0)?.toIntOrNull() ?: return 0 to 1
            val totalChunks = parts.getOrNull(1)?.toIntOrNull() ?: return 0 to 1
            return chunkIndex to totalChunks.coerceAtLeast(1)
        }

        internal fun nodeIndexFromUtterance(utteranceId: String?): Int? {
            if (utteranceId == null || !utteranceId.startsWith(OpenDocumentSpeech.UTTERANCE_PREFIX)) return null
            return utteranceId.removePrefix(OpenDocumentSpeech.UTTERANCE_PREFIX)
                .split('_')
                .getOrNull(2)
                ?.toIntOrNull()
        }

        fun buildReadableUnits(
            nodes: List<DocumentNode>,
            announceHeadings: Boolean = true,
            announcePageBreaks: Boolean = true,
            tableLinearizationMode: String = "ROW_WISE"
        ): List<Pair<Int, String>> {
            val list = mutableListOf<Pair<Int, String>>()
            nodes.forEachIndexed { index, node ->
                speechTextsFor(
                    node = node,
                    announceHeadings = announceHeadings,
                    announcePageBreaks = announcePageBreaks,
                    tableLinearizationMode = tableLinearizationMode
                ).forEach { speechText ->
                    if (speechText.isNotBlank()) {
                        list.add(Pair(index, speechText))
                    }
                }
            }
            return foldPageAnnouncements(list)
        }

        private val pageAnnouncement = Regex("^Page \\d+ of \\d+$")

        fun foldPageAnnouncements(units: List<Pair<Int, String>>): List<Pair<Int, String>> {
            val folded = mutableListOf<Pair<Int, String>>()
            var index = 0
            while (index < units.size) {
                val current = units[index]
                val following = units.getOrNull(index + 1)
                if (following != null && pageAnnouncement.matches(current.second)) {
                    folded.add(following.first to "${current.second}. ${following.second}")
                    index += 2
                } else {
                    folded.add(current)
                    index += 1
                }
            }
            return folded
        }

        fun speechTextsFor(
            node: DocumentNode,
            announceHeadings: Boolean = true,
            announcePageBreaks: Boolean = true,
            tableLinearizationMode: String = "ROW_WISE"
        ): List<String> {
            val speechText = when (node) {
                is DocumentNode.Heading -> {
                    if (announceHeadings) "Heading Level ${node.level}: ${node.text}" else node.text
                }
                is DocumentNode.Paragraph -> node.text.takeIf { it.isNotBlank() }
                is DocumentNode.ListItem -> "Item ${node.itemIndex}. ${node.text}"
                is DocumentNode.Link -> "Link: ${node.text}"
                is DocumentNode.Image -> "Image: ${node.contentDescription}"
                is DocumentNode.Table -> null
                is DocumentNode.PageBreak -> {
                    if (announcePageBreaks) "Page ${node.pageNumber} of ${node.totalPages}" else null
                }
            }
            return if (node is DocumentNode.Table) {
                TableSpeech.speechParts(node, tableLinearizationMode)
            } else {
                listOfNotNull(speechText)
            }
        }

        fun linearizeTableRowWise(table: DocumentNode.Table): String = TableSpeech.linearizeRowWise(table)

        fun linearizeTableColumnWise(table: DocumentNode.Table): String = TableSpeech.linearizeColumnWise(table)
    }
}
