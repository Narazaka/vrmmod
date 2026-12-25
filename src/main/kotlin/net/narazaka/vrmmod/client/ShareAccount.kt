package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.vroidhub.*
import java.nio.file.Path

/**
 * What the files said about sharing when they were read.
 *
 * The current settings must be passed to each function, as the user may have decided not to share since then.
 */
internal class ShareAccount(
    private val appScope: String = "",
    private val tokenScope: String? = null,
    /** Judged from the cached model lists. */
    private val judged: VRoidHubSelection? = null,
) {
    /** Returns null if nothing is known about the model or no VRoid Hub model is used. */
    fun selection(config: VrmModConfig): VRoidHubSelection? {
        val modelId = config.activeVRoidHubModelId ?: return null
        return resolveSelection(modelId, config.vroidHubSelection, null) ?: resolveSelection(modelId, judged, null)
    }

    /** Returns null if the model may be shared or no VRoid Hub model is used. */
    fun blocker(config: VrmModConfig, stop: ShareBlocker?): ShareBlocker? {
        if (config.activeVRoidHubModelId == null) return null
        return findShareBlocker(config.shareOwnModel, appScope, tokenScope, selection(config), stop)
    }

    companion object {
        /** Reads the model lists only if [config] has no record of the model. */
        fun load(gameDir: Path, config: VrmModConfig): ShareAccount {
            val configDir = gameDir.resolve("config")
            val modelId = config.activeVRoidHubModelId
            return ShareAccount(
                appScope = VRoidHubConfig.load(configDir).takeIf { it.isAvailable }?.scope ?: "",
                tokenScope = VRoidHubAuth.loadToken(configDir)?.scope,
                judged = if (modelId == null || modelId == config.vroidHubSelection?.modelId) null
                else resolveSelection(modelId, null, VRoidHubModelCache.loadApiCache(gameDir)),
            )
        }
    }
}
