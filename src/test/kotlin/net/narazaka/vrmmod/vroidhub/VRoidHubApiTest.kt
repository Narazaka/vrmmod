package net.narazaka.vrmmod.vroidhub

import com.sun.net.httpserver.HttpExchange
import net.narazaka.vrmmod.vroidhub.FailureKind.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipException
import kotlin.random.Random

class VRoidHubApiTest {
    private val hub = FakeVRoidHub()

    /** `Authorization` of each request to the download API. */
    private val authorizations = CopyOnWriteArrayList<String?>()

    /** `Authorization` of each request to the storage. */
    private val storageAuthorizations = CopyOnWriteArrayList<String?>()

    @AfterEach
    fun tearDown() = hub.close()

    private fun HttpExchange.authorization(): String? = requestHeaders.getFirst("Authorization")

    private fun HttpExchange.redirect(location: String) {
        responseHeaders.add("Location", location)
        respond(302)
    }

    private fun onDownload(handler: (HttpExchange) -> Unit) = hub.handle("/api/download_licenses/L1/download") {
        authorizations += it.authorization()
        handler(it)
    }

    private fun onStorage(handler: (HttpExchange) -> Unit) {
        onDownload { it.redirect("${hub.url}/storage") }
        hub.handle("/storage") {
            storageAuthorizations += it.authorization()
            handler(it)
        }
    }

    /** After [headerDelayMs], keeps sending [chunk] every [intervalMs]. The latch opens when the client disconnects. */
    private fun onStorageEndless(chunk: ByteArray, intervalMs: Long, headerDelayMs: Long = 0): CountDownLatch {
        val disconnected = CountDownLatch(1)
        onStorage {
            Thread.sleep(headerDelayMs)
            try {
                it.sendResponseHeaders(200, 0)
                while (true) {
                    it.responseBody.write(chunk)
                    it.responseBody.flush()
                    Thread.sleep(intervalMs)
                }
            } catch (_: IOException) {
                disconnected.countDown()
            }
        }
        return disconnected
    }

