package org.blackaddons.cheat.movement

import com.google.gson.Gson
import org.blackaddons.api.Platform
import org.blackaddons.api.util.io.Disk
import org.blackaddons.cheat.CheatAddon
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Saved recordings, one `<name>.json` each in `config/blackaddons/movements` - the folder the pre-1.0 builds used, so
 * their recordings show up here as they are.
 */
object MovementStorage {
    private const val EXTENSION = ".json"
    private const val LIST_TTL_MS = 2_000L
    private val NAME = Regex("[A-Za-z0-9_\\-]{1,32}")
    private val gson = Gson()

    // Recordings are small and replayed often, and the step editor asks for the names while it draws.
    private val loaded = ConcurrentHashMap<String, MovementData>()

    @Volatile
    private var names: List<String> = emptyList()

    @Volatile
    private var namesReadAt = 0L

    val directory: Path get() = Platform.configDir.resolve("movements")

    fun isValidName(name: String?): Boolean = name != null && NAME.matches(name)

    fun exists(name: String): Boolean = isValidName(name) && Files.exists(file(name))

    /** Sorted case-insensitively. Re-read at most every couple of seconds. */
    fun list(): List<String> {
        val now = System.currentTimeMillis()
        if (now - namesReadAt < LIST_TTL_MS) return names
        namesReadAt = now
        names = runCatching {
            if (!Files.isDirectory(directory)) return@runCatching emptyList()
            Files.list(directory).use { files ->
                files.map { it.fileName.toString() }
                    .filter { it.endsWith(EXTENSION) }
                    .map { it.removeSuffix(EXTENSION) }
                    .filter(::isValidName)
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .toList()
            }
        }.getOrElse {
            CheatAddon.log.warn("Could not list saved movements", it)
            emptyList()
        }
        return names
    }

    /** Null when the name is invalid, the file is missing, or it doesn't hold a usable recording. */
    fun load(name: String): MovementData? {
        if (!isValidName(name)) return null
        loaded[name]?.let { return it }
        val data = runCatching { Disk.read(file(name))?.let { gson.fromJson(it, MovementData::class.java) } }
            .onFailure { CheatAddon.log.warn("Could not read movement '{}'", name, it) }
            .getOrNull()
            ?.takeIf { it.isValid }
            ?: return null
        loaded[name] = data
        return data
    }

    /** Blocking: call it off the client thread. */
    fun save(name: String, data: MovementData) {
        require(isValidName(name)) { "Invalid movement name" }
        Disk.write(file(name), gson.toJson(data))
        loaded[name] = data
        namesReadAt = 0L
    }

    fun delete(name: String): Boolean {
        if (!isValidName(name)) return false
        loaded.remove(name)
        namesReadAt = 0L
        return runCatching { Files.deleteIfExists(file(name)) }.getOrDefault(false)
    }

    private fun file(name: String): Path = directory.resolve(name + EXTENSION)
}
