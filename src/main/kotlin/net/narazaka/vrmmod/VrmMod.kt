package net.narazaka.vrmmod

import net.narazaka.vrmmod.network.VrmModNetwork
import net.narazaka.vrmmod.network.VrmModServer
import dev.architectury.event.events.common.LifecycleEvent
import dev.architectury.event.events.common.PlayerEvent
import org.slf4j.Logger
import org.slf4j.LoggerFactory

object VrmMod {
    const val MOD_ID = "vrmmod"

    val logger: Logger = LoggerFactory.getLogger(MOD_ID)

    /** Runs on both clients and dedicated servers. Must not reach client-only classes. */
    fun init() {
        VrmModNetwork.register()

        // Handle player disconnect on server side
        PlayerEvent.PLAYER_QUIT.register { player ->
            val server = player.server ?: return@register
            VrmModServer.handlePlayerDisconnect(player.uuid, server)
        }

        // In singleplayer, the next world runs in the same process
        LifecycleEvent.SERVER_STOPPED.register { VrmModServer.clear() }
    }
}
