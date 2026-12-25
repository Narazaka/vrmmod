package net.narazaka.vrmmod.vroidhub

import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.google.gson.reflect.TypeToken
import net.narazaka.vrmmod.VrmMod
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.PushbackInputStream
import java.lang.reflect.Type
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException

/** VRoid Hub answered with an unexpected HTTP status. */
class VRoidHubException(val status: Int, message: String) : RuntimeException(message)

class NotLoggedInException : RuntimeException("Not logged in to VRoid Hub")

class ModelTooLargeException(maxBytes: Long) : RuntimeException("Model exceeds $maxBytes bytes")

enum class FailureKind { RATE_LIMITED, UNAUTHORIZED, REJECTED, TRANSIENT, TOO_LARGE, BROKEN }

fun failureKind(e: Throwable): FailureKind = when (e) {
    is VRoidHubException -> when (e.status) {
        429 -> FailureKind.RATE_LIMITED
        401 -> FailureKind.UNAUTHORIZED
        408 -> FailureKind.TRANSIENT
        in 400..499 -> FailureKind.REJECTED
        else -> FailureKind.TRANSIENT
    }
    is NotLoggedInException -> FailureKind.UNAUTHORIZED
    is ModelTooLargeException -> FailureKind.TOO_LARGE
    is ZipException -> FailureKind.BROKEN
    is IOException -> FailureKind.TRANSIENT
    else -> FailureKind.BROKEN
}

