package org.blackaddons.platform.util

import net.fabricmc.loader.api.FabricLoader
import net.fabricmc.loader.api.ModContainer
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket
import org.blackaddons.api.event.ClientTickEvent
import org.blackaddons.api.event.EventListener
import org.blackaddons.api.event.EventPriority
import org.blackaddons.core.backend.PacketTrace
import org.blackaddons.core.log.Log
import org.blackaddons.platform.event.impl.PacketEvent
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Backs `/blackaddons packets`. Every packet the client sends is put on the mod whose code sent it: C2S fires on the
 * sending thread, so the stack above Minecraft's send call shows the caller. Sizes come from the encoder, before
 * compression. Received packets come from the server, not from a mod, so only mod channels are listed for them.
 */
object PacketTracer : PacketTrace.Backend {
    private val log = Log.area("Packets")

    private const val MINECRAFT = "Minecraft"
    private const val CONNECTION = "net.minecraft.network.Connection"
    private const val LISTENER_PREFIX = "net.minecraft.client.multiplayer.Client"
    private const val TOP_TYPES = 3
    private const val KIB = 1024.0

    // Classes never sent on a mod's behalf. Minecraft's own classes still count when a mod's mixin runs inside them.
    private val IGNORED_PREFIXES = listOf(
        "java.", "javax.", "jdk.", "sun.", "kotlin.", "kotlinx.", "net.minecraft.", "com.mojang.", "io.netty.",
        "org.spongepowered.", "com.llamalad7.", "net.fabricmc.", "org.slf4j.", "org.apache.", "org.lwjgl.",
    )

    // Mixin names merged injector methods like handler$zza000$modid$name.
    private val injectorName = Regex("""^(handler|redirect|localvar|modify\w*|wrapOperation|wrapMethod|wrapWithCondition)\$[0-9a-z]+\$([^$]+)\$""")

    // Merged methods by convention named modid$name.
    private val prefixedName = Regex("""^([A-Za-z0-9_\-]+)\$""")

