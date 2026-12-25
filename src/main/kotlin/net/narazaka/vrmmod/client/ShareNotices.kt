package net.narazaka.vrmmod.client

/** Decides when to tell the user why the model is not shared. */
internal class ShareNotices {
    private val told = mutableSetOf<ShareBlocker>()
    private var newStop: ShareBlocker? = null

    /** Every stop is told, even if it is for the same reason as before. */
    fun onStopped(stop: ShareBlocker) {
        newStop = stop
    }

    /** Returns what to tell now. Apart from stops, only what the user can resolve is told, once per launch. */
    fun next(blocker: ShareBlocker?): ShareBlocker? {
        if (blocker == null) return null
        val isResolvable = blocker == ShareBlocker.NEED_RELOGIN || blocker == ShareBlocker.NEED_RESELECT
        if (blocker != newStop && (!isResolvable || blocker in told)) return null
        told += blocker
        newStop = null
        return blocker
    }
}
