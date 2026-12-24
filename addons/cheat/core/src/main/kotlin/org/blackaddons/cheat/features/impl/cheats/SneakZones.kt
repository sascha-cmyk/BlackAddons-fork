package org.blackaddons.cheat.features.impl.cheats

import org.blackaddons.api.Platform
import org.blackaddons.api.event.ClientTickEvent
import org.blackaddons.api.feature.Categories
import org.blackaddons.api.feature.Feature
import org.blackaddons.api.player.Lease
import org.blackaddons.api.player.MoveKey
import org.blackaddons.cheat.actions.AlignEngine
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

object SneakZones : Feature(
    description = "Holds sneak while you stand in, or are about to walk into, one of your zones.",
    name = "Sneak Zones",
) {
    override val section = Categories.Cheats.General

    private const val MAX_PATH_SAMPLES = 200
    private const val PATH_SAMPLE_SPACING = 0.25
    private const val MAX_ENTRY_LENGTH = 96

    private val zones by list("Zones", placeholder = "33 169 63 35 180 70", itemMaxLength = MAX_ENTRY_LENGTH)
        .withDescription("One block box per entry: x1 y1 z1 x2 y2 z2, or x1 z1 x2 z2 for any height. Both corners count as inside.")

    @Suppress("unused")
    private val addHere by button("Add Current Block", ::addCurrentBlock, label = "Add")
        .withDescription("Adds the block you are standing in as a zone of its own.")

    private val lookAhead by number("Look-Ahead", default = 4.0, min = 0.0, max = 10.0, step = 1.0, unit = "ticks")
        .withDescription("Sneaks this many ticks before you would reach a zone at your current speed, so you are already slow when you get there.")

    private val minHold by number("Minimum Hold", default = 5.0, min = 0.0, max = 20.0, step = 1.0, unit = "ticks")
        .withDescription("Keeps sneaking this long after you leave a zone.")

    private var hold: Lease? = null
    private var holdTicksLeft = 0

    private var parsedFrom: List<String>? = null
    private var parsed: List<IntArray> = emptyList()

    override fun init() {
        // Before the player's input, so the sneak applies to this very tick.
        register<ClientTickEvent.Pre> { tick() }
    }

    override fun onDisable() = release()

    private fun tick() {
        if (!Platform.player.isInGame || Platform.movement.isScreenOpen) {
            release()
            return
        }
        // Align picks its own sneak.
        if (AlignEngine.active) return

        val ahead = lookAhead.value.toInt()
        val reach = ahead.toDouble()
        val player = Platform.player
        if (insideOrApproaching(player.x, player.y, player.z, Platform.movement.velocityX * reach, Platform.movement.velocityZ * reach)) {
            holdTicksLeft = minHold.value.toInt()
            press()
        } else if (holdTicksLeft > 0) {
            holdTicksLeft--
            press()
        } else {
            release()
        }
    }

    private fun press() {
        if (hold?.isActive != true) hold = Platform.movement.hold(MoveKey.SNEAK, this)
    }

    private fun release() {
        holdTicksLeft = 0
        hold?.release()
        hold = null
    }

    // Samples the straight path ahead every quarter block, so a fast run can't skip a thin zone.
    private fun insideOrApproaching(x: Double, y: Double, z: Double, dx: Double, dz: Double): Boolean {
        val steps = ceil(hypot(dx, dz) / PATH_SAMPLE_SPACING).toInt().coerceIn(1, MAX_PATH_SAMPLES)
        for (i in 0..steps) {
            val t = i.toDouble() / steps
            if (insideAny(x + dx * t, y, z + dz * t)) return true
        }
        return false
    }

    private fun insideAny(x: Double, y: Double, z: Double): Boolean {
        val bx = floor(x).toInt()
        val by = floor(y).toInt()
        val bz = floor(z).toInt()
        return zones().any { zone ->
            bx in zone[0]..zone[3] && by in zone[1]..zone[4] && bz in zone[2]..zone[5]
        }
    }

    private fun zones(): List<IntArray> {
        val source = zones.value
        if (source !== parsedFrom) {
            parsed = source.mapNotNull(::parseZone)
            parsedFrom = source
        }
        return parsed
    }

    /** min x, y, z then max x, y, z; any height when the entry has no Ys. Null when it doesn't parse. */
    internal fun parseZone(entry: String): IntArray? {
        val parts = entry.trim().split(Regex("[\\s,;]+"))
        val values = parts.map { it.toDoubleOrNull()?.let { v -> floor(v).toInt() } ?: return null }
        return when (values.size) {
            6 -> intArrayOf(
                minOf(values[0], values[3]), minOf(values[1], values[4]), minOf(values[2], values[5]),
                maxOf(values[0], values[3]), maxOf(values[1], values[4]), maxOf(values[2], values[5]),
            )
            4 -> intArrayOf(
                minOf(values[0], values[2]), Int.MIN_VALUE, minOf(values[1], values[3]),
                maxOf(values[0], values[2]), Int.MAX_VALUE, maxOf(values[1], values[3]),
            )
            else -> null
        }
    }

    /** The pre-1.0 config's values. Nulls keep what's set here. */
    internal fun adoptLegacy(zones: List<String>, lookAheadTicks: Int?, minHoldTicks: Int?, enabled: Boolean?) {
        val merged = (this.zones.value + zones.map { it.take(MAX_ENTRY_LENGTH) }).distinct()
        if (merged != this.zones.value) this.zones.value = merged
        lookAheadTicks?.let { lookAhead.value = it.toDouble().coerceIn(lookAhead.min, lookAhead.max) }
        minHoldTicks?.let { minHold.value = it.toDouble().coerceIn(minHold.min, minHold.max) }
        if (enabled == true && !this.enabled) toggle()
    }

    private fun addCurrentBlock() {
        if (!Platform.player.isInGame) return
        val player = Platform.player
        val x = floor(player.x).toInt()
        val y = floor(player.y).toInt()
        val z = floor(player.z).toInt()
        zones.add("$x $y $z $x $y $z")
        Platform.config.save()
    }
}
