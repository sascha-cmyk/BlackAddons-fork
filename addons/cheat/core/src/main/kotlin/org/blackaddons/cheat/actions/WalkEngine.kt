package org.blackaddons.cheat.actions

import org.blackaddons.api.Platform
import org.blackaddons.api.player.MoveKey
import org.blackaddons.api.world.Vec3d
import org.blackaddons.api.world.ViewAngles
import java.util.EnumSet
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Runs a WALK_TO step. Every tick it tries the nine key combinations and keeps the one whose coasting stop lands
 * nearest the target, so the player walks there with plain movement keys and comes to rest on it. Sprint is held off
 * the whole way, because sprint physics would break the prediction.
 */
internal object WalkEngine {
    private const val BASE_AIR_DRAG = 0.91f
    private const val MOVEMENT_SPEED_FACTOR = 0.21600002f
    private const val MOVEMENT_INPUT_SCALE = 0.98
    private const val VANILLA_FRICTION = 0.6
    private const val STOPPED_SPEED = 0.01
    private const val MIN_LOOK_DISTANCE = 0.05
    private const val SNEAK_WAIT_MAX_TICKS = 5
    private const val MAX_LOOK_TICKS = 100
    private const val EXACT_FINISH_TIMEOUT_MS = 5000L
    private const val TIE_EPSILON = 1.0e-9
    private const val MIN_INPUT_SQ = 1.0e-7

    /*
     * Following a look point while walking: a critically damped spring on yaw and pitch, so the view speeds up and
     * slows down smoothly instead of moving at a constant rate with hard corners. Per tick: about 4 / ω ticks to settle.
     */
    private const val FOLLOW_OMEGA = 0.6
    private const val FOLLOW_SETTLED_DEGREES = 0.02
    private const val FOLLOW_SETTLED_SPEED = 0.05
    private const val SWITCH_RADIUS = 0.5
    private const val NANOS_PER_TICK = 50_000_000.0
    private const val MAX_FRAME_TICKS = 2.0
    private const val STANDING_EYE = 1.62
    private const val SNEAKING_EYE = 1.27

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
    private var startedAt = TimeSource.Monotonic.markNow()
    private var timeoutMs = 10_000L
    private var sneakWaitTicks = 0
    private var lookingPhase = false
    private var lookTicks = 0
    private var forward = 0
    private var strafe = 0

    // The point to keep looking at while walking, or null.
    private var follow: Vec3d? = null
    private var followSpeed = 12f
    private var followParams = RotateSettings.params(12f, humanize = true)
    private var lastFrame = 0L
    private var yawVelocity = 0.0
    private var pitchVelocity = 0.0

    // Where the walk began, and the point past which the view switches to [switchLook].
    private var startX = 0.0
    private var startZ = 0.0
    private var switchAt: Vec3d? = null
    private var switchLook: Vec3d? = null

    /** True while a walk keeps its view on a look point, so the action aim stays held. */
    val isFollowing: Boolean get() = active && follow != null

    /** What to hold this tick, or null while not walking. */
    val keys: Set<MoveKey>?
        get() {
            if (!active) return null
            return EnumSet.noneOf(MoveKey::class.java).apply {
                if (forward > 0) add(MoveKey.FORWARD)
                if (forward < 0) add(MoveKey.BACKWARD)
                if (strafe > 0) add(MoveKey.LEFT)
                if (strafe < 0) add(MoveKey.RIGHT)
                if (sneak) add(MoveKey.SNEAK)
            }
        }