object VRoidHubApi {
    private val gson = Gson()
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(10))
        .build()
    private const val API_BODY_TIMEOUT_MS = 30_000L
    private const val RATE_LIMIT_PAUSE_MS = 300_000L

    @Volatile
    internal var baseUrl: String = "https://hub.vroid.com"

    @Volatile
    internal var headerTimeoutMs = 30_000L

    @Volatile
    internal var autoRequestsPausedUntilMs = 0L

    /**
     * Whether automatic requests must wait because VRoid Hub returned 429 recently.
     * More time left than the whole pause means that the clock was turned back.
     */
    fun areAutoRequestsPaused(nowMs: Long): Boolean = autoRequestsPausedUntilMs - nowMs in 1..RATE_LIMIT_PAUSE_MS

    fun getAccount(accessToken: String): Result<AccountInfo> = get("/api/account", accessToken)

    fun getHearts(accessToken: String, count: Int = 100): Result<List<CharacterModel>> =
        get<List<CharacterModel>>("/api/hearts?count=$count", accessToken)
            .onSuccess { VrmMod.logger.debug("Hearts: {} models", it.size) }

    fun getAccountCharacterModels(accessToken: String, count: Int = 100): Result<List<CharacterModel>> =
        get<List<CharacterModel>>("/api/account/character_models?count=$count", accessToken)
            .onSuccess { VrmMod.logger.debug("Account models: {} models", it.size) }

    fun postDownloadLicense(accessToken: String, characterModelId: String): Result<DownloadLicense> =
        post("/api/download_licenses", accessToken, mapOf("character_model_id" to characterModelId))

    fun postDownloadLicenseMultiplay(accessToken: String, characterModelId: String): Result<DownloadLicense> =
        post("/api/download_licenses/multiplay", accessToken, mapOf("character_model_id" to characterModelId))

    /**
     * Downloads the VRM of a license.
     *
     * [maxBytes] limits the size after gzip decompression, [timeoutMs] the time to receive the whole body.
     */
    fun downloadModel(
        licenseId: String,
        accessToken: String?,
        maxBytes: Long = Long.MAX_VALUE,
        timeoutMs: Long = 300_000,
    ): Result<ByteArray> = runCatching {
        val storageUrl = requestStorageUrl(licenseId, accessToken)
        val response = send(buildRequest(storageUrl))
        response.body().use { body ->
            if (response.statusCode() != 200) throw IOException("Model storage returned ${response.statusCode()}")
            readBody(body, maxBytes, timeoutMs)
        }
    }

    /** Downloads another player's model. Retries without the token if it is refused, as multiplay licenses need none. */
    fun downloadSharedModel(licenseId: String, accessToken: String?, maxBytes: Long): Result<ByteArray> {
        val result = downloadModel(licenseId, accessToken, maxBytes)
        val status = (result.exceptionOrNull() as? VRoidHubException)?.status
        if (accessToken == null || (status != 401 && status != 403)) return result
        return downloadModel(licenseId, null, maxBytes)
    }

    private fun requestStorageUrl(licenseId: String, accessToken: String?): String {
        val path = "/api/download_licenses/${URLEncoder.encode(licenseId, Charsets.UTF_8)}/download"
        val response = send(buildApiRequest(path, accessToken))
        response.body().close()
        if (response.statusCode() != 302) throw apiError(response.statusCode())
        return response.headers().firstValue("Location").orElse(null)
            ?: throw IOException("No Location header in 302 response")
    }

    private inline fun <reified T> get(path: String, accessToken: String): Result<T> = runCatching {
        requestData(buildApiRequest(path, accessToken), object : TypeToken<VRoidHubResponse<T>>() {}.type)
    }

    private inline fun <reified T> post(path: String, accessToken: String, body: Map<String, String>): Result<T> = runCatching {
        val request = buildApiRequest(path, accessToken) {
            header("Content-Type", "application/json")
            POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body)))
        }
        requestData(request, object : TypeToken<VRoidHubResponse<T>>() {}.type)
    }

    private fun <T> requestData(request: HttpRequest, type: Type): T =
        requestJson<VRoidHubResponse<T>, T>(request, type) { it.data }

    /** Fails if the body of the response is not JSON of [type], or if [extract] finds no usable value in it. */
    internal fun <J, T> requestJson(request: HttpRequest, type: Type, extract: (J) -> T?): T {
        val json = requestText(request)
        val parsed: J? = try {
            gson.fromJsonWithoutNulls(json, type)
        } catch (_: JsonParseException) {
            null
        }
        return parsed?.let(extract) ?: throw IOException("Unexpected response body from VRoid Hub")
    }

    /** Returns the body of a 2xx response. */
    internal fun requestText(request: HttpRequest): String {
        val response = send(request)
        return response.body().use { body ->
            if (response.statusCode() !in 200..299) throw apiError(response.statusCode())
            readBody(body, Long.MAX_VALUE, API_BODY_TIMEOUT_MS).decodeToString()
        }
    }

    internal fun buildApiRequest(
        path: String,
        accessToken: String?,
        configure: HttpRequest.Builder.() -> Unit = {},
    ): HttpRequest = buildRequest("$baseUrl$path") {
        header("X-Api-Version", "11")
        if (accessToken != null) header("Authorization", "Bearer $accessToken")
        configure()
    }

    private fun buildRequest(url: String, configure: HttpRequest.Builder.() -> Unit = {}): HttpRequest = try {
        HttpRequest.newBuilder(URI.create(url)).apply(configure).build()
    } catch (_: IllegalArgumentException) {
        // The original message contains the URL or the header value, which must not be logged.
        throw IOException("Invalid URL or header")
    }

    /** Returns when the headers have arrived. The caller must close the body. */
    private fun send(request: HttpRequest): HttpResponse<InputStream> {
        // HttpRequest.timeout is not used because it also covers the body on Java 26 and later.
        val future = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
        try {
            return future.get(headerTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            throw IOException("Could not connect to VRoid Hub", e.cause)
        } catch (_: TimeoutException) {
            abandon(future)
            throw HttpTimeoutException("Timed out waiting for response headers")
        } catch (_: InterruptedException) {
            abandon(future)
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted while waiting for response headers")
        }
    }

    private fun abandon(future: CompletableFuture<HttpResponse<InputStream>>) {
        future.cancel(true)
        // cancel does nothing if the response has already arrived, which leaves its body open.
        future.whenComplete { response, _ -> response?.body()?.close() }
    }

    private fun apiError(status: Int): VRoidHubException {
        if (status == 429) {
            autoRequestsPausedUntilMs = System.currentTimeMillis() + RATE_LIMIT_PAUSE_MS
            return VRoidHubException(status, "Too many requests to VRoid Hub. Please try again in a few minutes")
        }
        return VRoidHubException(status, "VRoid Hub API returned $status")
    }

    /** Reads [body] to the end, decompressing it if gzipped, and closes it. */
    private fun readBody(body: InputStream, maxBytes: Long, timeoutMs: Long): ByteArray {
        // Closing makes a blocked read fail. It runs on the timer thread, as pool threads may all be blocked in reads.
        val timer = CompletableFuture.delayedExecutor(timeoutMs, TimeUnit.MILLISECONDS) { it.run() }
        val timedOut = AtomicBoolean()
        val abort = CompletableFuture.runAsync({ timedOut.set(true); body.close() }, timer)
        try {
            return decompressIfGzipped(body).use { readUpTo(it, maxBytes) }
        } catch (e: IOException) {
            throw if (timedOut.get()) HttpTimeoutException("Timed out while receiving the response") else e
        } finally {
            abort.cancel(false)
        }
    }

    /** VRoid Hub serves VRM files gzip-compressed from S3. */
    private fun decompressIfGzipped(body: InputStream): InputStream {
        val input = PushbackInputStream(body, 2)
        val head = input.readNBytes(2)
        input.unread(head)
        val isGzip = head.size == 2 && head[0] == 0x1F.toByte() && head[1] == 0x8B.toByte()
        return if (isGzip) GZIPInputStream(input) else input
    }

    private fun readUpTo(input: InputStream, maxBytes: Long): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return output.toByteArray()
            if (output.size() + read.toLong() > maxBytes) throw ModelTooLargeException(maxBytes)
            output.write(buffer, 0, read)
        }
    }
}
