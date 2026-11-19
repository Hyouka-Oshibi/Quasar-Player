package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.source.MetadataCleaner
import org.junit.Assert.assertEquals
import org.junit.Test

class MetadataCleanerTest {

    @Test
    fun testCleanTitle_removesOfficialVideoTags() {
        assertEquals("Never Gonna Give You Up", MetadataCleaner.cleanTitle("Never Gonna Give You Up (Official Music Video)"))
        assertEquals("Song Name", MetadataCleaner.cleanTitle("Song Name [Official Audio]"))
        assertEquals("Song Name", MetadataCleaner.cleanTitle("Song Name (Lyric Video)"))
        assertEquals("Song Name", MetadataCleaner.cleanTitle("Song Name (HD)"))
        assertEquals("Song Name", MetadataCleaner.cleanTitle("Song Name (4K)"))
        assertEquals("Song Name", MetadataCleaner.cleanTitle("Song Name [MV]"))
        assertEquals("Song Name", MetadataCleaner.cleanTitle("Song Name (Full Song)"))
    }

    @Test
    fun testCleanTitle_removesPipeSuffix() {
        assertEquals("Awesome Track", MetadataCleaner.cleanTitle("Awesome Track | Official Music Video"))
        assertEquals("Awesome Track", MetadataCleaner.cleanTitle("Awesome Track | Official Video"))
    }

    @Test
    fun testCleanTitle_preservesCleanTitles() {
        assertEquals("Bohemian Rhapsody", MetadataCleaner.cleanTitle("Bohemian Rhapsody"))
        assertEquals("Hotel California", MetadataCleaner.cleanTitle("Hotel California"))
    }

    @Test
    fun testCleanTitle_preservesOriginalWhenStrippedToBlank() {
        assertEquals("(Official Video)", MetadataCleaner.cleanTitle("(Official Video)"))
    }

    @Test
    fun testCleanChannelName_removesTopicAndVevo() {
        assertEquals("Queen", MetadataCleaner.cleanChannelName("Queen - Topic"))
        assertEquals("TaylorSwift", MetadataCleaner.cleanChannelName("TaylorSwiftVEVO"))
        assertEquals("Radiohead", MetadataCleaner.cleanChannelName("Radiohead - Topic"))
    }

    @Test
    fun testCleanChannelName_handlesNullAndBlank() {
        assertEquals("Unknown Artist", MetadataCleaner.cleanChannelName(null))
        assertEquals("Unknown Artist", MetadataCleaner.cleanChannelName(""))
        assertEquals("Unknown Artist", MetadataCleaner.cleanChannelName("   "))
        assertEquals("Unknown Artist", MetadataCleaner.cleanChannelName("- Topic"))
    }
}
