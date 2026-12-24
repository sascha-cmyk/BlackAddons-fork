package org.blackaddons.cheat

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.blackaddons.api.Platform
import org.blackaddons.api.event.ClientTickEvent
import org.blackaddons.api.event.EventBus
import org.blackaddons.api.event.subscribe
import org.blackaddons.api.util.io.Disk
import org.blackaddons.cheat.actions.RotateSettings
import org.blackaddons.cheat.features.impl.cheats.MovementRecorder
import org.blackaddons.cheat.features.impl.cheats.SneakZones
import java.nio.file.Files
import java.nio.file.Path

/**
 * Takes the Sneak Zones, the Movement Recorder hotkey and the rotation settings from the pre-1.0 config
 * (`profiles/config/<profile>.json` in the same folder). A marker in the addon's data folder remembers which version
 * of that file it took them from, so later edits here stick until the old file itself changes.
 */
internal object LegacyCheatConfig {
    /** Raised when more is taken from the old config, so a file adopted by an older build is read again. */
    private const val ADOPT_VERSION = "v3"
    private const val MARKER_FILE = "legacy-config-imported-v2.txt"
    private const val DEFAULT_PROFILE = "default"
    private val PROFILE_NAME = Regex("[A-Za-z0-9 _.-]{1,64}")

    private var checked = false

    fun init(dataDir: Path) {
        // On the first tick, after the config has loaded, so it can't overwrite what this sets.
        EventBus.subscribe<ClientTickEvent.Pre> {
            if (checked) return@subscribe
            checked = true
            runCatching { adopt(dataDir) }.onFailure { CheatAddon.log.warn("Could not read the old BlackAddons config", it) }
        }
    }

    private fun adopt(dataDir: Path) {
        val marker = dataDir.resolve(MARKER_FILE)
        val config = legacyConfig() ?: return
        // Taken again whenever the old file changes (e.g. a newer copy put in its place), never twice from the same one.
        val stamp = "$ADOPT_VERSION|${config.toAbsolutePath()}|${Files.size(config)}|${Files.getLastModifiedTime(config).toMillis()}"
        if (runCatching { Files.readString(marker).trim() }.getOrNull() == stamp) return
        val root = JsonParser.parseString(Files.readString(config)).takeIf { it.isJsonObject }?.asJsonObject ?: return

        val zones = root.find("autoSneakZones")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.mapNotNull { it.takeIf { e -> e.isJsonPrimitive }?.asString?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
        SneakZones.adoptLegacy(
            zones = zones,
            lookAheadTicks = root.int("autoSneakLookAheadTicks"),
            minHoldTicks = root.int("autoSneakMinHoldTicks"),
            enabled = root.bool("autoSneakZonesEnabled"),
        )
        MovementRecorder.adoptLegacy(root.int("movementRecordKeyCode"))
        RotateSettings.adoptLegacy(
            speed = root.float("rotationSpeed"),
            humanizerOn = root.bool("rotationHumanizerEnabled"),
            curve = root.float("rotationVariance"),
            smooth = root.float("rotationSmoothness"),
            randomness = root.float("rotationTargetRandomness"),
        )

        Platform.config.save()
        Disk.write(marker, stamp)
        CheatAddon.log.info("Took Sneak Zones ({}), the Movement Recorder hotkey and the rotation settings from {}", zones.size, config)
    }

    private fun legacyConfig(): Path? {
        val dir = Platform.configDir.resolve("profiles").resolve("config")
        val active = runCatching { Files.readString(dir.resolve("active.txt")).trim() }.getOrNull()
            ?.takeIf { PROFILE_NAME.matches(it) } ?: DEFAULT_PROFILE
        return dir.resolve("$active.json").takeIf { Files.isRegularFile(it) }
            // Before profiles the old builds kept everything in one file.
            ?: Platform.configDir.resolve("config.json").takeIf { Files.isRegularFile(it) }
    }

    /** The old config grouped its keys into blocks (`"rotation": {...}`); older ones kept them all at the top. */
    private fun JsonObject.find(name: String): JsonElement? {
        this[name]?.let { return it }
        for ((_, value) in entrySet()) {
            if (value.isJsonObject) value.asJsonObject.find(name)?.let { return it }
        }
        return null
    }

    private fun JsonObject.int(name: String): Int? =
        find(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt

    private fun JsonObject.float(name: String): Float? =
        find(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asFloat

    private fun JsonObject.bool(name: String): Boolean? =
        find(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
}
