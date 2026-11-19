package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.ui.settings.AudioBalancingMode
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioBalancingTest {

    @Test
    fun testAudioBalancingMode_gainValues() {
        assertEquals(200, AudioBalancingMode.GENTLE.gainMb)
        assertEquals(350, AudioBalancingMode.BALANCED.gainMb)
        assertEquals(500, AudioBalancingMode.STRONG.gainMb)
    }

    @Test
    fun testAudioBalancingMode_fromString() {
        assertEquals(AudioBalancingMode.GENTLE, AudioBalancingMode.fromString("GENTLE"))
        assertEquals(AudioBalancingMode.BALANCED, AudioBalancingMode.fromString("BALANCED"))
        assertEquals(AudioBalancingMode.STRONG, AudioBalancingMode.fromString("STRONG"))
    }

    @Test
    fun testAudioBalancingMode_fromString_fallbackOnInvalid() {
        assertEquals(AudioBalancingMode.BALANCED, AudioBalancingMode.fromString("UNKNOWN"))
        assertEquals(AudioBalancingMode.BALANCED, AudioBalancingMode.fromString(null))
        assertEquals(AudioBalancingMode.BALANCED, AudioBalancingMode.fromString(""))
    }
}
