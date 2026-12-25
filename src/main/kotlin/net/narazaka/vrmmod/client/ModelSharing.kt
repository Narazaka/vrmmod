package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.VrmMod
import net.narazaka.vrmmod.network.VrmModClientNetwork
import net.narazaka.vrmmod.render.VrmPlayerManager
import net.narazaka.vrmmod.vroidhub.*
import dev.architectury.platform.Platform
import net.minecraft.Util
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import java.util.concurrent.CompletableFuture

/** Shares the user's own VRoid Hub model with the players on the same server. Must be used on the client thread. */
object ModelSharing {
    private val state = ModelShareState()
    private val notices = ShareNotices()
    private var account = ShareAccount()

    /** Running license requests by ticket. */
    private val issues = mutableMapOf<Int, CompletableFuture<Result<DownloadLicense>>>()

    /** Running fetch of the model lists, from which a model without a record is judged. */
    private var listsFetch: CompletableFuture<*>? = null

    /** Returns why the model is not shared, or null if it may be shared or no VRoid Hub model is used. */
    fun currentBlocker(): ShareBlocker? = account.blocker(VrmModClient.currentConfig, state.stop)

    /** Must be called when the token, the app or the cached model lists may have changed. */
    fun refreshAccount() {
        account = ShareAccount.load(Platform.getGameFolder(), VrmModClient.currentConfig)
    }

    /** The user is not told to select a model until [fetch] is done, as the model may turn out to be shareable. */
    fun onFetchingModelLists(fetch: CompletableFuture<*>) {
        listsFetch = fetch
    }

    /** Must be called every second. */
    fun tick(nowMs: Long) {
        // The results are collected here because Minecraft discards the tasks passed to execute when disconnecting.
        for ((ticket, issue) in issues.filterValues { it.isDone }) {
            issues.remove(ticket)
            issue.join().onSuccess { state.onIssued(ticket, it, nowMs) }.onFailure { e ->
                VrmMod.logger.warn("Failed to issue a multiplay license", e)
                state.onIssueFailed(ticket, failureKind(e), nowMs)?.let(notices::onStopped)
            }
        }
        if (listsFetch?.isDone == true) {
            listsFetch = null
            refreshAccount()
        }

        val connected = isConnected()
        for (action in state.tick(nowMs, connected, desired(), VRoidHubApi.areAutoRequestsPaused(nowMs))) {
            when (action) {
                is ShareAction.Announce -> VrmModClientNetwork.send(action.model)
                is ShareAction.Issue -> issues[action.ticket] = issue(action.modelId)
            }
        }

        if (connected && listsFetch == null && Minecraft.getInstance().screen == null) {
            notices.next(currentBlocker())?.let {
                VrmModClient.showChat(Component.literal("[VRM Mod] ").append(Component.translatable(it.messageKey)))
            }
        }
    }

    /** A proxy may move the player to another server without [onQuit]. */
    fun onJoin() {
        state.onDisconnected()
        refreshAccount()
    }

    fun onQuit() = state.onDisconnected()

    /** Must be called when the user has selected a model, even if it is the same one. */
    fun onReselected() {
        state.onReselected()
        refreshAccount()
    }

    /** Allows sharing again after a failure that only the user can resolve. */
    fun resume() {
        state.resume()
        refreshAccount()
    }

    /** Whether others may see the model here. Nobody can join a world that is not open to LAN. */
    private fun isConnected(): Boolean {
        val mc = Minecraft.getInstance()
        return mc.player != null && mc.singleplayerServer?.isPublished != false && VrmModClientNetwork.canServerReceive()
    }

    private fun desired(): Desired {
        val player = Minecraft.getInstance().player ?: return Desired.None
        if (currentBlocker() != null) return Desired.None
        val selection = account.selection(VrmModClient.currentConfig) ?: return Desired.None
        val loadedModelId = OwnVRoidHubModel.loadedModelId
            ?: return OwnVRoidHubModel.loadingModelId?.let(Desired::Loading) ?: Desired.None
        val vrm = VrmPlayerManager.get(player.uuid) ?: return Desired.Loading(loadedModelId)
        return Desired.Share(loadedModelId, vrm.cachedScale, vrm.animationConfig.normalMode, selection.isR18)
    }

    private fun issue(modelId: String): CompletableFuture<Result<DownloadLicense>> {
        VrmMod.logger.info("Issuing a multiplay license for VRoid Hub model {}", modelId)
        val configDir = Platform.getGameFolder().resolve("config")
        return CompletableFuture.supplyAsync({
            runCatching {
                VRoidHubAuth.withToken(configDir, VRoidHubConfig.load(configDir)) { token ->
                    VRoidHubApi.postDownloadLicenseMultiplay(token.accessToken, modelId)
                }.getOrThrow()
            }
        }, Util.ioPool())
    }
}
