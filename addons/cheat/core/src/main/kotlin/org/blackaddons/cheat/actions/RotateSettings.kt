package org.blackaddons.cheat.actions

import org.blackaddons.api.feature.FeatureExtension
import org.blackaddons.api.player.RotationEasing
import org.blackaddons.api.player.RotationParams
import org.blackaddons.core.features.impl.settings.Actions

/**
 * ROTATE settings. They go into [Actions] but live here, so legit builds don't show dead controls.
 *
 * Turns work like the pre-1.0 builds' rotation: a cubic Bezier from the current view to the target, `angle / speed`
 * ticks long (at least one), bowed by Curve, eased by Smoothness, with micro-noise while the humanizer is on. A step's
 * own speed (degrees per tick) wins over Rotation Speed, the way the old per-step rotationSpeed did.
 */
internal object RotateSettings : FeatureExtension(Actions) {

    private val rotationSpeed by number("Rotation Speed", default = 12.0, min = 0.5, max = 90.0, step = 0.5, unit = "°/tick")
        .withDescription("How fast ROTATE turns when the step has no speed of its own. Degrees per tick, like the old builds.")

    private val humanizer by boolean("Rotation Humanizer", default = true)
        .withDescription("Bowed path, noise and a random aim point, like the old builds' humanizer. Off: a straight, eased turn.")

    private val variance by number("Rotation Curve", default = 0.08, min = 0.0, max = 0.5, step = 0.01)
        .withDescription("How far a humanized turn bows away from a straight line.")

    private val smoothness by number("Rotation Smoothness", default = 0.5, min = 0.0, max = 1.0, step = 0.05)
        .withDescription("0 turns at a constant rate; 1 starts soft and settles slowly.")

    private val rotationJitter by number("Rotation Jitter", default = 0.2, min = 0.0, max = 1.0, step = 0.01, unit = "blocks")
        .withDescription("Random offset added to the point a ROTATE step aims at, so repeated runs do not land on the exact same spot. Has no effect on Insta Snap steps or steps that aim by angle.")

    /** In blocks, for coordinate ROTATE steps. */
    val jitter: Float get() = rotationJitter.value.toFloat()

    val globalSpeed: Float get() = rotationSpeed.value.toFloat()

    /** [degreesPerTick] 0 or less means [globalSpeed]. */
    fun params(degreesPerTick: Float, humanize: Boolean): RotationParams {
        val human = humanize && humanizer.value
        return RotationParams(
            speed = if (degreesPerTick > 0f) degreesPerTick else globalSpeed,
            humanize = human,
            randomness = if (human) jitter else 0f,
            curve = variance.value.toFloat(),
            easing = RotationEasing.HUMAN,
            smoothness = smoothness.value.toFloat(),
            noise = 1f,
            blackum = null,
        )
    }

    /** Degrees per tick for a step: its own old rotationSpeed if set, else [globalSpeed] times its multiplier. */
    fun stepSpeed(rotationSpeed: Float, multiplier: Float): Float =
        if (rotationSpeed > 0f) rotationSpeed else globalSpeed * multiplier.coerceAtLeast(0.1f)

    /** The pre-1.0 config's `rotation` block. */
    fun adoptLegacy(speed: Float?, humanizerOn: Boolean?, curve: Float?, smooth: Float?, randomness: Float?) {
        speed?.takeIf { it > 0f }?.let { rotationSpeed.value = it.toDouble().coerceIn(0.5, 90.0) }
        humanizerOn?.let { humanizer.value = it }
        curve?.let { variance.value = it.toDouble().coerceIn(0.0, 0.5) }
        smooth?.let { smoothness.value = it.toDouble().coerceIn(0.0, 1.0) }
        randomness?.let { rotationJitter.value = it.toDouble().coerceIn(0.0, 1.0) }
    }
}
