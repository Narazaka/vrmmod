package net.narazaka.vrmmod.client

/** Decides when to return to the model that was last selected with the account. */
internal class ModelRestorer {
    /** Whether the user has logged in and the account is not known yet. */
    var isPending = false
        private set

    fun onLoggedIn() {
        isPending = true
    }

    /** The model that the user has just selected is kept. */
    fun onReselected() {
        isPending = false
    }

    /** Returns the configuration to use instead of [config], once after each login, or null to keep it. */
    fun restore(config: VrmModConfig, accountId: String): VrmModConfig? {
        if (!isPending || accountId.isEmpty()) return null
        isPending = false
        val modelId = config.vroidHubSelections[accountId]?.modelId?.ifEmpty { null } ?: return null
        return config.copy(vroidHubModelId = modelId).takeIf { it != config }
    }
}
