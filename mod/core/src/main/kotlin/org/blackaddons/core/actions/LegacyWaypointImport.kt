package org.blackaddons.core.actions

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.blackaddons.api.Platform
import org.blackaddons.api.util.io.Disk
import org.blackaddons.core.log.Log
import java.nio.file.Files
import java.nio.file.Path

/**
 * Brings waypoints and their groups over from the pre-1.0 builds, which kept them as `profiles/waypoints/<profile>.json`
 * in the same config folder. Their steps already save in the flat step format; what needs a hand is the fields that
 * were renamed and the step behaviour that changed (see [adaptSteps]). Waypoints and groups whose id is already in the
 * current profile are replaced by the old file's version, so running it again re-applies the conversion.
 */
internal object LegacyWaypointImport {
    private const val DEFAULT_PROFILE = "default"
    private const val MARKER_FILE = "legacy-import.txt"
    private val PROFILE_NAME = Regex("[A-Za-z0-9 _.-]{1,64}")

    sealed interface Result {
        data class Imported(val file: String, val waypoints: Int, val groups: Int, val updated: Int) : Result
        data class NotFound(val file: String) : Result
        data class Failed(val file: String, val reason: String) : Result
    }

    private val legacyDir: Path get() = Platform.configDir.resolve("profiles").resolve("waypoints")

    /** The old builds' profile names, for tab completion. */
    fun profiles(): List<String> = runCatching {
        Files.list(legacyDir).use { files ->
            files.map { it.fileName.toString() }
                .filter { it.endsWith(".json") && !it.endsWith("_groups.json") }
                .map { it.removeSuffix(".json") }
                .sorted()
                .toList()
        }
    }.getOrDefault(emptyList())

    /**
     * Runs at startup: picks up the old build's waypoints by itself, and again whenever that file changes (the old
     * build still writing to it), so the old config keeps working with no command.
     */
    fun autoImport() {
        val file = locate(null) ?: return
        val stamp = runCatching { "$IMPORT_VERSION|${file.toAbsolutePath()}|${Files.size(file)}|${Files.getLastModifiedTime(file).toMillis()}" }
            .getOrNull() ?: return
        val marker = ActionStorage.actionsDir.resolve(MARKER_FILE)
        if (runCatching { Files.readString(marker).trim() }.getOrNull() == stamp) return
        when (val result = run(null)) {
            is Result.Imported -> {
                Log.main.info(
                    "Imported legacy waypoints from {}: {} new, {} updated, {} groups",
                    result.file, result.waypoints, result.updated, result.groups,
                )
                runCatching { Disk.write(marker, stamp) }.onFailure { Log.main.warn("Could not write {}", marker, it) }
            }
            is Result.Failed, is Result.NotFound -> Unit
        }
    }

    private fun locate(profile: String?): Path? {
        val name = profile ?: activeProfile()
        if (!PROFILE_NAME.matches(name)) return null
        return legacyDir.resolve("$name.json").takeIf { Files.isRegularFile(it) }
            // The builds before profiles kept a single file at the top of the folder.
            ?: Platform.configDir.resolve("waypoints.json").takeIf { profile == null && Files.isRegularFile(it) }
    }

    /** [profile] null means the one the old build had selected. */
    fun run(profile: String? = null): Result {
        val name = profile ?: activeProfile()
        val file = locate(profile) ?: return Result.NotFound(legacyDir.resolve("$name.json").toString())

        return try {
            val root = JsonParser.parseString(Files.readString(file))
            val waypoints = when {
                root.isJsonArray -> root.asJsonArray
                root.isJsonObject -> root.asJsonObject.getAsJsonArray("waypoints") ?: JsonArray()
                else -> JsonArray()
            }
            val groups = JsonArray().apply {
                if (root.isJsonObject) root.asJsonObject.getAsJsonArray("groups")?.let { addAll(it) }
                legacyGroupsFile(file)?.let { addAll(it) }
            }
            merge(file.toString(), waypoints, groups)
        } catch (e: Exception) {
            Log.main.error("Failed to import legacy waypoints from {}", file, e)
            Result.Failed(file.toString(), e.message ?: e.javaClass.simpleName)
        }
    }

    private fun activeProfile(): String = runCatching { Files.readString(legacyDir.resolve("active.txt")).trim() }
        .getOrNull()?.takeIf { it.isNotEmpty() } ?: DEFAULT_PROFILE

    // Older builds kept the groups next to the waypoints.
    private fun legacyGroupsFile(file: Path): JsonArray? {
        val groups = file.resolveSibling(file.fileName.toString().removeSuffix(".json") + "_groups.json")
        if (!Files.isRegularFile(groups)) return null
        return runCatching { JsonParser.parseString(Files.readString(groups)) }.getOrNull()?.let { element ->
            when {
                element.isJsonArray -> element.asJsonArray
                element.isJsonObject -> element.asJsonObject.getAsJsonArray("groups")
                else -> null
            }
        }
    }

