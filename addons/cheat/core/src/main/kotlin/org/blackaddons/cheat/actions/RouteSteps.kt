package org.blackaddons.cheat.actions

import org.blackaddons.api.Platform
import org.blackaddons.api.actions.StepCategory
import org.blackaddons.api.actions.StepContext
import org.blackaddons.api.ui.node.NodeProperty
import org.blackaddons.api.ui.node.NodeRows
import org.blackaddons.api.ui.node.nodeProperties
import org.blackaddons.api.util.I18n
import org.blackaddons.api.util.containsIgnoreCase
import org.blackaddons.api.world.Vec3d
import org.blackaddons.cheat.movement.MovementPlayer
import org.blackaddons.cheat.movement.MovementStorage
import kotlin.math.floor
import kotlin.math.roundToInt

// The same keys as CheatSteps, so every step reads as one editor.
private val tr = I18n.scope("blackaddons.actions")

private fun prop(key: String, fallback: String): String = tr("graph.prop.$key", fallback)

/*
 * Field names are the ones the pre-1.0 builds saved, so imported steps keep their settings. They differ only where a
 * setting changed meaning: rotationSpeed became aimSpeed, the same multiplier ROTATE uses.
 */

/** Walks to X/Z with plain movement keys and stops on the spot. */
object WalkToStep : CheatStep<WalkToStep.Params>("WALK_TO") {
    data class Params(
        var targetX: Double = 0.0,
        var targetZ: Double = 0.0,
        /** Timeout. 0 means 10 seconds. */
        var durationSeconds: Float = 0f,
        var walkSneak: Boolean = false,
        /** Runs an Align on the target once the walk stops. */
        var walkExactFinish: Boolean = false,
        /** 100 is the plain physics. Lower it if the walk overshoots, raise it if it stops short. */
        var walkSpeedPercent: Float = 100f,
        var walkArrivalRadius: Float = 0.2f,
        var walkLookAtTarget: Boolean = true,
        var instaSnap: Boolean = false,
        var aimSpeed: Float = 1f,
        /** Degrees per tick, as the old builds saved it. 0 means Rotation Speed times [aimSpeed]. */
        var rotationSpeed: Float = 0f,
        /** Where the view goes when it turns. The default keeps the pitch, as the old builds did. */
        var walkLook: WalkLook = WalkLook.DIRECTION,
        var walkPitch: Float = 30f,
        var walkLookX: Double = 0.0,
        var walkLookY: Double = 0.0,
        var walkLookZ: Double = 0.0,
        /** Stands still until the first turn is done; off walks off at once and turns on the way. */
        var walkTurnFirst: Boolean = true,
        /** Once the walk has passed [walkSwitchX]/[walkSwitchZ], the view moves smoothly to the second look point. */
        var walkSwitchLook: Boolean = false,
        var walkSwitchX: Double = 0.0,
        var walkSwitchZ: Double = 0.0,
        var walkSwitchLookX: Double = 0.0,
        var walkSwitchLookY: Double = 0.0,
        var walkSwitchLookZ: Double = 0.0,
    )

    /** How Walk To aims while "Look at target first" is on. */
    enum class WalkLook(val key: String, val fallback: String) {
        /** Turns toward the target and keeps the current pitch. */
        DIRECTION("walk_look_direction", "Direction (keep pitch)"),
        /** Turns toward the target with a set pitch. */
        PITCH("walk_look_pitch", "Direction + pitch"),
        /** Turns toward the ground at the target. */
        GROUND("walk_look_ground", "Ground at target"),
        /** Looks at a set point and keeps looking at it while walking. */
        POINT("walk_look_point", "Look at point"),
        ;

        val label: String get() = prop(key, fallback)
    }

    private const val DEFAULT_TIMEOUT_MS = 10_000L
    private const val HALF = 0.5

    override val displayName: String get() = tr("step_type.walk_to", "Walk To")
    override val category: StepCategory get() = StepCategory.MOVEMENT

    override fun newParams() = Params()

