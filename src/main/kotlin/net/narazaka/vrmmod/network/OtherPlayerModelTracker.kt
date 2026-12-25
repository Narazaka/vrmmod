package net.narazaka.vrmmod.network

import net.narazaka.vrmmod.vroidhub.FailureKind
import java.util.UUID

/** Decides whose model to fetch and whose to unload. Not thread-safe. */
class OtherPlayerModelTracker {
    data class Settings(val showOthers: Boolean, val showR18: Boolean, val maxModels: Int, val maxMegabytes: Int)

    /** [onShown] or [onFailed] must be called for it, unless it is no longer [isCurrent]. */
    data class Fetch(val player: UUID, val model: SharedModel, val generation: Long)

    /** [newScale] is to be applied to the model that is shown. */
    data class Update(val unload: Boolean, val newScale: Float?)

    /** [unload] comes first. It includes players whose model is still being fetched. */
    data class Plan(val unload: List<UUID>, val fetch: List<Fetch>)

    private sealed interface State {
        data object Unfetched : State

        /** Lasts until the model is shown, so it includes parsing. */
        class Fetching(val generation: Long, val maxMegabytes: Int) : State
        data object Shown : State
        class Failed(val kind: FailureKind, val atMs: Long, val maxMegabytes: Int) : State
    }

    private class Entry(var model: SharedModel) {
        var state: State = State.Unfetched

        /** Number of the last tick in which the player was nearby. */
        var lastSeenTick = 0L

        val isActive: Boolean get() = state is State.Fetching || state == State.Shown
    }

    private val entries = HashMap<UUID, Entry>()

    /** Start of the last fetch within the interval. Kept even if the player shares no model or [clear] is called. */
    private val fetchStartedAtMs = HashMap<UUID, Long>()
    private var lastGeneration = 0L
    private var ticks = 0L

    /** [model] must be valid. */
    fun update(player: UUID, model: SharedModel?): Update {
        if (model == null) return Update(unload = entries.remove(player)?.isActive == true, newScale = null)
        val entry = entries.getOrPut(player) { Entry(model) }
        val old = entry.model
        entry.model = model
        if (model.modelId != old.modelId || model.versionId != old.versionId || model.normalMode != old.normalMode) {
            val wasActive = entry.isActive
            entry.state = State.Unfetched
            return Update(wasActive, null)
        }
        if (model.licenseId != old.licenseId && entry.state is State.Failed) entry.state = State.Unfetched
        return Update(false, model.scale.takeIf { it != old.scale && entry.state == State.Shown })
    }

    /**
     * Must be called every second.
     *
     * @param nearby other players, the nearest first
     * @param outdatedFetches players whose fetch is still running although it is no longer [isCurrent]
     */
    fun tick(nowMs: Long, nearby: List<UUID>, settings: Settings, requestsPaused: Boolean, outdatedFetches: Set<UUID>): Plan {
        ticks++
        for (player in nearby) entries[player]?.lastSeenTick = ticks
        for (entry in entries.values) {
            if ((entry.state as? State.Failed)?.canRetry(nowMs, settings) == true) entry.state = State.Unfetched
        }
        fetchStartedAtMs.values.removeIf { !isWithin(it, FETCH_INTERVAL_MS, nowMs) }

        // At most one fetch per player, so that nobody takes both places by changing the model again and again.
        // Unloading does not end a fetch, so those unloaded below still count.
        val running = outdatedFetches + entries.filterValues { it.state is State.Fetching }.keys
        val unload = mutableListOf<UUID>()
        fun unload(player: UUID) {
            entries.getValue(player).state = State.Unfetched
            unload += player
        }

        for ((player, entry) in entries) if (entry.isActive && !settings.allows(entry.model)) unload(player)

        val active = entries.filterValues { it.isActive }
        val away = ArrayDeque(active.filterValues { it.lastSeenTick != ticks }.entries.sortedBy { it.value.lastSeenTick }.map { it.key })
        val near = ArrayDeque(nearby.distinct().filter { it in active })
        while (away.size + near.size > settings.maxModels) unload(away.removeFirstOrNull() ?: near.removeLast())

        val fetch = mutableListOf<Fetch>()
        for (player in nearby) {
            val entry = entries[player] ?: continue
            if (entry.state != State.Unfetched || player in fetchStartedAtMs || player in running || !settings.allows(entry.model)) continue
            if (requestsPaused || running.size + fetch.size >= MAX_RUNNING_FETCHES) break
            if (away.size + near.size >= settings.maxModels) unload(away.removeFirstOrNull() ?: break)
            near += player
            fetchStartedAtMs[player] = nowMs
            entry.state = State.Fetching(++lastGeneration, settings.maxMegabytes)
            fetch += Fetch(player, entry.model, lastGeneration)
        }
        return Plan(unload, fetch)
    }

    /** Whether the result is still wanted. */
    fun isCurrent(fetch: Fetch): Boolean = fetchingState(fetch) != null

    /** Returns the scale to apply, or null if the model must not be shown. */
    fun onShown(fetch: Fetch): Float? {
        fetchingState(fetch) ?: return null
        val entry = entries.getValue(fetch.player)
        entry.state = State.Shown
        return entry.model.scale
    }

    fun onFailed(fetch: Fetch, kind: FailureKind, nowMs: Long) {
        val state = fetchingState(fetch) ?: return
        val entry = entries.getValue(fetch.player)
        entry.state = if (kind == FailureKind.RATE_LIMITED || entry.model.licenseId != fetch.model.licenseId) State.Unfetched
        else State.Failed(kind, nowMs, state.maxMegabytes)
    }

    /** Forgets all models. Returns the players to unload. */
    fun clear(): List<UUID> {
        val active = entries.filterValues { it.isActive }.keys.toList()
        entries.clear()
        return active
    }

    private fun fetchingState(fetch: Fetch): State.Fetching? =
        (entries[fetch.player]?.state as? State.Fetching)?.takeIf { it.generation == fetch.generation }

    private fun Settings.allows(model: SharedModel): Boolean = showOthers && (showR18 || !model.isR18)

    private fun State.Failed.canRetry(nowMs: Long, settings: Settings): Boolean = when (kind) {
        FailureKind.TRANSIENT -> !isWithin(atMs, RETRY_INTERVAL_MS, nowMs)
        FailureKind.TOO_LARGE -> maxMegabytes != settings.maxMegabytes
        else -> false
    }

    /** More time left than the whole interval means that the clock was turned back. */
    private fun isWithin(startMs: Long, intervalMs: Long, nowMs: Long): Boolean = startMs + intervalMs - nowMs in 1..intervalMs

    private companion object {
        const val MAX_RUNNING_FETCHES = 2
        const val FETCH_INTERVAL_MS = 30_000L
        const val RETRY_INTERVAL_MS = 60_000L
    }
}
