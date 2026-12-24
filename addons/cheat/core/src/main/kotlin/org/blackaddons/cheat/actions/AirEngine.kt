package org.blackaddons.cheat.actions

import org.blackaddons.api.Platform
import org.blackaddons.api.player.MoveKey
import org.blackaddons.api.world.ViewAngles
import java.util.EnumSet
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Runs an AIR_MOVE_TO step: steers the player to X/Z while airborne (a fall, or a high jump with jump boost), the way
 * WALK_TO does on the ground. Every airborne tick it tries the nine key combinations and keeps the one whose air glide
 * comes to rest nearest the target. Until the player leaves the ground it presses nothing, so a run-up or the jump
 * itself stays yours. Sprint is held off while steering, because sprint changes the air speed.
 */
internal object AirEngine {
    private const val AIR_DRAG = 0.91f

    /** The player's air acceleration without sprint (`getFlyingSpeed`). */
    private const val AIR_SPEED = 0.02
    private const val MOVEMENT_INPUT_SCALE = 0.98
    private const val STOPPED_SPEED = 0.01
    private const val MIN_LOOK_DISTANCE = 0.05
    private const val EXACT_FINISH_TIMEOUT_MS = 5000L
    private const val TIE_EPSILON = 1.0e-9
    private const val MIN_INPUT_SQ = 1.0e-7

