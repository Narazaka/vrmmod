package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.client.ShareBlocker.*
import net.narazaka.vrmmod.vroidhub.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class ShareAccountTest {
    @TempDir
    lateinit var gameDir: Path
    private val configDir get() = gameDir.resolve("config").createDirectories()

    private val scope = "multiplay default"
    private val shareable = VRoidHubSelection("1", isR18 = false, shareable = true)
    private val config = VrmModConfig(modelSource = ModelSource.VROID_HUB, vroidHubModelId = "1").withRecord(shareable)
    private val withoutRecord = config.copy(vroidHubSelections = emptyMap())
    private val publicModel = CharacterModel("1", is_other_users_available = true, license = CharacterModelLicense("everyone"))

    private fun VrmModConfig.withRecord(record: VRoidHubSelection, accountId: String = "a") = copy(vroidHubSelections = mapOf(accountId to record))
    private fun load(config: VrmModConfig = this.config): ShareAccount = ShareAccount.load(gameDir, config)
    private fun writeFiles(appScope: String = scope, tokenScope: String = scope, accountId: String = "a") {
        configDir.resolve("vrmmod-vroidhub-secrets.json").writeText("""{"clientId":"test_id","clientSecret":"test_secret","scope":"$appScope"}""")
        login("test_token", accountId, tokenScope)
    }
    private fun login(accessToken: String, accountId: String, tokenScope: String = scope) {
        VRoidHubAuth.saveToken(configDir, TokenResponse(accessToken, expires_in = 3600, scope = tokenScope))
        VRoidHubAuth.saveAccountId(configDir, VRoidHubAuth.loadToken(configDir)!!, accountId)
    }
    private fun saveLists(accountId: String = "a", own: List<CharacterModel> = emptyList(), hearts: List<CharacterModel> = emptyList()) =
        VRoidHubModelCache.saveApiCache(gameDir, ApiResponseCache(accountId = accountId, accountModels = own, hearts = hearts))

    @Test
    fun `changed settings take effect without reading the files again`() {
        writeFiles()
        saveLists(own = listOf(publicModel))
        for (account in listOf(load(), load(withoutRecord))) {
            assertNull(account.blocker(config, null))
            assertEquals(PRIVATE_MODEL, account.blocker(config.withRecord(shareable.copy(shareable = false)), null))
            assertEquals(NEED_RESELECT, account.blocker(config.withRecord(shareable.copy(shareable = null)), null))
            assertEquals(SHARING_OFF, account.blocker(config.copy(shareOwnModel = false), null))
            assertEquals(NEED_RESELECT, account.blocker(config.copy(vroidHubModelId = "2"), null))
            assertEquals(REJECTED, account.blocker(config, REJECTED))
        }
    }

    @Test
    fun `nothing is known and nothing blocks while no VRoid Hub model is used`() {
        writeFiles()
        for (unused in listOf(config.copy(modelSource = ModelSource.LOCAL), config.copy(vroidHubModelId = null))) {
            assertNull(load(unused).blocker(unused, REJECTED))
            assertNull(load(unused).selection(unused))
        }
    }

    @Test
    fun `scopes are read from the files`() {
        writeFiles(appScope = "default")
        assertEquals(APP_UNSUPPORTED, load().blocker(config, null))
        writeFiles(tokenScope = "default")
        assertEquals(NEED_RELOGIN, load().blocker(config, null))
        writeFiles()
        assertNull(load().blocker(config, null))
        VRoidHubAuth.deleteToken(configDir)
        assertEquals(NEED_RELOGIN, load().blocker(config, null))
    }

    @Test
    fun `sharing is unsupported without an app`() {
        assumeFalse(VRoidHubSecrets.defaultConfig().isAvailable)
        assertEquals(APP_UNSUPPORTED, load().blocker(config, null))
    }

    @Test
    fun `model without a record is judged from the cached lists`() {
        writeFiles()
        assertEquals(NEED_RESELECT, load(withoutRecord).blocker(withoutRecord, null))

        saveLists(own = listOf(publicModel))
        assertEquals(shareable, load(withoutRecord).selection(withoutRecord))
        val recordOfOther = config.withRecord(shareable.copy(modelId = "2", shareable = false))
        assertNull(load(recordOfOther).blocker(recordOfOther, null))

        saveLists(own = listOf(publicModel.copy(is_other_users_available = false)))
        assertEquals(NEED_RESELECT, load(withoutRecord).blocker(withoutRecord, null))
        saveLists(hearts = listOf(publicModel.copy(is_other_users_available = false)))
        assertEquals(PRIVATE_MODEL, load(withoutRecord).blocker(withoutRecord, null))
    }

    @Test
    fun `record wins over the cached lists`() {
        writeFiles()
        saveLists(own = listOf(publicModel))
        val private = config.withRecord(shareable.copy(shareable = false))
        assertEquals(PRIVATE_MODEL, load(private).blocker(private, null))
    }

    @Test
    fun `record of another account is ignored`() {
        writeFiles()
        val recordOfOther = config.withRecord(shareable, accountId = "b")
        assertNull(load(recordOfOther).selection(recordOfOther))
        assertEquals(NEED_RESELECT, load(recordOfOther).blocker(recordOfOther, null))
        val both = config.copy(vroidHubSelections = mapOf("a" to shareable.copy(shareable = false), "b" to shareable))
        assertEquals(PRIVATE_MODEL, load(both).blocker(both, null))
    }

    @Test
    fun `cached lists of another account are ignored`() {
        writeFiles()
        for (accountId in listOf("b", "")) {
            saveLists(accountId, own = listOf(publicModel))
            assertNull(load(withoutRecord).selection(withoutRecord), accountId)
        }
    }

    @Test
    fun `nothing is known about the model while the account is unknown`() {
        writeFiles(accountId = "")
        saveLists(accountId = "", own = listOf(publicModel))
        for (config in listOf(config, withoutRecord, config.withRecord(shareable, accountId = ""))) {
            assertNull(load(config).selection(config))
            assertEquals(NEED_RESELECT, load(config).blocker(config, null))
        }
    }

    /** Reads the files, calls [change], and requests a license. Returns the result and the tokens that VRoid Hub received. */
    private fun issueAfter(accountId: String = "a", change: () -> Unit): Pair<Result<DownloadLicense>, List<String>> = FakeVRoidHub().use { hub ->
        val tokens = mutableListOf<String>()
        hub.handle("/api/download_licenses/multiplay") {
            tokens += it.requestHeaders.getFirst("Authorization").removePrefix("Bearer ")
            it.respond(200, """{"data": {"id": "L1"}}""".toByteArray())
        }
        writeFiles(accountId = accountId)
        val account = load()
        change()
        account.issueLicense(configDir, "1") to tokens
    }

    @Test
    fun `license is issued only with a token of the same account`() {
        val (issued, tokens) = issueAfter {}
        assertEquals("L1", issued.getOrThrow().id)
        assertEquals(listOf("test_token"), tokens)
        assertEquals(listOf("a2"), issueAfter { login("a2", "a") }.second, "Logged in again")

        val refused = listOf(
            issueAfter { login("b1", "b") }, issueAfter { login("b1", "") }, issueAfter { VRoidHubAuth.deleteToken(configDir) },
            issueAfter(accountId = "") {},
        )
        for ((result, used) in refused) {
            assertTrue(result.isFailure)
            assertEquals(emptyList<String>(), used)
        }
    }

    @Test
    fun `license is not requested again with a token of another account`() {
        FakeVRoidHub().use { hub ->
            var requests = 0
            hub.handle("/api/download_licenses/multiplay") { requests++; login("b1", "b"); it.respond(401) }
            writeFiles()
            assertTrue(load().issueLicense(configDir, "1").isFailure)
            assertEquals(1, requests)
        }
    }
}
