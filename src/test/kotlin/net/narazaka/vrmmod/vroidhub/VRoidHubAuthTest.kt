package net.narazaka.vrmmod.vroidhub

import com.google.gson.Gson
import com.sun.net.httpserver.HttpExchange
import net.narazaka.vrmmod.vroidhub.FailureKind.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

class VRoidHubAuthTest {
    @TempDir
    lateinit var configDir: Path

    private val hub = FakeVRoidHub()
    private val config = VRoidHubConfig("test_id", "test_secret")
    private val expired = SavedToken("old", "r1", expiresAt = 1, scope = "multiplay default")
    private val valid = expired.copy(expiresAt = System.currentTimeMillis() / 1000 + 3600)

    /** Form of each request to the token API. */
    private val tokenRequests = CopyOnWriteArrayList<String>()

    @AfterEach
    fun tearDown() = hub.close()

    private val tokenFile get() = configDir.resolve("vrmmod-vroidhub-token.json").toFile()

    private fun save(token: SavedToken) = tokenFile.writeText(Gson().toJson(token))

    private fun getValidToken(rejectedAccessToken: String? = null) =
        VRoidHubAuth.getValidToken(configDir, config, rejectedAccessToken)

    private fun onToken(handler: (HttpExchange) -> Unit) = hub.handle("/oauth/token") {
        tokenRequests += it.requestBody.readBytes().decodeToString()
        handler(it)
    }

    private fun HttpExchange.respondToken(
        accessToken: String = "new",
        refreshToken: String = "r2",
        scope: String = "multiplay default",
    ) = respond(200, Gson().toJson(TokenResponse(accessToken, "Bearer", 3600, refreshToken, scope)).toByteArray())

    private fun url(config: VRoidHubConfig) = VRoidHubAuth.buildAuthorizeUrl(config).first

