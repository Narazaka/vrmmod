package net.narazaka.vrmmod.network

import net.narazaka.vrmmod.VrmMod
import net.narazaka.vrmmod.animation.AnimationConfig
import net.narazaka.vrmmod.client.VrmModClient
import net.narazaka.vrmmod.network.OtherPlayerModelTracker.Fetch
import net.narazaka.vrmmod.network.OtherPlayerModelTracker.Settings
import net.narazaka.vrmmod.render.VrmPlayerManager
import net.narazaka.vrmmod.vroidhub.*
import net.minecraft.Util
import net.minecraft.client.Minecraft
import java.io.File
import java.util.concurrent.CompletableFuture

/** Fetches and shows the models that other players share. Must be used on the client thread. */
object MultiplayModelHandler {
    private val tracker = OtherPlayerModelTracker()

    /** Running downloads, including those that are no longer needed. */
    private val downloads = mutableMapOf<Fetch, CompletableFuture<Result<ByteArray>>>()

    /** Running parses, including those that are no longer needed. */
    private val parses = mutableMapOf<Fetch, CompletableFuture<*>>()

    private val configDir: File get() = Minecraft.getInstance().gameDirectory.resolve("config")

    fun handlePlayerModel(payload: PlayerModelPayload) {
        val player = payload.playerUUID
        if (player == Minecraft.getInstance().player?.uuid) return
        val model = payload.model?.takeIf { it.isValid() }
        if (model != payload.model) VrmMod.logger.warn("Player {} shares an invalid VRM model", player)

        val update = tracker.update(player, model)
        if (update.unload) VrmPlayerManager.unload(player)
        update.newScale?.let { VrmPlayerManager.get(player)?.cachedScale = it }
    }

    /** Must be called every second. */
    fun tick(nowMs: Long) {
        // The results are collected here because Minecraft discards the tasks passed to execute when disconnecting.
        for ((fetch, download) in downloads.filterValues { it.isDone }) {
            downloads.remove(fetch)
            if (tracker.isCurrent(fetch)) onDownloaded(fetch, download.join(), nowMs)
        }
        parses.values.removeIf { it.isDone }

        val mc = Minecraft.getInstance()
        val self = mc.player ?: return
        val level = mc.level ?: return
        val nearby = level.players().filter { it.uuid != self.uuid }.sortedBy { it.distanceToSqr(self) }.map { it.uuid }
        val config = VrmModClient.currentConfig
        val settings = Settings(
            showOthers = config.showOtherPlayerModels,
            showR18 = config.showR18Models,
            maxModels = config.maxOtherPlayerModels.coerceIn(0, 100),
            maxMegabytes = config.maxOtherPlayerModelMegabytes.coerceIn(1, 500),
        )
        val outdatedFetches = (downloads.keys + parses.keys).filterNot(tracker::isCurrent).map { it.player }.toSet()
        val plan = tracker.tick(nowMs, nearby, settings, VRoidHubApi.areAutoRequestsPaused(nowMs), outdatedFetches)
        plan.unload.forEach(VrmPlayerManager::unload)
        for (fetch in plan.fetch) downloads[fetch] = download(fetch, settings.maxMegabytes * 1024L * 1024L)
    }

    /** Must be called on joining and leaving, as a proxy may move the player to another server without leaving. */
    fun reset() = tracker.clear().forEach(VrmPlayerManager::unload)

    private fun download(fetch: Fetch, maxBytes: Long): CompletableFuture<Result<ByteArray>> {
        VrmMod.logger.info("Downloading the VRM model of player {}", fetch.player)
        val tokenDir = configDir.toPath()
        return CompletableFuture.supplyAsync({
            runCatching {
                val token = VRoidHubAuth.loadToken(tokenDir)?.takeUnless { it.isExpired }
                VRoidHubApi.downloadSharedModel(fetch.model.licenseId, token?.accessToken, maxBytes).getOrThrow()
            }
        }, Util.ioPool())
    }

    private fun onDownloaded(fetch: Fetch, result: Result<ByteArray>, nowMs: Long) {
        result.onSuccess { show(fetch, it) }.onFailure { e ->
            val kind = failureKind(e)
            VrmMod.logger.warn("Could not download the VRM model of player {}: {} ({})", fetch.player, e.message, kind)
            tracker.onFailed(fetch, kind, nowMs)
        }
    }

    private fun show(fetch: Fetch, vrm: ByteArray) {
        val animationConfig = AnimationConfig.load(configDir).copy(normalMode = fetch.model.normalMode)
        VrmPlayerManager.unload(fetch.player)
        parses[fetch] = VrmPlayerManager.loadFromBytes(
            fetch.player, vrm, "multiplay:${fetch.model.modelId}", null, animationConfig, true,
            onLoaded = { state ->
                val scale = tracker.onShown(fetch)
                if (scale != null) state.cachedScale = scale else VrmPlayerManager.unload(fetch.player)
            },
            onFailed = { tracker.onFailed(fetch, FailureKind.BROKEN, System.currentTimeMillis()) },
        )
    }
}
