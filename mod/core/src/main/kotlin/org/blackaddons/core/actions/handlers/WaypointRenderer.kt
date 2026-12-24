package org.blackaddons.core.actions.handlers

import org.blackaddons.api.Platform
import org.blackaddons.api.world.WorldRenderer
import org.blackaddons.core.actions.ActionStorage
import org.blackaddons.core.actions.WaitMode
import org.blackaddons.core.actions.WaypointAnimation
import org.blackaddons.core.actions.WaypointDefinition
import org.blackaddons.core.actions.WaypointShape
import org.blackaddons.core.actions.steps.WaitStep
import org.blackaddons.core.render.WorldRenderPrefs
import java.awt.Color
import kotlin.math.PI
import kotlin.math.sin

/** Draws the active waypoints, their [WaypointAnimation] and the path of their position waits. */
internal object WaypointRenderer {
    private const val RADAR_PERIOD_MS = 1500L
    private const val DOUBLE_RADAR_PERIOD_MS = 2000L
    private const val PULSE_PERIOD_MS = 2000L
    private const val BOUNCE_PERIOD_MS = 1000L
    private const val BREATH_PERIOD_MS = 3000L
    private const val BOUNCE_HEIGHT = 0.2
    private const val MIN_RING_RADIUS = 0.05

    /** One outline to draw: [scale] of the radius, lifted by [lift], its alpha times [alpha]. */
    private class Layer(val scale: Double, val lift: Double, val alpha: Float)

    fun render() {
        if (!Platform.player.isInGame) return

        val renderer = Platform.worldRenderer
        val throughBlocks = !WorldRenderPrefs.waypointDepthCheck()
        val depthPriority = !throughBlocks
        val now = System.currentTimeMillis()

        for (wp in ActionStorage.waypoints) {
            if (!WaypointActionHandler.isWaypointActive(wp)) continue

            val rawColor = wp.colorRgb
            val color = if ((rawColor and 0xFF000000.toInt()) == 0) Color(rawColor or 0xFF000000.toInt(), true) else Color(rawColor, true)

            if (wp.showBeacon && renderer.isVisible(wp.x - 0.5, -64.0, wp.z - 0.5, wp.x + 0.5, 320.0, wp.z + 0.5)) {
                renderer.beacon(wp.x, wp.z, color, throughBlocks = throughBlocks)
            }

            // Old saves and enum names from newer builds read as null.
            @Suppress("USELESS_ELVIS")
            val layers = layers(wp.animation ?: WaypointAnimation.STATIC, wp.radius, now)
            val main = layers.first()
            val shapeVisible = renderer.isVisible(
                wp.x - wp.radius, wp.y - BOUNCE_HEIGHT, wp.z - wp.radius,
                wp.x + wp.radius, wp.y + wp.height + BOUNCE_HEIGHT, wp.z + wp.radius,
            )

            if (shapeVisible) {
                if (wp.showFullShape) drawFilled(renderer, wp, main, color, throughBlocks, depthPriority)
                if (wp.showShape) {
                    drawOutline(renderer, wp, main, color, throughBlocks, depthPriority, full = true)
                    for (i in 1 until layers.size) drawOutline(renderer, wp, layers[i], color, throughBlocks, depthPriority, full = false)
                }
            }

            if (wp.showText && wp.name.isNotBlank()) {
                renderer.text(wp.name, wp.x, wp.y + wp.height + 0.5 + main.lift, wp.z, color, 1.2f, throughBlocks)
            }

            renderWaitPath(renderer, wp, color, throughBlocks, depthPriority)
        }
    }

    private fun layers(animation: WaypointAnimation, radius: Double, now: Long): List<Layer> = when (animation) {
        WaypointAnimation.STATIC -> listOf(Layer(1.0, 0.0, 1f))
        WaypointAnimation.PULSE -> listOf(Layer(0.9 + 0.1 * wave(now, PULSE_PERIOD_MS), 0.0, 1f))
        WaypointAnimation.BOUNCE -> listOf(Layer(1.0, BOUNCE_HEIGHT * wave(now, BOUNCE_PERIOD_MS), 1f))
        WaypointAnimation.BREATH -> listOf(Layer(1.0, 0.0, (0.6 + 0.4 * wave(now, BREATH_PERIOD_MS)).toFloat()))
        WaypointAnimation.RADAR -> listOf(Layer(1.0, 0.0, 0.8f)) + sweep(progress(now, RADAR_PERIOD_MS), radius)
        WaypointAnimation.DOUBLE_RADAR -> listOf(Layer(1.0, 0.0, 0.6f)) +
            sweep(progress(now, DOUBLE_RADAR_PERIOD_MS), radius) +
            sweep(progress(now + DOUBLE_RADAR_PERIOD_MS / 2, DOUBLE_RADAR_PERIOD_MS), radius)
    }