    override fun execute(params: Params, context: StepContext) {
        // 0, 0 is the field's default, not a place anyone walks to: fall back to the waypoint running the step.
        val target = if (params.targetX != 0.0 || params.targetZ != 0.0) Vec3d(params.targetX, 0.0, params.targetZ) else context.waypoint ?: return
        val timeoutMs = if (params.durationSeconds > 0f) (params.durationSeconds * 1000f).toLong() else DEFAULT_TIMEOUT_MS
        val lookPoint = when (params.walkLook) {
            // The top of the block you stand on, at the target.
            WalkLook.GROUND -> Vec3d(target.x, Platform.player.y, target.z)
            WalkLook.POINT -> Vec3d(params.walkLookX, params.walkLookY, params.walkLookZ)
            else -> null
        }
        CheatActionStepHandler.startWalk(
            target.x, target.z, params.walkSneak, params.walkArrivalRadius, params.walkSpeedPercent, params.walkExactFinish,
            timeoutMs, params.walkLookAtTarget, params.instaSnap, RotateSettings.stepSpeed(params.rotationSpeed, params.aimSpeed),
            lookPitch = params.walkPitch.takeIf { params.walkLook == WalkLook.PITCH },
            lookPoint = lookPoint,
            followPoint = params.walkLook == WalkLook.POINT,
            turnFirst = params.walkTurnFirst,
            switchAt = if (params.walkSwitchLook) Vec3d(params.walkSwitchX, 0.0, params.walkSwitchZ) else null,
            switchLook = if (params.walkSwitchLook) Vec3d(params.walkSwitchLookX, params.walkSwitchLookY, params.walkSwitchLookZ) else null,
        )
    }

    override fun summary(params: Params): String = "X:${params.targetX.toInt()} Z:${params.targetZ.toInt()}"

    // Classic step timing holds the queue on this alone. Exact Finish's Align holds it through AlignStep.
    override fun isBusy(): Boolean = WalkEngine.active

    override fun properties(params: Params): List<NodeProperty> = nodeProperties {
        coordinates(params::targetX, null, params::targetZ)
        note(tr("step.walk_to_help", "Leave X and Z at 0 to walk to the waypoint that runs this step."))
        number(prop("timeout", "Timeout"), params::durationSeconds, 0.5, min = 0.0, decimals = 1)
        number(prop("arrival_radius", "Arrival radius"), params::walkArrivalRadius, 0.05, min = 0.01, max = 5.0)
        number(prop("speed_correction", "Speed correction %"), params::walkSpeedPercent, 5.0, min = 10.0, max = 300.0, decimals = 0)
        toggle(prop("sneak", "Sneak"), params::walkSneak)
        toggle(prop("exact_finish", "Exact finish (Align)"), params::walkExactFinish)
        toggle(prop("look_at_target", "Look at target first"), params::walkLookAtTarget)
        if (params.walkLookAtTarget) lookRows(params)
        toggle(prop("walk_switch_look", "Switch look on the way"), params::walkSwitchLook)
        if (params.walkSwitchLook) {
            number(prop("walk_switch_x", "Switch at X"), params::walkSwitchX, 0.5)
            number(prop("walk_switch_z", "Switch at Z"), params::walkSwitchZ, 0.5)
            buttons(
                prop("here", "Here") to {
                    // The middle of the block you stand on.
                    params.walkSwitchX = floor(Platform.player.x) + HALF
                    params.walkSwitchZ = floor(Platform.player.z) + HALF
                },
            )
            number(prop("walk_switch_look_x", "Then look X"), params::walkSwitchLookX, 0.5)
            number(prop("walk_switch_look_y", "Then look Y"), params::walkSwitchLookY, 0.5)
            number(prop("walk_switch_look_z", "Then look Z"), params::walkSwitchLookZ, 0.5)
            buttons(
                prop("look", "Look") to {
                    Platform.interaction.crosshairBlock?.let {
                        params.walkSwitchLookX = it.x + HALF
                        params.walkSwitchLookY = it.y + HALF
                        params.walkSwitchLookZ = it.z + HALF
                    }
                },
            )
            note(
                tr(
                    "step.walk_switch_look_help",
                    "Once you have walked past this block, the view turns smoothly to the second point and stays on it.",
                ),
            )
        }
        if (!params.walkLookAtTarget && !params.walkSwitchLook) return@nodeProperties
        number(prop("speed", "Speed"), params::aimSpeed, 0.1, min = 0.1, max = 5.0, decimals = 1)
        toggle(prop("instant_snap", "Instant snap"), params::instaSnap)
    }

