package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.VrmMod
import net.narazaka.vrmmod.render.VrmPlayerManager
import net.narazaka.vrmmod.vroidhub.*
import net.minecraft.Util
import net.minecraft.client.Minecraft
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** Fetches and shows the user's own VRoid Hub model. Must be used on the client thread. */
object OwnVRoidHubModel {
    private val state = OwnModelState { VrmModClient.currentConfig.activeVRoidHubModelId }

    /** Running fetches by model ID. */
    private val fetches = mutableMapOf<String, CompletableFuture<Result<ByteArray>>>()

    /** The VRoid Hub model that is shown. */
    val loadedModelId: String? get() = state.loadedModelId

    /** The model that is being fetched or parsed, or waits for a retry. */
    val loadingModelId: String? get() = state.loadingModelId

    /**
     * Loads the selected model again. It is fetched only if it is not in memory or if [redownload] is true.
     *
     * [player] is null outside a world. The model is then loaded on joining the next one.
     */
    fun load(player: UUID?, redownload: Boolean = false) {
        if (player != null) VrmPlayerManager.unload(player)
        state.load(player, redownload)
        val nowMs = System.currentTimeMillis()
        // Only automatic requests are paused, not those by selecting a model.
        advance(nowMs, requestsPaused = !redownload && areAutoRequestsPaused(nowMs))
    }

    /** Must be called every second. */
    fun tick(nowMs: Long) {
        // The results are collected here because Minecraft discards the tasks passed to execute when disconnecting.
        for ((modelId, fetch) in fetches.filterValues { it.isDone }) {
            fetches.remove(modelId)
            val result = fetch.join().onFailure { VrmMod.logger.warn("Failed to fetch VRoid Hub model {}", modelId, it) }
            state.onFetched(modelId, result, nowMs)
        }
        advance(nowMs, areAutoRequestsPaused(nowMs))
    }

    /** Allows loading again after a failure that only the user can resolve. */
    fun resume() {
        state.resume()
        val nowMs = System.currentTimeMillis()
        advance(nowMs, areAutoRequestsPaused(nowMs))
    }

    /** Must be called when the models of all players are unloaded. */
    fun onQuit() = state.onQuit()

    /** The account that has just logged in may not be able to load the model of the previous one. */
    private fun areAutoRequestsPaused(nowMs: Long): Boolean =
        VRoidHubApi.areAutoRequestsPaused(nowMs) || ModelSharing.isIdentifyingAccount

    private fun advance(nowMs: Long, requestsPaused: Boolean) {
        when (val action = state.next(nowMs, requestsPaused)) {
            is OwnModelState.Action.Fetch -> fetches[action.modelId] = fetch(action.modelId)
            is OwnModelState.Action.Show -> show(action)
            is OwnModelState.Action.Notify -> VrmModClient.showChat(
                if (action.kind == FailureKind.UNAUTHORIZED) "vrmmod.vroidhub.own_model_need_login"
                else "vrmmod.vroidhub.own_model_failed"
            )
            null -> {}
        }
    }

    private fun fetch(modelId: String): CompletableFuture<Result<ByteArray>> {
        VrmMod.logger.info("Downloading VRoid Hub model: {}", modelId)
        val configDir = Minecraft.getInstance().gameDirectory.resolve("config").toPath()
        return CompletableFuture.supplyAsync({
            runCatching {
                val config = VRoidHubConfig.load(configDir)
                check(config.isAvailable) { "VRoid Hub is not configured" }
                VRoidHubAuth.withToken(configDir, config) { token ->
                    VRoidHubApi.postDownloadLicense(token.accessToken, modelId).mapCatching {
                        VRoidHubApi.downloadModel(it.id, token.accessToken).getOrThrow()
                    }
                }.getOrThrow()
            }
        }, Util.ioPool())
    }

    private fun show(action: OwnModelState.Action.Show) {
        val config = VrmModClient.currentConfig
        val (animationDir, animationConfig) = VrmModClient.loadAnimationSettings(config)
        VrmPlayerManager.unload(action.player)
        VrmPlayerManager.loadFromBytes(
            action.player, action.vrm, "vroidhub:${action.modelId}", animationDir, animationConfig, config.useVrmaAnimation,
            onLoaded = { state.onShown() },
            onFailed = { state.onShowFailed(System.currentTimeMillis()) },
        )
    }
}