    /** forward, strafe (left positive), like Minecraft's input vector. */
    private val CANDIDATES = arrayOf(
        intArrayOf(0, 0), intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1),
        intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1),
    )

    var active: Boolean = false
        private set

    private var targetX = 0.0
    private var targetZ = 0.0
    private var sneak = false
    private var arrivalRadius = 0.2
    private var speedFactor = 1.0
    private var exactFinish = false
    private var endOnLanding = true
    private var startedAt = TimeSource.Monotonic.markNow()
    private var timeoutMs = 10_000L
    private var wasAirborne = false
    private var lookAtTarget = false
    private var instaSnap = false
    private var aimSpeed = 12f
    private var forward = 0
    private var strafe = 0

    /** What to hold this tick, or null to leave the player's own keys alone (still on the ground). */
    val keys: Set<MoveKey>?
        get() {
            if (!active || !wasAirborne) return null
            return EnumSet.noneOf(MoveKey::class.java).apply {
                if (forward > 0) add(MoveKey.FORWARD)
                if (forward < 0) add(MoveKey.BACKWARD)
                if (strafe > 0) add(MoveKey.LEFT)
                if (strafe < 0) add(MoveKey.RIGHT)
                if (sneak) add(MoveKey.SNEAK)
            }
        }

    fun start(
        x: Double,
        z: Double,
        sneak: Boolean,
        arrivalRadius: Float,
        speedPercent: Float,
        exactFinish: Boolean,
        endOnLanding: Boolean,
        timeoutMs: Long,
        lookAtTarget: Boolean,
        instaSnap: Boolean,
        /** Degrees per tick. */
        aimSpeed: Float,
    ) {
        targetX = x
        targetZ = z
        this.sneak = sneak
        this.arrivalRadius = arrivalRadius.toDouble().coerceAtLeast(0.01)
        speedFactor = (speedPercent / 100.0).coerceAtLeast(0.1)
        this.exactFinish = exactFinish
        this.endOnLanding = endOnLanding
        this.timeoutMs = timeoutMs
        this.lookAtTarget = lookAtTarget
        this.instaSnap = instaSnap
        this.aimSpeed = aimSpeed
        startedAt = TimeSource.Monotonic.markNow()
        wasAirborne = false
        forward = 0
        strafe = 0
        active = true
        if (!Platform.player.onGround) takeOff()
    }

    fun cancel() {
        if (!active) return
        active = false
        forward = 0
        strafe = 0
        if (!AlignEngine.active && !WalkEngine.active) Platform.movement.setSprintBlocked(false)
    }

    /** Runs after the tick's movement, so the keys it picks apply to the next one. */
    fun tick() {
        if (!active) return

        val player = Platform.player
        val movement = Platform.movement
        if (!player.isInGame || movement.isScreenOpen || movement.isPassenger || movement.isFallFlying) {
            cancel()
            return
        }
        if (startedAt.elapsedNow() > timeoutMs.milliseconds) {
            cancel()
            return
        }

        if (!wasAirborne) {
            // Waiting for the jump or the fall; the player's keys stay theirs.
            if (player.onGround) return
            takeOff()
        }

        if (player.onGround || movement.isClimbing || movement.isInFluid) {
            finish()
            return
        }
        if (movement.isSprinting) movement.stopSprinting()

        val dx = targetX - player.x
        val dz = targetZ - player.z
        val distance = hypot(dx, dz)

        val vx = movement.velocityX
        val vz = movement.velocityZ
        val speed = hypot(vx, vz)

        val drag = AlignSolver.modifiedFriction(AIR_DRAG, movement.airDragModifier).toDouble()
        val acceleration = AIR_SPEED * speedFactor
        val inputScale = if (sneak && movement.isCrouching) movement.sneakingSpeed.toDouble() else 1.0

        val yawRad = Math.toRadians(movement.serverYaw.toDouble())
        val sinYaw = sin(yawRad)
        val cosYaw = cos(yawRad)
        // Pressing nothing after this tick, the velocity shrinks geometrically: the whole glide is v / (1 - drag).
        val coast = 1.0 / (1.0 - drag)

        var bestForward = 0
        var bestStrafe = 0
        var bestError = Double.MAX_VALUE
        for ((f, s) in CANDIDATES) {
            val (ax, az) = accelerationFor(s, f, inputScale, acceleration, sinYaw, cosYaw)
            val restX = (vx + ax) * coast
            val restZ = (vz + az) * coast
            val error = hypot(dx - restX, dz - restZ)
            if (error < bestError - TIE_EPSILON) {
                bestError = error
                bestForward = f
                bestStrafe = s
            }
        }

        val bestIsStop = bestForward == 0 && bestStrafe == 0
        if (!endOnLanding && speed < STOPPED_SPEED && (distance <= arrivalRadius || bestIsStop)) {
            finish()
            return
        }
        // Over the target and drifting to a stop: hold still, keep correcting until the landing.
        if (distance <= arrivalRadius && bestIsStop) {
            forward = 0
            strafe = 0
            return
        }
        forward = bestForward
        strafe = bestStrafe
    }

    private fun takeOff() {
        wasAirborne = true
        Platform.movement.setSprintBlocked(true)
        val player = Platform.player
        val dx = targetX - player.x
        val dz = targetZ - player.z
        // No time to wait for the turn up here: it turns while steering.
        if (lookAtTarget && hypot(dx, dz) > MIN_LOOK_DISTANCE) {
            val yaw = ViewAngles.wrapYaw(Math.toDegrees(atan2(dz, dx)).toFloat() - 90f)
            val aim = ActionAim.lease()
            aim.turnTo(yaw, player.pitch, RotateSettings.params(aimSpeed, humanize = !instaSnap))
            if (instaSnap) aim.snap()
        }
    }

    private fun finish() {
        cancel()
        if (!exactFinish) return
        AlignEngine.start(
            targetX, targetZ, EXACT_FINISH_TIMEOUT_MS,
            lookAfter = false, useLookAfterCoords = false, postYaw = 0f, postPitch = 0f,
            lookAtX = 0.0, lookAtY = 0.0, lookAtZ = 0.0,
            dontWaitForPerfectAlign = AlignSettings.mayFinishWhileMoving,
        )
    }

    /** Minecraft's `getInputVector`: the input, normalized past length 1, scaled and turned by the yaw. */
    private fun accelerationFor(strafe: Int, forward: Int, inputScale: Double, acceleration: Double, sinYaw: Double, cosYaw: Double): Pair<Double, Double> {
        var x = strafe * MOVEMENT_INPUT_SCALE * inputScale
        var z = forward * MOVEMENT_INPUT_SCALE * inputScale
        val lengthSq = x * x + z * z
        if (lengthSq < MIN_INPUT_SQ) return 0.0 to 0.0
        if (lengthSq > 1.0) {
            val length = sqrt(lengthSq)
            x /= length
            z /= length
        }
        x *= acceleration
        z *= acceleration
        return (x * cosYaw - z * sinYaw) to (z * cosYaw + x * sinYaw)
    }
}
