package net.narazaka.vrmmod.vroidhub

import com.google.gson.Gson
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

class VRoidHubModelCacheTest {
    @TempDir
    lateinit var gameDir: Path

    private val configDir get() = gameDir.resolve("config")
    private val hub = FakeVRoidHub()
    private val config = VRoidHubConfig("test_id", "test_secret")

    /** Access token of each request to the API of model lists. */
    private val listRequests = CopyOnWriteArrayList<String>()

    private val previous = ApiResponseCache(
        fetchedAt = "2020-01-01T00:00:00Z",
        userName = "previous",
        hearts = listOf(CharacterModel(id = "old-heart")),
        accountModels = listOf(CharacterModel(id = "old-own")),
    )

    @BeforeEach
    fun setUp() {
        login("a")
        hub.handle("/api/account") { it.respond(200, """{"data": {"user_detail": {"user": {"id": "1", "name": "new"}}}}""".toByteArray()) }
        onHearts()
        onAccountModels()
    }

    @AfterEach
    fun tearDown() = hub.close()

    private fun login(accessToken: String) = VRoidHubAuth.saveToken(configDir, TokenResponse(accessToken, "Bearer", 3600, "r-$accessToken"))

    private fun onHearts(status: (String) -> Int = { 200 }) = onList("/api/hearts", "new-heart", status)
    private fun onAccountModels(status: (String) -> Int = { 200 }) = onList("/api/account/character_models", "new-own", status)

    /** [status] is determined from the access token. */
    private fun onList(path: String, modelId: String, status: (String) -> Int) = hub.handle(path) {
        val accessToken = it.requestHeaders.getFirst("Authorization").removePrefix("Bearer ")
        listRequests += accessToken
        it.respond(status(accessToken), """{"data": [{"id": "$modelId"}]}""".toByteArray())
    }

    private fun fetch(): Result<ApiResponseCache> =
        VRoidHubAuth.withToken(configDir, config) { VRoidHubModelCache.fetchApiCache(gameDir, configDir, it) }

    private fun ApiResponseCache.ids() = hearts.map { it.id } to accountModels.map { it.id }

    @Test fun `only saved models are deleted`(@TempDir gameDir: Path) {
        val dir = gameDir.resolve("cache/vrmmod/vroidhub").toFile().apply { mkdirs() }
        for (name in listOf("1_2.vrm", "3_4.vrm", "cache.json", "api-cache.json", "note.txt")) dir.resolve(name).writeText("{}")
        VRoidHubModelCache.deleteLegacyModelFiles(gameDir)
        assertEquals(setOf("api-cache.json", "note.txt"), dir.list()!!.toSet())
        VRoidHubModelCache.deleteLegacyModelFiles(gameDir)
    }

    @Test
    fun `folders are neither deleted nor created along with saved models`(@TempDir gameDir: Path) {
        VRoidHubModelCache.deleteLegacyModelFiles(gameDir)
        assertEquals(emptyList<String>(), gameDir.toFile().list()!!.toList())

        val dir = gameDir.resolve("cache/vrmmod/vroidhub").toFile()
        for (name in listOf("folder.vrm", "cache.json", "folder")) assertTrue(dir.resolve(name).mkdirs())
        dir.resolve("folder/1_2.vrm").writeText("{}")
        VRoidHubModelCache.deleteLegacyModelFiles(gameDir)
        assertEquals(setOf("folder.vrm", "cache.json", "folder"), dir.list()!!.toSet())
        assertTrue(dir.resolve("folder/1_2.vrm").exists())
    }

    @Test
    fun `deleted lists are gone`() {
        assertTrue(VRoidHubModelCache.deleteApiCache(gameDir))
        VRoidHubModelCache.saveApiCache(gameDir, previous)
        assertEquals(previous, VRoidHubModelCache.loadApiCache(gameDir))
        assertTrue(VRoidHubModelCache.deleteApiCache(gameDir))
        assertNull(VRoidHubModelCache.loadApiCache(gameDir))
    }

    @Test
    fun `failure to delete the lists is reported`() {
        val file = VRoidHubModelCache.getCacheDir(gameDir).resolve("api-cache.json")
        assertTrue(file.resolve("child").mkdirs())
        assertFalse(VRoidHubModelCache.deleteApiCache(gameDir))
    }

    @Test
    fun `null in the saved lists is the same as a missing value`() {
        VRoidHubModelCache.getCacheDir(gameDir).resolve("api-cache.json")
            .writeText("""{"userName": null, "hearts": null, "accountModels": [{"id": null, "license": {"characterization_allowed_user": null}}]}""")
        assertEquals(ApiResponseCache(accountModels = listOf(CharacterModel(license = CharacterModelLicense()))), VRoidHubModelCache.loadApiCache(gameDir))
    }