    private val walker: StackWalker = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)

    private class Tally {
        var count = 0L
        var bytes = 0L
        val types = HashMap<String, Long>()
    }

    private val lock = Any()
    private val outgoing = HashMap<String, Tally>()
    private val channels = HashMap<String, Long>()
    private var received = 0L
    private var seconds = 0
    private var endsAtMs = 0L
    private var report: ((List<String>) -> Unit)? = null

    // Packet -> sender, until the encoder has measured it.
    private val unmeasured: MutableMap<Any, String> = Collections.synchronizedMap(IdentityHashMap())

    // Class name -> display name of its mod, "" for none worth naming.
    private val classOwners = ConcurrentHashMap<String, String>()
    private val modOwners = ConcurrentHashMap<String, String>()

    @Volatile
    private var recording = false

    fun install() {
        PacketTrace.backend = this
        EventListener(PacketEvent.C2S.Post::class.java, EventPriority.LOWEST) {
            if (recording) onSent(event.packet)
        }.register()
        EventListener(PacketEvent.S2C.Pre::class.java, EventPriority.LOWEST) {
            if (recording) onReceived(event.packet)
        }.register()
        EventListener(ClientTickEvent.Post::class.java, EventPriority.NORMAL) {
            if (recording && System.currentTimeMillis() >= endsAtMs) finish()
        }.register()
    }

    override fun start(seconds: Int, report: (List<String>) -> Unit): Boolean {
        synchronized(lock) {
            if (recording) return false
            outgoing.clear()
            channels.clear()
            received = 0L
            unmeasured.clear()
            this.seconds = seconds
            this.report = report
            endsAtMs = System.currentTimeMillis() + seconds * 1000L
            recording = true
        }
        return true
    }

    /** From the encoder mixin, on the netty thread. */
    @JvmStatic
    fun onEncoded(packet: Any, bytes: Int) {
        if (!recording) return
        val sender = unmeasured.remove(packet) ?: return
        synchronized(lock) { outgoing[sender]?.let { it.bytes += bytes } }
    }

    private fun onSent(packet: Packet<*>) {
        val sender = try {
            walker.walk { frames -> pickSender(frames.iterator()) }
        } catch (t: Throwable) {
            log.debug("Couldn't tell who sent a packet", t)
            MINECRAFT
        }
        val type = typeName(packet)
        synchronized(lock) {
            val tally = outgoing.getOrPut(sender) { Tally() }
            tally.count++
            tally.types.merge(type, 1L, Long::plus)
        }
        unmeasured[packet] = sender
    }

    private fun onReceived(packet: Packet<*>) {
        val channel = (packet as? ClientboundCustomPayloadPacket)?.let { channelOf { it.payload().type().id.toString() } }
        synchronized(lock) {
            received++
            if (channel != null) channels.merge(channel, 1L, Long::plus)
        }
    }

    private fun finish() {
        val lines = ArrayList<String>()
        val callback: ((List<String>) -> Unit)?
        synchronized(lock) {
            recording = false
            callback = report
            report = null
            lines += "Packets sent in ${seconds}s, by the mod that sent them (sizes before compression):"
            if (outgoing.isEmpty()) lines += "  nothing"
            for ((sender, tally) in outgoing.entries.sortedByDescending { it.value.count }) {
                val top = tally.types.entries.sortedByDescending { it.value }.take(TOP_TYPES)
                    .joinToString(", ") { "${it.key} ${count(it.value)}" }
                lines += "  $sender: ${count(tally.count)} · ${size(tally.bytes)} ($top)"
            }
            if (channels.isNotEmpty()) {
                lines += "Mod channels received: " +
                    channels.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key} ${count(it.value)}" }
            }
            lines += "Received in total: ${count(received)} packets (sent by the server, not by your mods)"
            outgoing.clear()
            channels.clear()
            unmeasured.clear()
        }
        callback?.invoke(lines)
    }

    // The first frame past Minecraft's send methods that belongs to a mod, or Minecraft itself.
    private fun pickSender(frames: Iterator<StackWalker.StackFrame>): String {
        var inSend = false
        var pastSend = false
        while (frames.hasNext()) {
            val frame = frames.next()
            val cls = frame.className
            if (!pastSend) {
                val isSend = cls == CONNECTION || (cls.startsWith(LISTENER_PREFIX) && frame.methodName.startsWith("send"))
                if (isSend) {
                    inSend = true
                    continue
                }
                // Our own listener and event bus sit above the send call.
                if (!inSend) continue
                pastSend = true
            }
            ownerOf(frame)?.let { return it }
        }
        return MINECRAFT
    }

    private fun ownerOf(frame: StackWalker.StackFrame): String? {
        val method = frame.methodName
        injectorName.find(method)?.let { match ->
            // A wrapper stays on the stack around everything it wraps, so it says nothing about the sender.
            if (match.groupValues[1].startsWith("wrap")) return null
            return modName(match.groupValues[2])
        }
        prefixedName.find(method)?.let { match -> modName(match.groupValues[1].lowercase())?.let { return it } }
        val cls = frame.className
        if (IGNORED_PREFIXES.any { cls.startsWith(it) }) return null
        return classOwner(cls)
    }

    private fun classOwner(className: String): String? {
        val owner = classOwners.getOrPut(className) {
            // Lambdas are hidden classes named after their host.
            val host = className.substringBefore("$\$Lambda").substringBefore('/')
            val file = host.replace('.', '/') + ".class"
            val container = FabricLoader.getInstance().allMods.firstOrNull { it.findPath(file).isPresent }
            container?.let { modName(it.metadata.id) } ?: ""
        }
        return owner.ifEmpty { null }
    }

    // Display name of the mod that ships [id] (its top-level jar), or null for Minecraft, Java, Fabric and libraries.
    private fun modName(id: String): String? {
        val name = modOwners.getOrPut(id) {
            val container = FabricLoader.getInstance().getModContainer(id).orElse(null)
            if (container == null) {
                ""
            } else {
                var top: ModContainer = container
                while (true) top = top.containingMod.orElse(null) ?: break
                val topId = top.metadata.id
                if (ignored(topId)) "" else top.metadata.name
            }
        }
        return name.ifEmpty { null }
    }

    private fun ignored(id: String) =
        id == "minecraft" || id == "java" || id == "fabricloader" || id == "mixinextras" ||
            id.startsWith("fabric") || id.startsWith("org_jetbrains") || id.startsWith("kotlin")

    private fun typeName(packet: Packet<*>): String {
        val name = packet.javaClass.name.substringAfterLast('.')
        if (packet !is ServerboundCustomPayloadPacket) return name
        return channelOf { packet.payload().type().id.toString() }?.let { "$name[$it]" } ?: name
    }

    private inline fun channelOf(read: () -> String): String? = try {
        read()
    } catch (_: Throwable) {
        null
    }

    private fun count(value: Long) = String.format("%,d", value)

    private fun size(bytes: Long) = if (bytes < KIB) "$bytes B" else String.format("%.1f KiB", bytes / KIB)
}
