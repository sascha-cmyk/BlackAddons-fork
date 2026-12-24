package org.blackaddons.cheat.movement

import org.blackaddons.api.player.MoveKey
import java.util.Locale

/**
 * The recording in progress and the last finished one, which `/b movement save` writes to disk. Samples come from the
 * Movement Recorder feature, once per tick.
 */
object MovementRecording {
    private const val MAX_TICKS = 12_000
    private const val TICKS_PER_SECOND = 20.0

    var isRecording: Boolean = false
        private set

    /** Kept until the next recording starts, so it can still be saved under a name. */
    var lastRecording: MovementData? = null
        private set

    private var startX = 0.0
    private var startY = 0.0
    private var startZ = 0.0

    private var leftPressed = false
    private var rightPressed = false
    private var leftDown = false
    private var rightDown = false

    private val keys = ArrayList<Int>()
    private val yaws = ArrayList<Float>()
    private val pitches = ArrayList<Float>()

    fun toggle() = if (isRecording) stop(announce = true) else start()

    fun start() {
        if (MovementPlayer.active) {
            MovementChat.fail(MovementChat.tr("cannot_record_playing", "Cannot record while a movement is playing."))
            return
        }
        clear()
        isRecording = true
        MovementChat.ok(MovementChat.tr("recording_started", "Movement recording started. Press the hotkey again to stop."))
    }

    /** [announce] false keeps quiet about it, for stops the player didn't ask for. */
    fun stop(announce: Boolean) {
        if (!isRecording) return
        isRecording = false
        val ticks = keys.size
        if (ticks == 0) {
            if (announce) MovementChat.fail(MovementChat.tr("recording_empty", "Recording stopped, but nothing was recorded."))
            return
        }
        lastRecording = MovementData(
            keys = keys.toIntArray(),
            yaw = yaws.toFloatArray(),
            pitch = pitches.toFloatArray(),
            hasStart = true,
            startX = startX,
            startY = startY,
            startZ = startZ,
        )
        clear()
        if (announce) {
            MovementChat.ok(
                MovementChat.tr(
                    "recording_stopped", "Recording stopped: %d ticks (%s s). Save it with /b movement save <name>.",
                    ticks, String.format(Locale.ROOT, "%.1f", ticks / TICKS_PER_SECOND),
                ),
            )
        }
    }

    /**
     * One tick: the keys and the camera that move the player this tick. [x], [y], [z] are where the tick starts; only
     * the first one is kept.
     */
    fun sample(pressed: Set<MoveKey>, yaw: Float, pitch: Float, x: Double, y: Double, z: Double) {
        if (!isRecording) return
        if (keys.isEmpty()) {
            startX = x
            startY = y
            startZ = z
        }
        var bits = MovementData.bitsOf(pressed)
        if (leftPressed) bits = bits or MovementData.LEFT_PRESS
        if (rightPressed) bits = bits or MovementData.RIGHT_PRESS
        if (leftDown) bits = bits or MovementData.LEFT_HELD
        if (rightDown) bits = bits or MovementData.RIGHT_HELD
        leftPressed = false
        rightPressed = false
        keys += bits
        yaws += yaw
        pitches += pitch
        if (keys.size >= MAX_TICKS) {
            stop(announce = false)
            MovementChat.fail(MovementChat.tr("recording_max", "Recording stopped: the maximum length of 10 minutes was reached."))
        }
    }

    /** The player's own mouse buttons, from the recorder: [button] 0 is left, 1 is right. */
    fun mouse(button: Int, press: Boolean) {
        when (button) {
            LEFT -> {
                if (press) leftPressed = true
                leftDown = press
            }
            RIGHT -> {
                if (press) rightPressed = true
                rightDown = press
            }
        }
    }

    private const val LEFT = 0
    private const val RIGHT = 1

    private fun clear() {
        leftPressed = false
        rightPressed = false
        keys.clear()
        yaws.clear()
        pitches.clear()
    }
}
