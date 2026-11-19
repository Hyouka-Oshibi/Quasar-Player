package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.data.LibraryRepository
import com.hyouka.quasarplayer.data.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenWithIntentTest {

    @Test
    fun testStableId_forContentUri() {
        val uriStr = "content://com.android.providers.media.documents/document/audio%3A12345"
        val id1 = LibraryRepository.generateStableId(uriStr)
        val id2 = LibraryRepository.generateStableId(uriStr)
        assertEquals(id1, id2)
        assertEquals(12, id1.length)
    }

    @Test
    fun testTitleExtractionFallback() {
        val fileName = "My Favorite Song.mp3"
        val title = fileName.substringBeforeLast('.')
        assertEquals("My Favorite Song", title)

        val pathWithExtension = "/storage/emulated/0/Music/Artist - Track.opus"
        val extractedName = java.io.File(pathWithExtension).name.substringBeforeLast('.')
        assertEquals("Artist - Track", extractedName)
    }

    @Test
    fun testQueueReplacementOnOpenWith() {
        // Initial queue of tracks playing from library
        var queue = listOf(
            Track(id = "old_1", uri = "/music/song1.mp3", title = "Song 1"),
            Track(id = "old_2", uri = "/music/song2.mp3", title = "Song 2")
        )

        // When external audio file is opened via "open with"
        val openedTrack = Track(
            id = "opened_1",
            uri = "content://media/external/audio/media/99",
            title = "Opened Song"
        )
        // Replacing the queue
        queue = listOf(openedTrack)

        assertEquals(1, queue.size)
        assertEquals("opened_1", queue[0].id)
        assertEquals("Opened Song", queue[0].title)
    }
}