    @Test
    fun `fetched lists replace the cache`() {
        VRoidHubModelCache.saveApiCache(gameDir, previous)
        val before = Instant.now()
        val fetched = fetch().getOrThrow()
        assertEquals("new", fetched.userName)
        assertEquals(listOf("new-heart") to listOf("new-own"), fetched.ids())
        assertFalse(Instant.parse(fetched.fetchedAt).isBefore(before))
        assertEquals(fetched, VRoidHubModelCache.loadApiCache(gameDir))
    }

    @Test
    fun `failed list is taken over from the cache, which is kept`() {
        VRoidHubModelCache.saveApiCache(gameDir, previous)
        onHearts { 503 }
        assertEquals(listOf("old-heart") to listOf("new-own"), fetch().getOrThrow().ids())
        assertEquals(previous, VRoidHubModelCache.loadApiCache(gameDir))
        onHearts(); onAccountModels { 403 }
        assertEquals(listOf("new-heart") to listOf("old-own"), fetch().getOrThrow().ids())
        assertEquals(previous, VRoidHubModelCache.loadApiCache(gameDir))
    }

    @Test
    fun `lists are not regarded as fetched just now unless both were fetched`() {
        fetch().getOrThrow()
        assertTrue(VRoidHubModelCache.loadApiCache(gameDir)!!.isRecent)
        for (status in listOf({ onHearts { 503 } }, { onAccountModels { 503 } }, { onHearts { 503 }; onAccountModels { 503 } })) {
            onHearts(); onAccountModels(); status()
            assertFalse(fetch().getOrThrow().isRecent)
        }
        onHearts(); onAccountModels()
        assertTrue(fetch().getOrThrow().isRecent)
    }

    @Test
    fun `lists expire after the given time`() {
        fun fetched(secondsAgo: Long) = previous.copy(fetchedAt = Instant.now().minusSeconds(secondsAgo).toString())
        assertFalse(fetched(secondsAgo = 50).isExpired(1))
        assertTrue(fetched(secondsAgo = 70).isExpired(1))
        assertTrue(fetched(secondsAgo = -60).isExpired(1), "The clock was turned back")
        for (fetchedAt in listOf("", "broken")) assertTrue(previous.copy(fetchedAt = fetchedAt).isExpired(1), fetchedAt)
    }

    @Test
    fun `permission and age limit changed after caching are noticed when selecting`() {
        val allowed = CharacterModel(id = "1", is_other_users_available = true, license = CharacterModelLicense(characterization_allowed_user = "everyone"))
        VRoidHubModelCache.saveApiCache(gameDir, previous.copy(accountModels = listOf(allowed)))
        val changed = allowed.copy(is_other_users_available = false, age_limit = AgeLimit(is_adult = true))
        hub.handle("/api/account/character_models") { it.respond(200, """{"data": [${Gson().toJson(changed)}]}""".toByteArray()) }
        assertEquals(SelectionJudgment(VRoidHubSelection("1", isR18 = true, shareable = null), needsAnswer = true), judgeSelection("1", fetch().getOrThrow(), "1"))

        VRoidHubModelCache.saveApiCache(gameDir, previous.copy(fetchedAt = Instant.now().toString(), accountModels = listOf(allowed)))
        onAccountModels { 503 }
        val takenOver = fetch().getOrThrow()
        assertEquals(listOf(allowed), takenOver.accountModels)
        assertEquals(SelectionJudgment(VRoidHubSelection("1", isR18 = true, shareable = null), needsAnswer = false), judgeSelection("1", takenOver, "1"))
    }

    @Test
    fun `failure of the account alone does not matter`() {
        VRoidHubModelCache.saveApiCache(gameDir, previous)
        hub.handle("/api/account") { it.respond(503) }
        val fetched = fetch().getOrThrow()
        assertEquals("previous", fetched.userName)
        assertEquals(listOf("new-heart") to listOf("new-own"), fetched.ids())
        assertEquals("", fetched.accountId)
        assertEquals(fetched, VRoidHubModelCache.loadApiCache(gameDir))
    }

    @Test
    fun `account is saved with the token and the lists`() {
        assertEquals("1", fetch().getOrThrow().accountId)
        assertEquals("1", VRoidHubAuth.loadToken(configDir)!!.accountId)
        hub.handle("/api/account") { it.respond(503) }
        assertEquals("1", fetch().getOrThrow().accountId, "Known from the last time")
        assertEquals("1", VRoidHubAuth.loadToken(configDir)!!.accountId)
        assertEquals("1", VRoidHubModelCache.loadApiCache(gameDir)!!.accountId)
    }