    private fun gzip(data: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(data) } }.toByteArray()

    @Test
    fun `failure kinds`() {
        assertEquals(RATE_LIMITED, failureKind(VRoidHubException(429, "")))
        assertEquals(UNAUTHORIZED, failureKind(VRoidHubException(401, "")))
        assertEquals(UNAUTHORIZED, failureKind(NotLoggedInException()))
        for (s in listOf(400, 403, 404)) assertEquals(REJECTED, failureKind(VRoidHubException(s, "")))
        for (s in listOf(200, 408, 500, 503)) assertEquals(TRANSIENT, failureKind(VRoidHubException(s, "")))
        for (e in listOf(IOException(), EOFException())) assertEquals(TRANSIENT, failureKind(e))
        assertEquals(TOO_LARGE, failureKind(ModelTooLargeException(1)))
        for (e in listOf(ZipException(), IllegalStateException())) assertEquals(BROKEN, failureKind(e))
    }

    @Test
    fun `downloads plain and gzipped models`() {
        val model = Random(1).nextBytes(200_000)
        for (served in listOf(model, gzip(model), ByteArray(1), ByteArray(0))) {
            onStorage { it.respond(200, served) }
            val expected = if (served.size < 2) served else model
            assertArrayEquals(expected, VRoidHubApi.downloadModel("L1", "t").getOrThrow())
        }
        assertEquals(List(4) { "Bearer t" }, authorizations)
        assertEquals(List(4) { null }, storageAuthorizations)
    }

    @Test
    fun `corrupted gzip is broken but truncated gzip is transient`() {
        val served = gzip(ByteArray(1000))
        val badCrc = served.copyOf().also { it[it.size - 8]++ }
        for ((body, kind) in listOf(badCrc to BROKEN, served.copyOf(served.size - 4) to TRANSIENT)) {
            onStorage { it.respond(200, body) }
            assertEquals(kind, failureKind(VRoidHubApi.downloadModel("L1", "t").failure()))
        }
    }

    @Test
    fun `model of exactly the limit is accepted`() {
        for (served in listOf(ByteArray(1000), gzip(ByteArray(1000)))) {
            onStorage { it.respond(200, served) }
            assertEquals(1000, VRoidHubApi.downloadModel("L1", "t", maxBytes = 1000).getOrThrow().size)
            assertEquals(TOO_LARGE, failureKind(VRoidHubApi.downloadModel("L1", "t", maxBytes = 999).failure()))
        }
    }

    @Test
    fun `size limit applies after decompression`() {
        onStorage { it.respond(200, gzip(ByteArray(1_000_000))) }
        assertInstanceOf(
            ModelTooLargeException::class.java,
            VRoidHubApi.downloadModel("L1", "t", maxBytes = 1000).failure(),
        )
    }

    @Test
    fun `size limit applies while receiving`() {
        val disconnected = onStorageEndless(ByteArray(1000), intervalMs = 1)
        val failure = withinSeconds(5) { VRoidHubApi.downloadModel("L1", "t", maxBytes = 10_000).failure() }
        assertInstanceOf(ModelTooLargeException::class.java, failure)
        assertTrue(disconnected.await(5, TimeUnit.SECONDS), "The connection is left open")
    }

    @Test
    fun `works without a token`() {
        onStorage { it.respond(200, ByteArray(10)) }
        assertEquals(10, VRoidHubApi.downloadSharedModel("L1", null, 1000).getOrThrow().size)
        assertEquals(listOf(null), authorizations)
    }

    @Test
    fun `retries once without the token on 401 and 403`() {
        for (status in listOf(401, 403)) {
            authorizations.clear()
            onStorage { it.respond(200, ByteArray(10)) }
            onDownload { if (it.authorization() != null) it.respond(status) else it.redirect("${hub.url}/storage") }
            assertEquals(10, VRoidHubApi.downloadSharedModel("L1", "t", 1000).getOrThrow().size)
            assertEquals(listOf("Bearer t", null), authorizations)
        }
    }

    @Test
    fun `gives up when the retry without the token is refused`() {
        onDownload { it.respond(401) }
        assertEquals(UNAUTHORIZED, failureKind(VRoidHubApi.downloadSharedModel("L1", "t", 1000).failure()))
        assertEquals(listOf("Bearer t", null), authorizations)
    }

    @Test
    fun `does not retry on 404`() {
        onDownload { it.respond(404) }
        val failure = VRoidHubApi.downloadSharedModel("L1", "t", 1000).failure()
        assertEquals(404, (failure as VRoidHubException).status)
        assertEquals(1, authorizations.size)
    }

    @Test
    fun `storage failure is transient`() {
        onStorage { it.respond(403) }
        assertEquals(TRANSIENT, failureKind(VRoidHubApi.downloadSharedModel("L1", "t", 1000).failure()))
        assertEquals(1, authorizations.size)
    }

    @Test
    fun `request without response headers is aborted`() {
        VRoidHubApi.headerTimeoutMs = 1000
        val disconnected = onStorageEndless(ByteArray(1000), intervalMs = 1, headerDelayMs = 1500)
        val failure = withinSeconds(5) { VRoidHubApi.downloadModel("L1", "t").failure() }
        assertEquals(TRANSIENT, failureKind(failure))
        assertTrue(disconnected.await(5, TimeUnit.SECONDS), "The connection is left open")
    }

    @Test
    fun `header timeout does not apply to the body`() {
        VRoidHubApi.headerTimeoutMs = 1000
        onStorage {
            it.sendResponseHeaders(200, 15)
            repeat(15) { _ ->
                Thread.sleep(100)
                it.responseBody.write(1)
                it.responseBody.flush()
            }
        }
        assertEquals(15, VRoidHubApi.downloadModel("L1", "t").getOrThrow().size)
    }

    @Test
    fun `stalled download is aborted`() {
        onStorage {
            it.sendResponseHeaders(200, 1000)
            it.responseBody.write(ByteArray(10))
            it.responseBody.flush()
            Thread.sleep(60_000)
        }
        val failure = withinSeconds(3) { VRoidHubApi.downloadModel("L1", "t", timeoutMs = 300).failure() }
        assertEquals(TRANSIENT, failureKind(failure))
        assertEquals("Timed out while receiving the response", failure.message)
    }

    @Test
    fun `slowly trickling download is aborted`() {
        val disconnected = onStorageEndless(ByteArray(1), intervalMs = 20)
        val failure = withinSeconds(3) { VRoidHubApi.downloadModel("L1", "t", timeoutMs = 300).failure() }
        assertEquals(TRANSIENT, failureKind(failure))
        assertTrue(disconnected.await(5, TimeUnit.SECONDS), "The connection is left open")
    }

    @Test
    fun `429 pauses automatic requests for five minutes`() {
        hub.handle("/api/hearts") { it.respond(429) }
        onDownload { it.respond(429) }
        val requests = listOf<() -> Result<*>>(
            { VRoidHubApi.getHearts("t") },
            { VRoidHubApi.downloadSharedModel("L1", null, 1000) },
        )
        for (request in requests) {
            VRoidHubApi.autoRequestsPausedUntilMs = 0
            assertFalse(VRoidHubApi.areAutoRequestsPaused(System.currentTimeMillis()))
            assertEquals(RATE_LIMITED, failureKind(request().failure()))
            val now = System.currentTimeMillis()
            assertTrue(VRoidHubApi.areAutoRequestsPaused(now + 290_000))
            assertFalse(VRoidHubApi.areAutoRequestsPaused(now + 301_000))
            assertFalse(VRoidHubApi.areAutoRequestsPaused(now - 3_600_000), "Extended by turning the clock back")
        }
    }

    @Test
    fun `interrupted request fails and keeps the interrupt status`() {
        val caller = Thread.currentThread()
        hub.handle("/api/hearts") {
            caller.interrupt()
            Thread.sleep(60_000)
        }
        val result = VRoidHubApi.getHearts("t")
        assertTrue(Thread.interrupted())
        assertInstanceOf(InterruptedIOException::class.java, result.failure())
    }

    @Test
    fun `unexpected body is transient`() {
        for (body in listOf("<html></html>", "", "null", "{}", """{"data":null}""", """{"data":"x"}""")) {
            hub.handle("/api/hearts") { it.respond(200, body.toByteArray()) }
            assertEquals(TRANSIENT, failureKind(VRoidHubApi.getHearts("t").failure()), body)
        }
        hub.handle("/api/hearts") { it.respond(200, """{"data":[{"id":"1"}]}""".toByteArray()) }
        assertEquals(listOf("1"), VRoidHubApi.getHearts("t").getOrThrow().map { it.id })
    }

    @Test
    fun `license is issued for the requested model`() {
        val received = CopyOnWriteArrayList<List<String?>>()
        hub.handle("/api/download_licenses/multiplay") {
            received += listOf(it.requestMethod, it.authorization(), it.requestBody.readBytes().decodeToString())
            it.respond(201, """{"data":{"id":"L1","character_model_id":"100","character_model_version_id":"200","expires_at":"x"}}""".toByteArray())
        }
        val license = VRoidHubApi.postDownloadLicenseMultiplay("t", "100").getOrThrow()
        assertEquals(DownloadLicense("L1", "100", "200", "x"), license)
        assertEquals(listOf(listOf("POST", "Bearer t", """{"character_model_id":"100"}""")), received)
    }

    @Test
    fun `null in a response is the same as a missing value`() {
        hub.handle("/api/hearts") {
            it.respond(200, """{"data":[{"id":"1","name":null,"license":{"credit":null,"modification":"allow"}}],"error":null}""".toByteArray())
        }
        val expected = CharacterModel(id = "1", license = CharacterModelLicense(modification = "allow"))
        assertEquals(listOf(expected), VRoidHubApi.getHearts("t").getOrThrow())
    }

    @Test
    fun `unusable redirect is transient`() {
        onDownload { it.respond(302) }
        assertEquals(TRANSIENT, failureKind(VRoidHubApi.downloadModel("L1", "t").failure()))
        for (location in listOf("/storage", "ftp://127.0.0.1/", "http://127.0.0.1:x y/", "")) {
            onDownload { it.redirect(location) }
            assertEquals(TRANSIENT, failureKind(VRoidHubApi.downloadModel("L1", "t").failure()), location)
        }
    }

    @Test
    fun `failures do not reveal secrets`() {
        val secrets = listOf("tokenSecret", "licenseSecret", "signatureSecret")
        val path = "/api/download_licenses/licenseSecret/download"
        fun download() = VRoidHubApi.downloadModel("licenseSecret", "tokenSecret", timeoutMs = 300).failure()

        hub.handle(path) { it.respond(404, secrets.joinToString().toByteArray()) }
        val failures = mutableListOf(download(), VRoidHubApi.downloadModel("licenseSecret /", "tokenSecret").failure())
        hub.handle("/storage") { it.respond(403, secrets.joinToString().toByteArray()) }
        for (location in listOf("${hub.url}/storage?s=signatureSecret", "http://127.0.0.1:1/?s=signatureSecret", "ftp://signatureSecret/", "signatureSecret", "h t://signatureSecret")) {
            hub.handle(path) { it.redirect(location) }
            failures += download()
        }
        hub.handle("/api/hearts") { it.respond(200, """{"data":"signatureSecret"}""".toByteArray()) }
        failures += VRoidHubApi.getHearts("tokenSecret").failure()

        assertEquals(8, failures.size)
        for (failure in failures) for (secret in secrets) {
            assertFalse(failure.stackTraceToString().contains(secret), failure.stackTraceToString())
        }
    }

    @Test
    fun `license id cannot change the requested path`() {
        val requested = CopyOnWriteArrayList<String>()
        for (path in listOf("/api/account", "/api/download_licenses/..%2F..%2Faccount%3Fx%3D/download"))
            hub.handle(path) { requested += it.requestURI.rawPath; it.respond(404) }
        VRoidHubApi.downloadModel("../../account?x=", "t").failure()
        assertEquals(listOf("/api/download_licenses/..%2F..%2Faccount%3Fx%3D/download"), requested)
    }
}
