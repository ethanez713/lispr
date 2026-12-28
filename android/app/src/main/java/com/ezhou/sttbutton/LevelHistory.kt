package com.ezhou.sttbutton

/** The latest loudness readings, oldest first, as heights from 0 to 1, moving one place every [periodMs]. */
class LevelHistory(private val size: Int, private val periodMs: Long) {
    private val levels = DoubleArray(size)
    private var next = 0
    private var addedAtMs = 0L

    /** How far the readings have moved towards the next place, from 0 to 1. */
    var progress = 1f
        private set

    /** Takes the readings that are due by [nowMs]. After a pause longer than the whole row it starts afresh. */
    fun advance(nowMs: Long, level: () -> Double) {
        if (nowMs - addedAtMs > size * periodMs) addedAtMs = nowMs - periodMs
        while (nowMs - addedAtMs >= periodMs) {
            addedAtMs += periodMs
            add(level())
        }
        progress = (nowMs - addedAtMs).toFloat() / periodMs
    }

    /** Puts the readings in their places, for a row that does not move. */
    fun settle() {
        progress = 1f
    }

    private fun add(level: Double) {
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
