package org.blackaddons.cheat.features.impl.cheats

import org.blackaddons.api.Platform
import org.blackaddons.api.event.EventPriority
import org.blackaddons.api.event.WorldChangeEvent
import org.blackaddons.api.event.input.MouseClickEvent
import org.blackaddons.api.event.input.MovementInputEvent
import org.blackaddons.api.feature.Categories
import org.blackaddons.api.feature.Feature
import org.blackaddons.api.input.InputBinding
import org.blackaddons.api.player.MoveKey
import org.blackaddons.cheat.movement.MovementRecording

object MovementRecorder : Feature(
    description = "Records your movement keys, camera and left/right clicks with a hotkey. Save a recording with /b movement save <name> and play it from a Play Movement step or /b movement play.",
    name = "Movement Recorder",
) {
    override val section = Categories.Cheats.General

    private val recordKey by keybind("Record Hotkey")
        .withDescription("Starts a recording, and stops it on the next press.")

    override fun init() {
        onKeybind(recordKey) { MovementRecording.toggle() }

        // Last, so the sample is the keys that actually move the player this tick.
        register<MovementInputEvent>(EventPriority.LOWEST) {
            val player = Platform.player
            // Sprinting by double-tapping W or toggle sprint holds no sprint key; record it as held so it replays.
            val keys = if (Platform.movement.isSprinting && MoveKey.SPRINT !in event.pressed) event.pressed + MoveKey.SPRINT else event.pressed
            MovementRecording.sample(keys, player.yaw, player.pitch, player.x, player.y, player.z)
        }

        // Left and right clicks too, so they replay on the tick they happened, not afterwards.
        register<MouseClickEvent> {
            if (!Platform.screenHost.anyScreenOpen && (event.isPress || event.isRelease)) MovementRecording.mouse(event.button, event.isPress)
        }

        register<WorldChangeEvent> { MovementRecording.stop(announce = true) }
    }

    /** The pre-1.0 hotkey worked whenever it was bound, so a bound key also turns this on. */
    internal fun adoptLegacy(keyCode: Int?) {
        if (keyCode == null || keyCode < 0 || recordKey.binding != InputBinding.NONE) return
        // The old builds stored mouse buttons as 1000 + button.
        recordKey.binding = if (keyCode >= LEGACY_MOUSE_OFFSET) InputBinding.mouse(keyCode - LEGACY_MOUSE_OFFSET) else InputBinding.keyboard(keyCode)
        if (!enabled) toggle()
    }

    override fun onDisable() {
        MovementRecording.stop(announce = true)
    }

    private const val LEGACY_MOUSE_OFFSET = 1000
}
