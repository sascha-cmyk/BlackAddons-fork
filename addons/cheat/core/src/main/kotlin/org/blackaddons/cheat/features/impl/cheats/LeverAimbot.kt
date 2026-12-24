package org.blackaddons.cheat.features.impl.cheats

import org.blackaddons.api.Platform
import org.blackaddons.api.event.ClientTickEvent
import org.blackaddons.api.event.EventPriority
import org.blackaddons.api.event.WorldChangeEvent
import org.blackaddons.api.event.render.RenderWorldEvent
import org.blackaddons.api.event.world.BlockChangeEvent
import org.blackaddons.api.feature.Categories
import org.blackaddons.api.feature.Feature
import org.blackaddons.api.feature.settings.impl.BooleanSetting
import org.blackaddons.api.feature.settings.impl.KeybindSetting
import org.blackaddons.api.feature.settings.impl.ModeSetting
import org.blackaddons.api.feature.settings.impl.NumberSetting
import org.blackaddons.api.feature.settings.impl.StringSetting
import org.blackaddons.api.input.InputType
import org.blackaddons.api.player.Aim
import org.blackaddons.api.player.ClickRequest
import org.blackaddons.api.player.ClientAction
import org.blackaddons.api.player.ClientActionResult
import org.blackaddons.api.player.HandBack
import org.blackaddons.api.player.Lease
import org.blackaddons.api.player.RotationEasing
import org.blackaddons.api.player.RotationParams
import org.blackaddons.api.world.BlockHitboxes
import org.blackaddons.api.world.BlockPos3
import org.blackaddons.api.world.Vec3d
import org.blackaddons.api.world.ViewAngles
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Two levers, each with a zone you can set. While you stand in a lever's zone and it is within its reach, the camera is pulled onto it every frame,
 * left-clicks it once the crosshair is on it, and lets go as soon as the lever block changes. A flipped lever stays done until you
 * leave its area.
 */
