package net.narazaka.vrmmod.vroidhub

/** The model chosen by the user. [shareable] is null while the user has not answered whether to share it. */
data class VRoidHubSelection(
    val modelId: String = "",
    val isR18: Boolean = true,
    val shareable: Boolean? = null,
)

/** [shareable] is null if the model must not be shared unless the user agrees. */
enum class SharePermission(val shareable: Boolean?) {
    ALLOWED(true),
    OWN_NOT_ALLOWED(null),
    OTHERS_NOT_ALLOWED(false),
}

fun CharacterModel.allowsAvatarUseByEveryone(): Boolean {
    val meta = latest_character_model_version?.vrm_meta
    val isVrm10 = latest_character_model_version?.spec_version?.startsWith("1") == true
    return if (isVrm10 && meta != null) meta.avatarPermission == "everyone"
    else license?.characterization_allowed_user == "everyone"
}

fun CharacterModel.isR18(): Boolean = age_limit?.let { it.is_r18 || it.is_adult } ?: false

/** The API reference does not explain how the two permissions relate, so both are required. */
fun sharePermission(model: CharacterModel, isOwn: Boolean): SharePermission = when {
    model.is_other_users_available && model.allowsAvatarUseByEveryone() -> SharePermission.ALLOWED
    isOwn -> SharePermission.OWN_NOT_ALLOWED
    else -> SharePermission.OTHERS_NOT_ALLOWED
}

/** What to record for a model selected by the user. If [needsAnswer], the user decides whether it is shareable. */
data class SelectionJudgment(val selection: VRoidHubSelection, val needsAnswer: Boolean)

/**
 * [lists] must have been fetched for this selection, or be null if that failed.
 * [accountId] is the account that is logged in now, or empty if unknown.
 * A model that cannot be verified with the lists of the account must not be shared, as its permissions may have changed.
 */
fun judgeSelection(modelId: String, lists: ApiResponseCache?, accountId: String): SelectionJudgment {
    val selection = lists?.takeIf { it.isRecent && it.isOf(accountId) }?.let { resolveSelection(modelId, recorded = null, it) }
        ?: return SelectionJudgment(VRoidHubSelection(modelId), needsAnswer = false)
    return SelectionJudgment(selection, needsAnswer = selection.shareable == null)
}

/** Returns [recorded] if it is about [modelId], or else judges from the model lists. Null means that nothing is known. */
fun resolveSelection(modelId: String, recorded: VRoidHubSelection?, cache: ApiResponseCache?): VRoidHubSelection? {
    if (modelId.isEmpty()) return null
    if (recorded?.modelId == modelId) return recorded
    if (cache == null) return null
    val own = cache.accountModels.find { it.id == modelId }
    val model = own ?: cache.hearts.find { it.id == modelId } ?: return null
    return VRoidHubSelection(modelId, model.isR18(), sharePermission(model, isOwn = own != null).shareable)
}
