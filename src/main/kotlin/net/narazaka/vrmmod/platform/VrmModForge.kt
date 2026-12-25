//? if forge {
/*package net.narazaka.vrmmod.platform

import net.narazaka.vrmmod.VrmMod
import net.minecraftforge.fml.common.Mod
import net.minecraftforge.fml.loading.FMLEnvironment

@Mod(VrmMod.MOD_ID)
class VrmModForge {
    init {
        VrmMod.init()
        if (FMLEnvironment.dist.isClient) {
            VrmModForgeClient.init()
        }
    }
}
*///?}
