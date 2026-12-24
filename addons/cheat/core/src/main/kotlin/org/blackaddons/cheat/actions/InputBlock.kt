package org.blackaddons.cheat.actions

import org.blackaddons.api.event.EventBus
import org.blackaddons.api.event.EventPriority
import org.blackaddons.api.event.input.MovementInputEvent
import org.blackaddons.api.event.subscribe
import org.blackaddons.api.player.MoveKey
import java.util.EnumSet
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Runs BLOCK_MOVEMENT_KEYS: for a while the player's own movement keys do nothing. Only the player's keys are cleared:
 * steps that move the player (Walk To, Align, Move Keybinds, Play Movement) drive and hold after this and still work.
 */
internal object InputBlock {
    private val blocked = EnumSet.noneOf(MoveKey::class.java)
    private var until = TimeSource.Monotonic.markNow()
    private var active = false

    fun init() {
        // Last, so it clears what other listeners left of the player's own keys.
        EventBus.subscribe<MovementInputEvent>(EventPriority.LOWEST) { apply(event) }
    }

    fun start(seconds: Float, keys: Set<MoveKey>) {
        if (keys.isEmpty() || seconds <= 0f) return
        val end = TimeSource.Monotonic.markNow() + (seconds * MILLIS_PER_SECOND).toLong().milliseconds
        // Overlapping blocks: the later end and every key of both.
        if (!active || end > until) until = end
        if (!active) blocked.clear()
        blocked.addAll(keys)
        active = true
    }

    fun clear() {
        active = false
        blocked.clear()
    }

    private fun apply(event: MovementInputEvent) {
        if (!active) return
        if (until.hasPassedNow()) {
            clear()
            return
        }
        event.press(event.pressed - blocked)
    }

    private const val MILLIS_PER_SECOND = 1000f
}
