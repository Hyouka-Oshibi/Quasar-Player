package com.hyouka.quasarplayer.playback

/**
 * Pure ordering calculations for "Play Next" queue operations in both linear and shuffled modes.
 */
object QueueOrderHelper {

    /**
     * Computes the target index for ExoPlayer's `moveMediaItem(existingIndex, targetIndex)`
     * so that the moved track lands immediately after [currentIndex].
     *
     * ExoPlayer's `moveMediaItem(from, to)` removes `from` first (shifting indices > `from` down by 1)
     * and inserts the item at `to`.
     */
    fun moveTargetIndexLinear(currentIndex: Int, existingIndex: Int): Int {
        return if (existingIndex < currentIndex) {
            currentIndex
        } else {
            currentIndex + 1
        }
    }

    /**
     * Moves [existingIndex] inside [currentOrder] so it plays immediately after [currentIndex].
     * Preserves the relative order of all other tracks in the shuffle sequence.
     */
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

    /**
     * Inserts a newly appended track at [newIndex] immediately after [currentIndex]
     * inside [currentOrder] without disturbing any other shuffled positions.
     */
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
