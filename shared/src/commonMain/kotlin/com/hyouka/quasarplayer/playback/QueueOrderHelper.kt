package com.hyouka.quasarplayer.playback

/**
 * Pure ordering calculations for "Play Next" queue operations in both linear and shuffled modes.
 */
object QueueOrderHelper {

    fun moveTargetIndexLinear(currentIndex: Int, existingIndex: Int): Int {
        return if (existingIndex < currentIndex) {
            currentIndex
        } else {
            currentIndex + 1
        }
    }

    fun moveToNextInShuffleOrder(
        currentOrder: List<Int>,
        currentIndex: Int,
        existingIndex: Int
    ): List<Int> {
        if (existingIndex == currentIndex) return currentOrder
        val mutable = currentOrder.toMutableList()
        val removed = mutable.remove(existingIndex)
        val currentPos = mutable.indexOf(currentIndex)
        if (currentPos == -1) {
            if (removed) mutable.add(existingIndex)
            return mutable
        }
        mutable.add(currentPos + 1, existingIndex)
        return mutable
    }

    fun insertNextInShuffleOrder(
        currentOrder: List<Int>,
        currentIndex: Int,
        newIndex: Int
    ): List<Int> {
        val mutable = currentOrder.filterNot { it == newIndex }.toMutableList()
        val currentPos = mutable.indexOf(currentIndex)
        if (currentPos == -1) {
            mutable.add(newIndex)
            return mutable
        }
        mutable.add(currentPos + 1, newIndex)
        return mutable
    }
}