    private fun NodeRows.lookRows(params: Params) {
        choice(prop("walk_look", "Look"), WalkLook.entries.map { it.label }, { params.walkLook.ordinal }) {
            params.walkLook = WalkLook.entries[it]
        }
        when (params.walkLook) {
            WalkLook.DIRECTION -> {}
            WalkLook.PITCH -> {
                number(prop("pitch", "Pitch"), { params.walkPitch.toDouble() }, { params.walkPitch = it.toFloat().coerceIn(-90f, 90f) }, 1.0, decimals = 1)
                buttons(prop("capture", "Capture") to { params.walkPitch = (Platform.player.pitch * 10f).roundToInt() / 10f })
            }
            WalkLook.GROUND -> note(tr("step.walk_look_ground_help", "Looks at the ground at the walk target before walking."))
            WalkLook.POINT -> {
                number(prop("look_x", "Look X"), params::walkLookX, 0.5)
                number(prop("look_y", "Look Y"), params::walkLookY, 0.5)
                number(prop("look_z", "Look Z"), params::walkLookZ, 0.5)
                buttons(
                    prop("look", "Look") to {
                        // The middle of the block in the crosshair; type exact decimals into the fields for any other spot.
                        Platform.interaction.crosshairBlock?.let {
                            params.walkLookX = it.x + HALF
                            params.walkLookY = it.y + HALF
                            params.walkLookZ = it.z + HALF
                        }
                    },
                )
                note(tr("step.walk_look_point_help", "Looks at this point and keeps looking at it while walking."))
            }
        }
        toggle(prop("walk_turn_first", "Turn before walking"), params::walkTurnFirst)
    }
}

/** Steers to X/Z in the air (a fall, or a high jump with jump boost), with the same settings as WALK_TO. */
object AirMoveToStep : CheatStep<AirMoveToStep.Params>("AIR_MOVE_TO") {
    data class Params(
        var targetX: Double = 0.0,
        var targetZ: Double = 0.0,
        /** Timeout, counted from the start, so it includes the wait for the jump. 0 means 10 seconds. */
        var durationSeconds: Float = 0f,
        var walkSneak: Boolean = false,
        /** Runs an Align on the target once the player has landed. */
        var walkExactFinish: Boolean = false,
        /** 100 is the plain physics. Lower it if it overshoots, raise it if it falls short. */
        var walkSpeedPercent: Float = 100f,
        var walkArrivalRadius: Float = 0.2f,
        /** Keep steering until the landing; off ends the step as soon as it hangs still over the target. */
        var airEndOnLanding: Boolean = true,
        var walkLookAtTarget: Boolean = false,
        var instaSnap: Boolean = false,
        var aimSpeed: Float = 1f,
        /** Degrees per tick. 0 means Rotation Speed times [aimSpeed]. */
        var rotationSpeed: Float = 0f,
    )

    private const val DEFAULT_TIMEOUT_MS = 10_000L

    override val displayName: String get() = tr("step_type.air_move_to", "Air Move To")
    override val category: StepCategory get() = StepCategory.MOVEMENT

    override fun newParams() = Params()

    override fun execute(params: Params, context: StepContext) {
        // 0, 0 is the field's default: fall back to the waypoint running the step.
        val target = if (params.targetX != 0.0 || params.targetZ != 0.0) Vec3d(params.targetX, 0.0, params.targetZ) else context.waypoint ?: return
        val timeoutMs = if (params.durationSeconds > 0f) (params.durationSeconds * 1000f).toLong() else DEFAULT_TIMEOUT_MS
        CheatActionStepHandler.startAirMove(
            target.x, target.z, params.walkSneak, params.walkArrivalRadius, params.walkSpeedPercent, params.walkExactFinish,
            params.airEndOnLanding, timeoutMs, params.walkLookAtTarget, params.instaSnap,
            RotateSettings.stepSpeed(params.rotationSpeed, params.aimSpeed),
        )
    }

    override fun summary(params: Params): String = "X:${params.targetX.toInt()} Z:${params.targetZ.toInt()}"

    // Classic step timing holds the queue on this, like WALK_TO.
    override fun isBusy(): Boolean = AirEngine.active

    override fun properties(params: Params): List<NodeProperty> = nodeProperties {
        coordinates(params::targetX, null, params::targetZ)
        note(tr("step.air_move_to_help", "Leave X and Z at 0 to fly to the waypoint that runs this step. It waits until you are in the air, then steers until you land."))
        number(prop("timeout", "Timeout"), params::durationSeconds, 0.5, min = 0.0, decimals = 1)
        number(prop("arrival_radius", "Arrival radius"), params::walkArrivalRadius, 0.05, min = 0.01, max = 5.0)
        number(prop("speed_correction", "Speed correction %"), params::walkSpeedPercent, 5.0, min = 10.0, max = 300.0, decimals = 0)
        toggle(prop("end_on_landing", "Steer until landing"), params::airEndOnLanding)
        toggle(prop("sneak", "Sneak"), params::walkSneak)
        toggle(prop("exact_finish", "Exact finish (Align)"), params::walkExactFinish)
        toggle(prop("look_at_target", "Look at target first"), params::walkLookAtTarget)
        if (!params.walkLookAtTarget) return@nodeProperties
        number(prop("speed", "Speed"), params::aimSpeed, 0.1, min = 0.1, max = 5.0, decimals = 1)
        toggle(prop("instant_snap", "Instant snap"), params::instaSnap)
    }
}

