package com.core.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

/**
 * Data class representing user customization preferences.
 */
data class UserPreferences(
    val fontScale: Float = 1.0f,
    val hapticsEnabled: Boolean = true,
    val ttsRate: Float = 1.0f,
    val ttsPitch: Float = 1.0f,
    val ttsEnabled: Boolean = false,
    val ttsVoiceName: String = "",
    val ttsNeuralVoiceName: String = "",
    val ttsSeekStep: Int = 1,
    val ttsAnnounceHeadings: Boolean = true,
    val ttsAnnouncePageBreaks: Boolean = true,
    val tableLinearizationMode: String = "ROW_WISE",
    val ttsEngine: String = "SYSTEM"
)

val Context.userPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(name = "core_user_preferences")

/**
 * High-performance, persistent user preferences repository backed by Jetpack DataStore.
 * Ensures font scale, haptics, TTS pitch/speed, and TTS enabled states survive app restart and process death.
 */
class UserPreferencesRepository(
    private val dataStore: DataStore<Preferences>
) {
    constructor(context: Context) : this(context.userPreferencesDataStore)

    companion object {
        val KEY_FONT_SCALE = floatPreferencesKey("font_scale")
        val KEY_HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val KEY_TTS_RATE = floatPreferencesKey("tts_rate")
        val KEY_TTS_PITCH = floatPreferencesKey("tts_pitch")
        val KEY_TTS_ENABLED = booleanPreferencesKey("tts_enabled")
        val KEY_TTS_VOICE_NAME = stringPreferencesKey("tts_voice_name")
        val KEY_TTS_NEURAL_VOICE_NAME = stringPreferencesKey("tts_neural_voice_name")
        val KEY_TTS_SEEK_STEP = intPreferencesKey("tts_seek_step")
        val KEY_TTS_ANNOUNCE_HEADINGS = booleanPreferencesKey("tts_announce_headings")
        val KEY_TTS_ANNOUNCE_PAGE_BREAKS = booleanPreferencesKey("tts_announce_page_breaks")
        val KEY_TABLE_LINEARIZATION_MODE = stringPreferencesKey("table_linearization_mode")
        val KEY_TTS_ENGINE = stringPreferencesKey("tts_engine")
    }

    val preferences: Flow<UserPreferences> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            UserPreferences(
                fontScale = prefs[KEY_FONT_SCALE] ?: 1.0f,
                hapticsEnabled = prefs[KEY_HAPTICS_ENABLED] ?: true,
                ttsRate = prefs[KEY_TTS_RATE] ?: 1.0f,
                ttsPitch = prefs[KEY_TTS_PITCH] ?: 1.0f,
                ttsEnabled = prefs[KEY_TTS_ENABLED] ?: false,
                ttsVoiceName = prefs[KEY_TTS_VOICE_NAME] ?: "",
                ttsNeuralVoiceName = prefs[KEY_TTS_NEURAL_VOICE_NAME] ?: "",
                ttsSeekStep = prefs[KEY_TTS_SEEK_STEP] ?: 1,
                ttsAnnounceHeadings = prefs[KEY_TTS_ANNOUNCE_HEADINGS] ?: true,
                ttsAnnouncePageBreaks = prefs[KEY_TTS_ANNOUNCE_PAGE_BREAKS] ?: true,
                tableLinearizationMode = prefs[KEY_TABLE_LINEARIZATION_MODE] ?: "ROW_WISE",
                ttsEngine = prefs[KEY_TTS_ENGINE] ?: "SYSTEM"
            )
        }

    suspend fun setFontScale(scale: Float) {
        dataStore.edit { prefs ->
            prefs[KEY_FONT_SCALE] = scale.coerceIn(0.8f, 1.8f)
        }
    }

    suspend fun setHapticsEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_HAPTICS_ENABLED] = enabled
        }
    }

    suspend fun setTtsRate(rate: Float) {
        dataStore.edit { prefs ->
            prefs[KEY_TTS_RATE] = rate.coerceIn(0.75f, 2.0f)
        }
    }

    suspend fun setTtsPitch(pitch: Float) {
        dataStore.edit { prefs ->
            prefs[KEY_TTS_PITCH] = pitch.coerceIn(0.8f, 1.5f)
        }
    }

    suspend fun setTtsEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_TTS_ENABLED] = enabled
        }
    }

    suspend fun setTtsVoiceName(voiceName: String) {
        dataStore.edit { prefs ->
            prefs[KEY_TTS_VOICE_NAME] = voiceName
        }
    }

    suspend fun setTtsNeuralVoiceName(voiceName: String) {
        dataStore.edit { prefs ->
            prefs[KEY_TTS_NEURAL_VOICE_NAME] = voiceName
        }
    }

    suspend fun setTtsSeekStep(step: Int) {
        dataStore.edit { prefs ->
            prefs[KEY_TTS_SEEK_STEP] = step.coerceIn(1, 5)
        }
    }

    suspend fun setTtsAnnounceHeadings(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_TTS_ANNOUNCE_HEADINGS] = enabled
        }
    }

    suspend fun setTtsAnnouncePageBreaks(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_TTS_ANNOUNCE_PAGE_BREAKS] = enabled
        }
    }

    suspend fun setTableLinearizationMode(mode: String) {
        dataStore.edit { prefs ->
            prefs[KEY_TABLE_LINEARIZATION_MODE] = mode
        }
    }

    suspend fun setTtsEngine(engine: String) {
        dataStore.edit { prefs ->
            prefs[KEY_TTS_ENGINE] = engine
        }
    }
}
