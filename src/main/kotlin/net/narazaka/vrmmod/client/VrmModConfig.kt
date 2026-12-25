package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.VrmMod
import net.narazaka.vrmmod.vroidhub.VRoidHubSelection
import net.narazaka.vrmmod.vroidhub.fromJsonWithoutNulls
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Configuration for the VRM mod.
 *
 * Loaded from `config/vrmmod.json`. If the file does not exist,
 * default values are used.
 */
/**
 * First-person view mode.
 * - "vanilla": MC default hands, no VRM in first person
 * - "vrm_mc_camera": VRM body with head removed, MC default camera position
 * - "vrm_vrm_camera": VRM body with head removed, camera at VRM eye height (future)
 */
enum class FirstPersonMode {
    VANILLA,
    VRM_MC_CAMERA,
    VRM_VRM_CAMERA,
}

/** Which model source to use when both local and VRoid Hub are configured. */
enum class ModelSource {
    LOCAL,
    VROID_HUB,
}

data class VrmModConfig(
    val localModelPath: String? = null,
    /** Directory containing .vrma animation files. Null to use built-in procedural animation. */
    val animationDir: String? = null,
    /** Set to false to use procedural (VanillaPoseProvider) animation instead of vrma files. */
    val useVrmaAnimation: Boolean = true,
    /** First-person view mode. */
    val firstPersonMode: FirstPersonMode = FirstPersonMode.VRM_MC_CAMERA,
    /** Selected VRoid Hub model ID. Null means no VRoid Hub model selected. */
    val vroidHubModelId: String? = null,
    /** Which model source to use. */
    val modelSource: ModelSource = ModelSource.LOCAL,
    /** VRoid Hub API cache TTL in minutes. Model lists are cached and refreshed after this period. */
    val vroidHubCacheTtlMinutes: Int = 10080,
    /** Show the own VRoid Hub model to other players. */
    val shareOwnModel: Boolean = true,
    val showOtherPlayerModels: Boolean = true,
    val showR18Models: Boolean = false,
    /** Max number of other players' models shown at once (0-100). */
    val maxOtherPlayerModels: Int = 10,
    /** Max size of another player's model in MB (1-500). */
    val maxOtherPlayerModelMegabytes: Int = 50,
    /** Recorded when the user selects a model. Not to be trusted if its model ID differs from [vroidHubModelId]. */
    val vroidHubSelection: VRoidHubSelection? = null,
) {
    /** The VRoid Hub model to use. Null while a local model is used. */
    val activeVRoidHubModelId: String? get() = vroidHubModelId.takeIf { modelSource == ModelSource.VROID_HUB }

    /** Resolves localModelPath to a File, supporting both absolute and relative paths.
     *  Relative paths are resolved from the Minecraft game directory. */
    fun resolveModelFile(): File? {
        val path = localModelPath ?: return null
        val file = File(path)
        return if (file.isAbsolute) file
        else net.minecraft.client.Minecraft.getInstance().gameDirectory.resolve(path)
    }

    companion object {
        private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

        /** Configurations that could not be saved, by config directory. The files are outdated until a save succeeds. */
        private val unsaved = mutableMapOf<File, VrmModConfig>()

        /**
         * Loads the mod configuration from `vrmmod.json` in the given config directory.
         *
         * @param configDir the Minecraft config directory
         * @return the last configuration if it could not be saved, or else the one in the file,
         *   or a default instance if the file does not exist
         */
        fun load(configDir: File): VrmModConfig {
            unsaved[configDir.absoluteFile.normalize()]?.let { return it }
            val configFile = File(configDir, "vrmmod.json")
            if (!configFile.exists()) {
                VrmMod.logger.info("No config file found at {}, creating default", configFile.absolutePath)
                val default = VrmModConfig()
                try {
                    configFile.parentFile.mkdirs()
                    configFile.writeText(gson.toJson(default))
                } catch (e: Exception) {
                    VrmMod.logger.warn("Failed to write default config", e)
                }
                return default
            }
            return try {
                val text = configFile.readText()
                gson.fromJsonWithoutNulls(text, VrmModConfig::class.java) ?: VrmModConfig()
            } catch (e: Exception) {
                VrmMod.logger.error("Failed to load config from {}", configFile.absolutePath, e)
                VrmModConfig()
            }
        }

        /**
         * Saves the given configuration to `vrmmod.json` in the given config directory.
         *
         * @param configDir the Minecraft config directory
         * @param config the configuration to save
         * @return whether it was saved. If not, it is lost when the game is closed
         */
        fun save(configDir: File, config: VrmModConfig): Boolean {
            val configFile = File(configDir, "vrmmod.json")
            val key = configDir.absoluteFile.normalize()
            return try {
                configFile.parentFile.mkdirs()
                replaceFile(configFile, gson.toJson(config))
                unsaved -= key
                VrmMod.logger.info("Saved config to {}", configFile.absolutePath)
                true
            } catch (e: Exception) {
                unsaved[key] = config
                VrmMod.logger.error("Failed to save config to {}", configFile.absolutePath, e)
                false
            }
        }

        /** Writes to a temporary file first, so that a failure leaves [file] as it was. */
        private fun replaceFile(file: File, text: String) {
            // If it is a link, the file it points to is replaced.
            val target = file.canonicalFile
            val temp = File(target.path + ".tmp")
            try {
                temp.writeText(text)
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } finally {
                temp.delete()
            }
        }
    }
}
