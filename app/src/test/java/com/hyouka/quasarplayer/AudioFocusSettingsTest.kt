package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.ui.settings.SettingsRepository
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.lang.reflect.Modifier

class AudioFocusSettingsTest {

    @Test
    fun testSettingsRepository_hasIgnoreAudioFocusMethods() {
        val repoClass = SettingsRepository::class.java

        // Verify getter flow exists
        val flowMethod = repoClass.methods.firstOrNull { it.name == "getIgnoreAudioFocusFlow" }
        assertNotNull("SettingsRepository should have getIgnoreAudioFocusFlow()", flowMethod)

        // Verify mutator suspend function exists
        val setterMethod = repoClass.methods.firstOrNull { it.name == "setIgnoreAudioFocus" }
        assertNotNull("SettingsRepository should have setIgnoreAudioFocus()", setterMethod)
    }
}
