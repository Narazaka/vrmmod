package net.narazaka.vrmmod.vroidhub

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import net.narazaka.vrmmod.VrmMod
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

data class AuthSession(
    val codeVerifier: String,
    val state: String,
)

data class SavedToken(
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAt: Long = 0,
    val scope: String = "",
    /** VRoid Hub user ID. Empty until [VRoidHubAuth.saveAccountId] is called after a login. */
    val accountId: String = "",
) {
    val isExpired: Boolean get() = System.currentTimeMillis() / 1000 >= expiresAt
}

fun hasMultiplayScope(scope: String): Boolean = "multiplay" in scope.split(" ")

object VRoidHubAuth {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private const val REDIRECT_URI = "urn:ietf:wg:oauth:2.0:oob"

    /** Held while a refresh request is running. */
    private val refreshLock = Any()

    /** Held only while the token file is accessed, so that the client thread can take it. */
    private val fileLock = Any()

    fun generateCodeVerifier(): String {
        val bytes = ByteArray(64)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            .replace("[^A-Za-z0-9\\-._~]".toRegex(), "")
            .take(96)
    }

    fun generateCodeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun buildAuthorizeUrl(config: VRoidHubConfig): Pair<String, AuthSession> {
        val verifier = generateCodeVerifier()
        val challenge = generateCodeChallenge(verifier)
        val state = generateCodeVerifier().take(32)

        val url = "${VRoidHubApi.baseUrl}/oauth/authorize" +
            "?response_type=code" +
            "&client_id=${enc(config.clientId)}" +
            "&redirect_uri=${enc(REDIRECT_URI)}" +
            "&scope=${enc(config.scope)}" +
            "&state=${enc(state)}" +
            "&code_challenge=${enc(challenge)}" +
            "&code_challenge_method=S256"

        return url to AuthSession(codeVerifier = verifier, state = state)
    }

    fun exchangeToken(config: VRoidHubConfig, code: String, session: AuthSession): Result<TokenResponse> {
        return postToken(mapOf(
            "client_id" to config.clientId,
            "client_secret" to config.clientSecret,
            "redirect_uri" to REDIRECT_URI,
            "grant_type" to "authorization_code",
            "code" to code,
            "code_verifier" to session.codeVerifier,
        )).recoverCatching { e ->
            if (e !is VRoidHubException || !isRefused(e)) throw e
            // 401 is invalid_client in RFC 6749, while a wrong code is answered with 400.
            val refused = if (e.status == 401) "app credentials (clientId / clientSecret)" else "authorization code"
            throw VRoidHubException(e.status, "VRoid Hub did not accept the $refused")
        }
    }

    /**
     * Returns the saved token, refreshing it first if it has expired or is the one that VRoid Hub rejected.
     * Waits for the network, so call it on `Util.ioPool()`, not on the client thread or the common pool.
     */
    fun getValidToken(configDir: Path, config: VRoidHubConfig, rejectedAccessToken: String? = null): Result<SavedToken> =
        runCatching { synchronized(refreshLock) { loadOrRefreshToken(configDir, config, rejectedAccessToken) } }

    /** Calls [block] with a valid token, and once more with a refreshed one if VRoid Hub answers 401. */
    fun <T> withToken(configDir: Path, config: VRoidHubConfig, block: (SavedToken) -> Result<T>): Result<T> {
        val token = getValidToken(configDir, config).getOrElse { return Result.failure(it) }
        val result = block(token)
        if ((result.exceptionOrNull() as? VRoidHubException)?.status != 401) return result
        return block(getValidToken(configDir, config, token.accessToken).getOrElse { return Result.failure(it) })
    }