    private fun merge(file: String, waypoints: JsonArray, groups: JsonArray): Result {
        val gson = ActionJson.gson()
        val knownGroups = HashSet<java.util.UUID>()
        var addedGroups = 0
        var addedWaypoints = 0
        var updated = 0

        for (element in groups) {
            val group = element.objectOrNull()?.let { gson.fromJson(withoutNulls(it), ActionGroup::class.java) } ?: continue
            if (!knownGroups.add(group.id)) continue
            if (!replace(ActionStorage.waypointGroups, group) { it.id == group.id }) {
                ActionStorage.waypointGroups += group
                addedGroups++
            }
        }
        ActionStorage.waypointGroups.mapTo(knownGroups) { it.id }

        val seen = HashSet<java.util.UUID>()
        for (element in waypoints) {
            val json = element.objectOrNull()?.let(::adapt) ?: continue
            val waypoint = gson.fromJson(json, WaypointDefinition::class.java)
            if (!seen.add(waypoint.id)) continue
            waypoint.adoptLegacyTriggers()
            if (waypoint.groupId != null && waypoint.groupId !in knownGroups) waypoint.groupId = null
            if (replace(ActionStorage.waypoints, waypoint) { it.id == waypoint.id }) {
                updated++
            } else {
                ActionStorage.waypoints += waypoint
                addedWaypoints++
            }
        }

        if (addedWaypoints > 0 || addedGroups > 0 || updated > 0) ActionStorage.save()
        return Result.Imported(file, addedWaypoints, addedGroups, updated)
    }

    /** The old builds wrote every field, nulls included, and called the color `color` (ARGB). */
    private fun adapt(old: JsonObject): JsonObject {
        val json = withoutNulls(old)
        json.remove("color")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { color ->
            json.addProperty("colorRgb", color.asInt and RGB_MASK)
        }
        json.remove("dimension")
        json.remove("collapsed")
        json.getAsJsonArray("actions")?.forEach { action ->
            action.objectOrNull()?.getAsJsonArray("actions")?.let(::adaptSteps)
        }
        return json
    }

    private fun <T> replace(list: MutableList<T>, item: T, same: (T) -> Boolean): Boolean {
        val index = list.indexOfFirst(same)
        if (index < 0) return false
        list[index] = item
        return true
    }

    /**
     * Makes old steps run the way they did:
     * - Timing. The old queue ran steps side by side, each [delaySeconds] after the one before it started. Only Align,
     *   Walk To and Play Movement held the next steps back until they were done. Steps here wait for everything before
     *   them by default, so only a step right after one of those three keeps waitForPrevious.
     * - Aim. The old ROTATE on coordinates and Align's look-after on coordinates aimed at the block's centre (+0.5 on
     *   each axis); here both aim at the exact point.
     */
    private fun adaptSteps(steps: JsonArray) {
        var previous: String? = null
        for (element in steps) {
            val step = element.objectOrNull() ?: continue
            adoptTicks(step)
            val type = step["type"]?.takeIf { it.isJsonPrimitive }?.asString ?: LEGACY_DEFAULT_TYPE
            when (type) {
                "ROTATE" -> if (step.flag("useCoordinates")) centre(step, "targetX", "targetY", "targetZ")
                "ALIGN" -> if (step.flag("lookAfterAlign") && step.flag("useLookAfterCoords")) centre(step, "alignLookAtX", "alignLookAtY", "alignLookAtZ")
            }
            // Stop Actions always ran at once, even while an Align held the rest back.
            step.addProperty("waitForPrevious", type != "STOP_ACTIONS" && previous in BLOCKING_TYPES)
            previous = type
        }
    }

    private fun JsonObject.flag(name: String): Boolean = this[name]?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false

    private fun centre(step: JsonObject, vararg fields: String) {
        for (field in fields) {
            val value = step[field]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble ?: 0.0
            step.addProperty(field, value + BLOCK_CENTRE)
        }
    }

    // Some old steps only had their timing in ticks; the old builds read the seconds from those when they were 0.
    private fun adoptTicks(step: JsonObject) {
        for ((seconds, ticks) in listOf("delaySeconds" to "delayTicks", "durationSeconds" to "durationTicks")) {
            val savedSeconds = step[seconds]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asFloat ?: 0f
            val savedTicks = step[ticks]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: 0
            if (savedSeconds <= 0f && savedTicks > 0) step.addProperty(seconds, savedTicks / TICKS_PER_SECOND)
            step.remove(ticks)
        }
    }

    // A null in a Kotlin non-null field would only blow up later, far from the file that held it.
    private fun withoutNulls(json: JsonObject): JsonObject = JsonObject().also { copy ->
        json.entrySet().forEach { (name, value) ->
            when {
                value.isJsonNull -> Unit
                value.isJsonObject -> copy.add(name, withoutNulls(value.asJsonObject))
                value.isJsonArray -> copy.add(name, JsonArray().apply {
                    value.asJsonArray.forEach { item -> if (!item.isJsonNull) add(if (item.isJsonObject) withoutNulls(item.asJsonObject) else item) }
                })
                else -> copy.add(name, value)
            }
        }
    }

    private fun JsonElement.objectOrNull(): JsonObject? = takeIf { it.isJsonObject }?.asJsonObject

    /** Raised when the conversion changes, so files imported by an older build are converted again. */
    private const val IMPORT_VERSION = "v2"
    private const val RGB_MASK = 0xFFFFFF
    private const val TICKS_PER_SECOND = 20f
    private const val BLOCK_CENTRE = 0.5
    private const val LEGACY_DEFAULT_TYPE = "SWITCH_SLOT"
    private val BLOCKING_TYPES = setOf("ALIGN", "WALK_TO", "PLAY_MOVEMENT")
}
