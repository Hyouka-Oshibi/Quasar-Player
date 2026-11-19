package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.data.LibraryRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class StableIdTest {

    @Test
    fun testGenerateStableId_deterministic() {
        val id1 = LibraryRepository.generateStableId("Song.mp3")
        val id2 = LibraryRepository.generateStableId("Song.mp3")
        assertEquals(id1, id2)
        assertEquals(12, id1.length)
    }

    @Test
    fun testGenerateStableId_caseInsensitive() {
        val id1 = LibraryRepository.generateStableId("Song.mp3")
        val id2 = LibraryRepository.generateStableId("song.MP3")
        assertEquals(id1, id2)
    }

    @Test
    fun testGenerateStableId_differentForDifferentFiles() {
        val id1 = LibraryRepository.generateStableId("TrackA.mp3")
        val id2 = LibraryRepository.generateStableId("TrackB.mp3")
        assertNotEquals(id1, id2)
    }
}
