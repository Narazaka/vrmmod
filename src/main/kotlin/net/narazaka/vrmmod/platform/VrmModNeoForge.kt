//? if neoforge {
/*package net.narazaka.vrmmod.platform

import net.narazaka.vrmmod.VrmMod
import net.neoforged.fml.ModContainer
import net.neoforged.fml.common.Mod
import net.neoforged.fml.loading.FMLEnvironment

@Mod(VrmMod.MOD_ID)
class VrmModNeoForge(container: ModContainer) {
    init {
        VrmMod.init()
        if (FMLEnvironment.dist.isClient) {
            VrmModNeoForgeClient.init(container)
        }
    }
}
*///?}
