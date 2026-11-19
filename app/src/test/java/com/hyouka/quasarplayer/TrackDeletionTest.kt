package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackDeletionTest {

    @Test
    fun testTrackRemovalFromPlaylist_singleTrack() {
        val trackA = Track(id = "track_1", uri = "/music/song1.mp3", title = "Song 1")
        val trackB = Track(id = "track_2", uri = "/music/song2.mp3", title = "Song 2")
        val playlist = Playlist(
            name = "Favorites",
            created = System.currentTimeMillis(),
            trackIds = mutableListOf(trackA.id, trackB.id),
            uri = null
        )

        val tracksToDelete = listOf(trackA)
        val deletedIds = tracksToDelete.map { it.id }.toSet()
        playlist.trackIds.removeAll { it in deletedIds }

        assertEquals(1, playlist.trackIds.size)
        assertEquals("track_2", playlist.trackIds[0])
        assertFalse(playlist.trackIds.contains("track_1"))
    }

    @Test
    fun testTrackRemovalFromPlaylist_batchTracks() {
        val playlist = Playlist(
            name = "Gym",
            created = System.currentTimeMillis(),
            trackIds = mutableListOf("id_1", "id_2", "id_3", "id_4"),
            uri = null
        )

        val deletedIds = setOf("id_1", "id_3")
        playlist.trackIds.removeAll { it in deletedIds }

        assertEquals(2, playlist.trackIds.size)
        assertTrue(playlist.trackIds.contains("id_2"))
        assertTrue(playlist.trackIds.contains("id_4"))
        assertFalse(playlist.trackIds.contains("id_1"))
        assertFalse(playlist.trackIds.contains("id_3"))
    }

    @Test
    fun testCachedIndexFilteringOnDeletion() {
        val tracks = listOf(
            Track(id = "1", uri = "file:///music/a.mp3", title = "A"),
            Track(id = "2", uri = "file:///music/b.mp3", title = "B"),
            Track(id = "3", uri = "content://media/external/audio/media/3", title = "C")
        )

        val toDelete = listOf(
            Track(id = "2", uri = "file:///music/b.mp3", title = "B")
        )
        val deleteIds = toDelete.map { it.id }.toSet()
        val deleteUris = toDelete.map { it.uri }.toSet()

        val updated = tracks.filterNot { it.id in deleteIds || it.uri in deleteUris }

        assertEquals(2, updated.size)
        assertEquals("1", updated[0].id)
        assertEquals("3", updated[1].id)
    }
}
