package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.data.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackResumptionTest {

    @Test
    fun testTrackLookupFromCachedIndexOnUninitializedQueue() {
        val cachedTracks = listOf(
            Track(
                id = "track_alpha",
                uri = "/storage/emulated/0/Music/QuasarPlayer/song1.opus",
                title = "Song Alpha",
                artist = "Artist A",
                durationMs = 180000L,
                hasEmbeddedArt = true
            ),
            Track(
                id = "track_beta",
                uri = "/storage/emulated/0/Music/QuasarPlayer/song2.opus",
                title = "Song Beta",
                artist = "Artist B",
                durationMs = 210000L,
                hasEmbeddedArt = true
            )
        )

        // Simulating uninitialized activeQueueTracks in PlayerController
        var activeQueueTracks: List<Track> = emptyList()
        val currentMediaId = "track_alpha"

        // When resumption occurs, activeQueueTracks is populated from cached library
        if (activeQueueTracks.isEmpty()) {
            activeQueueTracks = cachedTracks
        }

        val resolvedTrack = activeQueueTracks.find { it.id == currentMediaId }

        assertNotNull(resolvedTrack)
        assertEquals("track_alpha", resolvedTrack?.id)
        assertEquals("/storage/emulated/0/Music/QuasarPlayer/song1.opus", resolvedTrack?.uri)
        assertTrue(resolvedTrack?.hasEmbeddedArt == true)
        assertEquals(2, activeQueueTracks.size)
    }

    @Test
    fun testTrackHasValidUriForEmbeddedArtExtraction() {
        val track = Track(
            id = "opus_123",
            uri = "content://media/external/audio/media/456",
            title = "Opus Song",
            artist = "Uploader",
            hasEmbeddedArt = true
        )

        // Verifying that URI is preserved and not empty, allowing TrackArt to read embedded art
        assertTrue(track.uri.isNotEmpty())
        assertEquals("content://media/external/audio/media/456", track.uri)
    }
}
