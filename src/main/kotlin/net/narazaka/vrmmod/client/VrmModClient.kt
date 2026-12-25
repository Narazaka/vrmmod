package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.VrmMod
import net.narazaka.vrmmod.animation.AnimationConfig
import net.narazaka.vrmmod.network.MultiplayModelHandler
import net.narazaka.vrmmod.network.VrmModClientNetwork
import net.narazaka.vrmmod.render.VrmPlayerManager
import net.narazaka.vrmmod.vroidhub.VRoidHubModelCache
import com.mojang.blaze3d.platform.InputConstants
import dev.architectury.event.events.client.ClientPlayerEvent
import dev.architectury.event.events.client.ClientTickEvent
import dev.architectury.platform.Platform
import dev.architectury.registry.client.keymappings.KeyMappingRegistry
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import java.io.File

/**
 * Client-side initialization for the VRM mod.
 *
 * Registers keybindings and event listeners for VRM model loading/unloading.
 */
object VrmModClient {

    /** Current config, accessible for first-person mode checks. */
    var currentConfig: VrmModConfig = VrmModConfig()

    /** False if the last configuration could not be saved, so that it is lost when the game is closed. */
    var isConfigSaved = true
        private set

    /** Key binding to open VRM config screen (unbound by default). */
    private val VRM_KEY = KeyMapping(
        "key.${VrmMod.MOD_ID}.config",
        InputConstants.Type.KEYSYM,
        InputConstants.UNKNOWN.value,
        "category.${VrmMod.MOD_ID}",
    )


    fun init() {
        VrmMod.logger.info("Initializing VRM Mod client")

        VrmModClientNetwork.register()
        VRoidHubModelCache.deleteLegacyModelFiles(Platform.getGameFolder())

        // The settings screen can be opened before joining a world
        currentConfig = VrmModConfig.load(Platform.getGameFolder().resolve("config").toFile())
        ModelSharing.refreshAccount()

        // Register keybinding
        KeyMappingRegistry.register(VRM_KEY)

        // Open VRM Mod screen when key is pressed
        ClientTickEvent.CLIENT_POST.register {
            while (VRM_KEY.consumeClick()) {
                Minecraft.getInstance().setScreen(VrmModScreen(null))
            }
        }

        // On world join: load VRM model from config if configured
        ClientPlayerEvent.CLIENT_PLAYER_JOIN.register { player ->
            val configDir = Minecraft.getInstance().gameDirectory.resolve("config")
            val config = VrmModConfig.load(configDir)
            currentConfig = config
            ModelSharing.onJoin()
            MultiplayModelHandler.reset()

            when (config.modelSource) {
                ModelSource.LOCAL -> {
                    val (animDir, animationConfig) = loadAnimationSettings(config)
                    val file = config.resolveModelFile()
                    if (file != null && file.exists()) {
                        VrmMod.logger.info("Loading local VRM model: {}", file.absolutePath)
                        VrmPlayerManager.loadLocal(player.uuid, file, animDir, animationConfig, config.useVrmaAnimation)
                    } else if (file != null) {
                        VrmMod.logger.warn("Configured VRM model file not found: {}", file.absolutePath)
                    }
                }
                ModelSource.VROID_HUB -> OwnVRoidHubModel.load(player.uuid)
            }
        }

        // On world leave: unload all VRM models
        ClientPlayerEvent.CLIENT_PLAYER_QUIT.register { _ ->
            VrmMod.logger.info("Unloading all VRM models")
            VrmPlayerManager.clear()
            OwnVRoidHubModel.onQuit()
            ModelSharing.onQuit()
            MultiplayModelHandler.reset()
        }

        // Every second
        var ticks = 0
        ClientTickEvent.CLIENT_POST.register {
            if (++ticks % 20 == 0) {
                val nowMs = System.currentTimeMillis()
                OwnVRoidHubModel.tick(nowMs)
                ModelSharing.tick(nowMs)
                MultiplayModelHandler.tick(nowMs)
            }
        }
    }

    /** Uses [config] from now on and saves it. */
    fun applyConfig(config: VrmModConfig) {
        currentConfig = config
        isConfigSaved = VrmModConfig.save(Platform.getGameFolder().resolve("config").toFile(), config)
        if (!isConfigSaved && Minecraft.getInstance().player != null) showChat("vrmmod.config.save_failed")
    }

    /** Shows the message of [key] in the chat. */
    fun showChat(key: String) {
        Minecraft.getInstance().gui.chat.addMessage(Component.literal("[VRM Mod] ").append(Component.translatable(key)))
    }

    /** Returns the directory of .vrma files, if used, and the animation config. */
    fun loadAnimationSettings(config: VrmModConfig): Pair<File?, AnimationConfig> {
        val configDir = Minecraft.getInstance().gameDirectory.resolve("config")
        val animDir = if (config.useVrmaAnimation) config.animationDir?.let { File(it) } else null

        // Load animation config: prefer animationDir/vrmmod-animations.json, fall back to config dir
        val animDirConfig = animDir?.let { File(it, "vrmmod-animations.json") }
        if (animDir == null || animDirConfig?.exists() != true) return animDir to AnimationConfig.load(configDir)
        VrmMod.logger.info("Loading animation config from animation dir: {}", animDirConfig.absolutePath)
        return animDir to AnimationConfig.load(animDir)
    }
}
