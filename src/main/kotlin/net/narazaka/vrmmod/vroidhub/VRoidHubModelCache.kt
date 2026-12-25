package net.narazaka.vrmmod.vroidhub

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import net.narazaka.vrmmod.VrmMod
import java.io.File
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

data class CacheEntry(
    val versionId: String = "",
    val filePath: String = "",
    val downloadedAt: String = "",
)

data class CacheMetadata(
    val models: MutableMap<String, CacheEntry> = mutableMapOf(),
)

/**
 * Cached VRoid Hub API response (model lists + user info).
 * Saved to `cache/vrmmod/vroidhub/api-cache.json`.
 */
data class ApiResponseCache(
    val fetchedAt: String = "",
    val userName: String = "",
    val hearts: List<CharacterModel> = emptyList(),
    val accountModels: List<CharacterModel> = emptyList(),
) {
    /** Whether both lists were fetched just now, so that the permissions and age limits are the current ones. */
    val isRecent: Boolean get() = !isExpired(1)

    fun isExpired(ttlMinutes: Int): Boolean {
        if (fetchedAt.isEmpty()) return true
        return try {
            // The age is negative if the clock was turned back.
            Duration.between(Instant.parse(fetchedAt), Instant.now()).seconds !in 0..ttlMinutes * 60L
        } catch (_: Exception) { true }
    }

    fun findVersionId(modelId: String): String {
        return (hearts + accountModels)
            .firstOrNull { it.id == modelId }
            ?.latest_character_model_version?.id ?: ""
    }
}

object VRoidHubModelCache {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    fun getCacheDir(gameDir: Path): File {
        val dir = gameDir.resolve("cache/vrmmod/vroidhub").toFile()
        dir.mkdirs()
        return dir
    }

    fun getCachedModel(gameDir: Path, modelId: String, versionId: String): File? {
        val metadata = loadMetadata(gameDir)
        val entry = metadata.models[modelId] ?: return null
        if (versionId.isNotEmpty() && entry.versionId != versionId) return null
        val file = File(entry.filePath)
        return if (file.exists()) file else null
    }

    /**
     * Returns the cached model file regardless of version.
     * Used when loading at world join without making API calls.
     */
    fun getCachedModelAnyVersion(gameDir: Path, modelId: String): File? {
        return getCachedModel(gameDir, modelId, "")
    }

    fun cacheModel(gameDir: Path, modelId: String, versionId: String, data: ByteArray): File {
        val cacheDir = getCacheDir(gameDir)
        val file = File(cacheDir, "${modelId}_${versionId}.vrm")
        file.writeBytes(data)

        val metadata = loadMetadata(gameDir)
        // Remove old version if exists
        metadata.models[modelId]?.let { old ->
            if (old.filePath != file.absolutePath) File(old.filePath).delete()
        }
        metadata.models[modelId] = CacheEntry(
            versionId = versionId,
            filePath = file.absolutePath,
            downloadedAt = java.time.Instant.now().toString(),
        )
        saveMetadata(gameDir, metadata)
        return file
    }

    // ========================================================================
    // API response cache
    // ========================================================================

    fun loadApiCache(gameDir: Path): ApiResponseCache? {
        val file = apiCacheFile(gameDir)
        if (!file.exists()) return null
        return try {
            gson.fromJsonWithoutNulls(file.readText(), ApiResponseCache::class.java)
        } catch (_: Exception) { null }
    }

    fun saveApiCache(gameDir: Path, cache: ApiResponseCache) {
        try {
            apiCacheFile(gameDir).writeText(gson.toJson(cache))
        } catch (e: Exception) {
            VrmMod.logger.warn("Failed to save VRoid Hub model lists", e)
        }
    }

    /**
     * Must be called when the user logs in or out, as the lists tell which models are the user's own.
     * Returns false if the lists are still there.
     */
    fun deleteApiCache(gameDir: Path): Boolean = apiCacheFile(gameDir).let { it.delete() || !it.exists() }

    /**
     * Fetches the model lists with [token] and saves them.
     *
     * A list that could not be fetched is taken over from the cache, which is then left as it is,
     * and [ApiResponseCache.fetchedAt] of the result is empty. Fails only if VRoid Hub rejects the token.
     */
    fun fetchApiCache(gameDir: Path, configDir: Path, token: SavedToken): Result<ApiResponseCache> {
        val account = VRoidHubApi.getAccount(token.accessToken)
        val hearts = VRoidHubApi.getHearts(token.accessToken)
        val accountModels = VRoidHubApi.getAccountCharacterModels(token.accessToken)

        val failures = listOfNotNull(hearts.exceptionOrNull(), accountModels.exceptionOrNull())
        failures.find { failureKind(it) == FailureKind.UNAUTHORIZED }?.let { return Result.failure(it) }
        failures.forEach { VrmMod.logger.warn("Failed to fetch a VRoid Hub model list", it) }

        val previous = loadApiCache(gameDir)
        val fetched = ApiResponseCache(
            fetchedAt = if (failures.isEmpty()) Instant.now().toString() else "",
            userName = account.getOrNull()?.user_detail?.user?.name ?: previous?.userName ?: "",
            hearts = hearts.getOrElse { previous?.hearts ?: emptyList() },
            accountModels = accountModels.getOrElse { previous?.accountModels ?: emptyList() },
        )
        // The user may have logged out or logged in to another account in the meantime.
        if (failures.isEmpty() && VRoidHubAuth.loadToken(configDir) == token) saveApiCache(gameDir, fetched)
        return Result.success(fetched)
    }

    private fun apiCacheFile(gameDir: Path): File = getCacheDir(gameDir).resolve("api-cache.json")

    // ========================================================================
    // Model file metadata
    // ========================================================================

    private fun loadMetadata(gameDir: Path): CacheMetadata {
        val file = getCacheDir(gameDir).resolve("cache.json")
        if (!file.exists()) return CacheMetadata()
        return try {
            gson.fromJson(file.readText(), CacheMetadata::class.java) ?: CacheMetadata()
        } catch (e: Exception) {
            CacheMetadata()
        }
    }

    private fun saveMetadata(gameDir: Path, metadata: CacheMetadata) {
        val file = getCacheDir(gameDir).resolve("cache.json")
        file.writeText(gson.toJson(metadata))
    }
}
