package org.blackaddons.cheat.movement

import org.blackaddons.api.Platform
import org.blackaddons.api.commands.ArgType
import org.blackaddons.api.commands.CommandBuilder
import org.blackaddons.api.commands.CommandContext
import org.blackaddons.api.commands.subcommands
import org.blackaddons.api.util.concurrent.OffThread

/**
 * `/b movement <list|save|play|delete|stop>`. Brigadier merges this branch into the host's `/blackaddons` tree, so the
 * root and its aliases keep doing what the host made them do.
 */
internal object MovementCommands {
    private val ROOTS = arrayOf("blackaddons", "black", "b", "bl")
    private val tr get() = MovementChat.tr

    fun register() {
        Platform.commands.register(ROOTS.first(), *ROOTS.copyOfRange(1, ROOTS.size)) {
            subcommands("movement", "movements") { branches() }
        }
    }

    private fun CommandBuilder.branches() {
        execute { help() }
        subcommand("list") { execute { list() } }
        subcommand("save") {
            arg("name", ArgType.StrArg) { execute { save(str("name")) } }
        }
        subcommand("play") {
            arg("name", ArgType.StrArg) {
                suggests { MovementStorage.list() }
                execute { play(str("name")) }
            }
        }
        subcommand("delete") {
            arg("name", ArgType.StrArg) {
                suggests { MovementStorage.list() }
                execute { delete(str("name")) }
            }
        }
        subcommand("stop") {
            execute {
                val wasPlaying = MovementPlayer.active
                MovementPlayer.cancel()
                reply(MovementChat.line(if (wasPlaying) tr("stopped", "Stopped the movement.") else tr("nothing_playing", "No movement is playing.")))
            }
        }
    }

    private fun CommandContext.help() {
        reply(MovementChat.line(tr("help", "Movement Recorder: record with its hotkey, then:")))
        reply(MovementChat.line("/b movement save <name> · list · play <name> · delete <name> · stop"))
    }

    private fun CommandContext.list() {
        val names = MovementStorage.list()
        reply(MovementChat.line(if (names.isEmpty()) tr("list_empty", "No movements saved yet.") else tr("list", "Saved movements: %s", names.joinToString(", "))))
    }

    private fun CommandContext.save(name: String) {
        if (!MovementStorage.isValidName(name)) {
            reply(MovementChat.failLine(tr("invalid_name", "Name may only contain letters, numbers, _ and - (max 32 characters).")))
            return
        }
        if (MovementRecording.isRecording) {
            reply(MovementChat.failLine(tr("stop_first", "Stop the recording first (press the hotkey again).")))
            return
        }
        val data = MovementRecording.lastRecording?.takeIf { it.isValid }
        if (data == null) {
            reply(MovementChat.failLine(tr("nothing_recorded", "No recorded movement yet. Record one with the hotkey first.")))
            return
        }
        val replacing = MovementStorage.exists(name)
        // The reply lands on the next tick, back on the client thread.
        OffThread.run(
            "movement-save",
            work = { MovementStorage.save(name, data); null },
            onFailure = { it.message ?: it.javaClass.simpleName },
        ) { error ->
            Platform.scheduler.schedule(0) {
                if (error != null) {
                    MovementChat.fail(tr("save_failed", "Could not save movement: %s", error))
                } else if (replacing) {
                    MovementChat.ok(tr("replaced", "Replaced movement '%s' (%d ticks).", name, data.length))
                } else {
                    MovementChat.ok(tr("saved", "Saved movement '%s' (%d ticks).", name, data.length))
                }
            }
        }
    }

    private fun CommandContext.play(name: String) {
        if (MovementPlayer.play(name)) reply(MovementChat.okLine(tr("playing", "Playing movement '%s'. Press Esc to cancel.", name)))
    }

    private fun CommandContext.delete(name: String) {
        if (MovementStorage.delete(name)) {
            reply(MovementChat.okLine(tr("deleted", "Deleted movement '%s'.", name)))
        } else {
            reply(MovementChat.failLine(tr("not_found", "Movement '%s' not found.", name)))
        }
    }
}
