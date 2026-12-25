//? if fabric {
package net.narazaka.vrmmod.platform

import net.narazaka.vrmmod.VrmMod
import net.fabricmc.api.ModInitializer

class VrmModFabric : ModInitializer {
    override fun onInitialize() {
        VrmMod.init()
    }
}
//?}
