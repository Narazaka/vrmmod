package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.client.ShareBlocker.*
import net.narazaka.vrmmod.vroidhub.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
    private val config = VrmModConfig(modelSource = ModelSource.VROID_HUB, vroidHubModelId = "1", vroidHubSelection = shareable)
    private val withoutRecord = config.copy(vroidHubSelection = null)
    private val publicModel = CharacterModel("1", is_other_users_available = true, license = CharacterModelLicense("everyone"))

    private fun load(config: VrmModConfig = this.config): ShareAccount = ShareAccount.load(gameDir, config)
    private fun writeFiles(appScope: String = scope, tokenScope: String = scope) {
        configDir.resolve("vrmmod-vroidhub-secrets.json").writeText("""{"clientId":"test_id","clientSecret":"test_secret","scope":"$appScope"}""")
        VRoidHubAuth.saveToken(configDir, TokenResponse("test_token", expires_in = 3600, scope = tokenScope))
    }

    @Test
    fun `changed settings take effect without reading the files again`() {
        writeFiles()
        VRoidHubModelCache.saveApiCache(gameDir, ApiResponseCache(accountModels = listOf(publicModel)))
        for (account in listOf(load(), load(withoutRecord))) {
            assertNull(account.blocker(config, null))
            assertEquals(PRIVATE_MODEL, account.blocker(config.copy(vroidHubSelection = shareable.copy(shareable = false)), null))
            assertEquals(NEED_RESELECT, account.blocker(config.copy(vroidHubSelection = shareable.copy(shareable = null)), null))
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

        VRoidHubModelCache.saveApiCache(gameDir, ApiResponseCache(accountModels = listOf(publicModel)))
        assertEquals(shareable, load(withoutRecord).selection(withoutRecord))
        val recordOfOther = config.copy(vroidHubSelection = shareable.copy(modelId = "2", shareable = false))
        assertNull(load(recordOfOther).blocker(recordOfOther, null))

        VRoidHubModelCache.saveApiCache(gameDir, ApiResponseCache(accountModels = listOf(publicModel.copy(is_other_users_available = false))))
        assertEquals(NEED_RESELECT, load(withoutRecord).blocker(withoutRecord, null))
        VRoidHubModelCache.saveApiCache(gameDir, ApiResponseCache(hearts = listOf(publicModel.copy(is_other_users_available = false))))
        assertEquals(PRIVATE_MODEL, load(withoutRecord).blocker(withoutRecord, null))
    }

    @Test
    fun `record wins over the cached lists`() {
        writeFiles()
        VRoidHubModelCache.saveApiCache(gameDir, ApiResponseCache(accountModels = listOf(publicModel)))
        val private = config.copy(vroidHubSelection = shareable.copy(shareable = false))
        assertEquals(PRIVATE_MODEL, load(private).blocker(private, null))
    }
}
