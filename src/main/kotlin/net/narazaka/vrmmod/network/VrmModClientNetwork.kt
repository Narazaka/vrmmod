package net.narazaka.vrmmod.network

import net.narazaka.vrmmod.VrmMod
import dev.architectury.networking.NetworkManager
//? if !HAS_CUSTOM_PAYLOAD {
/*import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf*/
//?}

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

    fun canServerReceive(): Boolean =
        //? if HAS_CUSTOM_PAYLOAD {
        NetworkManager.canServerReceive(ModelAnnouncePayload.TYPE)
        //?} else {
        /*NetworkManager.canServerReceive(ModelAnnouncePayload.PACKET_ID)*/
        //?}

    /**
     * Must only be called while [canServerReceive] is true.
     *
     * An invalid model is sent as none, because the server disconnects the player for an over-long ID.
     */
    fun send(model: SharedModel?) {
        val payload = ModelAnnouncePayload(model?.takeIf { it.isValid() })
        //? if HAS_CUSTOM_PAYLOAD {
        NetworkManager.sendToServer(payload)
        //?} else {
        /*val buf = FriendlyByteBuf(Unpooled.buffer())
        ModelAnnouncePayload.encode(buf, payload)
        NetworkManager.sendToServer(ModelAnnouncePayload.PACKET_ID, buf)*/
        //?}
        if (payload.model == model) VrmMod.logger.info("Announced own model to the server: {}", model?.modelId ?: "none")
        else VrmMod.logger.warn("Announced no model to the server because the ID, license or scale of the own model is invalid")
    }
}