/** Turns to look at an exact point. Unlike ROTATE it never aims by angle. */
object LookAtStep : CheatStep<LookAtStep.Params>("LOOK_AT") {
    data class Params(
        var targetX: Double = 0.0,
        var targetY: Double = 0.0,
        var targetZ: Double = 0.0,
        var aimSpeed: Float = 1f,
        /** Degrees per tick, as the old builds saved it. 0 means Rotation Speed times [aimSpeed]. */
        var rotationSpeed: Float = 0f,
        var lookAtSeconds: Float = 0f,
        var instaSnap: Boolean = false,
    )

    override val displayName: String get() = tr("step_type.look_at", "Look At")
    override val category: StepCategory get() = StepCategory.MOVEMENT

    override fun newParams() = Params()

    override fun execute(params: Params, context: StepContext) {
        if (params.targetX == 0.0 && params.targetY == 0.0 && params.targetZ == 0.0) return
        CheatActionStepHandler.lookAt(
            Vec3d(params.targetX, params.targetY, params.targetZ), RotateSettings.stepSpeed(params.rotationSpeed, params.aimSpeed),
            params.lookAtSeconds, params.instaSnap,
        )
    }

    override fun summary(params: Params): String = "X:${params.targetX.toInt()} Y:${params.targetY.toInt()} Z:${params.targetZ.toInt()}"

    override fun properties(params: Params): List<NodeProperty> = nodeProperties {
        coordinates(params::targetX, params::targetY, params::targetZ)
        number(prop("speed", "Speed"), params::aimSpeed, 0.1, min = 0.1, max = 5.0, decimals = 1)
        number(prop("look_time", "Look time"), params::lookAtSeconds, 0.1, min = 0.0, decimals = 1)
        toggle(prop("instant_snap", "Instant snap"), params::instaSnap)
    }
}

/** Plays a recording from the Movement Recorder. Opening any screen stops it. */
private const val TICKS_PER_SECOND = 20f

object PlayMovementStep : CheatStep<PlayMovementStep.Params>("PLAY_MOVEMENT") {
    data class Params(
        var movementName: String = "",
        /** Stops the playback after this long. 0 plays the whole recording, as the old builds did. */
        var durationSeconds: Float = 0f,
        /** Aligns onto the recorded start and its first camera before playing, so the route lines up. */
        var movementAlignFirst: Boolean = false,
    )

    override val displayName: String get() = tr("step_type.play_movement", "Play Movement")
    override val category: StepCategory get() = StepCategory.MOVEMENT

    override fun newParams() = Params()

    override fun execute(params: Params, context: StepContext) {
        if (params.movementName.isBlank()) return
        CheatActionStepHandler.resetForPlayback()
        MovementPlayer.play(
            params.movementName,
            timeoutTicks = (params.durationSeconds * TICKS_PER_SECOND).roundToInt(),
            alignFirst = params.movementAlignFirst,
        )
    }

    override fun summary(params: Params): String = params.movementName

    // Classic step timing holds the queue on this alone.
    override fun isBusy(): Boolean = MovementPlayer.active

    override fun properties(params: Params): List<NodeProperty> = nodeProperties {
        text(
            prop("movement", "Movement"), params::movementName, "my_route",
            suggestions = { query ->
                val names = MovementStorage.list()
                if (query.isEmpty()) names else names.filter { it.containsIgnoreCase(query) }
            },
        )
        number(prop("timeout_optional", "Timeout (0 = none)"), params::durationSeconds, 0.5, min = 0.0, decimals = 1)
        toggle(prop("align_to_start", "Align to start first"), params::movementAlignFirst)
        if (MovementStorage.list().isEmpty()) {
            note(tr("step.play_movement_empty", "No movements saved yet. Record one with the Movement Recorder hotkey, then /b movement save <name>."))
        } else {
            note(tr("step.play_movement_help", "Opening any screen (Esc) stops the playback."))
        }
    }
}
