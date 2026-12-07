package com.hyouka.quasarplayer

import com.hyouka.quasarplayer.playback.QueueOrderHelper
import org.junit.Assert.assertEquals
import org.junit.Test

class QueueOrderHelperTest {

    @Test
    fun moveTargetIndexLinear_whenExistingIsBeforeCurrent() {
        // Queue: [A(0), B(1), C(2, playing), D(3)]
        // Removing A(0) shifts C to index 1, so inserting at 2 places A right after C
        val list = mutableListOf("A", "B", "C", "D")
        val target = QueueOrderHelper.moveTargetIndexLinear(currentIndex = 2, existingIndex = 0)
        val item = list.removeAt(0)
        list.add(target, item)
        assertEquals(listOf("B", "C", "A", "D"), list)
    }

    @Test
    fun moveTargetIndexLinear_whenExistingIsAfterCurrent() {
        // Queue: [A(0), B(1, playing), C(2), D(3)]
        // Removing D(3) leaves B at index 1, so inserting at 2 places D right after B
        val list = mutableListOf("A", "B", "C", "D")
        val target = QueueOrderHelper.moveTargetIndexLinear(currentIndex = 1, existingIndex = 3)
        val item = list.removeAt(3)
        list.add(target, item)
        assertEquals(listOf("A", "B", "D", "C"), list)
    }

    @Test
    fun moveToNextInShuffleOrder_movesExistingEarlierOrLaterTrackRightAfterCurrent() {
        val order = listOf(3, 1, 4, 0, 2)
        // Currently playing track index 4; move track index 3 (earlier) to play next
        assertEquals(
            listOf(1, 4, 3, 0, 2),
            QueueOrderHelper.moveToNextInShuffleOrder(order, currentIndex = 4, existingIndex = 3)
        )
        // Currently playing track index 4; move track index 2 (later) to play next
        assertEquals(
            listOf(3, 1, 4, 2, 0),
            QueueOrderHelper.moveToNextInShuffleOrder(order, currentIndex = 4, existingIndex = 2)
        )
    }

    @Test
    fun insertNextInShuffleOrder_insertsExternalTrackRightAfterCurrentWithoutScrambling() {
        val order = listOf(3, 1, 4, 0, 2)
        // Currently playing track index 1; insert brand new track at index 5
        assertEquals(
            listOf(3, 1, 5, 4, 0, 2),
            QueueOrderHelper.insertNextInShuffleOrder(order, currentIndex = 1, newIndex = 5)
        )
    }
}
