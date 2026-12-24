package org.blackaddons.core.backend

/**
 * `/blackaddons packets`: which mod sends each packet. The platform fills in [backend], since telling the senders apart
 * needs Minecraft's network classes.
 */
object PacketTrace {
    fun interface Backend {
        /** Records for [seconds], then hands the report's chat lines to [report] on the client thread. False if one is already running. */
        fun start(seconds: Int, report: (List<String>) -> Unit): Boolean
    }

    @Volatile
    var backend: Backend? = null
}
