package com.hyouka.quasarplayer.sync

import com.hyouka.quasarplayer.data.Playlist
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.Track
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QuasarSyncEngineTest {

    private class FakeBridge(
        private val tracks: List<Track> = emptyList(),
        private val playlists: List<Playlist> = emptyList()
    ) : SyncHostBridge {
        var snapshot = SyncPlaybackSnapshot(
            isPlaying = false,
            trackTitle = "Essbee - Revealed Malice",
            trackArtist = "Essbee",
            durationMs = 325_000L
        )
        val receivedCommands = mutableListOf<SyncCommandAction>()

        override fun getPlaybackSnapshot(): SyncPlaybackSnapshot = snapshot
        override fun executeCommand(action: SyncCommandAction) {
            receivedCommands.add(action)
            snapshot = when (action) {
                SyncCommandAction.PLAY_PAUSE -> snapshot.copy(isPlaying = !snapshot.isPlaying)
                SyncCommandAction.PAUSE -> snapshot.copy(isPlaying = false)
                SyncCommandAction.SHUFFLE -> snapshot.copy(shuffleEnabled = !snapshot.shuffleEnabled)
                SyncCommandAction.REPEAT -> snapshot.copy(repeatMode = (snapshot.repeatMode + 1) % 3)
                else -> snapshot
            }
        }

        override fun getLocalTracks(): List<Track> = tracks
        override fun getLocalPlaylists(): List<Playlist> = playlists
        override fun readTrackPurl(track: Track): String? = null
        override fun onIdentityChanged(identity: SyncIdentity) {}
    }

    @Test
    fun twoPeersInviteAcceptControlPlaybackAndShareLibrary() = runBlocking {
        val sampleTrack = Track(
            id = "abc123456789",
            uri = "/music/song.opus",
            title = "Revealed Malice",
            artist = "Essbee",
            durationMs = 325_000L,
            sourceType = "YOUTUBE",
            sourceId = "dQw4w9WgXcQ",
            sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
        )
        val samplePlaylist = Playlist(
            name = "Late Night",
            created = 1000L,
            trackIds = mutableListOf(sampleTrack.id),
            author = "Hyouka",
            note = "Best set"
        )

        val bridgeA = FakeBridge()
        val bridgeB = FakeBridge(tracks = listOf(sampleTrack), playlists = listOf(samplePlaylist))

        val engineA = QuasarSyncEngine(
            initialIdentity = SyncIdentity("dev-a", "Hyouka-PC", "WINDOWS"),
            bridge = bridgeA,
            preferredHttpPort = 0,
            udpPort = 41927
        )
        val engineB = QuasarSyncEngine(
            initialIdentity = SyncIdentity("dev-b", "Pixel Phone", "ANDROID"),
            bridge = bridgeB,
            preferredHttpPort = 0,
            udpPort = 41928
        )

        try {
            engineA.start()
            engineB.start()

            // 1. Device A connects to Device B via IP:port
            val peerBRes = engineA.addManualPeer("127.0.0.1:${engineB.boundHttpPort}")
            assertTrue("Should reach Device B", peerBRes.isSuccess)
            val peerB = peerBRes.getOrThrow()
            assertEquals("Pixel Phone", peerB.deviceName)

            // 2. Unpaired devices cannot control playback or read library
            assertTrue(engineA.sendCommand(peerB, SyncCommandAction.PLAY_PAUSE).isFailure)
            assertTrue(engineA.fetchPeerLibrary(peerB).isFailure)

            // 3. Device A invites Device B -> B receives invite -> B accepts
            val inviteRes = engineA.invitePeer(peerB)
            assertTrue("Invite should succeed", inviteRes.isSuccess)
            delay(100L)
            val invitesOnB = engineB.incomingInvites.value
            assertEquals(1, invitesOnB.size)
            assertEquals("Hyouka-PC", invitesOnB.first().fromDeviceName)

            engineB.acceptInvite(invitesOnB.first())
            delay(100L)
            assertEquals(engineA.identity.value.groupId, engineB.identity.value.groupId)

            // 4. All 5 playback controls now work across the group
            val playRes = engineA.sendCommand(peerB, SyncCommandAction.PLAY_PAUSE)
            assertTrue(playRes.isSuccess)
            assertTrue(playRes.getOrThrow().isPlaying)

            val shuffleRes = engineA.sendCommand(peerB, SyncCommandAction.SHUFFLE)
            assertTrue(shuffleRes.isSuccess)
            assertTrue(shuffleRes.getOrThrow().shuffleEnabled)

            val repeatRes = engineA.sendCommand(peerB, SyncCommandAction.REPEAT)
            assertTrue(repeatRes.isSuccess)
            assertEquals(1, repeatRes.getOrThrow().repeatMode)

            assertTrue(engineA.sendCommand(peerB, SyncCommandAction.NEXT).isSuccess)
            assertTrue(engineA.sendCommand(peerB, SyncCommandAction.PREVIOUS).isSuccess)
            assertEquals(
                listOf(
                    SyncCommandAction.PLAY_PAUSE,
                    SyncCommandAction.SHUFFLE,
                    SyncCommandAction.REPEAT,
                    SyncCommandAction.NEXT,
                    SyncCommandAction.PREVIOUS
                ),
                bridgeB.receivedCommands
            )

            // 5. Device A fetches Device B's library and gets decodable QTR1/QPL2 share codes
            val libRes = engineA.fetchPeerLibrary(peerB)
            assertTrue(libRes.isSuccess)
            val lib = libRes.getOrThrow()
            assertEquals(1, lib.tracks.size)
            assertEquals(1, lib.playlists.size)

            val decodedTrack = PlaylistShareCodec.decodeTrack(lib.tracks.first().shareCode)
            assertNotNull(decodedTrack)
            assertEquals("Revealed Malice", decodedTrack?.title)

            val decodedPlaylist = PlaylistShareCodec.decode(lib.playlists.first().shareCode)
            assertNotNull(decodedPlaylist)
            assertEquals("Late Night", decodedPlaylist?.name)
            assertEquals("Hyouka", decodedPlaylist?.author)
            assertEquals("Best set", decodedPlaylist?.note)
        } finally {
            engineA.stop()
            engineB.stop()
        }
    }
}
