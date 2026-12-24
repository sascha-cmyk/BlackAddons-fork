package org.blackaddons.core.actions.handlers

import org.blackaddons.core.actions.WaypointDefinition
import org.blackaddons.core.actions.WaypointShape
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Where a waypoint's trigger volume is: a cylinder or a square box standing on its Y, [WaypointDefinition.height] tall. */
internal object WaypointGeometry {
    private const val EPSILON = 1.0e-7

    fun isInside(wp: WaypointDefinition, x: Double, y: Double, z: Double): Boolean {
        if (y < wp.y || y > wp.y + wp.height) return false
        val dx = x - wp.x
        val dz = z - wp.z
        return if (wp.shape == WaypointShape.BOX) {
            abs(dx) <= wp.radius && abs(dz) <= wp.radius
        } else {
            dx * dx + dz * dz <= wp.radius * wp.radius
        }
    }

    /** Whether the straight move from one point to the other touches the volume anywhere along the way. */
    fun crosses(wp: WaypointDefinition, fromX: Double, fromY: Double, fromZ: Double, toX: Double, toY: Double, toZ: Double): Boolean {
        if (isInside(wp, fromX, fromY, fromZ) || isInside(wp, toX, toY, toZ)) return true
        return if (wp.shape == WaypointShape.BOX) {
            crossesBox(wp, fromX, fromY, fromZ, toX, toY, toZ)
        } else {
            crossesCylinder(wp, fromX, fromY, fromZ, toX, toY, toZ)
        }
    }

    // Slab test: clip the segment's [0, 1] range against each axis in turn.
    private fun crossesBox(wp: WaypointDefinition, fromX: Double, fromY: Double, fromZ: Double, toX: Double, toY: Double, toZ: Double): Boolean {
        var range = 0.0..1.0
        range = clip(range, fromX, toX - fromX, wp.x - wp.radius, wp.x + wp.radius) ?: return false
        range = clip(range, fromY, toY - fromY, wp.y, wp.y + wp.height) ?: return false
        return clip(range, fromZ, toZ - fromZ, wp.z - wp.radius, wp.z + wp.radius) != null
    }

    private fun clip(range: ClosedFloatingPointRange<Double>, start: Double, delta: Double, min: Double, max: Double): ClosedFloatingPointRange<Double>? {
        if (abs(delta) < EPSILON) return if (start < min || start > max) null else range
        val t1 = (min - start) / delta
        val t2 = (max - start) / delta
        val lo = max(range.start, min(t1, t2))
        val hi = min(range.endInclusive, max(t1, t2))
        return if (lo <= hi) lo..hi else null
    }

    private fun crossesCylinder(wp: WaypointDefinition, fromX: Double, fromY: Double, fromZ: Double, toX: Double, toY: Double, toZ: Double): Boolean {
        val dx = toX - fromX
        val dy = toY - fromY
        val dz = toZ - fromZ

        // The part of the segment inside the height band.
        var lo = 0.0
        var hi = 1.0
        if (abs(dy) < EPSILON) {
            if (fromY < wp.y || fromY > wp.y + wp.height) return false
        } else {
            val t1 = (wp.y - fromY) / dy
            val t2 = (wp.y + wp.height - fromY) / dy
            lo = max(0.0, min(t1, t2))
            hi = min(1.0, max(t1, t2))
            if (lo > hi) return false
        }

        // Then where the horizontal path is within the radius: solve |o + t*d|^2 = r^2.
        val ox = fromX - wp.x
        val oz = fromZ - wp.z
        val a = dx * dx + dz * dz
        val r2 = wp.radius * wp.radius
        if (a < EPSILON) return ox * ox + oz * oz <= r2
        val b = 2.0 * (ox * dx + oz * dz)
        val c = ox * ox + oz * oz - r2
        val discriminant = b * b - 4.0 * a * c
        if (discriminant < 0.0) return false
        val root = sqrt(discriminant)
        val enter = (-b - root) / (2.0 * a)
        val exit = (-b + root) / (2.0 * a)
        val from = max(lo, min(enter, exit))
        val to = min(hi, max(enter, exit))
        return from <= to && to >= 0.0 && from <= 1.0
    }
}
