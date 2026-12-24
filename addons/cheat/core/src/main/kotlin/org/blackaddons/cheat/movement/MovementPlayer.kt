package org.blackaddons.cheat.movement

import org.blackaddons.api.Platform
import org.blackaddons.api.event.EventBus
import org.blackaddons.api.event.EventPriority
import org.blackaddons.api.event.render.RenderWorldEvent
import org.blackaddons.api.event.subscribe
import org.blackaddons.api.player.Aim
import org.blackaddons.api.player.AimPriority
import org.blackaddons.api.player.ClientAction
import org.blackaddons.api.player.Lease
import org.blackaddons.api.player.MoveKey
import org.blackaddons.api.player.MouseButton
import org.blackaddons.cheat.actions.AlignEngine
import org.blackaddons.cheat.actions.AlignSettings
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Plays a recording back tick by tick: the recorded keys through the action drive, the recorded camera through a HIGH
 * aim, the recorded left and right clicks on the tick they happened. Each tick starts on exactly the recorded camera, so the player moves where the recording moved; between ticks
 * the camera glides to the next sample every frame, so it neither steps at 20 Hz nor follows the mouse. Opening any
 * screen stops it, so Esc is the way out. The ticks come from [org.blackaddons.cheat.actions.CheatActionStepHandler],
 * before the player's own input each tick.
 *
 * With align first, it walks to where the recording started (Align) and faces its first camera before the first tick.
 */
object MovementPlayer {
    var active: Boolean = false
        private set

    private var data: MovementData? = null
    private var index = 0
    private var yawOffset = 0f
    private var current: Set<MoveKey> = emptySet()
    private var aim: Aim? = null
    private var aligning = false
    private var attackHold: Lease? = null
    private var useHold: Lease? = null

    /** What to hold this tick, or null while nothing plays (or it is still aligning). */
    val keys: Set<MoveKey>? get() = if (active && !aligning) current else null

    /** Ticks left before a timed playback stops; -1 plays to the end. */
    private var ticksLeft = -1

    private const val ALIGN_TIMEOUT_MS = 5000L

    /** Farther than this from the start after aligning, it plays anyway: the align did what it could. */
    private const val START_TOLERANCE = 0.3

    fun init() {
        // Last, so the glide is what gets drawn.
        EventBus.subscribe<RenderWorldEvent>(EventPriority.LOWEST) { frame(event.tickDelta) }
    }

    /**
     * False, with a chat line saying why, when it can't start. [timeoutTicks] above 0 stops the playback after that
     * many ticks even if the recording is longer. [alignFirst] walks to the recorded start first, for recordings that
     * have one.
     */
    fun play(name: String, timeoutTicks: Int = 0, alignFirst: Boolean = false): Boolean {
        if (!Platform.player.isInGame) return false
        if (MovementRecording.isRecording) {
            MovementChat.fail(MovementChat.tr("cannot_play_recording", "Cannot play a movement while recording."))
            return false
        }
        val loaded = MovementStorage.load(name)
        if (loaded == null) {
            MovementChat.fail(MovementChat.tr("not_found", "Movement '%s' not found.", name))
            return false
        }
        cancel()
        // The recording keeps its absolute yaw; shift it by whole turns so the camera doesn't spin to reach it.
        yawOffset = 360f * ((Platform.player.yaw - loaded.yaw[0]) / 360f).roundToInt()
        data = loaded
        index = 0
        ticksLeft = if (timeoutTicks > 0) timeoutTicks else -1
        current = emptySet()
        active = true
        aligning = alignFirst && loaded.hasStart
        if (aligning) {
            AlignEngine.start(
                loaded.startX, loaded.startZ, ALIGN_TIMEOUT_MS,
                lookAfter = true, useLookAfterCoords = false,
                postYaw = loaded.yaw[0] + yawOffset, postPitch = loaded.pitch[0],
                lookAtX = 0.0, lookAtY = 0.0, lookAtZ = 0.0,
                dontWaitForPerfectAlign = AlignSettings.mayFinishWhileMoving,
            )
        } else {
            aim = Platform.rotation.request(this, silent = false, priority = AimPriority.HIGH)
        }
        return true
    }

    fun cancel() {
        if (!active) return
        if (aligning) AlignEngine.cancel()
        active = false
        aligning = false
        data = null
        current = emptySet()
        aim?.release()
        aim = null
        releaseMouse()
    }

    private fun releaseMouse() {
        attackHold?.release()
        attackHold = null
        useHold?.release()
        useHold = null
    }

    /** The recorded clicks of this tick: holds while held, a single click for a press let go within the tick. */
    private fun replayMouse(bits: Int) {
        attackHold = replayButton(bits, MovementData.LEFT_PRESS, MovementData.LEFT_HELD, attackHold, MouseButton.ATTACK, ClientAction.Attack)
        useHold = replayButton(bits, MovementData.RIGHT_PRESS, MovementData.RIGHT_HELD, useHold, MouseButton.USE, ClientAction.Use)
    }

    private fun replayButton(bits: Int, pressBit: Int, heldBit: Int, hold: Lease?, button: MouseButton, click: ClientAction): Lease? {
        val pressed = bits and pressBit != 0
        val held = bits and heldBit != 0
        return when {
            // Starting a hold lands its first click on its own.
            held && hold == null -> Platform.interaction.hold(button, this)
            held -> {
                if (pressed) Platform.interaction.submit(click, owner = this)
                hold
            }
            else -> {
                hold?.release()
                if (pressed) Platform.interaction.submit(click, owner = this)
                null
            }
        }
    }

    fun tick() {
        if (!active) return
        val recording = data
        if (recording == null || !Platform.player.isInGame || Platform.movement.isScreenOpen) {
            cancel()
            return
        }
        if (aligning) {
            if (AlignEngine.active) return
            aligning = false
            val p = Platform.player
            if (hypot(p.x - recording.startX, p.z - recording.startZ) > START_TOLERANCE) {
                MovementChat.fail(MovementChat.tr("start_missed", "Could not reach the start of the movement exactly; playing from here."))
            }
            aim = Platform.rotation.request(this, silent = false, priority = AimPriority.HIGH)
        }
        if (index >= recording.length || ticksLeft == 0) {
            cancel()
            return
        }
        if (ticksLeft > 0) ticksLeft--
        current = MovementData.keysOf(recording.keys[index])
        replayMouse(recording.keys[index])
        // Exactly the recorded camera for this tick's movement.
        // Like the mouse: a programmatic set would hold clicks and mining back until the rotation packet, all movement long.
        aim?.setLikeMouse(recording.yaw[index] + yawOffset, recording.pitch[index])
        index++
    }

    /** Between ticks: from the camera this tick moved with toward the next tick's, by how far the frame is into the tick. */
    private fun frame(tickDelta: Float) {
        if (!active || aligning) return
        val recording = data ?: return
        val lease = aim ?: return
        if (lease.isEnded || index <= 0 || index >= recording.length) return
        val t = tickDelta.coerceIn(0f, 1f)
        val from = index - 1
        val yaw = recording.yaw[from] + (recording.yaw[index] - recording.yaw[from]) * t
        val pitch = recording.pitch[from] + (recording.pitch[index] - recording.pitch[from]) * t
        lease.setLikeMouse(yaw + yawOffset, pitch.coerceIn(-90f, 90f))
    }
}
