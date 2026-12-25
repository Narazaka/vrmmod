package net.narazaka.vrmmod.vroidhub

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.fail
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Local HTTP server that takes the place of VRoid Hub until it is closed. */
class FakeVRoidHub : AutoCloseable {
    private val handlers = ConcurrentHashMap<String, (HttpExchange) -> Unit>()
    private val executor = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val originalBaseUrl = VRoidHubApi.baseUrl
    private val originalHeaderTimeoutMs = VRoidHubApi.headerTimeoutMs
    val url = "http://127.0.0.1:${server.address.port}"

    init {
        server.executor = executor
        server.createContext("/") { exchange ->
            try {
                val handler = handlers[exchange.requestURI.rawPath]
                if (handler != null) handler(exchange) else exchange.respond(404)
            } finally {
                exchange.close()
            }
        }
        server.start()
        VRoidHubApi.baseUrl = url
    }

    /** Handles requests to exactly [path], replacing the previous handler. */
    fun handle(path: String, handler: (HttpExchange) -> Unit) {
        handlers[path] = handler
    }

    override fun close() {
        VRoidHubApi.baseUrl = originalBaseUrl
        VRoidHubApi.headerTimeoutMs = originalHeaderTimeoutMs
        VRoidHubApi.autoRequestsPausedUntilMs = 0
        server.stop(0)
        executor.shutdownNow()
    }

    private companion object {
        init {
            // Otherwise the body of a response arrives about 40 ms after its headers.
            System.setProperty("sun.net.httpserver.nodelay", "true")
        }
    }
}

fun HttpExchange.respond(status: Int, body: ByteArray = ByteArray(0)) {
    sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
    if (body.isNotEmpty()) responseBody.write(body)
}

fun Result<*>.failure(): Throwable = exceptionOrNull() ?: fail("Expected a failure")

fun <T> withinSeconds(seconds: Long, block: () -> T): T =
    assertTimeoutPreemptively<T>(Duration.ofSeconds(seconds)) { block() }