    // A ring growing from the middle to the edge, fading as it goes.
    private fun sweep(progress: Double, radius: Double): List<Layer> =
        if (progress * radius > MIN_RING_RADIUS) listOf(Layer(progress, 0.0, (1.0 - progress).toFloat() * 0.8f)) else emptyList()

    private fun wave(now: Long, periodMs: Long): Double = sin(progress(now, periodMs) * 2.0 * PI)

    private fun progress(now: Long, periodMs: Long): Double = (now % periodMs).toDouble() / periodMs

    private fun fade(color: Color, alpha: Float): Color =
        Color(color.red, color.green, color.blue, (color.alpha * alpha).toInt().coerceIn(0, 255))

    private fun drawFilled(renderer: WorldRenderer, wp: WaypointDefinition, layer: Layer, color: Color, throughBlocks: Boolean, depthPriority: Boolean) {
        val alpha = if (color.alpha == 255) 80 else color.alpha
        val filled = fade(Color(color.red, color.green, color.blue, alpha), layer.alpha)
        val r = wp.radius * layer.scale
        val y1 = wp.y + layer.lift
        val y2 = y1 + wp.height
        if (wp.shape == WaypointShape.BOX) {
            renderer.filledBox(wp.x - r, y1, wp.z - r, wp.x + r, y2, wp.z + r, filled, throughBlocks, depthPriority)
        } else {
            renderer.filledCylinder(wp.x, y1, wp.z, y2, r, filled, throughBlocks, depthPriority)
        }
    }

    /** [full] draws the whole shape; a radar sweep only draws its flat outline on the ground. */
    private fun drawOutline(
        renderer: WorldRenderer,
        wp: WaypointDefinition,
        layer: Layer,
        color: Color,
        throughBlocks: Boolean,
        depthPriority: Boolean,
        full: Boolean,
    ) {
        val c = fade(color, layer.alpha)
        val r = wp.radius * layer.scale
        val y1 = wp.y + layer.lift
        val y2 = if (full) y1 + wp.height else y1
        if (wp.shape == WaypointShape.BOX) {
            renderer.boxEdges(wp.x - r, y1, wp.z - r, wp.x + r, y2, wp.z + r, c, 2f, throughBlocks, depthPriority)
        } else {
            renderer.ring(wp.x, y1, wp.z, r, c, 2f, throughBlocks, depthPriority)
            if (full && wp.showFullShape && wp.height > 0) renderer.ring(wp.x, y2, wp.z, r, c, 2f, throughBlocks, depthPriority)
        }
    }

    private fun renderWaitPath(renderer: WorldRenderer, wp: WaypointDefinition, color: Color, throughBlocks: Boolean, depthPriority: Boolean) {
        val hasWaitSteps = wp.actions.any { action ->
            action.enabled && action.actions.any { it.enabled && it.paramsOf(WaitStep)?.waitMode == WaitMode.POSITION }
        }
        if (!hasWaitSteps) return

        var lastX = wp.x
        var lastY = wp.y + 0.5
        var lastZ = wp.z

        for (action in wp.actions) {
            if (!action.enabled) continue
            for (entry in action.actions) {
                val step = entry.paramsOf(WaitStep)?.takeIf { entry.enabled && it.waitMode == WaitMode.POSITION } ?: continue

                val stepX = if (step.useCoordinates) step.targetX else wp.x
                val stepY = if (step.useCoordinates) step.targetY else wp.y
                val stepZ = if (step.useCoordinates) step.targetZ else wp.z
                val stepRadius = if (step.waitRadius > 0.0) step.waitRadius else 1.0

                val stepVisible = renderer.isVisible(
                    minOf(lastX, stepX - stepRadius), minOf(lastY, stepY), minOf(lastZ, stepZ - stepRadius),
                    maxOf(lastX, stepX + stepRadius), maxOf(lastY, stepY + 0.5), maxOf(lastZ, stepZ + stepRadius),
                )
                if (stepVisible) {
                    renderer.line(lastX, lastY, lastZ, stepX, stepY + 0.5, stepZ, color, 2.5f, throughBlocks, depthPriority)
                    renderer.ring(stepX, stepY, stepZ, stepRadius, color, 2f, throughBlocks, depthPriority)
                }

                lastX = stepX
                lastY = stepY + 0.5
                lastZ = stepZ
            }
        }
    }
}