    @Test
    fun `account is known even if a list failed`() {
        onHearts { 503 }
        assertEquals("1", fetch().getOrThrow().accountId)
        assertEquals("1", VRoidHubAuth.loadToken(configDir)!!.accountId)
        assertNull(VRoidHubModelCache.loadApiCache(gameDir))
    }

    @Test
    fun `account without an ID is unknown`() {
        for (body in listOf("""{"data": {}}""", """{"data": {"user_detail": {"user": {"id": null, "name": "new"}}}}""", """{"data": {"user_detail": {"user": {"name": "new"}}}}""")) {
            hub.handle("/api/account") { it.respond(200, body.toByteArray()) }
            assertEquals("", fetch().getOrThrow().accountId, body)
            assertEquals("", VRoidHubAuth.loadToken(configDir)!!.accountId, body)
        }
    }

    private fun loadOrFetch(ttlMinutes: Int = 60): Result<ApiResponseCache> =
        VRoidHubAuth.withToken(configDir, config) { VRoidHubModelCache.loadOrFetchApiCache(gameDir, configDir, it, ttlMinutes) }

    @Test
    fun `cached lists are used only while they are recent and of the same account`() {
        fetch().getOrThrow()
        val cached = VRoidHubModelCache.loadApiCache(gameDir)!!.copy(hearts = previous.hearts)
        fun isCacheUsed(cache: ApiResponseCache): Boolean {
            VRoidHubModelCache.saveApiCache(gameDir, cache)
            listRequests.clear()
            val lists = loadOrFetch().getOrThrow()
            assertEquals(listRequests.isEmpty(), lists == cache)
            return lists == cache
        }
        assertTrue(isCacheUsed(cached))
        assertFalse(isCacheUsed(cached.copy(fetchedAt = previous.fetchedAt)), "Expired")
        assertFalse(isCacheUsed(cached.copy(accountId = "2")), "Another account")
        assertFalse(isCacheUsed(cached.copy(accountId = "")), "Saved by an older version")

        login("a")
        assertFalse(isCacheUsed(cached.copy(accountId = "")), "Account is not known yet")
        assertEquals("1", VRoidHubAuth.loadToken(configDir)!!.accountId)
        VRoidHubModelCache.deleteApiCache(gameDir)
        assertEquals("1", loadOrFetch().getOrThrow().accountId)
    }

    @Test
    fun `failed list is empty after the cache was deleted`() {
        VRoidHubModelCache.saveApiCache(gameDir, previous)
        VRoidHubModelCache.deleteApiCache(gameDir)
        onHearts { 503 }; onAccountModels { 503 }
        assertEquals(emptyList<String>() to emptyList<String>(), fetch().getOrThrow().ids())
        assertNull(VRoidHubModelCache.loadApiCache(gameDir))
    }

    @Test
    fun `token rejected with 401 is refreshed`() {
        hub.handle("/oauth/token") { it.respond(200, Gson().toJson(TokenResponse("b", "Bearer", 3600, "r-b")).toByteArray()) }
        for (rejectingHearts in listOf(true, false)) {
            login("a"); listRequests.clear()
            onHearts { if (rejectingHearts && it == "a") 401 else 200 }
            onAccountModels { if (!rejectingHearts && it == "a") 401 else 200 }
            val fetched = fetch().getOrThrow()
            assertEquals(listOf("new-heart") to listOf("new-own"), fetched.ids())
            assertEquals(listOf("a", "a", "b", "b"), listRequests)
            assertEquals(fetched, VRoidHubModelCache.loadApiCache(gameDir))
        }
    }

    @Test
    fun `401 is not covered by the cache`() {
        VRoidHubModelCache.saveApiCache(gameDir, previous)
        onHearts { 401 }; onAccountModels { 401 }
        hub.handle("/oauth/token") { it.respond(400) }
        assertInstanceOf(NotLoggedInException::class.java, fetch().failure())
        hub.handle("/oauth/token") { it.respond(200, Gson().toJson(TokenResponse("b", "Bearer", 3600, "r-b")).toByteArray()) }
        assertEquals(FailureKind.UNAUTHORIZED, failureKind(fetch().failure()))
        assertEquals(previous, VRoidHubModelCache.loadApiCache(gameDir))
    }

    @Test
    fun `lists of an account logged out in the meantime are not saved`() {
        for (whileFetching in listOf({ VRoidHubAuth.deleteToken(configDir) }, { login("other") })) {
            login("a")
            onAccountModels { whileFetching(); 200 }
            fetch().getOrThrow()
            assertNull(VRoidHubModelCache.loadApiCache(gameDir))
            assertEquals("", VRoidHubAuth.loadToken(configDir)?.accountId ?: "")
        }
    }
}
