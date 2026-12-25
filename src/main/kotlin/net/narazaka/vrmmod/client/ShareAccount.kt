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
    /** Empty if unknown. Nothing may be shared then. */
    val accountId: String = "",
    /** Judged from the cached model lists. */
    private val judged: VRoidHubSelection? = null,
) {
    /** Returns null if nothing is known about the model or no VRoid Hub model is used. */
    fun selection(config: VrmModConfig): VRoidHubSelection? {
        val modelId = config.activeVRoidHubModelId ?: return null
        if (accountId.isEmpty()) return null
        return resolveSelection(modelId, config.vroidHubSelections[accountId], null) ?: resolveSelection(modelId, judged, null)
    }

    /** Returns null if the model may be shared or no VRoid Hub model is used. */
    fun blocker(config: VrmModConfig, stop: ShareBlocker?): ShareBlocker? {
        if (config.activeVRoidHubModelId == null) return null
        return findShareBlocker(config.shareOwnModel, appScope, tokenScope, selection(config), stop)
    }

    /**
     * Issues a multiplay license, unless the user has logged out or logged in to another account since the files were read.
     * Waits for the network.
     */
    fun issueLicense(configDir: Path, modelId: String): Result<DownloadLicense> = runCatching {
        VRoidHubAuth.withToken(configDir, VRoidHubConfig.load(configDir)) { token ->
            check(accountId.isNotEmpty() && token.accountId == accountId) { "The VRoid Hub account has changed" }
            VRoidHubApi.postDownloadLicenseMultiplay(token.accessToken, modelId)
        }.getOrThrow()
    }

    companion object {
        /** Reads the model lists only if [config] has no record of the model. */
        fun load(gameDir: Path, config: VrmModConfig): ShareAccount {
            val configDir = gameDir.resolve("config")
            val token = VRoidHubAuth.loadToken(configDir)
            val accountId = token?.accountId ?: ""
            val modelId = config.activeVRoidHubModelId
            return ShareAccount(
                appScope = VRoidHubConfig.load(configDir).takeIf { it.isAvailable }?.scope ?: "",
                tokenScope = token?.scope,
                accountId = accountId,
                judged = if (modelId == null || modelId == config.vroidHubSelections[accountId]?.modelId) null
                else resolveSelection(modelId, null, VRoidHubModelCache.loadApiCache(gameDir)?.takeIf { it.isOf(accountId) }),
            )
        }
    }
}
