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

//? if HAS_CUSTOM_PAYLOAD {
data class ModelAnnouncePayload(val model: SharedModel?) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<ModelAnnouncePayload> = TYPE

    companion object {
        val TYPE = CustomPacketPayload.Type<ModelAnnouncePayload>(
            //? if HAS_RESOURCE_LOCATION_FACTORY {
            ResourceLocation.fromNamespaceAndPath(VrmMod.MOD_ID, "model_announce_v2")
            //?} else {
            /*ResourceLocation(VrmMod.MOD_ID, "model_announce_v2")*/
            //?}
        )
        val CODEC: StreamCodec<RegistryFriendlyByteBuf, ModelAnnouncePayload> =
            object : StreamCodec<RegistryFriendlyByteBuf, ModelAnnouncePayload> {
                override fun decode(buf: RegistryFriendlyByteBuf): ModelAnnouncePayload =
                    ModelAnnouncePayload(SharedModel.read(buf))

                override fun encode(buf: RegistryFriendlyByteBuf, payload: ModelAnnouncePayload) {
                    SharedModel.write(buf, payload.model)
                }
            }
    }
}
//?} else {
/*data class ModelAnnouncePayload(val model: SharedModel?) {
    companion object {
        val PACKET_ID = ResourceLocation(VrmMod.MOD_ID, "model_announce_v2")

        fun decode(buf: FriendlyByteBuf): ModelAnnouncePayload =
            ModelAnnouncePayload(SharedModel.read(buf))

        fun encode(buf: FriendlyByteBuf, payload: ModelAnnouncePayload) {
            SharedModel.write(buf, payload.model)
        }
    }
}*/
//?}
