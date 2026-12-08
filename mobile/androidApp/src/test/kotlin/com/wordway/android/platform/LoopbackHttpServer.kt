package com.wordway.android.platform

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal data class RecordedLoopbackRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String = "",
    val rawBody: ByteArray = ByteArray(0),
)

internal data class StubLoopbackResponse(
    val statusCode: Int,
    val contentType: String = "application/json; charset=utf-8",
    val body: String,
    val extraHeaders: Map<String, String> = emptyMap(),
)

/**
 * Shared minimal loopback HTTP/1.1 test server built purely on `java.net.ServerSocket`
 * so Android JVM unit tests run deterministically without external servers or mocks.
 */
internal class LoopbackHttpServer(
    private val rawHandler: (RecordedLoopbackRequest, OutputStream) -> Unit,
) : AutoCloseable {
    constructor(
        stubHandler: (RecordedLoopbackRequest) -> StubLoopbackResponse,
    ) : this(
        rawHandler = { req, out ->
            val reply = stubHandler(req)
            val replyBytes = reply.body.toByteArray(StandardCharsets.UTF_8)
            val extra =
                reply.extraHeaders.entries.joinToString(separator = "") { (k, v) -> "$k: $v\r\n" }
            val head =
                "HTTP/1.1 ${reply.statusCode} OK\r\n" +
                    "Content-Type: ${reply.contentType}\r\n" +
                    "Content-Length: ${replyBytes.size}\r\n" +
                    extra +
                    "Connection: close\r\n\r\n"
            out.write(head.toByteArray(StandardCharsets.UTF_8))
            out.write(replyBytes)
            out.flush()
        },
    )

    private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val running = AtomicBoolean(true)
    private val activeSockets = CopyOnWriteArrayList<Socket>()
    val recordedRequests = CopyOnWriteArrayList<RecordedLoopbackRequest>()

    val baseUrl: String
        get() = "http://127.0.0.1:${serverSocket.localPort}"

    private val acceptor =
        thread(isDaemon = true, name = "wordway-loopback-http-acceptor") {
            while (running.get()) {
                val client =
                    try {
                        serverSocket.accept()
                    } catch (_: SocketException) {
                        break
                    }
                activeSockets.add(client)
                thread(isDaemon = true, name = "wordway-loopback-http-client") {
                    try {
                        client.use { socket ->
                            runCatching {
                                val input = BufferedInputStream(socket.getInputStream())
                                val requestLine = readLineCrlf(input) ?: return@runCatching
                                val parts = requestLine.split(" ")
                                val method = parts.getOrElse(0) { "GET" }
                                val path = parts.getOrElse(1) { "/" }
                                val headers = mutableMapOf<String, String>()
                                while (true) {
                                    val line = readLineCrlf(input) ?: break
                                    if (line.isEmpty()) break
                                    val colon = line.indexOf(':')
                                    if (colon > 0) {
                                        val key =
                                            line
                                                .substring(0, colon)
                                                .trim()
                                                .lowercase(Locale.US)
                                        headers[key] = line.substring(colon + 1).trim()
                                    }
                                }
                                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                                val bodyBytes =
                                    if (contentLength > 0) {
                                        ByteArray(contentLength).also { buf ->
                                            var readSoFar = 0
                                            while (readSoFar < contentLength) {
                                                val n = input.read(buf, readSoFar, contentLength - readSoFar)
                                                if (n <= 0) break
                                                readSoFar += n
                                            }
                                            if (readSoFar < contentLength) {
                                                return@also
                                            }
                                        }
                                    } else {
                                        ByteArray(0)
                                    }
                                val req =
                                    RecordedLoopbackRequest(
                                        method = method,
                                        path = path,
                                        headers = headers,
                                        body = String(bodyBytes, StandardCharsets.UTF_8),
                                        rawBody = bodyBytes,
                                    )
                                recordedRequests.add(req)
                                rawHandler(req, socket.getOutputStream())
                            }
                        }
                    } finally {
                        activeSockets.remove(client)
                    }
                }
            }
        }

    private fun readLineCrlf(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString(StandardCharsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, StandardCharsets.UTF_8)
            }
            baos.write(b)
            prev = b
        }
    }

    override fun close() {
        running.set(false)
        runCatching { serverSocket.close() }
        activeSockets.forEach { socket -> runCatching { socket.close() } }
        acceptor.join(1_000)
    }
}
