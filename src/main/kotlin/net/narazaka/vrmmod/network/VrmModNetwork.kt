package net.narazaka.vrmmod.network

import net.narazaka.vrmmod.VrmMod
import dev.architectury.networking.NetworkManager
//? if HAS_CUSTOM_PAYLOAD {
import dev.architectury.platform.Platform
import dev.architectury.utils.Env
//?} else {
/*import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf*/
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

    fun sendToPlayer(player: ServerPlayer, payload: PlayerModelPayload) {
        //? if HAS_CUSTOM_PAYLOAD {
        // NeoForge throws when the client did not register the type
        if (NetworkManager.canPlayerReceive(player, PlayerModelPayload.TYPE)) {
            NetworkManager.sendToPlayer(player, payload)
        }
        //?} else {
        /*// canPlayerReceive is unusable here: on Forge, Architectury clients report their C2S IDs instead of S2C
        val buf = FriendlyByteBuf(Unpooled.buffer())
        PlayerModelPayload.encode(buf, payload)
        NetworkManager.sendToPlayer(player, PlayerModelPayload.PACKET_ID, buf)*/
        //?}
    }
}
