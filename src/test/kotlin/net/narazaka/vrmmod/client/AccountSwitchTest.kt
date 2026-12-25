package net.narazaka.vrmmod.client

import com.google.gson.Gson
import com.sun.net.httpserver.HttpExchange
import net.narazaka.vrmmod.animation.NormalMode
import net.narazaka.vrmmod.client.ShareBlocker.*
import net.narazaka.vrmmod.vroidhub.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/** Follows the user through logins with two accounts, in the way of [VrmModScreen] and [ModelSharing]. */
class AccountSwitchTest {
    @TempDir
    lateinit var gameDir: Path
    private val configDir get() = gameDir.resolve("config")
    private val appConfig get() = VRoidHubConfig.load(configDir)
    private val hub = FakeVRoidHub()

    private var config = VrmModConfig()
    private var account = ShareAccount()
    private val state = ModelShareState()
    private val restorer = ModelRestorer()

    private fun model(id: String, available: Boolean = true) =
        CharacterModel(id, is_other_users_available = available, license = CharacterModelLicense("everyone"))

    /** Own models by account. "x" and "y" need an answer, while "public" does not. */
    private val ownModels = mapOf("A" to listOf(model("x", false), model("public")), "B" to listOf(model("y", false)))

    /** The access token of each issued license. A token is the account followed by the number of the login. */
    private val issuedWith = CopyOnWriteArrayList<String>()
    private var logins = 0
    private var nowMs = 0L

    @BeforeEach
    fun setUp() {
        configDir.createDirectories().resolve("vrmmod-vroidhub-secrets.json").writeText("""{"clientId":"test_id","clientSecret":"test_secret"}""")
        hub.handle("/api/account") { it.respondData(AccountInfo(UserDetail(UserInfo("id-${it.account()}", "same name")))) }
        hub.handle("/api/hearts") { it.respondData(emptyList<CharacterModel>()) }
        hub.handle("/api/account/character_models") { it.respondData(ownModels.getValue(it.account())) }
        hub.handle("/api/download_licenses/multiplay") {
            issuedWith += it.token()
            it.respondData(DownloadLicense("${it.token()}-${issuedWith.size}", character_model_version_id = "1"))
        }
    }

    @AfterEach
    fun tearDown() = hub.close()

    private fun HttpExchange.token() = requestHeaders.getFirst("Authorization").removePrefix("Bearer ")
    private fun HttpExchange.account() = token().take(1)
    private fun HttpExchange.respondData(data: Any) = respond(200, Gson().toJson(mapOf("data" to data)).toByteArray())

    private fun refreshAccount() {
        account = ShareAccount.load(gameDir, config)
        if (account.accountId.isNotEmpty()) state.onAccountKnown(account.accountId)
    }

    private fun startLogin(name: String) {
        VRoidHubModelCache.deleteApiCache(gameDir)
        VRoidHubAuth.saveToken(configDir, TokenResponse("$name${++logins}", "Bearer", 3600, "r", "multiplay default"))
        restorer.onLoggedIn()
        state.resume()
        refreshAccount()
    }

    private fun openModelList() {
        VRoidHubAuth.withToken(configDir, appConfig) { VRoidHubModelCache.loadOrFetchApiCache(gameDir, configDir, it, ttlMinutes = 60) }.getOrThrow()
        refreshAccount()
        restorer.restore(config, account.accountId)?.let { config = it }
        refreshAccount()
    }

    private fun login(name: String) {
        startLogin(name)
        openModelList()
    }

    private fun logout() {
        VRoidHubAuth.deleteToken(configDir)
        VRoidHubModelCache.deleteApiCache(gameDir)
        refreshAccount()
    }

    private fun currentAccountId() = VRoidHubAuth.loadToken(configDir)?.accountId ?: ""

    /** Selects a model and gives [answer] if asked. Returns whether it was asked. */
    private fun select(modelId: String, answer: Boolean? = null, whileAsked: () -> Unit = {}): Boolean {
        val lists = VRoidHubAuth.withToken(configDir, appConfig) { VRoidHubModelCache.fetchApiCache(gameDir, configDir, it) }.getOrThrow()
        val accountId = currentAccountId()
        val (selection, needsAnswer) = judgeSelection(modelId, lists, accountId)
        whileAsked()
        config = config.withSelection(if (needsAnswer) selection.copy(shareable = answer) else selection, accountId, currentAccountId())
        state.onReselected()
        restorer.onReselected()
        refreshAccount()
        return needsAnswer
    }

    /** Stays on a server for some seconds, and returns the license that others see at the end. */
    private fun sharedLicense(): String? {
        state.onDisconnected()
        var license: String? = null
        repeat(5) {
            nowMs += 1000
            val isShareable = account.blocker(config, state.stop) == null && account.selection(config) != null
            val desired = if (isShareable) Desired.Share(config.activeVRoidHubModelId!!, 1f, NormalMode.AUTO, isR18 = false) else Desired.None
            for (action in state.tick(nowMs, connected = true, desired, requestsPaused = false)) when (action) {
                is ShareAction.Announce -> license = action.model?.licenseId
                is ShareAction.Issue -> account.issueLicense(configDir, action.modelId)
                    .onSuccess { state.onIssued(action.ticket, it, nowMs) }.onFailure { state.onIssueFailed(action.ticket, failureKind(it), nowMs) }
            }
        }
        return license
    }

    private fun assertNotShared(reason: ShareBlocker) {
        val issued = issuedWith.size
        assertNull(sharedLicense())
        assertEquals(issued, issuedWith.size)
        assertEquals(reason, account.blocker(config, state.stop))
    }

