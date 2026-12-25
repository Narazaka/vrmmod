//? if neoforge {
/*package net.narazaka.vrmmod.platform

import net.narazaka.vrmmod.client.VrmModScreen
import net.narazaka.vrmmod.client.VrmModClient
import net.narazaka.vrmmod.render.VrmFirstPersonRenderer
import net.neoforged.fml.ModContainer
import net.neoforged.neoforge.client.event.RenderLevelStageEvent
import net.neoforged.neoforge.client.gui.IConfigScreenFactory
import net.neoforged.neoforge.common.NeoForge

object VrmModNeoForgeClient {
    fun init(container: ModContainer) {
        VrmModClient.init()
        container.registerExtensionPoint(
            IConfigScreenFactory::class.java,
            IConfigScreenFactory { _, parent -> VrmModScreen(parent) },
        )

        NeoForge.EVENT_BUS.addListener<RenderLevelStageEvent> { event ->
            if (event.stage == RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
                val mc = net.minecraft.client.Minecraft.getInstance()
                val bufferSource = mc.renderBuffers().bufferSource()
                VrmFirstPersonRenderer.renderFirstPerson(
                    event.poseStack,
                    bufferSource,
                    event.partialTick.getGameTimeDeltaPartialTick(false),
                )
                bufferSource.endBatch()
            }
        }
    }
}
*///?}
