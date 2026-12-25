package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.animation.NormalMode
import net.narazaka.vrmmod.network.SharedModel
import net.narazaka.vrmmod.vroidhub.DownloadLicense
import net.narazaka.vrmmod.vroidhub.FailureKind
import net.narazaka.vrmmod.vroidhub.VRoidHubSelection
import net.narazaka.vrmmod.vroidhub.hasMultiplayScope
import java.time.OffsetDateTime

/** Why the user's own VRoid Hub model is not shared. */
enum class ShareBlocker(val messageKey: String) {
    SHARING_OFF("vrmmod.sharing.off"),
    APP_UNSUPPORTED("vrmmod.sharing.app_unsupported"),
    PRIVATE_MODEL("vrmmod.sharing.private_model"),
    NEED_RELOGIN("vrmmod.sharing.need_relogin"),
    NEED_RESELECT("vrmmod.sharing.need_reselect"),
    REJECTED("vrmmod.sharing.rejected"),
}

/** Returns null if the model may be shared. [tokenScope] is null while logged out. */
fun findShareBlocker(
    shareOwnModel: Boolean,
    appScope: String,
    tokenScope: String?,
    selection: VRoidHubSelection?,
    stop: ShareBlocker?,
): ShareBlocker? = when {
    !shareOwnModel -> ShareBlocker.SHARING_OFF
    !hasMultiplayScope(appScope) -> ShareBlocker.APP_UNSUPPORTED
    selection?.shareable == false -> ShareBlocker.PRIVATE_MODEL
    tokenScope == null || !hasMultiplayScope(tokenScope) -> ShareBlocker.NEED_RELOGIN
    selection?.shareable != true -> ShareBlocker.NEED_RESELECT
    else -> stop
}

/** What other players should see. */
sealed interface Desired {
    val modelId: String?

    data object None : Desired {
        override val modelId = null
    }

    /** The model is loaded again or for the first time. */
    data class Loading(override val modelId: String) : Desired
    data class Share(override val modelId: String, val scale: Float, val normalMode: NormalMode, val isR18: Boolean) : Desired
}

sealed interface ShareAction {
    /** [ModelShareState.onIssued] or [ModelShareState.onIssueFailed] must be called with [ticket], even after a disconnection. */
    data class Issue(val modelId: String, val ticket: Int) : ShareAction
    data class Announce(val model: SharedModel?) : ShareAction
}

/** Decides when to issue a multiplay license and what to announce to the server. */
class ModelShareState {
    private class Held(val modelId: String, val license: DownloadLicense, val issuedAtMs: Long) {
        private val renewAtMs = licenseRenewAt(license.expires_at, issuedAtMs)

        /** A time before it was issued means that the clock was turned back, so that the expiry is unknown. */
        fun isFresh(nowMs: Long) = nowMs in issuedAtMs until renewAtMs
    }

    /** The account of the license, the request and the failure. Kept while logged out. */
    private var accountId: String? = null

    private var held: Held? = null

    /** The only request whose result is used. */
    private var issuing: ShareAction.Issue? = null
    private var lastTicket = 0
    private var failedAtMs: Long? = null

    private var hasAnnounced = false
    private var announced: SharedModel? = null

    /** The account whose license was announced. */
    private var announcedBy: String? = null

    /** Set when only the user can resolve a failure. */
    var stop: ShareBlocker? = null
        private set

    /** Must be called every second. Nothing is requested or announced unless [connected]. */
    fun tick(nowMs: Long, connected: Boolean, desired: Desired, requestsPaused: Boolean): List<ShareAction> {
        if (!connected) return emptyList()
        val wanted = if (stop == null) desired else Desired.None
        if (issuing?.modelId != wanted.modelId) issuing = null
        val license = held?.takeIf { it.modelId == wanted.modelId && it.isFresh(nowMs) }?.license

        val actions = mutableListOf<ShareAction>()
        if (!hasAnnounced) {
            hasAnnounced = true
            actions += ShareAction.Announce(null)
        }
        val next = if (wanted is Desired.Share && license != null) wanted.toSharedModel(license)
        else announced?.takeIf {
            announcedBy == accountId && it.modelId == wanted.modelId && (wanted !is Desired.Share || it.isR18 == wanted.isR18)
        }
        if (next != announced) {
            announced = next
            announcedBy = accountId
            actions += ShareAction.Announce(next)
        }
        if (wanted is Desired.Share && license == null && issuing == null && !requestsPaused && !isWaitingForRetry(nowMs)) {
            actions += ShareAction.Issue(wanted.modelId, ++lastTicket).also { issuing = it }
        }
        return actions
    }

    fun onIssued(ticket: Int, license: DownloadLicense, nowMs: Long) {
        val issue = takeIssuing(ticket) ?: return
        held = Held(issue.modelId, license, nowMs)
        failedAtMs = null
    }

    /** Returns the reason if sharing has stopped because of this failure. */
    fun onIssueFailed(ticket: Int, kind: FailureKind, nowMs: Long): ShareBlocker? {
        takeIssuing(ticket) ?: return null
        stop = when (kind) {
            FailureKind.UNAUTHORIZED -> ShareBlocker.NEED_RELOGIN
            FailureKind.REJECTED -> ShareBlocker.REJECTED
            else -> null
        }
        failedAtMs = nowMs.takeIf { stop == null }
        return stop
    }

    /** Must be called when the user selects a model, even if it is the same one. */
    fun onReselected() {
        held = null
        issuing = null
        failedAtMs = null
        stop = null
    }

    /** Must be called when the account has become known, even if it is the same one. */
    fun onAccountKnown(accountId: String) {
        if (accountId == this.accountId) return
        this.accountId = accountId
        onReselected()
    }

    /** Allows issuing again after a failure that only the user can resolve. */
    fun resume() {
        stop = null
    }

    /** The next server knows nothing yet. */
    fun onDisconnected() {
        hasAnnounced = false
        announced = null
    }

    private fun takeIssuing(ticket: Int): ShareAction.Issue? =
        issuing?.takeIf { it.ticket == ticket }?.also { issuing = null }

    /** More time left than the whole interval means that the clock was turned back. */
    private fun isWaitingForRetry(nowMs: Long): Boolean =
        failedAtMs?.let { it + RETRY_INTERVAL_MS - nowMs in 1..RETRY_INTERVAL_MS } ?: false

    private fun Desired.Share.toSharedModel(license: DownloadLicense) = SharedModel(
        modelId = modelId,
        versionId = license.character_model_version_id,
        licenseId = license.id,
        scale = scale.coerceIn(SharedModel.MIN_SCALE, SharedModel.MAX_SCALE),
        normalMode = normalMode,
        isR18 = isR18,
    )

    private companion object {
        const val RETRY_INTERVAL_MS = 60_000L
    }
}

private const val HOUR_MS = 3_600_000L

/**
 * Returns when to replace a license: one hour before it expires.
 *
 * If [expiresAt] is unusable or already due, which means that the clock is wrong, a lifetime of 23 hours is assumed.
 * The result is at least one hour after [issuedAtMs], so that no clock makes requests frequent.
 */
internal fun licenseRenewAt(expiresAt: String, issuedAtMs: Long): Long {
    val renewAt = runCatching { OffsetDateTime.parse(expiresAt).toInstant().toEpochMilli() - HOUR_MS }.getOrNull()
    if (renewAt == null || renewAt <= issuedAtMs) return issuedAtMs + 22 * HOUR_MS
    return renewAt.coerceIn(issuedAtMs + HOUR_MS, issuedAtMs + 23 * HOUR_MS)
}
