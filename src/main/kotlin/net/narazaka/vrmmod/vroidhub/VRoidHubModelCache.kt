package net.narazaka.vrmmod.vroidhub

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import net.narazaka.vrmmod.VrmMod
import java.io.File
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

/**
 * Cached VRoid Hub API response (model lists + user info).
 * Saved to `cache/vrmmod/vroidhub/api-cache.json`.
 */
data class ApiResponseCache(
    val fetchedAt: String = "",
    /** The account whose lists these are. Empty if unknown. */
    val accountId: String = "",
    val userName: String = "",
    val hearts: List<CharacterModel> = emptyList(),
    val accountModels: List<CharacterModel> = emptyList(),
) {
    /** Whether both lists were fetched just now, so that the permissions and age limits are the current ones. */
    val isRecent: Boolean get() = !isExpired(1)

    /** False if either account is unknown. */
    fun isOf(accountId: String): Boolean = accountId.isNotEmpty() && accountId == this.accountId

    fun isExpired(ttlMinutes: Int): Boolean {
        if (fetchedAt.isEmpty()) return true
        return try {
            // The age is negative if the clock was turned back.
            Duration.between(Instant.parse(fetchedAt), Instant.now()).seconds !in 0..ttlMinutes * 60L
        } catch (_: Exception) { true }
    }
}

object VRoidHubModelCache {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    private fun cacheDir(gameDir: Path): File = gameDir.resolve("cache/vrmmod/vroidhub").toFile()

    fun getCacheDir(gameDir: Path): File = cacheDir(gameDir).also { it.mkdirs() }

    /** Deletes the models saved by older versions. */
    fun deleteLegacyModelFiles(gameDir: Path) {
        val files = cacheDir(gameDir).listFiles { file -> file.isFile && (file.name.endsWith(".vrm") || file.name == "cache.json") }
        for (file in files.orEmpty()) {
            if (!file.delete()) VrmMod.logger.warn("Failed to delete {}", file)
        }
    }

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

    /** Returns the cached lists if they are of the account of [token] and not older than [ttlMinutes], or else fetches them. */
    fun loadOrFetchApiCache(gameDir: Path, configDir: Path, token: SavedToken, ttlMinutes: Int): Result<ApiResponseCache> {
        val cached = loadApiCache(gameDir)?.takeIf { it.isOf(token.accountId) && !it.isExpired(ttlMinutes) }
        return if (cached != null) Result.success(cached) else fetchApiCache(gameDir, configDir, token)
    }

    /**
     * Fetches the model lists with [token] and saves them, and the account with the token.
     *
     * A list that could not be fetched is taken over from the cache, which is then left as it is,
     * and [ApiResponseCache.fetchedAt] of the result is empty. Fails only if VRoid Hub rejects the token.
     */
    fun fetchApiCache(gameDir: Path, configDir: Path, token: SavedToken): Result<ApiResponseCache> {
        val account = VRoidHubApi.getAccount(token.accessToken).getOrNull()?.user_detail?.user
        val hearts = VRoidHubApi.getHearts(token.accessToken)
        val accountModels = VRoidHubApi.getAccountCharacterModels(token.accessToken)

        val failures = listOfNotNull(hearts.exceptionOrNull(), accountModels.exceptionOrNull())
        failures.find { failureKind(it) == FailureKind.UNAUTHORIZED }?.let { return Result.failure(it) }
        failures.forEach { VrmMod.logger.warn("Failed to fetch a VRoid Hub model list", it) }

        val previous = loadApiCache(gameDir)
        val fetched = ApiResponseCache(
            fetchedAt = if (failures.isEmpty()) Instant.now().toString() else "",
            accountId = account?.id?.ifEmpty { null } ?: token.accountId,
            userName = account?.name ?: previous?.userName ?: "",
            hearts = hearts.getOrElse { previous?.hearts ?: emptyList() },
            accountModels = accountModels.getOrElse { previous?.accountModels ?: emptyList() },
        )
        val isStillLoggedIn = VRoidHubAuth.saveAccountId(configDir, token, fetched.accountId)
        if (isStillLoggedIn && failures.isEmpty()) saveApiCache(gameDir, fetched)
        return Result.success(fetched)
    }

    private fun apiCacheFile(gameDir: Path): File = getCacheDir(gameDir).resolve("api-cache.json")
}
