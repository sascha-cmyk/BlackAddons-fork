package org.blackaddons.core.actions.handlers
import org.blackaddons.api.Platform
import org.blackaddons.api.event.ClientTickEvent
import org.blackaddons.api.event.EventBus
import org.blackaddons.api.event.EventPriority
import org.blackaddons.api.event.WorldChangeEvent
import org.blackaddons.api.event.input.KeyInputEvent
import org.blackaddons.api.event.input.MouseClickEvent
import org.blackaddons.api.event.render.RenderWorldEvent
import org.blackaddons.api.event.subscribe
import org.blackaddons.api.event.world.BlockInteractEvent
import org.blackaddons.api.event.world.EntitySnapshot
import org.blackaddons.api.event.world.GuiEvent
import org.blackaddons.api.input.Keys
import org.blackaddons.api.util.Uuids
import org.blackaddons.core.actions.ActionStorage
import org.blackaddons.core.actions.DEFAULT_TRIGGER_KEY
import org.blackaddons.core.actions.WaypointAction
import org.blackaddons.core.actions.WaypointDefinition
import org.blackaddons.core.actions.execution.ActionRunner
import org.blackaddons.core.features.impl.settings.Actions
import java.util.UUID
import kotlin.math.floor
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal object WaypointActionHandler {
    private const val OTHERS_RANGE = 128.0
    private const val LEFT_BUTTON = 0
    private const val RIGHT_BUTTON = 1

    private enum class Trigger {
        ENTRY, EXIT, GUI_EXIT, KEY, LEFT_CLICK, RIGHT_CLICK;

        /** [key] is the pressed key code, for [KEY]. */
        fun firesOn(action: WaypointAction, key: Int?): Boolean = when (this) {
            ENTRY -> action.triggerOnEntry
            EXIT -> action.triggerOnExit
            GUI_EXIT -> action.triggerOnGuiExit
            KEY -> action.triggerOnKey1 && key != null && keyCode(action.triggerKey) == key
            LEFT_CLICK -> action.triggerOnLeftClick
            RIGHT_CLICK -> action.triggerOnRightClick
        }
    }

    private fun keyCode(name: String): Int =
        runCatching { Platform.keyNames.code(name.ifBlank { DEFAULT_TRIGGER_KEY }) }.getOrDefault(Keys.DIGIT_1)

    private var playerInsideState = HashMap<Pair<UUID, String>, Boolean>()
    private val lastTriggerTimes = mutableMapOf<Pair<UUID, String>, TimeSource.Monotonic.ValueTimeMark>()

    // Where we stood last tick, so a teleport or a fast dash straight through a waypoint still counts as entering it.
    private var lastSelfPos: DoubleArray? = null

    fun init() {
        EventBus.subscribe<ClientTickEvent.Post> { onTick() }
        // The line from the old world's position to the new one crosses nothing real.
        EventBus.subscribe<WorldChangeEvent> { lastSelfPos = null }
        EventBus.subscribe<RenderWorldEvent> { WaypointRenderer.render() }
        EventBus.subscribe<GuiEvent.Close> { onGuiClose() }
        EventBus.subscribe<KeyInputEvent> { onKey(event) }
        EventBus.subscribe<MouseClickEvent> { onMouse(event) }
        EventBus.subscribe<BlockInteractEvent.Attack>(EventPriority.HIGHEST) { if (isUnbreakable(event)) event.cancelled = true }
        EventBus.subscribe<BlockInteractEvent.Mine>(EventPriority.HIGHEST) { if (isUnbreakable(event)) event.cancelled = true }
    }

    private fun onTick() {
        if (!Platform.player.isInGame) {
            playerInsideState.clear()
            lastSelfPos = null
            return
        }

        val px = Platform.player.x
        val py = Platform.player.y
        val pz = Platform.player.z
        val self = Platform.player.name.orEmpty()
        val others = if (ActionStorage.waypoints.any { it.watchesOthers && isWaypointActive(it) }) otherPlayers(px, py, pz) else emptyList()
        val from = lastSelfPos

        val seen = HashMap<Pair<UUID, String>, Boolean>()
        for (wp in ActionStorage.waypoints) {
            val active = isWaypointActive(wp)
            track(wp, active, null, self, px, py, pz, seen) { from != null && WaypointGeometry.crosses(wp, from[0], from[1], from[2], px, py, pz) }
            if (wp.watchesOthers) {
                for (other in others) track(wp, active, other.name, other.name, other.x, other.y, other.z, seen)
            }
        }
        playerInsideState = seen
        lastSelfPos = doubleArrayOf(px, py, pz)
    }

    /** [crossed] only matters while outside: a pass through the waypoint between two ticks fires its entry once. */
    private fun track(
        wp: WaypointDefinition,
        active: Boolean,
        player: String?,
        name: String,
        x: Double,
        y: Double,
        z: Double,
        seen: MutableMap<Pair<UUID, String>, Boolean>,
        crossed: () -> Boolean = { false },
    ) {
        val key = wp.id to name
        if (!active) {
            seen[key] = false
            return
        }
        val inside = WaypointGeometry.isInside(wp, x, y, z)
        seen[key] = inside
        val before = playerInsideState[key] ?: return
        when {
            !before && (inside || crossed()) -> triggerActions(wp, player, name, Trigger.ENTRY)
            before && !inside -> triggerActions(wp, player, name, Trigger.EXIT)
        }
    }

    private fun otherPlayers(x: Double, y: Double, z: Double): List<EntitySnapshot> {
        val self = Platform.player.uuid
        return Platform.world.entitiesNear(x, y, z, OTHERS_RANGE)
            .filter { it.isPlayer && it.uuid != self && Uuids.isAccount(it.uuid) }
    }

    private fun onGuiClose() = triggerWhereStanding(Trigger.GUI_EXIT)

    private fun onKey(event: KeyInputEvent) {
        // A step pressing the key would set itself off again.
        if (!event.isPress || event.synthetic) return
        if (Platform.screenHost.anyScreenOpen) return
        triggerWhereStanding(Trigger.KEY, event.key)
    }

    /** The player's own mouse; clicks our steps send don't come through here. */
    private fun onMouse(event: MouseClickEvent) {
        if (!event.isPress || Platform.screenHost.anyScreenOpen) return
        when (event.button) {
            LEFT_BUTTON -> triggerWhereStanding(Trigger.LEFT_CLICK)
            RIGHT_BUTTON -> triggerWhereStanding(Trigger.RIGHT_CLICK)
        }
    }

    private fun triggerWhereStanding(trigger: Trigger, key: Int? = null) {
        if (!Platform.player.isInGame) return

        val px = Platform.player.x
        val py = Platform.player.y
        val pz = Platform.player.z
        val self = Platform.player.name.orEmpty()

        for (wp in ActionStorage.waypoints) {
            if (!isWaypointActive(wp)) continue
            if (WaypointGeometry.isInside(wp, px, py, pz)) triggerActions(wp, null, self, trigger, key)
        }
    }

    private fun isUnbreakable(event: BlockInteractEvent): Boolean = ActionStorage.waypoints.any { wp ->
        wp.unbreakable && isWaypointActive(wp) &&
            floor(wp.x).toInt() == event.x && floor(wp.y).toInt() == event.y && floor(wp.z).toInt() == event.z
    }

    fun isWaypointActive(wp: WaypointDefinition): Boolean {
        if (!wp.enabled) return false
        if (!ActionStorage.inActiveGroup(ActionStorage.waypointGroups, wp)) return false
        return true
    }

    private fun triggerActions(wp: WaypointDefinition, player: String?, name: String, trigger: Trigger, pressedKey: Int? = null) {
        val key = wp.id to name
        if (isOnCooldown(wp, key)) return

        var triggeredAny = false
        var queuedActions = false
        for (action in wp.actions) {
            if (!action.enabled || !action.triggeredBy.allows(player)) continue
            if (!trigger.firesOn(action, pressedKey)) continue
            triggeredAny = true

            if (ActionRunner.run(
                    steps = action.actions,
                    feedback = action,
                    waypoint = wp,
                    clearPrevious = Actions.waypointsInterrupt && !queuedActions,
                    defaultNotificationTitle = wp.name.ifBlank { "Waypoint Action" },
                    player = player,
                )) {
                queuedActions = true
            }
        }

        if (triggeredAny) {
            lastTriggerTimes[key] = TimeSource.Monotonic.markNow()
        }
    }

    private fun isOnCooldown(wp: WaypointDefinition, key: Pair<UUID, String>): Boolean {
        if (wp.reuseCooldownSeconds <= 0f) return false
        val last = lastTriggerTimes[key] ?: return false
        return last.elapsedNow() < wp.reuseCooldownSeconds.toDouble().seconds
    }
}
