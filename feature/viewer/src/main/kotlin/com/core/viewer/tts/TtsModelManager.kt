package com.core.viewer.tts

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * State representing model availability and download progress.
 */
sealed class ModelDownloadState {
    object NotDownloaded : ModelDownloadState()
    data class Downloading(val progressPercent: Int, val bytesDownloaded: Long, val totalBytes: Long) : ModelDownloadState()
    object Extracting : ModelDownloadState()
    object Downloaded : ModelDownloadState()
    data class Error(val message: String) : ModelDownloadState()
}

/**
 * Manages downloading, extracting, and verifying on-device TTS model packages.
 * Files are kept strictly in app-private storage (`filesDir/tts_models/`).
 */
class TtsModelManager(
    private val context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "TtsModelManager"
    }

    private val _downloadStates = MutableStateFlow<Map<String, ModelDownloadState>>(emptyMap())
    val downloadStates: StateFlow<Map<String, ModelDownloadState>> = _downloadStates.asStateFlow()

    private val activeDownloadJobs = mutableMapOf<String, Job>()

    init {
        // Initialize state for all catalog models
        refreshAllStates()
    }

    fun refreshAllStates() {
        val currentMap = mutableMapOf<String, ModelDownloadState>()
        TtsModelCatalog.ALL_MODELS.forEach { spec ->
            currentMap[spec.id] = if (isModelDownloaded(spec)) {
                ModelDownloadState.Downloaded
            } else {
                ModelDownloadState.NotDownloaded
            }
        }
        _downloadStates.value = currentMap
    }

    fun isModelDownloaded(spec: TtsModelSpec): Boolean {
        val modelDir = spec.getModelDir(context)
        if (!modelDir.exists() || !modelDir.isDirectory) return false

        val hasOnnx = findModelFile(spec) != null
        val hasTokens = findTokensFile(spec) != null
        val hasDataDir = findDataDir(spec) != null
        val hasDictDir = findDictDir(spec) != null

        return if (spec.engineType == TtsEngineType.NEURAL_KOKORO) {
            val hasVoices = findKokoroVoicesFile(spec) != null
            hasOnnx && hasTokens && hasVoices && (hasDataDir || hasDictDir)
        } else {
            hasOnnx && hasTokens && hasDataDir
        }
    }

    fun findModelFile(spec: TtsModelSpec): File? {
        val dir = spec.getModelDir(context)
        return if (dir.exists()) dir.walkTopDown().firstOrNull { it.isFile && it.extension.equals("onnx", ignoreCase = true) } else null
    }

    fun findTokensFile(spec: TtsModelSpec): File? {
        val dir = spec.getModelDir(context)
        return if (dir.exists()) dir.walkTopDown().firstOrNull { it.isFile && it.name.equals("tokens.txt", ignoreCase = true) } else null
    }

    fun findDataDir(spec: TtsModelSpec): File? {
        val dir = spec.getModelDir(context)
        if (dir.exists()) {
            val local = dir.walkTopDown().firstOrNull { it.isDirectory && it.name.equals("espeak-ng-data", ignoreCase = true) }
            if (local != null) return local
        }
        val rootDir = File(context.filesDir, "tts_models")
        return if (rootDir.exists()) rootDir.walkTopDown().firstOrNull { it.isDirectory && it.name.equals("espeak-ng-data", ignoreCase = true) } else null
    }

    fun findKokoroVoicesFile(spec: TtsModelSpec): File? {
        val dir = spec.getModelDir(context)
        return if (dir.exists()) dir.walkTopDown().firstOrNull { it.isFile && (it.name.equals("voices.bin", ignoreCase = true) || it.name.endsWith(".bin", ignoreCase = true)) } else null
    }

    fun findDictDir(spec: TtsModelSpec): File? {
        val dir = spec.getModelDir(context)
        if (dir.exists()) {
            val local = dir.walkTopDown().firstOrNull { it.isDirectory && it.name.equals("dict", ignoreCase = true) }
            if (local != null) return local
        }
        val rootDir = File(context.filesDir, "tts_models")
        return if (rootDir.exists()) rootDir.walkTopDown().firstOrNull { it.isDirectory && it.name.equals("dict", ignoreCase = true) } else null
    }

    fun findLexiconPath(spec: TtsModelSpec): String {
        val dir = spec.getModelDir(context)
        if (!dir.exists()) return ""
        val lexiconFiles = dir.walkTopDown()
            .filter { it.isFile && it.name.startsWith("lexicon", ignoreCase = true) && it.extension.equals("txt", ignoreCase = true) }
            .toList()
        if (lexiconFiles.isEmpty()) return ""
        val sorted = lexiconFiles.sortedByDescending { it.name.contains("us-en", ignoreCase = true) || it.name.contains("en", ignoreCase = true) }
        return sorted.joinToString(",") { it.absolutePath }
    }

    fun findLexiconFile(spec: TtsModelSpec): File? {
        val dir = spec.getModelDir(context)
        if (!dir.exists()) return null
        val lexiconFiles = dir.walkTopDown().filter { it.isFile && it.name.startsWith("lexicon", ignoreCase = true) }.toList()
        return lexiconFiles.firstOrNull { it.name.contains("us-en", ignoreCase = true) }
            ?: lexiconFiles.firstOrNull { it.name.contains("en", ignoreCase = true) }
            ?: lexiconFiles.firstOrNull()
    }

    fun downloadModel(spec: TtsModelSpec) {
        if (activeDownloadJobs[spec.id]?.isActive == true) return

        val job = scope.launch(Dispatchers.IO) {
            updateState(spec.id, ModelDownloadState.Downloading(0, 0, spec.sizeBytes))
            val targetDir = spec.getModelDir(context)
            val tempArchive = File(context.cacheDir, "model_dl_${spec.id}.tar.bz2")

            try {
                // Check disk space
                val usableSpace = context.filesDir.usableSpace
                val requiredSpace = (spec.sizeBytes * 2.5).toLong()
                if (usableSpace < requiredSpace) {
                    throw IllegalStateException("Insufficient disk space. Needed ~${spec.estimatedSizeText}, but only ${usableSpace / (1024 * 1024)} MB available.")
                }

                // Download archive with redirect handling
                var currentUrl = spec.downloadUrl
                var connection: HttpURLConnection
                var redirects = 0
                val maxRedirects = 5

                while (true) {
                    val url = URL(currentUrl)
                    connection = (url.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15000
                        readTimeout = 60000
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "CORE-Accessible-Reader-Android")
                    }

                    val code = connection.responseCode
                    if (code in 300..399 && redirects < maxRedirects) {
                        val newLocation = connection.getHeaderField("Location")
                        if (!newLocation.isNullOrBlank()) {
                            currentUrl = newLocation
                            redirects++
                            connection.disconnect()
                            continue
                        }
                    }

                    if (code !in 200..299) {
                        throw IllegalStateException("Server returned HTTP $code")
                    }
                    break
                }

                val totalLength = if (connection.contentLengthLong > 0) connection.contentLengthLong else spec.sizeBytes
                var bytesReadTotal = 0L

                connection.inputStream.use { input ->
                    FileOutputStream(tempArchive).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        var read: Int
                        var lastReportedPercent = 0

                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            bytesReadTotal += read
                            val percent = if (totalLength > 0) ((bytesReadTotal * 100) / totalLength).toInt().coerceIn(0, 99) else 50
                            if (percent != lastReportedPercent) {
                                lastReportedPercent = percent
                                updateState(spec.id, ModelDownloadState.Downloading(percent, bytesReadTotal, totalLength))
                            }
                        }
                    }
                }

                // Extract archive
                updateState(spec.id, ModelDownloadState.Extracting)
                if (!targetDir.exists()) {
                    targetDir.mkdirs()
                }

                extractTarBz2(tempArchive, targetDir)

                // Verify extraction
                if (isModelDownloaded(spec)) {
                    updateState(spec.id, ModelDownloadState.Downloaded)
                    Log.i(TAG, "Successfully downloaded and verified model ${spec.id}")
                } else {
                    throw IllegalStateException("Archive extracted but model files (.onnx / tokens.txt) were not found.")
                }
            } catch (e: CancellationException) {
                Log.i(TAG, "Download cancelled for ${spec.id}")
                updateState(spec.id, ModelDownloadState.NotDownloaded)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to download model ${spec.id}", e)
                updateState(spec.id, ModelDownloadState.Error(e.localizedMessage ?: "Download failed"))
            } finally {
                if (tempArchive.exists()) {
                    tempArchive.delete()
                }
                activeDownloadJobs.remove(spec.id)
            }
        }

        activeDownloadJobs[spec.id] = job
    }

    fun cancelDownload(specId: String) {
        activeDownloadJobs[specId]?.cancel()
        activeDownloadJobs.remove(specId)
        updateState(specId, ModelDownloadState.NotDownloaded)
    }

    fun deleteModel(spec: TtsModelSpec): Boolean {
        cancelDownload(spec.id)
        val dir = spec.getModelDir(context)
        val success = if (dir.exists()) dir.deleteRecursively() else true
        updateState(spec.id, ModelDownloadState.NotDownloaded)
        return success
    }

    private fun extractTarBz2(archiveFile: File, targetDir: File) {
        val canonicalDest = targetDir.canonicalFile
        if (!canonicalDest.exists()) {
            canonicalDest.mkdirs()
        }

        FileInputStream(archiveFile).use { fileIn ->
            BufferedInputStream(fileIn).use { bufferedIn ->
                BZip2CompressorInputStream(bufferedIn).use { bzIn ->
                    TarArchiveInputStream(bzIn).use { tarIn ->
                        var entry = tarIn.nextEntry
                        while (entry != null) {
                            val cleanName = entry.name.replace('\\', '/').trimStart('/')
                            val normalizedRelativePath = normalizeArchiveEntryPath(cleanName)

                            if (normalizedRelativePath.isNotBlank()) {
                                val outputFile = File(canonicalDest, normalizedRelativePath)
                                if (!outputFile.canonicalFile.startsWith(canonicalDest)) {
                                    throw SecurityException("Zip slip detected in archive: ${entry.name}")
                                }

                                if (entry.isDirectory || cleanName.endsWith("/")) {
                                    outputFile.mkdirs()
                                } else {
                                    outputFile.parentFile?.mkdirs()
                                    FileOutputStream(outputFile).use { out ->
                                        val buf = ByteArray(16 * 1024)
                                        var len: Int
                                        while (tarIn.read(buf).also { len = it } != -1) {
                                            out.write(buf, 0, len)
                                        }
                                    }
                                }
                            }
                            entry = tarIn.nextEntry
                        }
                    }
                }
            }
        }
    }

    private fun normalizeArchiveEntryPath(rawName: String): String {
        val clean = rawName.replace('\\', '/').trimStart('/')
        val firstSlash = clean.indexOf('/')
        if (firstSlash != -1) {
            val firstSegment = clean.substring(0, firstSlash)
            if (firstSegment.startsWith("vits-") || firstSegment.startsWith("kokoro-") || firstSegment.contains("piper")) {
                return clean.substring(firstSlash + 1)
            }
        } else if (clean.startsWith("vits-") || clean.startsWith("kokoro-") || clean.contains("piper")) {
            return "" // Root archive folder itself
        }
        return clean
    }


    private fun updateState(specId: String, state: ModelDownloadState) {
        val current = _downloadStates.value.toMutableMap()
        current[specId] = state
        _downloadStates.value = current
    }
}
