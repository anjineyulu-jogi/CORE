package com.core.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class UserPreferencesRepositoryTest {

    private lateinit var tempFile: File
    private lateinit var repository: UserPreferencesRepository
    private val testDispatcher = UnconfinedTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    @Before
    fun setup() {
        tempFile = File.createTempFile("datastore_test", ".preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = testScope,
            produceFile = { tempFile }
        )
        repository = UserPreferencesRepository(dataStore)
    }

    @After
    fun tearDown() {
        tempFile.delete()
    }

    @Test
    fun testDefaultPreferences() = testScope.runTest {
        val prefs = repository.preferences.first()
        assertEquals(1.0f, prefs.fontScale, 0.001f)
        assertTrue(prefs.hapticsEnabled)
        assertEquals(1.0f, prefs.ttsRate, 0.001f)
        assertEquals(1.0f, prefs.ttsPitch, 0.001f)
        assertFalse(prefs.ttsEnabled)
    }

    @Test
    fun testUpdatePreferences() = testScope.runTest {
        repository.setFontScale(1.4f)
        repository.setHapticsEnabled(false)
        repository.setTtsRate(1.25f)
        repository.setTtsPitch(0.9f)
        repository.setTtsEnabled(true)

        val prefs = repository.preferences.first()
        assertEquals(1.4f, prefs.fontScale, 0.001f)
        assertFalse(prefs.hapticsEnabled)
        assertEquals(1.25f, prefs.ttsRate, 0.001f)
        assertEquals(0.9f, prefs.ttsPitch, 0.001f)
        assertTrue(prefs.ttsEnabled)
    }

    @Test
    fun testSettingsSubgroupsCompleteness() {
        val subgroups = com.core.app.ui.settings.SettingsSubgroup.entries
        assertEquals("Expected exactly 7 settings subgroups", 7, subgroups.size)

        subgroups.forEach { subgroup ->
            assertTrue("Title must not be blank for ${subgroup.name}", subgroup.title.isNotBlank())
            assertTrue("Subtitle must not be blank for ${subgroup.name}", subgroup.subtitle.isNotBlank())
            org.junit.Assert.assertNotNull("Icon must be defined for ${subgroup.name}", subgroup.icon)
        }

        val names = subgroups.map { it.name }
        assertTrue(names.contains("VISUAL"))
        assertTrue(names.contains("HAPTICS"))
        assertTrue(names.contains("SPEECH"))
        assertTrue(names.contains("PLAYER"))
        assertTrue(names.contains("SCREEN_READER"))
        assertTrue(names.contains("DIAGNOSTICS"))
        assertTrue(names.contains("UPDATES"))
    }
}
