package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.SharedTrackItem
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.source.MetadataCleaner
import com.hyouka.quasarplayer.ui.artwork.ArtworkAspectHelper
import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SharedCommonTest {

    @Test
    fun shareCodecRoundTripWorksOnAllPlatforms() {
        val track = Track(
            id = "abc123456789",
            uri = "/music/Sample Song [dQw4w9WgXcQ].m4a",
            title = "Sample Song",
            artist = "Artist",
            durationMs = 212_000L,
            sourceType = "YOUTUBE",
            sourceId = "dQw4w9WgXcQ",
            sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        )
        val encodedTrack = PlaylistShareCodec.encodeTrack(track)
        assertTrue(encodedTrack.isDownloadable)
        val decodedTrack = PlaylistShareCodec.decodeTrack(encodedTrack.code)
        assertNotNull(decodedTrack)
        assertEquals("Sample Song", decodedTrack.title)
        assertEquals(SharedTrackItem.YouTube("dQw4w9WgXcQ"), decodedTrack.item)

        val encodedPl = PlaylistShareCodec.encode(
            playlistName = "Club Mix",
            tracks = listOf(track),
            author = "Hyouka",
            note = "Late night"
        )
        val decodedPl = PlaylistShareCodec.decode(encodedPl.code)
        assertNotNull(decodedPl)
        assertEquals("Club Mix", decodedPl.name)
        assertEquals("Hyouka", decodedPl.author)
        assertEquals("Late night", decodedPl.note)
        assertEquals(1, decodedPl.items.size)
    }

    @Test
    fun artworkLetterboxDetectionWorksOnAllPlatforms() {
        val crop = ArtworkAspectHelper.detectLetterboxCrop(1280, 720) { x, _ ->
            if (x < 280 || x >= 1000) 0xFF1A1B26.toInt() else 0xFFCBA6F7.toInt()
        }
        assertEquals(720, crop.width)
        assertEquals(720, crop.height)
        assertEquals(1f, ArtworkAspectHelper.computeDisplayAspectRatio(crop.width, crop.height, ArtworkAspectMode.ADAPTIVE))
    }

    @Test
    fun metadataCleanerCleansTitles() {
        assertEquals("Rick Astley", MetadataCleaner.cleanChannelName("Rick Astley - Topic"))
        assertEquals("Never Gonna Give You Up", MetadataCleaner.cleanTitle("Never Gonna Give You Up (Official Music Video)"))
    }
}
