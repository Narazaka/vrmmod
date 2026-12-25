package net.narazaka.vrmmod.network

import net.narazaka.vrmmod.VrmMod
import dev.architectury.networking.NetworkManager
//? if HAS_CUSTOM_PAYLOAD {
import dev.architectury.platform.Platform
import dev.architectury.utils.Env
//?}
import net.minecraft.server.level.ServerPlayer

/** Network registration for both clients and dedicated servers. Must not reference client-only classes. */
object VrmModNetwork {
    fun register() {
        VrmMod.logger.info("Registering VRM mod network packets")

        //? if HAS_CUSTOM_PAYLOAD {
        // Register C2S receiver (server handles ModelAnnounce)
        NetworkManager.registerReceiver(
            NetworkManager.c2s(),
            ModelAnnouncePayload.TYPE,
            ModelAnnouncePayload.CODEC,
        ) { payload, context ->
            context.queue {
                val player = context.player
                if (player is ServerPlayer) {
                    VrmModServer.handleModelAnnounce(player, payload)
                }
            }
        }

        // On clients, registering the S2C receiver also registers the type, and registering it twice throws
        if (Platform.getEnvironment() == Env.SERVER) {
            NetworkManager.registerS2CPayloadType(PlayerModelPayload.TYPE, PlayerModelPayload.CODEC)
        }
        //?} else {
        /*// Register C2S receiver (server handles ModelAnnounce)
        NetworkManager.registerReceiver(
            NetworkManager.Side.C2S,
            ModelAnnouncePayload.PACKET_ID,
        ) { buf, context ->
            val payload = ModelAnnouncePayload.decode(buf)
            context.queue {
                val player = context.player
                if (player is ServerPlayer) {
                    VrmModServer.handleModelAnnounce(player, payload)
                }
            }
        }*/
        //?}
    }
}