    @Test
    fun `code verifier has valid length and characters`() {
        val verifier = VRoidHubAuth.generateCodeVerifier()
        assertTrue(verifier.length in 43..128, "Length: ${verifier.length}")
        assertTrue(verifier.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "-._~" },
            "Invalid characters in: $verifier")
    }

    @Test
    fun `code challenge is base64url without padding`() {
        val verifier = "test_verifier_string_that_is_long_enough_for_pkce"
        val challenge = VRoidHubAuth.generateCodeChallenge(verifier)
        assertFalse(challenge.contains('+'), "Should not contain +")
        assertFalse(challenge.contains('/'), "Should not contain /")
        assertFalse(challenge.contains('='), "Should not contain =")
        assertTrue(challenge.isNotEmpty())
    }

    @Test
    fun `authorize URL contains required parameters`() {
        val config = VRoidHubConfig(clientId = "test_id", clientSecret = "test_secret")
        val (url, session) = VRoidHubAuth.buildAuthorizeUrl(config)
        assertTrue(url.contains("response_type=code"))
        assertTrue(url.contains("client_id=test_id"))
        assertTrue(url.contains("redirect_uri=urn"))
        assertTrue(url.contains("code_challenge="))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("state="))
        assertTrue(session.codeVerifier.isNotEmpty())
        assertTrue(session.state.isNotEmpty())
    }

    @Test
    fun `authorize URL requests the configured scope`() {
        assertTrue(url(VRoidHubConfig("id", "secret")).contains("&scope=multiplay%20default&"))
        assertTrue(url(VRoidHubConfig("id", "secret", "default")).contains("&scope=default&"))
    }

    @Test
    fun `multiplay scope is matched as a word`() {
        assertTrue(hasMultiplayScope("multiplay default")); assertTrue(hasMultiplayScope("default multiplay"))
        assertFalse(hasMultiplayScope("default")); assertFalse(hasMultiplayScope("")); assertFalse(hasMultiplayScope("multiplayer"))
    }

    @Test
    fun `login saves the granted scope`() {
        onToken { it.respondToken("a", "r", "multiplay default") }
        val response = VRoidHubAuth.exchangeToken(config, "a+b c", AuthSession("verifier", "state")).getOrThrow()
        VRoidHubAuth.saveToken(configDir, response)
        val saved = VRoidHubAuth.loadToken(configDir)!!
        assertEquals(SavedToken("a", "r", saved.expiresAt, "multiplay default"), saved)
        assertFalse(saved.isExpired)
        val form = tokenRequests.single().split("&")
        for (param in listOf("client_id=test_id", "client_secret=test_secret", "grant_type=authorization_code", "code=a%2Bb%20c", "code_verifier=verifier"))
            assertTrue(param in form, param)
    }

    @Test
    fun `token saved by an older version has neither scope nor account`() {
        tokenFile.writeText("""{"accessToken": "a", "refreshToken": "r", "expiresAt": 1}""")
        assertEquals(SavedToken("a", "r", 1, scope = "", accountId = ""), VRoidHubAuth.loadToken(configDir))
    }

    @Test
    fun `without a saved token it is not logged in`() {
        assertInstanceOf(NotLoggedInException::class.java, getValidToken().failure())
        assertInstanceOf(NotLoggedInException::class.java, VRoidHubAuth.withToken(configDir, config) { Result.success(1) }.failure())
        assertEquals(0, tokenRequests.size)
    }

    @Test
    fun `valid token is returned without a request`() {
        save(valid)
        onToken { it.respondToken() }
        assertEquals(valid, getValidToken().getOrThrow())
        assertEquals(0, tokenRequests.size)
    }

    @Test
    fun `concurrent callers refresh only once`() {
        save(expired)
        onToken { Thread.sleep(300); it.respondToken() }
        val callers = 8
        val start = CyclicBarrier(callers)
        val executor = Executors.newFixedThreadPool(callers)
        try {
            val tokens = List(callers) { executor.submit(Callable { start.await(); getValidToken().getOrThrow() }) }
                .map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(1, tokenRequests.size)
            assertEquals(List(callers) { VRoidHubAuth.loadToken(configDir) }, tokens)
            assertEquals("new", tokens.first().accessToken)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `refresh keeps the scope when the response omits it`() {
        save(expired)
        onToken { it.respond(200, """{"access_token": "new", "token_type": "Bearer", "expires_in": 3600}""".toByteArray()) }
        val refreshed = getValidToken().getOrThrow()
        assertEquals(SavedToken("new", "r1", refreshed.expiresAt, "multiplay default"), refreshed)
        assertFalse(refreshed.isExpired)
        assertEquals(refreshed, VRoidHubAuth.loadToken(configDir))
        val form = tokenRequests.single().split("&")
        assertTrue("grant_type=refresh_token" in form); assertTrue("refresh_token=r1" in form)
    }

    @Test
    fun `refresh keeps the account and login forgets it`() {
        save(expired.copy(accountId = "a"))
        onToken { it.respondToken() }
        assertEquals("a", getValidToken().getOrThrow().accountId)
        assertEquals("a", VRoidHubAuth.loadToken(configDir)!!.accountId)
        VRoidHubAuth.saveToken(configDir, TokenResponse("other"))
        assertEquals("", VRoidHubAuth.loadToken(configDir)!!.accountId)
    }

    @Test
    fun `account is saved only with the token it belongs to`() {
        save(valid)
        assertTrue(VRoidHubAuth.saveAccountId(configDir, valid, "a"))
        assertEquals(valid.copy(accountId = "a"), VRoidHubAuth.loadToken(configDir))
        assertTrue(VRoidHubAuth.saveAccountId(configDir, valid, ""), "Unknown")
        assertEquals(valid.copy(accountId = "a"), VRoidHubAuth.loadToken(configDir))

        VRoidHubAuth.saveToken(configDir, TokenResponse("other"))
        assertFalse(VRoidHubAuth.saveAccountId(configDir, valid, "a"))
        assertEquals("", VRoidHubAuth.loadToken(configDir)!!.accountId)
        VRoidHubAuth.deleteToken(configDir)
        assertFalse(VRoidHubAuth.saveAccountId(configDir, valid, "a"))
        assertFalse(tokenFile.exists())
    }

    @Test
    fun `account found during refresh is kept`() {
        save(expired)
        onToken { VRoidHubAuth.saveAccountId(configDir, expired, "a"); it.respondToken() }
        val refreshed = withinSeconds(5) { getValidToken().getOrThrow() }
        assertEquals(SavedToken("new", "r2", refreshed.expiresAt, "multiplay default", "a"), refreshed)
        assertEquals(refreshed, VRoidHubAuth.loadToken(configDir))
        assertEquals(1, tokenRequests.size)
    }

    @Test
    fun `null in a token response is the same as a missing value`() {
        save(expired)
        onToken { it.respond(200, """{"access_token": "new", "token_type": null, "expires_in": 3600, "refresh_token": null, "scope": null}""".toByteArray()) }
        val refreshed = getValidToken().getOrThrow()
        assertEquals(SavedToken("new", "r1", refreshed.expiresAt, "multiplay default"), refreshed)
        assertEquals(refreshed, VRoidHubAuth.loadToken(configDir))
        val login = VRoidHubAuth.exchangeToken(config, "code", AuthSession("verifier", "state")).getOrThrow()
        assertEquals(TokenResponse("new", "", 3600, "", ""), login)
    }

    @Test
    fun `null in the saved token is the same as a missing value`() {
        tokenFile.writeText("""{"accessToken": "a", "refreshToken": null, "expiresAt": null, "scope": null, "accountId": null}""")
        assertEquals(SavedToken("a", "", 0, ""), VRoidHubAuth.loadToken(configDir))
        for (content in listOf("", "null", "{", "[]")) {
            tokenFile.writeText(content)
            assertNull(VRoidHubAuth.loadToken(configDir), content)
        }
    }

    @Test
    fun `refresh takes over the values of the response`() {
        save(expired)
        onToken { it.respondToken("new", "r2", "default") }
        val refreshed = getValidToken().getOrThrow()
        assertEquals(SavedToken("new", "r2", refreshed.expiresAt, "default"), refreshed)
    }

    @Test
    fun `rejected token is refreshed even before expiry`() {
        save(valid)
        onToken { it.respondToken() }
        assertEquals("old", getValidToken(rejectedAccessToken = "another").getOrThrow().accessToken)
        assertEquals(0, tokenRequests.size)
        assertEquals("new", getValidToken(rejectedAccessToken = "old").getOrThrow().accessToken)
        assertEquals("new", getValidToken(rejectedAccessToken = "old").getOrThrow().accessToken)
        assertEquals(1, tokenRequests.size)
    }

    @Test
    fun `refused refresh means not logged in`() {
        save(expired)
        for (status in listOf(400, 401)) {
            onToken { it.respond(status) }
            assertInstanceOf(NotLoggedInException::class.java, getValidToken().failure(), "$status")
        }
    }

    @Test
    fun `server error while refreshing is transient`() {
        save(expired)
        onToken { it.respond(503) }
        assertEquals(TRANSIENT, failureKind(getValidToken().failure()))
        for (body in listOf("", "null", "{}", "<html></html>", """{"access_token": ""}""", """{"access_token": null}""")) {
            onToken { it.respond(200, body.toByteArray()) }
            assertEquals(TRANSIENT, failureKind(getValidToken().failure()), body)
        }
        assertEquals(expired, VRoidHubAuth.loadToken(configDir))
    }

    @Test
    fun `429 while refreshing pauses automatic requests`() {
        save(expired)
        onToken { it.respond(429) }
        assertEquals(RATE_LIMITED, failureKind(getValidToken().failure()))
        assertTrue(VRoidHubApi.areAutoRequestsPaused(System.currentTimeMillis()))
    }

    @Test
    fun `logout during refresh is respected`() {
        for (status in listOf(200, 503)) {
            save(expired)
            onToken {
                VRoidHubAuth.deleteToken(configDir)
                if (status == 200) it.respondToken() else it.respond(status)
            }
            assertInstanceOf(NotLoggedInException::class.java, withinSeconds(5) { getValidToken().failure() }, "$status")
            assertFalse(tokenFile.exists(), "$status")
        }
    }

    @Test
    fun `login to another account during refresh is respected`() {
        for (status in listOf(200, 400, 503)) {
            save(expired)
            onToken {
                VRoidHubAuth.saveToken(configDir, TokenResponse("other", "Bearer", 3600, "r-other", "default"))
                if (status == 200) it.respondToken() else it.respond(status)
            }
            assertEquals("other", withinSeconds(5) { getValidToken().getOrThrow() }.accessToken, "$status")
            assertEquals("r-other", VRoidHubAuth.loadToken(configDir)!!.refreshToken, "$status")
        }
    }

    @Test
    fun `logout and login win at any moment of a refresh`() {
        val responding = Semaphore(0)
        onToken { responding.release(); it.respondToken() }
        val executor = Executors.newSingleThreadExecutor()
        try {
            repeat(300) { i ->
                save(expired)
                val refresh = executor.submit(Callable { getValidToken() })
                assertTrue(responding.tryAcquire(5, TimeUnit.SECONDS))
                val until = System.nanoTime() + i * 5_000L
                while (System.nanoTime() < until) Thread.onSpinWait()
                val login = if (i % 2 == 0) null else TokenResponse("other", "Bearer", 3600, "r-other")
                if (login == null) VRoidHubAuth.deleteToken(configDir) else VRoidHubAuth.saveToken(configDir, login)
                refresh.get(5, TimeUnit.SECONDS)
                assertEquals(login?.access_token, VRoidHubAuth.loadToken(configDir)?.accessToken, "$i")
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `withToken refreshes and retries once on 401`() {
        save(valid)
        onToken { it.respondToken() }
        val used = mutableListOf<String>()
        val result = VRoidHubAuth.withToken<Unit>(configDir, config) {
            used += it.accessToken
            Result.failure(VRoidHubException(401, ""))
        }
        assertEquals(401, (result.failure() as VRoidHubException).status)
        assertEquals(listOf("old", "new"), used)
        assertEquals(1, tokenRequests.size)
    }

    @Test
    fun `withToken returns the result of the retry`() {
        save(valid)
        onToken { it.respondToken() }
        val result = VRoidHubAuth.withToken(configDir, config) {
            if (it.accessToken == "old") Result.failure(VRoidHubException(401, "")) else Result.success(it.accessToken)
        }
        assertEquals("new", result.getOrThrow())
    }

    @Test
    fun `withToken does not retry other failures`() {
        save(valid)
        onToken { it.respondToken() }
        for (status in listOf(403, 404, 429, 503)) {
            var calls = 0
            val result = VRoidHubAuth.withToken<Unit>(configDir, config) { calls++; Result.failure(VRoidHubException(status, "")) }
            assertEquals(status, (result.failure() as VRoidHubException).status)
            assertEquals(1, calls)
        }
        assertEquals(0, tokenRequests.size)
    }

    @Test
    fun `failure messages can be shown to the user`() {
        save(expired)
        fun login() = VRoidHubAuth.exchangeToken(config, "code", AuthSession("verifier", "state")).failure().message
        for (status in listOf(400, 403)) {
            onToken { it.respond(status) }
            assertEquals("VRoid Hub did not accept the authorization code", login(), "$status")
        }
        onToken { it.respond(401) }
        assertEquals("VRoid Hub did not accept the app credentials (clientId / clientSecret)", login())
        onToken { it.respond(429) }
        assertEquals("Too many requests to VRoid Hub. Please try again in a few minutes", login())
        assertEquals("Too many requests to VRoid Hub. Please try again in a few minutes", getValidToken().failure().message)
        VRoidHubApi.baseUrl = "http://127.0.0.1:1"
        assertEquals("Could not connect to VRoid Hub", getValidToken().failure().message)
    }

    @Test
    fun `failures do not reveal secrets`() {
        val secrets = listOf("idValue", "secretValue", "codeValue", "verifierValue", "accessValue", "refreshValue")
        val config = VRoidHubConfig("idValue", "secretValue")
        save(SavedToken("accessValue", "refreshValue", expiresAt = 1))
        val failures = mutableListOf<Throwable>()
        for (status in listOf(200, 400, 429, 503)) {
            for (path in listOf("/oauth/token", "/oauth/revoke")) hub.handle(path) { it.respond(status, secrets.joinToString().toByteArray()) }
            failures += VRoidHubAuth.exchangeToken(config, "codeValue", AuthSession("verifierValue", "state")).failure()
            failures += VRoidHubAuth.getValidToken(configDir, config).failure()
            if (status != 200) failures += VRoidHubAuth.revokeToken(config, "accessValue").failure()
        }
        VRoidHubApi.baseUrl = "http://127.0.0.1:1"
        failures += VRoidHubAuth.getValidToken(configDir, config).failure()

        assertEquals(12, failures.size)
        for (failure in failures) for (secret in secrets) {
            assertFalse(failure.stackTraceToString().contains(secret), failure.stackTraceToString())
        }
    }
}
