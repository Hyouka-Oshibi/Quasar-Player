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

    @Test
    fun groupSleepSyncPrefersFirstJoinerThenSyncsExplicitChanges() {
        val now = 10_000L
        val endA = now + 30 * 60_000L
        val endB = now + 60 * 60_000L
        val endNew = now + 90 * 60_000L

        // 1. Device A (joined first, sleep ON) vs Device B (joined second, sleep OFF) -> B adopts A
        val bAdoptsA = com.hyouka.quasarplayer.sync.QuasarSyncEngine.resolveGroupSleepState(
            local = com.hyouka.quasarplayer.sync.SyncSleepState(enabled = false, endTimestampMs = 0L, revision = 0L),
            peer = com.hyouka.quasarplayer.sync.SyncSleepState(enabled = true, endTimestampMs = endA, revision = 0L, sourceJoinedAtMs = 1000L),
            localJoinedAtMs = 2000L,
            peerJoinedAtMs = 1000L,
            localDeviceId = "devB",
            peerDeviceId = "devA",
            nowMs = now
        )
        assertNotNull(bAdoptsA)
        assertTrue(bAdoptsA.enabled)
        assertEquals(endA, bAdoptsA.endTimestampMs)

        // 2. Both have sleep ON on join -> Device A (joined first at 1000) beats Device B (joined at 2000)
        val bYieldsToFirstJoiner = com.hyouka.quasarplayer.sync.QuasarSyncEngine.resolveGroupSleepState(
            local = com.hyouka.quasarplayer.sync.SyncSleepState(enabled = true, endTimestampMs = endB, revision = 0L, sourceJoinedAtMs = 2000L),
            peer = com.hyouka.quasarplayer.sync.SyncSleepState(enabled = true, endTimestampMs = endA, revision = 0L, sourceJoinedAtMs = 1000L),
            localJoinedAtMs = 2000L,
            peerJoinedAtMs = 1000L,
            localDeviceId = "devB",
            peerDeviceId = "devA",
            nowMs = now
        )
        assertNotNull(bYieldsToFirstJoiner)
        assertEquals(endA, bYieldsToFirstJoiner.endTimestampMs)

        // Device A keeps its own timer when seeing B
        val aKeepsOwn = com.hyouka.quasarplayer.sync.QuasarSyncEngine.resolveGroupSleepState(
            local = com.hyouka.quasarplayer.sync.SyncSleepState(enabled = true, endTimestampMs = endA, revision = 0L, sourceJoinedAtMs = 1000L),
            peer = com.hyouka.quasarplayer.sync.SyncSleepState(enabled = true, endTimestampMs = endB, revision = 0L, sourceJoinedAtMs = 2000L),
            localJoinedAtMs = 1000L,
            peerJoinedAtMs = 2000L,
            localDeviceId = "devA",
            peerDeviceId = "devB",
            nowMs = now
        )
        assertEquals(null, aKeepsOwn)

        // 3. Any device (even B who joined second) explicitly changes sleep time -> bumps revision -> A syncs!
        val aSyncsToBChange = com.hyouka.quasarplayer.sync.QuasarSyncEngine.resolveGroupSleepState(
            local = com.hyouka.quasarplayer.sync.SyncSleepState(enabled = true, endTimestampMs = endA, revision = 0L, sourceJoinedAtMs = 1000L),
            peer = com.hyouka.quasarplayer.sync.SyncSleepState(enabled = true, endTimestampMs = endNew, revision = 1L, updatedAtMs = now, updatedByDeviceId = "devB"),
            localJoinedAtMs = 1000L,
            peerJoinedAtMs = 2000L,
            localDeviceId = "devA",
            peerDeviceId = "devB",
            nowMs = now
        )
        assertNotNull(aSyncsToBChange)
        assertEquals(endNew, aSyncsToBChange.endTimestampMs)
        assertEquals(1L, aSyncsToBChange.revision)

        // 4. Device turns sleep mode OFF (revision 2) -> peer turns OFF too
        val bTurnsOff = com.hyouka.quasarplayer.sync.QuasarSyncEngine.resolveGroupSleepState(
            local = com.hyouka.quasarplayer.sync.SyncSleepState(enabled = true, endTimestampMs = endNew, revision = 1L, updatedAtMs = now),
            peer = com.hyouka.quasarplayer.sync.SyncSleepState(enabled = false, endTimestampMs = 0L, revision = 2L, updatedAtMs = now + 500L, updatedByDeviceId = "devA"),
            localJoinedAtMs = 2000L,
            peerJoinedAtMs = 1000L,
            localDeviceId = "devB",
            peerDeviceId = "devA",
            nowMs = now + 500L
        )
        assertNotNull(bTurnsOff)
        assertEquals(false, bTurnsOff.enabled)
        assertEquals(2L, bTurnsOff.revision)
    }
}
