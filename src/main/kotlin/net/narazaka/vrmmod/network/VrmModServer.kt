package net.narazaka.vrmmod.network

import net.narazaka.vrmmod.VrmMod
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import java.util.UUID

/** All functions must be called on the server thread. */
object VrmModServer {
    private val registry = SharedModelRegistry()

    fun handleModelAnnounce(player: ServerPlayer, payload: ModelAnnouncePayload) {
        // A queued announcement can be processed after its connection has quit
        if (player.server.playerList.getPlayer(player.uuid)?.connection !== player.connection) return

        val model = payload.model
        when {
            model == null -> VrmMod.logger.info("Player {} shares no VRM model", player.gameProfile.name)
            model.isValid() -> VrmMod.logger.info("Player {} announced VRM model: {}", player.gameProfile.name, model.modelId)
            else -> VrmMod.logger.warn("Player {} announced an invalid VRM model", player.gameProfile.name)
        }
        deliver(player.server, registry.announce(player.uuid, model))
    }

    fun handlePlayerDisconnect(playerUUID: UUID, server: MinecraftServer) {
        deliver(server, registry.quit(playerUUID))
    }

    fun clear() {
        registry.clear()
    }

    private fun deliver(server: MinecraftServer, deliveries: List<SharedModelRegistry.Delivery>) {
        for ((to, subject, model) in deliveries) {
            val player = server.playerList.getPlayer(to) ?: continue
            VrmModNetwork.sendToPlayer(player, PlayerModelPayload(subject, model))
        }
    }
}