    /** [speedPercent] scales the predicted acceleration: under 100 if it overshoots, over 100 if it stops short. */
    fun start(
        x: Double,
        z: Double,
        sneak: Boolean,
        arrivalRadius: Float,
        speedPercent: Float,
        exactFinish: Boolean,
        timeoutMs: Long,
        lookAtTarget: Boolean,
        instaSnap: Boolean,
        /** Degrees per tick. */
        aimSpeed: Float,
        /** Turns to this pitch instead of keeping the current one. Ignored with [lookPoint]. */
        lookPitch: Float? = null,
        /** Turns to this point instead of along the walk. */
        lookPoint: Vec3d? = null,
        /** Keeps the view on [lookPoint] the whole walk. */
        followPoint: Boolean = false,
        /** Stands still until the first turn is done. False walks off at once and turns on the way. */
        turnFirst: Boolean = true,
        /** Once the walk has passed this point (along the line from start to target), the view moves to [switchLook]. */
        switchAt: Vec3d? = null,
        switchLook: Vec3d? = null,
    ) {
        targetX = x
        targetZ = z
        this.sneak = sneak
        this.arrivalRadius = arrivalRadius.toDouble().coerceAtLeast(0.01)
        speedFactor = (speedPercent / 100.0).coerceAtLeast(0.1)
        this.exactFinish = exactFinish
        this.timeoutMs = timeoutMs
        startedAt = TimeSource.Monotonic.markNow()
        sneakWaitTicks = 0
        lookingPhase = false
        lookTicks = 0
        forward = 0
        strafe = 0

        follow = null
        lastFrame = 0L
        yawVelocity = 0.0
        pitchVelocity = 0.0
        val player = Platform.player
        startX = player.x
        startZ = player.z
        this.switchAt = switchAt?.takeIf { switchLook != null }
        this.switchLook = switchLook
        followSpeed = aimSpeed
        followParams = RotateSettings.params(aimSpeed, humanize = !instaSnap)
        val dx = x - player.x
        val dz = z - player.z
        if (lookAtTarget && player.isInGame) {
            val params = followParams
            val aim = ActionAim.lease()
            val turned = when {
                // Walking off at once: the spring turns to the point on the way, so there is no corner when it takes over.
                lookPoint != null && followPoint && !turnFirst && !instaSnap -> false
                lookPoint != null -> {
                    aim.turnToPoint(lookPoint, params)
                    true
                }
                hypot(dx, dz) > MIN_LOOK_DISTANCE -> {
                    val yaw = ViewAngles.wrapYaw(Math.toDegrees(atan2(dz, dx)).toFloat() - 90f)
                    aim.turnTo(yaw, (lookPitch ?: player.pitch).coerceIn(-90f, 90f), params)
                    true
                }
                else -> false
            }
            if (turned) {
                if (instaSnap) aim.snap()
                lookingPhase = turnFirst
            }
            if (followPoint && lookPoint != null) follow = lookPoint
        }

        Platform.movement.setSprintBlocked(true)
        active = true
    }

    fun cancel() {
        if (!active) return
        active = false
        follow = null
        switchAt = null
        forward = 0
        strafe = 0
        // Align shares the sprint block; Exact Finish hands over to it.
        if (!AlignEngine.active && !AirEngine.active) Platform.movement.setSprintBlocked(false)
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
        // An Exact Finish align from an earlier walk, or one queued alongside, drives until it is done.
        if (AlignEngine.active) return
        if (movement.isSprinting) movement.stopSprinting()

        val dx = targetX - player.x
        val dz = targetZ - player.z
        val distance = hypot(dx, dz)

        if (sneak && !movement.isCrouching && sneakWaitTicks < SNEAK_WAIT_MAX_TICKS) {
            sneakWaitTicks++
            stand()
            return
        }

        if (lookingPhase) {
            lookTicks++
            if (ActionAim.isBusy && lookTicks <= MAX_LOOK_TICKS) {
                stand()
                return
            }
            lookingPhase = false
        }

        checkSwitch(player.x, player.z)

        follow?.let { point ->
            // No Rotate: the silent aim can't be pulled per frame, so it turns again whenever it has settled.
            if (ActionAim.silentSpan) {
                val aim = ActionAim.lease()
                if (!aim.isTurning) aim.turnToPoint(point, followParams)
            }
        }

        if (!player.onGround) {
            stand()
            return
        }

        val vx = movement.velocityX
        val vz = movement.velocityZ
        val speed = hypot(vx, vz)

        val blockFriction = AlignSolver.modifiedFriction(movement.surfaceSlipperiness, movement.frictionModifier)
        val drag = (blockFriction * AlignSolver.modifiedFriction(BASE_AIR_DRAG, movement.airDragModifier)).toDouble()
        val walkSpeed = if (blockFriction > VANILLA_FRICTION) {
            movement.movementSpeed * (MOVEMENT_SPEED_FACTOR / (blockFriction * blockFriction * blockFriction))
        } else {
            movement.movementSpeed
        }
        val acceleration = walkSpeed * speedFactor
        val inputScale = if (sneak && movement.isCrouching) movement.sneakingSpeed.toDouble() else 1.0

        val yawRad = Math.toRadians(movement.serverYaw.toDouble())
        val sinYaw = sin(yawRad)
        val cosYaw = cos(yawRad)
        // Pressing nothing after this tick, the velocity shrinks geometrically: the whole slide is v / (1 - drag).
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
        if (speed < STOPPED_SPEED && (distance <= arrivalRadius || bestIsStop)) {
            finish()
            return
        }
        forward = bestForward
        strafe = bestStrafe
    }

