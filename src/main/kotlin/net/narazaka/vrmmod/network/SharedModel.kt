package net.narazaka.vrmmod.network

import net.narazaka.vrmmod.animation.NormalMode
import net.minecraft.network.FriendlyByteBuf

/** VRoid Hub model that a player shares with others. */
data class SharedModel(
    val modelId: String,
    val versionId: String,
    val licenseId: String,
    val scale: Float,
    val normalMode: NormalMode,
    val isR18: Boolean,
) {
    fun isValid(): Boolean =
        listOf(modelId, versionId, licenseId).all { ID_PATTERN.matches(it) } && scale in MIN_SCALE..MAX_SCALE

    companion object {
        const val MIN_SCALE = 0.05f
        const val MAX_SCALE = 10f
        private const val MAX_ID_LENGTH = 64
        private val ID_PATTERN = Regex("[A-Za-z0-9_-]{1,$MAX_ID_LENGTH}")

        fun write(buf: FriendlyByteBuf, model: SharedModel?) {
            buf.writeBoolean(model != null)
            if (model == null) return
            buf.writeUtf(model.modelId)
            buf.writeUtf(model.versionId)
            buf.writeUtf(model.licenseId)
            buf.writeFloat(model.scale)
            buf.writeByte(model.normalMode.ordinal)
            buf.writeBoolean(model.isR18)
        }

        /** Throws DecoderException for an over-long ID. Other values must be checked with [isValid]. */
        fun read(buf: FriendlyByteBuf): SharedModel? {
            if (!buf.readBoolean()) return null
            return SharedModel(
                modelId = buf.readUtf(MAX_ID_LENGTH),
                versionId = buf.readUtf(MAX_ID_LENGTH),
                licenseId = buf.readUtf(MAX_ID_LENGTH),
                scale = buf.readFloat(),
                normalMode = NormalMode.entries[buf.readByte().toInt().coerceIn(0, NormalMode.entries.size - 1)],
                isR18 = buf.readBoolean(),
            )
        }
    }
}
