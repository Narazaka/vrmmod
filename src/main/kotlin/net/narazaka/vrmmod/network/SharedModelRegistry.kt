package net.narazaka.vrmmod.network

import java.util.UUID

/** Server-side record of shared models. Decides what to send to whom. Not thread-safe. */
class SharedModelRegistry {
    data class Delivery(val to: UUID, val subject: UUID, val model: SharedModel?)

    /** Has an entry for every player who announced. A null value means no shared model. */
    private val models = HashMap<UUID, SharedModel?>()

    fun announce(player: UUID, model: SharedModel?): List<Delivery> {
        val isFirst = player !in models
        val current = model?.takeIf { it.isValid() }
        val previous = models.put(player, current)

        val changes = if (current != previous) deliverToOthers(player, current) else emptyList()
        val existing = if (isFirst) {
            models.filter { (subject, shared) -> subject != player && shared != null }
                .map { (subject, shared) -> Delivery(player, subject, shared) }
        } else {
            emptyList()
        }
        return changes + existing
    }

    fun quit(player: UUID): List<Delivery> =
        if (models.remove(player) != null) deliverToOthers(player, null) else emptyList()

    fun clear() {
        models.clear()
    }

    private fun deliverToOthers(subject: UUID, model: SharedModel?): List<Delivery> =
        models.keys.filter { it != subject }.map { Delivery(it, subject, model) }
}