object LeverAimbot : Feature(
    name = "Lever Aimbot",
    description = "Aims at two levers while you stand in their zones, left-clicks them and lets go once they have flipped.",
) {

    override val section = Categories.Cheats.Dungeons

    private val cooldown by boolean("Zone Cooldown", default = true)
        .withDescription("Once a lever has moved, its zone stays off for a while, even if you walk out and back in.")
    private val cooldownSeconds by number("Cooldown Time", default = 60.0, min = 5.0, max = 300.0, step = 5.0, unit = "s")
        .withDescription("How long a lever's zone stays off after the lever moved.")
        .showIf { cooldown.value }

    private val firstEnabled by boolean("First Lever", default = true)
        .withDescription("Lever at 86 128 46. Its zone is set below.")
        .group("First Lever")
    private val firstSpeed by number("First Lever Speed", default = 10.0, min = 1.0, max = 60.0, step = 0.5, unit = "°/tick")
        .withDescription("How fast it turns onto the first lever.")
        .showIf { firstEnabled.value }
        .group("First Lever")
    private val firstReach by number("First Lever Reach", default = 4.5, min = 3.0, max = 12.0, step = 0.5, unit = "blocks")
        .withDescription("How close the first lever has to be, from your eyes to the lever itself.")
        .showIf { firstEnabled.value }
        .group("First Lever")
    private val firstZone by string("First Lever Zone", default = "83 112 42 88 135 49", placeholder = "x1 y1 z1 x2 y2 z2", accepts = ::isZone)
        .withDescription("Where you have to stand for the first lever: two corners, six whole numbers.")
        .showIf { firstEnabled.value }
        .group("First Lever")
    private val firstNoRotate by boolean("First Lever No Rotate", default = false)
        .withDescription("Aims at the first lever without moving your camera (silent aim) and clicks along that aim.")
        .showIf { firstEnabled.value }
        .group("First Lever")
    private val firstTimeout by number("First Lever Timeout", default = 0.0, min = 0.0, max = 30.0, step = 0.5, unit = "s")
        .withDescription("Gives up on the first lever after this long without it moving, until you leave its zone. 0: no timeout.")
        .showIf { firstEnabled.value }
        .group("First Lever")

    private val firstAfterClick by boolean("First Lever After Click", default = false)
        .withDescription("Once the first lever has moved: wait, press a key, wait again, then right-click once.")
        .showIf { firstEnabled.value }
        .group("First Lever")
    private val firstKey by keybind("First Lever Key")
        .withDescription("The key pressed after the first lever moved. Unbound: no key, only the right-click.")
        .showIf { firstEnabled.value && firstAfterClick.value }
        .group("First Lever")
    private val firstKeyDelay by number("First Lever Key Delay", default = 5.0, min = 0.0, max = 100.0, step = 1.0, unit = "ticks")
        .withDescription("Wait after the first lever moved, before the key.")
        .showIf { firstEnabled.value && firstAfterClick.value }
        .group("First Lever")
    private val firstRightClickDelay by number("First Lever Right Click Delay", default = 5.0, min = 0.0, max = 100.0, step = 1.0, unit = "ticks")
        .withDescription("Wait after the key, before the right-click.")
        .showIf { firstEnabled.value && firstAfterClick.value }
        .group("First Lever")
    private val firstRotate by boolean("First Lever Rotate After", default = false)
        .withDescription("After the right-click, wait and then turn somewhere.")
        .showIf { firstEnabled.value && firstAfterClick.value }
        .group("First Lever")
    private val firstRotateDelay by number("First Lever Rotate Delay", default = 5.0, min = 0.0, max = 100.0, step = 1.0, unit = "ticks")
        .withDescription("Wait after the right-click, before the turn.")
        .showIf { firstEnabled.value && firstAfterClick.value && firstRotate.value }
        .group("First Lever")
    private val firstRotateSpeed by number("First Lever Rotate Speed", default = 10.0, min = 1.0, max = 60.0, step = 0.5, unit = "°/tick")
        .withDescription("How fast the turn is.")
        .showIf { firstEnabled.value && firstAfterClick.value && firstRotate.value }
        .group("First Lever")
    private val firstRotateTarget by mode("First Lever Rotate Target", default = ANGLES, modes = listOf(ANGLES, POINT))
        .withDescription("Angles: turn to a yaw and pitch.\nPoint: look at a spot in the world.")
        .showIf { firstEnabled.value && firstAfterClick.value && firstRotate.value }
        .group("First Lever")
    private val firstRotateYaw by number("First Lever Rotate Yaw", default = 0.0, min = -180.0, max = 180.0, step = 0.1, unit = "°")
        .withDescription("Yaw to turn to.")
        .showIf { firstEnabled.value && firstAfterClick.value && firstRotate.value && firstRotateTarget.value == ANGLES }
        .group("First Lever")
    private val firstRotatePitch by number("First Lever Rotate Pitch", default = 0.0, min = -90.0, max = 90.0, step = 0.1, unit = "°")
        .withDescription("Pitch to turn to.")
        .showIf { firstEnabled.value && firstAfterClick.value && firstRotate.value && firstRotateTarget.value == ANGLES }
        .group("First Lever")
    private val firstRotateX by number("First Lever Rotate X", default = 0.0, min = -1000.0, max = 1000.0, step = 0.1)
        .withDescription("X of the spot to look at.")
        .showIf { firstEnabled.value && firstAfterClick.value && firstRotate.value && firstRotateTarget.value == POINT }
        .group("First Lever")
    private val firstRotateY by number("First Lever Rotate Y", default = 0.0, min = -64.0, max = 320.0, step = 0.1)
        .withDescription("Y of the spot to look at.")
        .showIf { firstEnabled.value && firstAfterClick.value && firstRotate.value && firstRotateTarget.value == POINT }
        .group("First Lever")
    private val firstRotateZ by number("First Lever Rotate Z", default = 0.0, min = -1000.0, max = 1000.0, step = 0.1)
        .withDescription("Z of the spot to look at.")
        .showIf { firstEnabled.value && firstAfterClick.value && firstRotate.value && firstRotateTarget.value == POINT }
        .group("First Lever")
    private val firstRotateCapture by button("First Lever Rotate Capture", action = { captureView(firstRotateYaw, firstRotatePitch) }, label = "Use current view")
        .withDescription("Sets yaw and pitch to where you are looking right now.")
        .showIf { firstEnabled.value && firstAfterClick.value && firstRotate.value && firstRotateTarget.value == ANGLES }
        .group("First Lever")
    private val firstRotateLook by button("First Lever Rotate Look", action = { captureLook(firstRotateX, firstRotateY, firstRotateZ) }, label = "Use looked-at block")
        .withDescription("Sets X, Y and Z to the middle of the block you are looking at right now.")
        .showIf { firstEnabled.value && firstAfterClick.value && firstRotate.value && firstRotateTarget.value == POINT }
        .group("First Lever")

    private val secondEnabled by boolean("Second Lever", default = true)
        .withDescription("Lever at 84 121 34. Its zone is set below.")
        .group("Second Lever")
    private val secondSpeed by number("Second Lever Speed", default = 10.0, min = 1.0, max = 60.0, step = 0.5, unit = "°/tick")
        .withDescription("How fast it turns onto the second lever.")
        .showIf { secondEnabled.value }
        .group("Second Lever")
    private val secondReach by number("Second Lever Reach", default = 4.5, min = 3.0, max = 12.0, step = 0.5, unit = "blocks")
        .withDescription("How close the second lever has to be, from your eyes to the lever itself.")
        .showIf { secondEnabled.value }
        .group("Second Lever")
    private val secondZone by string("Second Lever Zone", default = "81 114 31 88 130 41", placeholder = "x1 y1 z1 x2 y2 z2", accepts = ::isZone)
        .withDescription("Where you have to stand for the second lever: two corners, six whole numbers.")
        .showIf { secondEnabled.value }
        .group("Second Lever")
    private val secondNoRotate by boolean("Second Lever No Rotate", default = false)
        .withDescription("Aims at the second lever without moving your camera (silent aim) and clicks along that aim.")
        .showIf { secondEnabled.value }
        .group("Second Lever")
    private val secondTimeout by number("Second Lever Timeout", default = 0.0, min = 0.0, max = 30.0, step = 0.5, unit = "s")
        .withDescription("Gives up on the second lever after this long without it moving, until you leave its zone. 0: no timeout.")
        .showIf { secondEnabled.value }
        .group("Second Lever")

    private val secondAfterClick by boolean("Second Lever After Click", default = false)
        .withDescription("Once the second lever has moved: wait, press a key, wait again, then right-click once.")
        .showIf { secondEnabled.value }
        .group("Second Lever")
    private val secondKey by keybind("Second Lever Key")
        .withDescription("The key pressed after the second lever moved. Unbound: no key, only the right-click.")
        .showIf { secondEnabled.value && secondAfterClick.value }
        .group("Second Lever")
    private val secondKeyDelay by number("Second Lever Key Delay", default = 5.0, min = 0.0, max = 100.0, step = 1.0, unit = "ticks")
        .withDescription("Wait after the second lever moved, before the key.")
        .showIf { secondEnabled.value && secondAfterClick.value }
        .group("Second Lever")
    private val secondRightClickDelay by number("Second Lever Right Click Delay", default = 5.0, min = 0.0, max = 100.0, step = 1.0, unit = "ticks")
        .withDescription("Wait after the key, before the right-click.")
        .showIf { secondEnabled.value && secondAfterClick.value }
        .group("Second Lever")
    private val secondRotate by boolean("Second Lever Rotate After", default = false)
        .withDescription("After the right-click, wait and then turn somewhere.")
        .showIf { secondEnabled.value && secondAfterClick.value }
        .group("Second Lever")
    private val secondRotateDelay by number("Second Lever Rotate Delay", default = 5.0, min = 0.0, max = 100.0, step = 1.0, unit = "ticks")
        .withDescription("Wait after the right-click, before the turn.")
        .showIf { secondEnabled.value && secondAfterClick.value && secondRotate.value }
        .group("Second Lever")
    private val secondRotateSpeed by number("Second Lever Rotate Speed", default = 10.0, min = 1.0, max = 60.0, step = 0.5, unit = "°/tick")
        .withDescription("How fast the turn is.")
        .showIf { secondEnabled.value && secondAfterClick.value && secondRotate.value }
        .group("Second Lever")
    private val secondRotateTarget by mode("Second Lever Rotate Target", default = ANGLES, modes = listOf(ANGLES, POINT))
        .withDescription("Angles: turn to a yaw and pitch.\nPoint: look at a spot in the world.")
        .showIf { secondEnabled.value && secondAfterClick.value && secondRotate.value }
        .group("Second Lever")
    private val secondRotateYaw by number("Second Lever Rotate Yaw", default = 0.0, min = -180.0, max = 180.0, step = 0.1, unit = "°")
        .withDescription("Yaw to turn to.")
        .showIf { secondEnabled.value && secondAfterClick.value && secondRotate.value && secondRotateTarget.value == ANGLES }
        .group("Second Lever")
    private val secondRotatePitch by number("Second Lever Rotate Pitch", default = 0.0, min = -90.0, max = 90.0, step = 0.1, unit = "°")
        .withDescription("Pitch to turn to.")
        .showIf { secondEnabled.value && secondAfterClick.value && secondRotate.value && secondRotateTarget.value == ANGLES }
        .group("Second Lever")
    private val secondRotateX by number("Second Lever Rotate X", default = 0.0, min = -1000.0, max = 1000.0, step = 0.1)
        .withDescription("X of the spot to look at.")
        .showIf { secondEnabled.value && secondAfterClick.value && secondRotate.value && secondRotateTarget.value == POINT }
        .group("Second Lever")
    private val secondRotateY by number("Second Lever Rotate Y", default = 0.0, min = -64.0, max = 320.0, step = 0.1)
        .withDescription("Y of the spot to look at.")
        .showIf { secondEnabled.value && secondAfterClick.value && secondRotate.value && secondRotateTarget.value == POINT }
        .group("Second Lever")
    private val secondRotateZ by number("Second Lever Rotate Z", default = 0.0, min = -1000.0, max = 1000.0, step = 0.1)
        .withDescription("Z of the spot to look at.")
        .showIf { secondEnabled.value && secondAfterClick.value && secondRotate.value && secondRotateTarget.value == POINT }
        .group("Second Lever")
    private val secondRotateCapture by button("Second Lever Rotate Capture", action = { captureView(secondRotateYaw, secondRotatePitch) }, label = "Use current view")
        .withDescription("Sets yaw and pitch to where you are looking right now.")
        .showIf { secondEnabled.value && secondAfterClick.value && secondRotate.value && secondRotateTarget.value == ANGLES }
        .group("Second Lever")
    private val secondRotateLook by button("Second Lever Rotate Look", action = { captureLook(secondRotateX, secondRotateY, secondRotateZ) }, label = "Use looked-at block")
        .withDescription("Sets X, Y and Z to the middle of the block you are looking at right now.")
        .showIf { secondEnabled.value && secondAfterClick.value && secondRotate.value && secondRotateTarget.value == POINT }
        .group("Second Lever")

    private const val ANGLES = "Angles"
    private const val POINT = "Point"

    private fun parseZone(text: String): IntArray? {
        val parts = text.trim().split(Regex("[\\s,;]+")).filter { it.isNotEmpty() }
        if (parts.size != 6) return null
        val numbers = parts.map { it.toIntOrNull() ?: return null }
        return numbers.toIntArray()
    }

    private fun isZone(text: String): Boolean = parseZone(text) != null

    private fun captureView(yaw: NumberSetting, pitch: NumberSetting) {
        if (!Platform.player.isInGame) return
        yaw.value = (ViewAngles.wrapYaw(Platform.player.yaw) * CAPTURE_SCALE).roundToInt() / CAPTURE_SCALE
        pitch.value = (Platform.player.pitch.coerceIn(-90f, 90f) * CAPTURE_SCALE).roundToInt() / CAPTURE_SCALE
    }

    private fun captureLook(x: NumberSetting, y: NumberSetting, z: NumberSetting) {
        val block = Platform.interaction.crosshairBlock ?: return
        x.value = block.x + HALF
        y.value = block.y + HALF
        z.value = block.z + HALF
    }

    private const val CAPTURE_SCALE = 10.0
    private const val HALF = 0.5

    private class Rotation(
        val enabled: BooleanSetting,
        val delay: NumberSetting,
        val speed: NumberSetting,
        val target: ModeSetting,
        val yaw: NumberSetting,
        val pitch: NumberSetting,
        val x: NumberSetting,
        val y: NumberSetting,
        val z: NumberSetting,
    )

    private class Area(x1: Int, y1: Int, z1: Int, x2: Int, y2: Int, z2: Int) {
        private val minX = min(x1, x2)
        private val maxX = max(x1, x2)
        private val minY = min(y1, y2)
        private val maxY = max(y1, y2)
        private val minZ = min(z1, z2)
        private val maxZ = max(z1, z2)

        /** By the block you stand in, corners included. */
        fun contains(x: Double, y: Double, z: Double): Boolean {
            val bx = floor(x).toInt()
            val by = floor(y).toInt()
            val bz = floor(z).toInt()
            return bx in minX..maxX && by in minY..maxY && bz in minZ..maxZ
        }
    }

    private class Target(
        val pos: BlockPos3,
        private val zone: StringSetting,
        val enabled: BooleanSetting,
        val speed: NumberSetting,
        val reach: NumberSetting,
        /** Aim at the top of the hitbox instead of its middle. */
        val aimTop: Boolean,
        val afterClick: BooleanSetting,
        val key: KeybindSetting,
        val keyDelay: NumberSetting,
        val rightClickDelay: NumberSetting,
        val rotation: Rotation,
        val noRotate: BooleanSetting,
        val timeout: NumberSetting,
    ) {
        private var parsedFrom: String? = null
        private var parsed: Area? = null

        /** The zone setting, read again whenever it changes; null while it doesn't parse. */
        val area: Area?
            get() {
                val text = zone.value
                if (text != parsedFrom) {
                    parsedFrom = text
                    parsed = parseZone(text)?.let { Area(it[0], it[1], it[2], it[3], it[4], it[5]) }
                }
                return parsed
            }

        fun inZone(x: Double, y: Double, z: Double): Boolean = area?.contains(x, y, z) == true

        /** Flipped while you were in the area; cleared when you leave it. */
        var done = false

        /** System.nanoTime() until which the zone stays off; 0 when there is no cooldown. */
        var cooldownUntil = 0L
    }

    private val targets = listOf(
        Target(BlockPos3(86, 128, 46), firstZone, firstEnabled, firstSpeed, firstReach, aimTop = true,
            firstAfterClick, firstKey, firstKeyDelay, firstRightClickDelay,
            Rotation(firstRotate, firstRotateDelay, firstRotateSpeed, firstRotateTarget, firstRotateYaw, firstRotatePitch, firstRotateX, firstRotateY, firstRotateZ),
            firstNoRotate, firstTimeout,
        ),
        Target(BlockPos3(84, 121, 34), secondZone, secondEnabled, secondSpeed, secondReach, aimTop = false,
            secondAfterClick, secondKey, secondKeyDelay, secondRightClickDelay,
            Rotation(secondRotate, secondRotateDelay, secondRotateSpeed, secondRotateTarget, secondRotateYaw, secondRotatePitch, secondRotateX, secondRotateY, secondRotateZ),
            secondNoRotate, secondTimeout,
        ),
    )

    private const val LEVER = "minecraft:lever"

    /** Share of the remaining angle closed per tick, before the speed cap: eases in on the lever instead of stopping dead. */
    private const val EASE_PER_TICK = 0.85

    /** Closer than this (degrees) it sits exactly on the lever's middle every frame, so a moving view never trails. */
    private const val LOCK_DEGREES = 2.5

    /** Below this (degrees) it is on the lever and holds still. */
    private const val SETTLED_DEGREES = 0.02f

    /** The game's eye heights; eyePos assumes standing, which is 0.35 too high while sneaking. */
    private const val STANDING_EYE = 1.62
    private const val SNEAKING_EYE = 1.27

    private fun eyeHeight(): Double = if (Platform.player.isSneaking) SNEAKING_EYE else STANDING_EYE

    private const val NANOS_PER_SECOND = 1_000_000_000.0
    private const val NANOS_PER_TICK = 50_000_000.0
    private const val MAX_FRAME_TICKS = 2.0

    /** If a click didn't flip it, click again after this long. */
    private const val RETRY_TICKS = 10

    private var aim: Aim? = null
    private var active: Target? = null
    private var poweredAtStart: String? = null
    private var click: ClickRequest? = null
    private var clickedAgo = -1
    private var lastFrame = 0L
    private var activeSince = TimeSource.Monotonic.markNow()
    private const val MILLIS_PER_SECOND = 1000.0
    private var tickCount = 0
    private val scheduled = mutableListOf<Pair<Int, () -> Unit>>()

    private const val KEY_HOLD_TICKS = 2
    private val heldKeys = mutableListOf<Lease>()

    override fun init() {
        // Pre: a click decided on Post misses the tick's click slot.
        register<ClientTickEvent.Pre>(EventPriority.LOW) { onTick() }
        // Every frame, not every tick, so the lock follows smoothly.
        register<RenderWorldEvent> { follow() }
        // Any change to the lever block is it moving, even one the server takes back right away.
        register<BlockChangeEvent> { onBlockChange(event.pos) }
        register<WorldChangeEvent> { reset() }
    }

    private fun onBlockChange(pos: BlockPos3) {
        val t = active ?: return
        if (pos != t.pos) return
        moved(t)
    }

    private fun moved(t: Target) {
        t.done = true
        if (cooldown.value) t.cooldownUntil = System.nanoTime() + (cooldownSeconds.value * NANOS_PER_SECOND).toLong()
        stop()
        if (t.afterClick.value) {
            val keyAt = t.keyDelay.value.toInt()
            schedule(keyAt) { pressKey(t.key) }
            val clickAt = keyAt + t.rightClickDelay.value.toInt()
            schedule(clickAt) {
                if (!Platform.screenHost.anyScreenOpen) Platform.interaction.submit(ClientAction.Use, owner = this)
            }
            if (t.rotation.enabled.value) schedule(clickAt + t.rotation.delay.value.toInt()) { rotate(t.rotation) }
        }
    }

    /** Its own lease, so the lever lock and this turn never share one. */
    private object Turn

    private var turnLease: Aim? = null

    private fun rotate(r: Rotation) {
        if (!Platform.player.isInGame || Platform.screenHost.anyScreenOpen) return
        turnLease?.release(HandBack.Discard)
        val lease = Platform.rotation.request(Turn, silent = false)
        turnLease = lease
        val params = turnParams(r.speed.value.toFloat())
        if (r.target.value == POINT) {
            lease.turnToPoint(Vec3d(r.x.value, r.y.value, r.z.value), params)
        } else {
            lease.turnTo(r.yaw.value.toFloat(), r.pitch.value.toFloat(), params)
        }
    }

    /** Lets go once the turn has arrived, so the view is yours again. */
    private fun releaseFinishedTurn() {
        val lease = turnLease ?: return
        if (lease.isEnded || !lease.isTurning) {
            lease.release(HandBack.Discard)
            turnLease = null
        }
    }

    private fun turnParams(speed: Float) = RotationParams(
        speed = speed,
        humanize = true,
        randomness = 0f,
        curve = 0.08f,
        easing = RotationEasing.HUMAN,
        smoothness = 0.5f,
        noise = 1f,
        blackum = null,
    )

    private fun pressKey(key: KeybindSetting) {
        val binding = key.binding
        if (!binding.isBound || Platform.screenHost.anyScreenOpen) return
        if (binding.type == InputType.MOUSE) {
            when (binding.code) {
                0 -> Platform.interaction.submit(ClientAction.Attack, owner = this)
                1 -> Platform.interaction.submit(ClientAction.Use, owner = this)
            }
            return
        }
        val lease = Platform.interaction.pressKey(Platform.keyNames.name(binding.code)) ?: return
        heldKeys.add(lease)
        // A polled bind has to see the key down for a whole tick.
        schedule(KEY_HOLD_TICKS) {
            lease.release()
            heldKeys.remove(lease)
        }
    }

    private fun schedule(ticks: Int, action: () -> Unit) {
        scheduled.add(tickCount + ticks to action)
    }

    private fun runScheduled() {
        if (scheduled.isEmpty()) return
        val due = scheduled.filter { it.first <= tickCount }
        if (due.isEmpty()) return
        scheduled.removeAll(due)
        due.forEach { it.second() }
    }

    override fun onDisable() {
        super.onDisable()
        reset()
    }

    private fun onTick() {
        tickCount++
        // Before the schedule, so a turn started this tick is checked from the next one.
        releaseFinishedTurn()
        runScheduled()
        val player = Platform.player
        if (!player.isInGame) {
            reset()
            return
        }
        val eye = Vec3d(player.x, player.y + eyeHeight(), player.z)
        for (t in targets) if (!t.inZone(player.x, player.y, player.z)) t.done = false

        active?.let { t ->
            val powered = powered(t.pos)
            when {
                // Flipped, by us or by hand.
                powered != null && powered != poweredAtStart -> moved(t)
                !wanted(t, eye, player.x, player.y, player.z) || powered == null -> stop()
            }
        }

        if (active == null) {
            val next = targets.firstOrNull { wanted(it, eye, player.x, player.y, player.z) && powered(it.pos) != null } ?: return
            active = next
            poweredAtStart = powered(next.pos)
            clickedAgo = -1
            cancelClick()
            lastFrame = 0L
            activeSince = TimeSource.Monotonic.markNow()
        }

        val t = active ?: return
        val timeout = t.timeout.value
        if (timeout > 0.0 && activeSince.elapsedNow() > (timeout * MILLIS_PER_SECOND).toLong().milliseconds) {
            t.done = true
            stop()
            return
        }
        val silent = t.noRotate.value
        val held = aim
        if (held == null || held.isEnded || held.silent != silent) {
            held?.release(HandBack.Discard)
            aim = Platform.rotation.request(this, silent = silent)
        }
        val lease = aim ?: return
        // No Rotate: the camera stays; the silent aim turns and holds, and turns again if the lever drifts off it.
        if (silent && !lease.isTurning && Platform.interaction.clickTargetBlock != t.pos) {
            lease.turnToPoint(aimPoint(t), turnParams(t.speed.value.toFloat()))
        }
        tryClick(t.pos, silent)
    }

    /**
     * Pulls the view toward the lever's middle every frame: eases in, never faster than the speed setting, and keeps
     * pulling back if you look away, until the lever has moved.
     */
    private fun follow() {
        val t = active ?: return
        val lease = aim ?: return
        if (lease.isEnded || lease.silent || Platform.screenHost.anyScreenOpen || !Platform.player.isInGame) {
            lastFrame = 0L
            return
        }
        val now = System.nanoTime()
        val dt = if (lastFrame == 0L) 1.0 else ((now - lastFrame) / NANOS_PER_TICK).coerceIn(0.0, MAX_FRAME_TICKS)
        lastFrame = now
        if (dt <= 0.0) return

        val player = Platform.player
        // The frame-interpolated eye, so walking doesn't make the goal jump once per tick.
        val eye = Vec3d(player.renderX, player.renderY + eyeHeight(), player.renderZ)
        val (goalYaw, goalPitch) = ViewAngles.between(eye, aimPoint(t))
        val dYaw = ViewAngles.yawDelta(player.yaw, goalYaw).toDouble()
        val dPitch = (goalPitch - player.pitch).toDouble()
        val dist = sqrt(dYaw * dYaw + dPitch * dPitch)
        if (dist < SETTLED_DEGREES) return

        val maxStep = t.speed.value * dt
        if (dist <= LOCK_DEGREES && dist <= maxStep * 2) {
            lease.set(player.yaw + dYaw.toFloat(), goalPitch.coerceIn(-90f, 90f))
            return
        }
        val eased = dist * (1.0 - (1.0 - EASE_PER_TICK).pow(dt))
        val step = min(eased, maxStep).coerceAtMost(dist)
        val k = step / dist
        lease.set(player.yaw + (dYaw * k).toFloat(), (player.pitch + (dPitch * k).toFloat()).coerceIn(-90f, 90f))
    }

    private fun wanted(t: Target, eye: Vec3d, x: Double, y: Double, z: Double): Boolean =
        t.enabled.value && !t.done && !onCooldown(t) && t.inZone(x, y, z) && eye.distance(aimPoint(t)) <= t.reach.value

    private fun tryClick(lever: BlockPos3, silent: Boolean) {
        if (clickedAgo >= 0) clickedAgo++
        if (Platform.screenHost.anyScreenOpen) return
        if (click?.isPending == true) return
        if (clickedAgo in 0 until RETRY_TICKS) return
        // The silent aim has its own target; the crosshair still shows the camera's.
        if (!silent && Platform.interaction.crosshairBlock != lever) return
        if (Platform.interaction.clickTargetBlock != lever) return
        click = Platform.interaction.submit(ClientAction.Attack, owner = this) { result ->
            if (result == ClientActionResult.SENT) clickedAgo = 0
        }
    }

    private fun stop() {
        cancelClick()
        active = null
        poweredAtStart = null
        clickedAgo = -1
        aim?.release(HandBack.Discard)
        aim = null
    }

    private fun onCooldown(t: Target): Boolean = t.cooldownUntil != 0L && System.nanoTime() - t.cooldownUntil < 0

    private fun reset() {
        stop()
        scheduled.clear()
        heldKeys.forEach { it.release() }
        heldKeys.clear()
        turnLease?.release(HandBack.Discard)
        turnLease = null
        targets.forEach {
            it.done = false
            it.cooldownUntil = 0L
        }
    }

    private fun cancelClick() {
        click?.cancel()
        click = null
    }

    /**
     * The middle of the lever's real hitbox. A lever is a small plate on one face of its block, so the block middle
     * would miss it; without a loaded shape the plate is worked out from `face` and `facing`.
     */
    private fun aimPoint(t: Target): Vec3d {
        val lever = t.pos
        val boxes = BlockHitboxes.vanilla { Platform.world.blockOutlineBoxes(lever.x, lever.y, lever.z) }
        if (boxes.isNotEmpty()) {
            // All parts of the shape together, in case it comes in more than one box.
            val minX = boxes.minOf { it.min.x }
            val minY = boxes.minOf { it.min.y }
            val minZ = boxes.minOf { it.min.z }
            val maxX = boxes.maxOf { it.max.x }
            val maxY = boxes.maxOf { it.max.y }
            val maxZ = boxes.maxOf { it.max.z }
            val y = if (t.aimTop) maxY - min(TOP_INSET, (maxY - minY) * TOP_INSET_SHARE) else (minY + maxY) / 2
            return Vec3d((minX + maxX) / 2, y, (minZ + maxZ) / 2)
        }
        var x = 0.5
        var y = 0.5
        var z = 0.5
        val face = Platform.world.blockProperty(lever.x, lever.y, lever.z, "face")
        when (face) {
            "floor" -> y = PLATE_NEAR
            "ceiling" -> y = PLATE_FAR
            else -> when (Platform.world.blockProperty(lever.x, lever.y, lever.z, "facing")) {
                "north" -> z = PLATE_FAR
                "south" -> z = PLATE_NEAR
                "west" -> x = PLATE_FAR
                "east" -> x = PLATE_NEAR
            }
        }
        if (t.aimTop) {
            // Top edge of the plate, just inside it.
            y = when (face) {
                "floor" -> FLOOR_TOP
                "ceiling" -> 1.0
                else -> WALL_TOP
            } - TOP_INSET
        }
        return Vec3d(lever.x + x, lever.y + y, lever.z + z)
    }

    /** How far under the top edge it aims, so the ray still lands on the lever. */
    private const val TOP_INSET = 0.04
    private const val TOP_INSET_SHARE = 0.15
    private const val FLOOR_TOP = 6.0 / 16.0
    private const val WALL_TOP = 13.0 / 16.0

    /** Middle of the lever base: 0-6 or 10-16 sixteenths of the block. */
    private const val PLATE_NEAR = 3.0 / 16.0
    private const val PLATE_FAR = 13.0 / 16.0

    private fun powered(lever: BlockPos3): String? {
        if (Platform.world.blockIdAt(lever.x, lever.y, lever.z) != LEVER) return null
        return Platform.world.blockProperty(lever.x, lever.y, lever.z, "powered")
    }
}
