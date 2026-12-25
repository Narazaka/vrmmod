package net.narazaka.vrmmod.network

import net.narazaka.vrmmod.VrmMod
//? if HAS_CUSTOM_PAYLOAD {
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
//?} else {
/*import net.minecraft.network.FriendlyByteBuf*/
//?}
import net.minecraft.resources.ResourceLocation
import java.util.UUID

//? if HAS_CUSTOM_PAYLOAD {
data class PlayerModelPayload(val playerUUID: UUID, val model: SharedModel?) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<PlayerModelPayload> = TYPE

    companion object {
        val TYPE = CustomPacketPayload.Type<PlayerModelPayload>(
            //? if HAS_RESOURCE_LOCATION_FACTORY {
            ResourceLocation.fromNamespaceAndPath(VrmMod.MOD_ID, "player_model_v2")
            //?} else {
            /*ResourceLocation(VrmMod.MOD_ID, "player_model_v2")*/
            //?}
        )
        val CODEC: StreamCodec<RegistryFriendlyByteBuf, PlayerModelPayload> =
            object : StreamCodec<RegistryFriendlyByteBuf, PlayerModelPayload> {
                override fun decode(buf: RegistryFriendlyByteBuf): PlayerModelPayload =
                    PlayerModelPayload(buf.readUUID(), SharedModel.read(buf))

                override fun encode(buf: RegistryFriendlyByteBuf, payload: PlayerModelPayload) {
                    buf.writeUUID(payload.playerUUID)
                    SharedModel.write(buf, payload.model)
                }
            }
    }
}
//?} else {
/*data class PlayerModelPayload(val playerUUID: UUID, val model: SharedModel?) {
    companion object {
        val PACKET_ID = ResourceLocation(VrmMod.MOD_ID, "player_model_v2")

        fun decode(buf: FriendlyByteBuf): PlayerModelPayload =
            PlayerModelPayload(buf.readUUID(), SharedModel.read(buf))

        fun encode(buf: FriendlyByteBuf, payload: PlayerModelPayload) {
            buf.writeUUID(payload.playerUUID)
            SharedModel.write(buf, payload.model)
        }
    }
}*/
//?}
