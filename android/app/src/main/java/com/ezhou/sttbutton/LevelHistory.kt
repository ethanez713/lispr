package com.ezhou.sttbutton

/** The latest loudness readings, oldest first, as heights from 0 to 1. */
class LevelHistory(private val size: Int) {
    private val levels = DoubleArray(size)
    private var next = 0

    fun add(level: Double) {
        levels[next] = level
        next = (next + 1) % size
    }

    /** [index] counts from the oldest. */
    operator fun get(index: Int): Double = levels[(next + index) % size]

    fun clear() = levels.fill(0.0)

    companion object {
        /** The loudest bands set the height, so a low voice and an "s" both show and neither is full height by itself. */
        fun levelOf(bands: DoubleArray?): Double {
            if (bands == null || bands.isEmpty()) return 0.0
            return bands.sortedDescending().take((bands.size + 1) / 2).map(WaveLevel::target).average()
        }
    }
}
