package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.vroidhub.FailureKind
import net.narazaka.vrmmod.vroidhub.failureKind
import java.util.UUID

/**
 * Decides when to fetch and show the user's own VRoid Hub model, and keeps the last fetched VRM in memory.
 *
 * [selectedModelId] returns null while a local model is used.
 */
internal class OwnModelState(private val selectedModelId: () -> String?) {
    sealed interface Action {
        /** [onFetched] must be called with the result, even if it is no longer needed. */
        data class Fetch(val modelId: String) : Action

        /** [onShown] or [onShowFailed] must be called, unless [load] or [onQuit] is called first. */
        data class Show(val player: UUID, val modelId: String, val vrm: ByteArray) : Action

        data class Notify(val kind: FailureKind) : Action
    }

    private class Failure(val modelId: String, val kind: FailureKind, val atMs: Long) {
        /** Whether only the user can resolve it. */
        val isFinal = kind != FailureKind.RATE_LIMITED && kind != FailureKind.TRANSIENT
        var notified = false
    }

    /** Null outside a world. */
    private var player: UUID? = null
    private var fetched: Pair<String, ByteArray>? = null
    private val fetching = mutableSetOf<String>()
    private var failure: Failure? = null

    /** Model that is being parsed, or shown if [isShown]. */
    private var showing: String? = null
    private var isShown = false

    val loadedModelId: String? get() = showing.takeIf { isShown && it == selectedModelId() }

    val loadingModelId: String?
        get() = selectedModelId()?.takeIf { player != null && it != loadedModelId && failureOf(it)?.isFinal != true }

    /** Starts over with showing the selected model. [player] is null outside a world. */
    fun load(player: UUID?, redownload: Boolean) {
        this.player = player
        showing = null
        if (redownload) {
            fetched = null
            failure = null
        }
    }

    fun resume() {
        failure = null
    }

    fun onQuit() {
        player = null
        showing = null
    }

    /** Returns what to do now. */
    fun next(nowMs: Long, requestsPaused: Boolean): Action? {
        val player = player ?: return null
        val modelId = selectedModelId()?.takeIf { it != showing } ?: return null
        failureOf(modelId)?.let {
            if (it.isFinal) {
                if (it.notified) return null
                it.notified = true
                return Action.Notify(it.kind)
            }
            // More time left than the whole interval means that the clock was turned back.
            if (it.kind == FailureKind.TRANSIENT && it.atMs + RETRY_INTERVAL_MS - nowMs in 1..RETRY_INTERVAL_MS) return null
        }
        fetched?.takeIf { it.first == modelId }?.let { (_, vrm) ->
            showing = modelId
            isShown = false
            return Action.Show(player, modelId, vrm)
        }
        if (requestsPaused || !fetching.add(modelId)) return null
        return Action.Fetch(modelId)
    }

    fun onFetched(modelId: String, result: Result<ByteArray>, nowMs: Long) {
        fetching -= modelId
        if (modelId != selectedModelId()) return
        result.onSuccess {
            fetched = modelId to it
            failure = null
        }.onFailure { failure = Failure(modelId, failureKind(it), nowMs) }
    }

    fun onShown() {
        isShown = true
    }

    fun onShowFailed(nowMs: Long) {
        failure = showing?.let { Failure(it, FailureKind.BROKEN, nowMs) }
        showing = null
    }

    private fun failureOf(modelId: String): Failure? = failure?.takeIf { it.modelId == modelId }

    private companion object {
        const val RETRY_INTERVAL_MS = 60_000L
    }
}
