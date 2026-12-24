package org.blackaddons.cheat.movement

import org.blackaddons.api.player.MoveKey

/**
 * One recording: per tick the held movement keys as bits, and the camera. The JSON shape is the one the pre-1.0
 * builds wrote, so their saved movements still play; recordings made since also keep where they started.
 */
class MovementData(
    var version: Int = 1,
    var keys: IntArray = IntArray(0),
    var yaw: FloatArray = FloatArray(0),
    var pitch: FloatArray = FloatArray(0),
    /** Feet position on the first tick. Old recordings have none. */
    var hasStart: Boolean = false,
    var startX: Double = 0.0,
    var startY: Double = 0.0,
    var startZ: Double = 0.0,
) {
    val length: Int get() = keys.size

    // Gson leaves a missing array null even in a non-null field.
    @Suppress("SENSELESS_COMPARISON")
    val isValid: Boolean
        get() = keys != null && yaw != null && pitch != null && keys.isNotEmpty() && keys.size == yaw.size && keys.size == pitch.size

    companion object {
        /** Saved bit for each key. Never change one, old recordings depend on it. */
        val BITS: Map<MoveKey, Int> = linkedMapOf(
            MoveKey.FORWARD to 1,
            MoveKey.BACKWARD to 2,
            MoveKey.LEFT to 4,
            MoveKey.RIGHT to 8,
            MoveKey.JUMP to 16,
            MoveKey.SNEAK to 32,
            MoveKey.SPRINT to 64,
        )

        /** The mouse, in the same per-tick number: a press since the last tick, and the button held this tick. */
        const val LEFT_PRESS = 128
        const val RIGHT_PRESS = 256
        const val LEFT_HELD = 512
        const val RIGHT_HELD = 1024

        fun bitsOf(keys: Set<MoveKey>): Int = keys.sumOf { BITS[it] ?: 0 }

        fun keysOf(bits: Int): Set<MoveKey> = BITS.filterValues { bits and it != 0 }.keys
    }
}