    /** Switches the view to the second look point once the walk has passed [switchAt]. */
    private fun checkSwitch(px: Double, pz: Double) {
        val at = switchAt ?: return
        val dirX = targetX - startX
        val dirZ = targetZ - startZ
        val lengthSq = dirX * dirX + dirZ * dirZ
        val passed = if (lengthSq < SWITCH_RADIUS * SWITCH_RADIUS) {
            hypot(at.x - px, at.z - pz) <= SWITCH_RADIUS
        } else {
            // Progress along the walk, so stepping a little to the side of the block still counts.
            (px - startX) * dirX + (pz - startZ) * dirZ >= (at.x - startX) * dirX + (at.z - startZ) * dirZ
        }
        if (!passed) return
        switchAt = null
        follow = switchLook
        // Never stand still for the first turn once the walk is past the switch.
        lookingPhase = false
    }

    /** Pulls the camera toward the look point every frame while walking, with smooth speed-up and slow-down. */
    fun frame() {
        val point = follow
        if (point == null || !active || lookingPhase || ActionAim.silentSpan || !Platform.player.isInGame || Platform.movement.isScreenOpen) {
            lastFrame = 0L
            yawVelocity = 0.0
            pitchVelocity = 0.0
            return
        }
        // A humanized first turn that is still running finishes first; the spring then picks up from there.
        if (ActionAim.isTurning) {
            lastFrame = 0L
            return
        }
        val now = System.nanoTime()
        val dt = if (lastFrame == 0L) 1.0 else ((now - lastFrame) / NANOS_PER_TICK).coerceIn(0.0, MAX_FRAME_TICKS)
        lastFrame = now
        if (dt <= 0.0) return

        val player = Platform.player
        // The frame-interpolated eye, so walking doesn't make the goal jump once per tick.
        val eyeHeight = if (player.isSneaking) SNEAKING_EYE else STANDING_EYE
        val eye = Vec3d(player.renderX, player.renderY + eyeHeight, player.renderZ)
        val (goalYaw, goalPitch) = ViewAngles.between(eye, point)
        val dYaw = ViewAngles.yawDelta(player.yaw, goalYaw).toDouble()
        val dPitch = (goalPitch - player.pitch).toDouble()
        val dist = sqrt(dYaw * dYaw + dPitch * dPitch)
        val speed = sqrt(yawVelocity * yawVelocity + pitchVelocity * pitchVelocity)
        if (dist < FOLLOW_SETTLED_DEGREES && speed < FOLLOW_SETTLED_SPEED) {
            yawVelocity = 0.0
            pitchVelocity = 0.0
            return
        }

        // Critically damped spring, in degrees per tick, capped at the step's speed.
        val omega = FOLLOW_OMEGA
        yawVelocity += (omega * omega * dYaw - 2.0 * omega * yawVelocity) * dt
        pitchVelocity += (omega * omega * dPitch - 2.0 * omega * pitchVelocity) * dt
        val newSpeed = sqrt(yawVelocity * yawVelocity + pitchVelocity * pitchVelocity)
        val cap = followSpeed.toDouble().coerceAtLeast(0.1)
        if (newSpeed > cap) {
            yawVelocity *= cap / newSpeed
            pitchVelocity *= cap / newSpeed
        }
        var stepYaw = yawVelocity * dt
        var stepPitch = pitchVelocity * dt
        // Never past the goal in one frame.
        if (abs(stepYaw) > abs(dYaw) && sign(stepYaw) == sign(dYaw)) stepYaw = dYaw
        if (abs(stepPitch) > abs(dPitch) && sign(stepPitch) == sign(dPitch)) stepPitch = dPitch

        // Written like mouse movement, so clicks during the walk aren't held back.
        ActionAim.lease().setLikeMouse(
            player.yaw + stepYaw.toFloat(),
            (player.pitch + stepPitch.toFloat()).coerceIn(-90f, 90f),
        )
    }

    private fun stand() {
        forward = 0
        strafe = 0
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