    /** A shares "x" and logs out. */
    private fun shareWithA() {
        login("A")
        assertTrue(select("x", answer = true))
        assertEquals("A1-1", sharedLicense())
        logout()
    }

    @Test
    fun `answer and license of one account are not used for another`() {
        shareWithA()
        login("B")
        assertEquals("x", config.vroidHubModelId, "B has no record")
        assertNotShared(NEED_RESELECT)
    }

    @Test
    fun `model and answer of the account return with it`() {
        shareWithA()
        login("B")
        assertTrue(select("y", answer = false))
        logout()

        login("A")
        assertEquals("x", config.vroidHubModelId)
        assertEquals("A3-2", sharedLicense(), "Shared without asking, with a new license")
        logout()

        login("B")
        assertEquals("y", config.vroidHubModelId)
        assertNotShared(PRIVATE_MODEL)
        select("y", answer = true)
        logout(); login("A"); logout(); login("B")
        assertEquals("y", config.vroidHubModelId)
        assertEquals("B6-3", sharedLicense())
    }

    @Test
    fun `selected model without a record is judged from the lists of the account`() {
        login("A")
        assertFalse(select("public"))
        logout()
        login("B")
        assertEquals("public", config.vroidHubModelId)
        assertNotShared(NEED_RESELECT)
        logout()

        hub.handle("/api/hearts") { it.respondData(listOf(model("public"))) }
        login("B")
        assertEquals("B3-1", sharedLicense())
    }

    @Test
    fun `logging in again with the same account keeps the answer and the license`() {
        shareWithA()
        login("A")
        assertEquals("x", config.vroidHubModelId)
        assertEquals("A1-1", sharedLicense())
        assertEquals(listOf("A1"), issuedWith)
    }

    @Test
    fun `nothing is shared while logged out or until the account is known`() {
        shareWithA()
        assertNotShared(NEED_RELOGIN)
        startLogin("A")
        assertNotShared(NEED_RESELECT)
        openModelList()
        assertEquals("A1-1", sharedLicense())
    }

    @Test
    fun `account that could not be identified after the login is restored later`() {
        shareWithA()
        login("B"); select("y", answer = true); logout()
        hub.handle("/api/account") { it.respond(503) }
        login("A")
        assertEquals("y", config.vroidHubModelId)
        assertNotShared(NEED_RESELECT)
        hub.handle("/api/account") { it.respondData(AccountInfo(UserDetail(UserInfo("id-A")))) }
        openModelList()
        assertEquals("x", config.vroidHubModelId)
        assertEquals("A3-2", sharedLicense())
    }

    @Test
    fun `update from an older version`() {
        for ((modelId, license) in listOf("public" to "A1-1", "x" to null, "gone" to null)) {
            config = VrmModConfig(modelSource = ModelSource.VROID_HUB, vroidHubModelId = modelId)
            VRoidHubAuth.saveToken(configDir, TokenResponse("A0", "Bearer", 3600, "r"))
            VRoidHubModelCache.saveApiCache(gameDir, ApiResponseCache(accountModels = listOf(model(modelId))))
            refreshAccount()
            assertNotShared(NEED_RELOGIN)
            logout()
            login("A")
            assertEquals(modelId, config.vroidHubModelId)
            if (license == null) assertNotShared(NEED_RESELECT) else assertEquals(license, sharedLicense())
        }
    }

    @Test
    fun `model ID changed by hand is neither shared by the record nor changed back`() {
        login("A")
        select("x", answer = true)
        config = config.copy(vroidHubModelId = "z")
        repeat(2) {
            refreshAccount()
            openModelList()
            assertEquals("z", config.vroidHubModelId)
            assertNotShared(NEED_RESELECT)
        }
    }

    @Test
    fun `answer given after the account changed is not used`() {
        login("A")
        select("x", answer = false)
        select("x", answer = true, whileAsked = { login("B") })
        assertNotShared(NEED_RESELECT)
        logout(); login("A")
        assertEquals("x", config.vroidHubModelId)
        assertNotShared(NEED_RESELECT)
    }

    @Test
    fun `refusal given after logging out also overrides the earlier answer`() {
        login("A")
        select("x", answer = true)
        select("x", answer = false, whileAsked = ::logout)
        assertNotShared(NEED_RELOGIN)
        login("A")
        assertNotShared(NEED_RESELECT)
    }

    @Test
    fun `model selected while the account is unknown is not shared and nothing is asked`() {
        hub.handle("/api/account") { it.respond(503) }
        login("A")
        for (modelId in listOf("x", "public")) {
            assertFalse(select(modelId))
            assertEquals(modelId, config.activeVRoidHubModelId)
            assertNotShared(NEED_RESELECT)
        }
    }

    @Test
    fun `license requested before the account changed is not used`() {
        login("A")
        select("x", answer = true)
        state.onDisconnected()
        val desired = Desired.Share("x", 1f, NormalMode.AUTO, isR18 = false)
        val issue = state.tick(nowMs, connected = true, desired, requestsPaused = false).filterIsInstance<ShareAction.Issue>().single()
        val issuing = account
        logout(); login("B")
        assertTrue(issuing.issueLicense(configDir, issue.modelId).isFailure)
        assertEquals(emptyList<String>(), issuedWith)
        state.onIssued(issue.ticket, DownloadLicense("late", character_model_version_id = "1"), nowMs)
        assertEquals(emptyList<ShareAction.Announce>(), state.tick(nowMs, connected = true, desired, requestsPaused = true))
    }
}
