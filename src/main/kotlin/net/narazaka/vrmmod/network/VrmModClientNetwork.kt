package net.narazaka.vrmmod.network

import dev.architectury.networking.NetworkManager

/** Client-only network registration. */
object VrmModClientNetwork {
    fun register() {
        //? if HAS_CUSTOM_PAYLOAD {
        // Register S2C receiver (client handles PlayerModel)
        NetworkManager.registerReceiver(
            NetworkManager.s2c(),
            PlayerModelPayload.TYPE,
            PlayerModelPayload.CODEC,
        ) { payload, context ->
            context.queue {
                MultiplayModelHandler.handlePlayerModel(payload)
            }
        }
        //?} else {
        /*// Register S2C receiver (client handles PlayerModel)
        NetworkManager.registerReceiver(
            NetworkManager.Side.S2C,
            PlayerModelPayload.PACKET_ID,
        ) { buf, context ->
            val payload = PlayerModelPayload.decode(buf)
            context.queue {
                MultiplayModelHandler.handlePlayerModel(payload)
            }
        }*/
        //?}
    }
}
