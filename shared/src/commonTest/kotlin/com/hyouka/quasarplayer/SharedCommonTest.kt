package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.SharedTrackItem
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.source.MetadataCleaner
import com.hyouka.quasarplayer.ui.artwork.ArtworkAspectHelper
import com.hyouka.quasarplayer.ui.settings.ArtworkAspectMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    @Test
    fun externalPlaylistUrlDetectionAndCsvAndSpotifyEmbedParsing() {
        val ytPl = com.hyouka.quasarplayer.data.ExternalPlaylistParser.detectPlaylistUrl(
            "https://music.youtube.com/playlist?list=PL1234567890abcdef"
        )
        assertNotNull(ytPl)
        assertEquals(com.hyouka.quasarplayer.data.ExternalPlaylistPlatform.YOUTUBE, ytPl.platform)

        // Single video or auto-mix radio should NOT trigger playlist import
        assertEquals(
            null,
            com.hyouka.quasarplayer.data.ExternalPlaylistParser.detectPlaylistUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        )
        assertEquals(
            null,
            com.hyouka.quasarplayer.data.ExternalPlaylistParser.detectPlaylistUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RDdQw4w9WgXcQ")
        )

        val scPl = com.hyouka.quasarplayer.data.ExternalPlaylistParser.detectPlaylistUrl(
            "https://soundcloud.com/artist-name/sets/chill-vibes"
        )
        assertNotNull(scPl)
        assertEquals(com.hyouka.quasarplayer.data.ExternalPlaylistPlatform.SOUNDCLOUD, scPl.platform)

        val spPl = com.hyouka.quasarplayer.data.ExternalPlaylistParser.detectPlaylistUrl(
            "https://open.spotify.com/intl-en/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc"
        )
        assertNotNull(spPl)
        assertEquals(com.hyouka.quasarplayer.data.ExternalPlaylistPlatform.SPOTIFY, spPl.platform)
        assertEquals("playlist", spPl.spotifyType)
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", spPl.spotifyId)

        val sampleEmbed = """
            <html><body><script id="__NEXT_DATA__" type="application/json">
            {"props":{"pageProps":{"state":{"data":{"entity":{"name":"Late Night Drive","subtitle":"Hyouka","trackList":[
              {"title":"Nightcall","subtitle":"Kavinsky","duration":258000},
              {"title":"Blinding Lights","subtitle":"The\u00A0Weeknd","duration":200040}
            ]}}}}}}
            </script></body></html>
        """.trimIndent()
        val spParsed = com.hyouka.quasarplayer.data.ExternalPlaylistParser.parseSpotifyEmbedHtml(sampleEmbed)
        assertNotNull(spParsed)
        assertEquals("Late Night Drive", spParsed.name)
        assertEquals("Hyouka", spParsed.author)
        assertEquals(2, spParsed.items.size)
        val firstItem = spParsed.items[0] as com.hyouka.quasarplayer.data.SharedTrackItem.SearchQuery
        assertEquals("Nightcall", firstItem.title)
        assertEquals("Kavinsky", firstItem.artist)
        assertEquals(258L, firstItem.durationSec)

        // Exportify CSV parsing (quoted commas, BOM, semicolon artists)
        val csv = "\uFEFFTrack URI,Track Name,Artist Name(s),Duration (ms)\r\n" +
            "spotify:track:1,\"Hello, World\",Artist A;Artist B,215000\r\n" +
            "spotify:track:2,Simple Song,Solo Artist,180000\r\n"
        val csvParsed = com.hyouka.quasarplayer.data.ExternalPlaylistParser.parseCsvPlaylist(csv, "my_1000_songs.csv")
        assertNotNull(csvParsed)
        assertEquals("my 1000 songs", csvParsed.name)
        assertEquals(2, csvParsed.items.size)
        val csvItem0 = csvParsed.items[0] as com.hyouka.quasarplayer.data.SharedTrackItem.SearchQuery
        assertEquals("Hello, World", csvItem0.title)
        assertEquals("Artist A, Artist B", csvItem0.artist)
        assertEquals(215L, csvItem0.durationSec)

        // Smart YouTube matcher prefers close duration over 1-hour loop
        val candidates = listOf(
            com.hyouka.quasarplayer.source.SearchResult("loop1", "Nightcall (1 Hour Loop)", "Random", 3_600_000L, null, com.hyouka.quasarplayer.source.SourceType.YOUTUBE, "https://youtu.be/loop1"),
            com.hyouka.quasarplayer.source.SearchResult("good1", "Nightcall", "Kavinsky - Topic", 258_000L, null, com.hyouka.quasarplayer.source.SourceType.YOUTUBE, "https://youtu.be/good1")
        )
        val picked = com.hyouka.quasarplayer.data.ExternalPlaylistParser.pickBestYouTubeMatch(candidates, "Nightcall", "Kavinsky", 258L)
        assertEquals("good1", picked?.id)
    }

    @Test
    fun downloadedBadgeMatchesByStoredIdFilenameSafUriAndSoundCloudUrl() {
        fun ytResult(id: String, title: String = "Song", url: String = "https://www.youtube.com/watch?v=$id") =
            com.hyouka.quasarplayer.source.SearchResult(
                id = id, title = title, uploader = "Artist", durationMs = 1000L,
                thumbnailUrl = null, source = com.hyouka.quasarplayer.source.SourceType.YOUTUBE, webpageUrl = url
            )

        fun scResult(id: String, url: String) =
            com.hyouka.quasarplayer.source.SearchResult(
                id = id, title = "SC Song", uploader = "Artist", durationMs = 1000L,
                thumbnailUrl = null, source = com.hyouka.quasarplayer.source.SourceType.SOUNDCLOUD, webpageUrl = url
            )

        val library = listOf(
            // Downloaded via app: stored fields + filename bracket.
            Track(
                id = "t1", uri = "/music/Stored Song [dQw4w9WgXcQ].opus", title = "Stored Song",
                sourceType = "YOUTUBE", sourceId = "dQw4w9WgXcQ",
                sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
            ),
            // Index lost (e.g. cleared app data): only the filename bracket identifies it.
            Track(id = "t2", uri = "/music/Filename Only [aqz-KE-bpKQ].opus", title = "Filename Only"),
            // Android SAF document uri: filename is percent-encoded inside the document id.
            Track(
                id = "t3",
                uri = "content://com.android.externalstorage.documents/document/primary%3AMusic%2FQuasarPlayer%2FSaf%20Song%20%5BjNQXAC9IVRw%5D.opus",
                title = "Saf Song"
            ),
            // SoundCloud by numeric filename bracket.
            Track(id = "t4", uri = "/music/SC Song [123456789].opus", title = "SC Song"),
            // SoundCloud secret link: numeric id never resolved, only the permalink URL is stored.
            Track(
                id = "t5", uri = "/music/Secret SC [-99999].opus", title = "Secret SC",
                sourceType = "SOUNDCLOUD", sourceId = "-99999",
                sourceUrl = "https://soundcloud.com/artist/secret-track/s-AbCdE"
            ),
            // Plain local file: no source identity at all.
            Track(id = "t6", uri = "/music/My Local Demo.mp3", title = "My Local Demo")
        )
        val keys = PlaylistShareCodec.downloadedSourceKeys(library)

        assertTrue(PlaylistShareCodec.isAlreadyDownloaded(ytResult("dQw4w9WgXcQ"), keys))
        assertTrue(PlaylistShareCodec.isAlreadyDownloaded(ytResult("aqz-KE-bpKQ"), keys))
        assertTrue(PlaylistShareCodec.isAlreadyDownloaded(ytResult("jNQXAC9IVRw"), keys))
        // Canonical id only in the webpage URL (short link), not in SearchResult.id.
        assertTrue(
            PlaylistShareCodec.isAlreadyDownloaded(
                ytResult(id = "whatever0", url = "https://youtu.be/dQw4w9WgXcQ"), keys
            )
        )
        assertTrue(
            PlaylistShareCodec.isAlreadyDownloaded(
                scResult("123456789", "https://soundcloud.com/someone/sc-song"), keys
            )
        )
        // SoundCloud id in double form ("123456789.0") still matches the numeric filename id.
        assertTrue(
            PlaylistShareCodec.isAlreadyDownloaded(
                scResult("123456789.0", "https://soundcloud.com/someone/sc-song"), keys
            )
        )
        // Permalink URL match when the numeric id could not be resolved at download time.
        assertTrue(
            PlaylistShareCodec.isAlreadyDownloaded(
                scResult("-99999", "https://soundcloud.com/artist/secret-track/s-AbCdE"), keys
            )
        )

        // Same title/artist but a different video is NOT a match — never match on title alone.
        assertFalse(
            PlaylistShareCodec.isAlreadyDownloaded(ytResult("ZZZZZZZZZZZ", title = "Stored Song"), keys)
        )
        assertFalse(
            PlaylistShareCodec.isAlreadyDownloaded(
                scResult("555555555", "https://soundcloud.com/someone/other-track"), keys
            )
        )
        assertFalse(PlaylistShareCodec.isAlreadyDownloaded(ytResult("dQw4w9WgXcQ"), emptySet()))
    }
}
