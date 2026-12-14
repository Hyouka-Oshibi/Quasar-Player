package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.data.ImportTrackSlot
import com.hyouka.quasarplayer.data.PlaylistShareCodec
import com.hyouka.quasarplayer.data.SharedTrackItem
import com.hyouka.quasarplayer.data.Track
import com.hyouka.quasarplayer.data.extractPurlFromOpusStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class PlaylistShareCodecTest {

    @Test
    fun encodeAndDecode_roundTrip_youtubeSoundCloudAndLocal() {
        val tracks = listOf(
            Track(
                id = "a1",
                uri = "file:///Music/QuasarPlayer/Song One [testVideo01].opus",
                title = "Song One",
                artist = "Artist A",
                durationMs = 212_000L
            ),
            Track(
                id = "a2",
                uri = "file:///Music/QuasarPlayer/SC Track [1234567890].opus",
                title = "SC Track",
                artist = "Artist B",
                durationMs = 180_000L
            ),
            Track(
                id = "a3",
                uri = "file:///Music/QuasarPlayer/Secret SC [-99999].opus",
                title = "Secret SC",
                artist = "Artist C",
                durationMs = 195_000L,
                sourceType = "SOUNDCLOUD",
                sourceId = "987654321",
                sourceUrl = "https://soundcloud.com/artist/secret-track/s-AbCdE"
            ),
            Track(
                id = "a4",
                uri = "file:///Music/QuasarPlayer/My Local Demo.mp3",
                title = "My Local Demo",
                artist = "Me",
                durationMs = 150_000L
            )
        )

        val encoded = PlaylistShareCodec.encode("Late Night | Mix", tracks)
        assertEquals(4, encoded.totalCount)
        assertEquals(3, encoded.downloadableCount)
        assertEquals(1, encoded.localOnlyCount)

        val decoded = PlaylistShareCodec.decode("Hey try this!\n${encoded.code}\nEnjoy!")
        assertNotNull(decoded)
        assertEquals("Late Night | Mix", decoded!!.name)
        assertEquals(4, decoded.items.size)
        assertEquals(SharedTrackItem.YouTube("testVideo01"), decoded.items[0])
        assertEquals(SharedTrackItem.SoundCloudId("1234567890"), decoded.items[1])
        assertEquals(
            SharedTrackItem.DirectUrl("https://soundcloud.com/artist/secret-track/s-AbCdE"),
            decoded.items[2]
        )
        assertEquals(
            SharedTrackItem.LocalFallback("My Local Demo", "Me", 150L),
            decoded.items[3]
        )
    }

    @Test
    fun encode50Songs_easilyFitsUnder2000Chars() {
        val tracks = (1..50).map { i ->
            val vid = "vid%08d".format(i)
            Track(
                id = "id$i",
                uri = "file:///Music/QuasarPlayer/Track $i [$vid].opus",
                title = "Track $i",
                artist = "Artist",
                durationMs = 200_000L
            )
        }
        val encoded = PlaylistShareCodec.encode("My 50 Track Mix", tracks)
        assertTrue("Expected code length < 1000, was ${encoded.code.length}", encoded.code.length < 1000)

        val decoded = PlaylistShareCodec.decode(encoded.code)
        assertNotNull(decoded)
        assertEquals(50, decoded!!.items.size)
    }

    @Test
    fun buildImportPlan_matchesOverlapAcrossYtScScientificAndLocal() {
        val existingLibrary = listOf(
            // Existing YouTube track with different title but same video ID
            Track(
                id = "lib_yt",
                uri = "file:///Music/QuasarPlayer/Renamed Song [testVideo01].opus",
                title = "Renamed Song",
                artist = "Rick",
                durationMs = 212_000L
            ),
            // Existing SoundCloud track saved with old Moshi Double scientific notation
            Track(
                id = "lib_sc",
                uri = "file:///Music/QuasarPlayer/Old SC [1.23456789E9].opus",
                title = "Old SC",
                artist = "DJ",
                durationMs = 180_000L
            ),
            // Existing local file with matching metadata
            Track(
                id = "lib_local",
                uri = "file:///Music/QuasarPlayer/01 - Home Recording.mp3",
                title = "Home Recording",
                artist = "Me",
                durationMs = 151_000L
            )
        )

        val decoded = PlaylistShareCodec.decode(
            PlaylistShareCodec.encode(
                "Shared",
                listOf(
                    Track("t1", "file:///a [testVideo01].opus", "Orig", "Rick", 212_000L),
                    Track("t2", "file:///b [1234567890].opus", "SC", "DJ", 180_000L),
                    Track("t3", "file:///c [9bZkp7q19f0].opus", "Missing YT", "Psy", 252_000L),
                    Track("t4", "file:///d.mp3", "Home Recording", "Me", 150_000L),
                    Track("t5", "file:///e.mp3", "Not On Receiver", "Someone", 120_000L)
                )
            ).code
        )!!

        val plan = PlaylistShareCodec.buildImportPlan(decoded, existingLibrary)
        assertEquals(3, plan.matchedCount)
        assertEquals(1, plan.missingDownloadableCount)
        assertEquals(1, plan.localOnlyCount)

        assertTrue(plan.slots[0] is ImportTrackSlot.Matched)
        assertEquals("lib_yt", (plan.slots[0] as ImportTrackSlot.Matched).existingTrack.id)
        assertTrue(plan.slots[1] is ImportTrackSlot.Matched)
        assertEquals("lib_sc", (plan.slots[1] as ImportTrackSlot.Matched).existingTrack.id)
        assertTrue(plan.slots[2] is ImportTrackSlot.MissingDownloadable)
        assertTrue(plan.slots[3] is ImportTrackSlot.Matched)
        assertEquals("lib_local", (plan.slots[3] as ImportTrackSlot.Matched).existingTrack.id)
        assertTrue(plan.slots[4] is ImportTrackSlot.MissingLocalOnly)
    }

    @Test
    fun extractPurlFromOpusStream_readsVorbisCommentPurl() {
        val opusBytes = buildSyntheticOggOpusWithTags(
            listOf(
                "title=Cool Track",
                "purl=https://soundcloud.com/artist/cool-track",
                "artist=Cool Artist"
            )
        )
        val purl = PlaylistShareCodec.extractPurlFromOpusStream(ByteArrayInputStream(opusBytes))
        assertEquals("https://soundcloud.com/artist/cool-track", purl)
    }

    @Test
    fun encodeAndDecode_qpl2WithAuthorAndNote_andShareMessageRoundTrip() {
        val tracks = listOf(
            Track(
                id = "a1",
                uri = "file:///Music/QuasarPlayer/Song One [testVideo01].opus",
                title = "Song One",
                artist = "Artist A",
                durationMs = 212_000L
            )
        )

        val encoded = PlaylistShareCodec.encode(
            playlistName = "Night Drive",
            tracks = tracks,
            author = "Hyouka",
            note = "Best with headphones"
        )
        assertTrue(encoded.code.startsWith("QPL2|"))

        val shareMessage = PlaylistShareCodec.formatShareMessage(
            playlistName = "Night Drive",
            author = "Hyouka",
            note = "Best with headphones",
            code = encoded.code
        )
        val decoded = PlaylistShareCodec.decode(shareMessage)
        assertNotNull(decoded)
        assertEquals("Night Drive", decoded!!.name)
        assertEquals("Hyouka", decoded.author)
        assertEquals("Best with headphones", decoded.note)
        assertEquals(1, decoded.items.size)

        // Blank author & note with 0 duration should fall back to compact QPL1
        val compact = PlaylistShareCodec.encode(
            playlistName = "Night Drive",
            tracks = listOf(tracks.first().copy(durationMs = 0L)),
            author = "   ",
            note = ""
        )
        assertTrue(compact.code.startsWith("QPL1|"))
        val decodedCompact = PlaylistShareCodec.decode(compact.code)
        assertNotNull(decodedCompact)
        assertNull(decodedCompact!!.author)
        assertNull(decodedCompact.note)

        // Duration should be preserved in QPL2 header
        assertEquals(212L, decoded.totalDurationSec)
    }

    @Test
    fun encodeAndDecodeTrack_qtr1RoundTripAndOverlapMatch() {
        val ytTrack = Track(
            id = "t_yt",
            uri = "file:///Music/QuasarPlayer/Sample Track [testVideo01].opus",
            title = "Sample Track",
            artist = "Rick",
            durationMs = 212_000L
        )
        val encoded = PlaylistShareCodec.encodeTrack(ytTrack)
        assertTrue(encoded.isDownloadable)
        assertTrue(encoded.code.startsWith("QTR1|"))

        val shareMsg = PlaylistShareCodec.formatTrackShareMessage(ytTrack, encoded.code)
        val decoded = PlaylistShareCodec.decodeTrack("Check this out:\n$shareMsg")
        assertNotNull(decoded)
        assertEquals("Sample Track", decoded!!.title)
        assertEquals(SharedTrackItem.YouTube("testVideo01"), decoded.item)

        // Overlap match against renamed copy in receiver's library
        val receiverLibrary = listOf(
            Track("receiver_id", "file:///Music/QuasarPlayer/Different Title [testVideo01].opus", "Different Title", "Rick", 212_000L)
        )
        val matchedSlot = PlaylistShareCodec.matchSingleTrack(decoded, receiverLibrary)
        assertTrue(matchedSlot is ImportTrackSlot.Matched)
        assertEquals("receiver_id", (matchedSlot as ImportTrackSlot.Matched).existingTrack.id)

        // Missing from empty library -> MissingDownloadable
        val missingSlot = PlaylistShareCodec.matchSingleTrack(decoded, emptyList())
        assertTrue(missingSlot is ImportTrackSlot.MissingDownloadable)
    }

    @Test
    fun decode_invalidClipboardReturnsNull() {
        assertNull(PlaylistShareCodec.decode(null))
        assertNull(PlaylistShareCodec.decode(""))
        assertNull(PlaylistShareCodec.decode("hello world"))
        assertNull(PlaylistShareCodec.decode("QPL1|Broken|"))
    }

    private fun buildSyntheticOggOpusWithTags(comments: List<String>): ByteArray {
        val out = ByteArrayOutputStream()

        // Page 0: OpusHead
        val opusHead = "OpusHead".toByteArray(StandardCharsets.US_ASCII) + ByteArray(11)
        writeOggPage(out, opusHead, headerType = 0x02)

        // Page 1: OpusTags
        val tagsBuf = ByteArrayOutputStream()
        tagsBuf.write("OpusTags".toByteArray(StandardCharsets.US_ASCII))
        val vendor = "Lavf".toByteArray(StandardCharsets.US_ASCII)
        tagsBuf.write(intLe(vendor.size))
        tagsBuf.write(vendor)
        tagsBuf.write(intLe(comments.size))
        for (c in comments) {
            val cb = c.toByteArray(StandardCharsets.UTF_8)
            tagsBuf.write(intLe(cb.size))
            tagsBuf.write(cb)
        }
        writeOggPage(out, tagsBuf.toByteArray(), headerType = 0x00)
        return out.toByteArray()
    }

    private fun writeOggPage(out: ByteArrayOutputStream, payload: ByteArray, headerType: Int) {
        out.write("OggS".toByteArray(StandardCharsets.US_ASCII))
        out.write(0) // version
        out.write(headerType)
        out.write(ByteArray(8)) // granule
        out.write(ByteArray(4)) // serial
        out.write(ByteArray(4)) // seq
        out.write(ByteArray(4)) // crc
        // segment table (assume payload < 255 for test)
        out.write(1)
        out.write(payload.size)
        out.write(payload)
    }

    private fun intLe(v: Int): ByteArray {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    }
}
