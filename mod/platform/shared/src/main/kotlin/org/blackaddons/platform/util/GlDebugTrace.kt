package org.blackaddons.platform.util

import org.blackaddons.core.log.Log
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL43C
import org.lwjgl.opengl.GLDebugMessageCallback
import org.lwjgl.opengl.KHRDebug

/**
 * Takes over Minecraft's OpenGL debug callback once the game is running. Each distinct message is logged like vanilla
 * does, but only the first few times, then counted and summed up once a minute instead of one line per frame.
 *
 * Errors also get a Java stack trace the first few times. Minecraft turns on synchronous debug output on NVIDIA, so the
 * driver calls back from inside the faulty GL call and the stack names the code (and mod) that made it.
 */
object GlDebugTrace {
    private val log = Log.area("GL")

    private const val FULL_LOGS = 5
    private const val STACK_LOGS = 3
    private const val SUMMARY_MS = 60_000L

    private const val TYPE_ERROR = 0x824C

    private class Seen(val text: String) {
        var count = 0L
        var sinceSummary = 0L
    }

    // Held so the native callback is never collected.
    private var callback: GLDebugMessageCallback? = null
    private val seen = HashMap<String, Seen>()
    private var lastSummary = 0L
    private var tried = false

    /** Call on the render thread, with the game's GL context current. Does nothing after the first call. */
    fun installOnce() {
        if (tried) return
        tried = true
        try {
            val caps = GL.getCapabilities()
            val created = GLDebugMessageCallback.create { source, type, id, severity, length, message, _ ->
                onMessage(source, type, id, severity, GLDebugMessageCallback.getMessage(length, message))
            }
            when {
                caps.GL_KHR_debug -> KHRDebug.glDebugMessageCallback(created, 0L)
                caps.OpenGL43 -> GL43C.glDebugMessageCallback(created, 0L)
                else -> {
                    created.free()
                    return
                }
            }
            callback = created
            lastSummary = System.currentTimeMillis()
            log.info("OpenGL debug output: repeated messages are counted, errors get a stack trace")
        } catch (t: Throwable) {
            // Not on OpenGL (Vulkan backend) or no context: leave Minecraft's handling alone.
            log.debug("OpenGL debug output left to Minecraft", t)
        }
    }

    private fun onMessage(source: Int, type: Int, id: Int, severity: Int, message: String) {
        synchronized(seen) {
            val entry = seen.getOrPut("$id|$type|$message") {
                Seen(
                    "OpenGL debug message: id=$id, source=${sourceName(source)}, type=${typeName(type)}, " +
                        "severity=${severityName(severity)}, message='$message'",
                )
            }
            entry.count++
            entry.sinceSummary++
            when {
                type == TYPE_ERROR && entry.count <= STACK_LOGS ->
                    log.warn(entry.text, Throwable("GL call stack (${entry.count}/$STACK_LOGS)"))
                entry.count <= FULL_LOGS -> log.info(entry.text)
                entry.count == FULL_LOGS + 1L -> log.info("${entry.text} (repeats are counted from now on)")
            }

            val now = System.currentTimeMillis()
            if (now - lastSummary < SUMMARY_MS) return
            lastSummary = now
            for (e in seen.values) {
                if (e.count > FULL_LOGS + 1 && e.sinceSummary > 0) {
                    log.info("Repeated {}x in the last minute ({} in total): {}", e.sinceSummary, e.count, e.text)
                }
                e.sinceSummary = 0
            }
        }
    }

    private fun sourceName(source: Int) = when (source) {
        0x8246 -> "API"
        0x8247 -> "WINDOW SYSTEM"
        0x8248 -> "SHADER COMPILER"
        0x8249 -> "THIRD PARTY"
        0x824A -> "APPLICATION"
        0x824B -> "OTHER"
        else -> "0x" + Integer.toHexString(source)
    }

    private fun typeName(type: Int) = when (type) {
        0x824C -> "ERROR"
        0x824D -> "DEPRECATED BEHAVIOR"
        0x824E -> "UNDEFINED BEHAVIOR"
        0x824F -> "PORTABILITY"
        0x8250 -> "PERFORMANCE"
        0x8251 -> "OTHER"
        0x8268 -> "MARKER"
        else -> "0x" + Integer.toHexString(type)
    }

    private fun severityName(severity: Int) = when (severity) {
        0x9146 -> "HIGH"
        0x9147 -> "MEDIUM"
        0x9148 -> "LOW"
        0x826B -> "NOTIFICATION"
        else -> "0x" + Integer.toHexString(severity)
    }
}