    private tailrec fun loadOrRefreshToken(configDir: Path, config: VRoidHubConfig, rejectedAccessToken: String?): SavedToken {
        val current = loadToken(configDir) ?: throw NotLoggedInException()
        if (!current.isExpired && current.accessToken != rejectedAccessToken) return current

        val response = refreshToken(config, current.refreshToken)
        synchronized(fileLock) {
            val saved = loadToken(configDir)
            if (saved?.accessToken == current.accessToken) {
                val refreshed = response
                    .getOrElse { e -> throw if (isRefused(e)) NotLoggedInException().initCause(e) else e }
                    .toSavedToken(previous = saved)
                writeToken(configDir, refreshed)
                return refreshed
            }
        }
        // The user logged out or logged in again in the meantime, so the response is about a token no longer in use.
        return loadOrRefreshToken(configDir, config, rejectedAccessToken)
    }

    /** Whether VRoid Hub refused the token or code itself, so that only logging in again helps. */
    private fun isRefused(e: Throwable): Boolean =
        failureKind(e).let { it == FailureKind.UNAUTHORIZED || it == FailureKind.REJECTED }

    private fun refreshToken(config: VRoidHubConfig, refreshToken: String): Result<TokenResponse> {
        return postToken(mapOf(
            "client_id" to config.clientId,
            "client_secret" to config.clientSecret,
            "grant_type" to "refresh_token",
            "refresh_token" to refreshToken,
        ))
    }

    fun revokeToken(config: VRoidHubConfig, accessToken: String): Result<Unit> = runCatching {
        val params = mapOf(
            "client_id" to config.clientId,
            "client_secret" to config.clientSecret,
            "token" to accessToken,
        )
        VRoidHubApi.requestText(buildFormRequest("/oauth/revoke", params))
    }

    fun saveToken(configDir: Path, token: TokenResponse) = writeToken(configDir, token.toSavedToken())

    /**
     * Records the account of [token], if [accountId] is not empty.
     * Returns false if the user has logged out or logged in again in the meantime. Nothing is recorded then.
     */
    fun saveAccountId(configDir: Path, token: SavedToken, accountId: String): Boolean = synchronized(fileLock) {
        val saved = loadToken(configDir)
        if (saved?.accessToken != token.accessToken) return false
        try {
            if (accountId.isNotEmpty() && accountId != saved.accountId) writeToken(configDir, saved.copy(accountId = accountId))
        } catch (e: IOException) {
            VrmMod.logger.warn("Failed to save the VRoid Hub account", e)
        }
        return true
    }

    fun loadToken(configDir: Path): SavedToken? = synchronized(fileLock) {
        val file = tokenFile(configDir)
        if (!file.exists()) return null
        try {
            gson.fromJsonWithoutNulls(file.readText(), SavedToken::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun deleteToken(configDir: Path) {
        synchronized(fileLock) { tokenFile(configDir).delete() }
    }

    private fun writeToken(configDir: Path, token: SavedToken) {
        synchronized(fileLock) {
            val file = tokenFile(configDir)
            file.parentFile?.mkdirs()
            file.writeText(gson.toJson(token))
        }
    }

    private fun tokenFile(configDir: Path): File = configDir.resolve("vrmmod-vroidhub-token.json").toFile()

    /** Values that the response omits are taken over from [previous]. */
    private fun TokenResponse.toSavedToken(previous: SavedToken = SavedToken()) = SavedToken(
        accessToken = access_token,
        refreshToken = refresh_token.ifEmpty { previous.refreshToken },
        expiresAt = System.currentTimeMillis() / 1000 + expires_in,
        scope = scope.ifEmpty { previous.scope },
        accountId = previous.accountId,
    )

    private fun postToken(params: Map<String, String>): Result<TokenResponse> = runCatching {
        VRoidHubApi.requestJson<TokenResponse, TokenResponse>(buildFormRequest("/oauth/token", params), TokenResponse::class.java) {
            it.takeIf { token -> token.access_token.isNotEmpty() }
        }
    }

    private fun buildFormRequest(path: String, params: Map<String, String>): HttpRequest =
        VRoidHubApi.buildApiRequest(path, accessToken = null) {
            header("Content-Type", "application/x-www-form-urlencoded")
            POST(HttpRequest.BodyPublishers.ofString(params.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }))
        }

    private fun enc(s: String): String = URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")
}
