package com.wordway.android.platform

import com.wordway.shared.core.WordwayEndpointConfig
import com.wordway.shared.core.engine.CloudHttpRequest
import com.wordway.shared.core.engine.CloudSseFrame
import com.wordway.shared.core.engine.CloudTransportErrorKind
import com.wordway.shared.core.engine.HybridEngine
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.moments.HttpMomentsTransport
import com.wordway.shared.core.moments.InMemoryDemoMomentsTransport
import com.wordway.shared.core.moments.MomentsRawHttpRequest
import com.wordway.shared.core.moments.MomentsRawHttpResponse
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private data class RecordedHttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String,
)

private data class StubHttpResponse(
    val statusCode: Int,
    val contentType: String = "application/json; charset=utf-8",
    val body: String,
)

/**
 * Minimal loopback HTTP/1.1 test server built purely on `java.net.ServerSocket`
 * so Android unit tests compile cleanly against `android.jar` without external servers.
 */
private class LoopbackHttpTestServer(
    private val handler: (RecordedHttpRequest) -> StubHttpResponse,
) : AutoCloseable {
    private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val running = AtomicBoolean(true)

    val baseUrl: String
        get() = "http://127.0.0.1:${serverSocket.localPort}"

    private val worker =
        thread(isDaemon = true, name = "wordway-http-test-server") {
            while (running.get()) {
                val socket =
                    try {
                        serverSocket.accept()
                    } catch (_: SocketException) {
                        break
                    }
                socket.use { client ->
                    val input = BufferedInputStream(client.getInputStream())
                    val requestLine = readLineCrlf(input) ?: return@use
                    val parts = requestLine.split(" ")
                    val method = parts.getOrElse(0) { "GET" }
                    val path = parts.getOrElse(1) { "/" }

                    val headers = mutableMapOf<String, String>()
                    while (true) {
                        val headerLine = readLineCrlf(input) ?: break
                        if (headerLine.isEmpty()) break
                        val colon = headerLine.indexOf(':')
                        if (colon > 0) {
                            val name = headerLine.substring(0, colon).trim().lowercase()
                            val value = headerLine.substring(colon + 1).trim()
                            headers[name] = value
                        }
                    }

                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    val bodyBytes = ByteArray(contentLength)
                    var readSoFar = 0
                    while (readSoFar < contentLength) {
                        val n = input.read(bodyBytes, readSoFar, contentLength - readSoFar)
                        if (n <= 0) break
                        readSoFar += n
                    }

                    val recorded =
                        RecordedHttpRequest(
                            method = method,
                            path = path,
                            headers = headers,
                            body = String(bodyBytes, 0, readSoFar, StandardCharsets.UTF_8),
                        )
                    val reply = handler(recorded)
                    val replyBytes = reply.body.toByteArray(StandardCharsets.UTF_8)
                    val out = client.getOutputStream()
                    val head =
                        "HTTP/1.1 ${reply.statusCode} OK\r\n" +
                            "Content-Type: ${reply.contentType}\r\n" +
                            "Content-Length: ${replyBytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                    out.write(head.toByteArray(StandardCharsets.UTF_8))
                    out.write(replyBytes)
                    out.flush()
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
        worker.join(1_000)
    }
}

class AndroidNetworkWiringTest {
    @Test
    fun `AndroidAttestationProvider matches HMAC vector, prefers Play Integrity, fails closed`(): Unit =
        runBlocking {
            val closed = AndroidAttestationProvider()
            assertNull(closed.attestationToken("11111111-1111-4111-8111-111111111111"))

            val devProvider = AndroidAttestationProvider(devAttestationSecret = "test-secret-key")
            // Independent golden vector verified against server/packages/cloud/src/security.ts
            assertEquals(
                "ww-attest.eb273d05baf9a9fb6cad4ecb85f9c0e32b65c47401b1e01d7d220dcbcdb88dbc",
                devProvider.attestationToken("11111111-1111-4111-8111-111111111111"),
            )
            // Case-insensitive and whitespace-trimmed deviceId parity with server
            assertEquals(
                "ww-attest.eb273d05baf9a9fb6cad4ecb85f9c0e32b65c47401b1e01d7d220dcbcdb88dbc",
                devProvider.attestationToken("  11111111-1111-4111-8111-111111111111  "),
            )

            val playIntegrityProvider =
                AndroidAttestationProvider(
                    playIntegrityTokenFetcher = { "play-integrity-signed-jwt-token" },
                    devAttestationSecret = "test-secret-key",
                )
            assertEquals(
                "play-integrity-signed-jwt-token",
                playIntegrityProvider.attestationToken("11111111-1111-4111-8111-111111111111"),
            )
            assertNull(playIntegrityProvider.attestationToken("   "))
        }

    @Test
    fun `AndroidHttpTransport handles multipart Cloud SSE, cancel, PAM, and Moments JSON`(): Unit =
        runBlocking {
            val recorded = mutableListOf<RecordedHttpRequest>()
            val server =
                LoopbackHttpTestServer { req ->
                    recorded.add(req)
                    when {
                        req.method == "POST" && req.path == "/api/cloud/v1/asks" ->
                            StubHttpResponse(
                                statusCode = 200,
                                contentType = "text/event-stream; charset=utf-8",
                                body =
                                    "event: response_segment\n" +
                                        "data: {\"ask_id\":\"ask-1\",\"response_id\":\"resp-1\"," +
                                        "\"seq\":0,\"lang\":\"vi\",\"text\":\"Đây là cốc\"}\n\n" +
                                        "event: response_segment\n" +
                                        "data: {\"ask_id\":\"ask-1\",\"response_id\":\"resp-1\"," +
                                        "\"seq\":1,\"lang\":\"en\",\"text\":\"mug\"}\n\n",
                            )
                        req.method == "POST" && req.path == "/api/cloud/v1/error-test" ->
                            StubHttpResponse(
                                statusCode = 429,
                                body = """{"code":"QUOTA_EXCEEDED","message":"Daily cap reached"}""",
                            )
                        req.method == "DELETE" && req.path == "/api/cloud/v1/asks/ask-1" ->
                            StubHttpResponse(
                                statusCode = 200,
                                body = """{"ask_id":"ask-1","cancelled":true,"media_purged":true}""",
                            )
                        req.method == "POST" && req.path == "/api/cloud/v1/pronunciation-assessments" ->
                            StubHttpResponse(
                                statusCode = 200,
                                body = """{"overall":91.0,"band":"GOOD"}""",
                            )
                        req.method == "POST" && req.path == "/api/moments/v1/accounts" ->
                            StubHttpResponse(
                                statusCode = 201,
                                body = """{"account_id":"acc_1"}""",
                            )
                        else -> StubHttpResponse(statusCode = 404, body = """{"code":"NOT_FOUND"}""")
                    }
                }

            val tempPhoto =
                File.createTempFile("wordway-photo-", ".jpg").apply {
                    writeBytes("FAKEJPEGDATA".toByteArray(StandardCharsets.UTF_8))
                    deleteOnExit()
                }
            val tempAudio =
                File.createTempFile("wordway-audio-", ".wav").apply {
                    writeBytes("RIFFAUDIO".toByteArray(StandardCharsets.UTF_8))
                    deleteOnExit()
                }

            server.use { srv ->
                try {
                    val transport = AndroidHttpTransport(cloudBaseUrl = srv.baseUrl)

                    val frames =
                        transport
                            .streamAsk(
                                CloudHttpRequest(
                                    method = "POST",
                                    path = "/api/cloud/v1/asks",
                                    headers =
                                        mapOf(
                                            "X-Device-Id" to "dev-123",
                                            "Accept" to "text/event-stream",
                                        ),
                                    fields =
                                        mapOf(
                                            "ask_id" to "ask-1",
                                            "question_text" to "Cái cốc này là gì?",
                                        ),
                                    photoUri = tempPhoto.toURI().toString(),
                                ),
                            ).toList()

                    assertEquals(2, frames.size)
                    val firstEvent = assertIs<CloudSseFrame.Event>(frames[0])
                    assertEquals("response_segment", firstEvent.event)
                    assertTrue(firstEvent.data.contains("Đây là cốc"))

                    val askReq = recorded[0]
                    assertTrue(askReq.headers["content-type"]?.startsWith("multipart/form-data; boundary=") == true)
                    assertEquals("dev-123", askReq.headers["x-device-id"])
                    assertTrue(askReq.body.contains("name=\"ask_id\""))
                    assertTrue(askReq.body.contains("name=\"photo\""))
                    assertTrue(askReq.body.contains("FAKEJPEGDATA"))

                    val errorFrames =
                        transport
                            .streamAsk(
                                CloudHttpRequest(
                                    method = "POST",
                                    path = "/api/cloud/v1/error-test",
                                    headers = mapOf("Accept" to "text/event-stream"),
                                    fields = mapOf("ask_id" to "ask-err"),
                                ),
                            ).toList()
                    val httpErr = assertIs<CloudSseFrame.HttpError>(errorFrames.single())
                    assertEquals(429, httpErr.statusCode)
                    assertTrue(httpErr.body.contains("QUOTA_EXCEEDED"))

                    val cancelRes =
                        transport.cancelAsk(
                            CloudHttpRequest(
                                method = "DELETE",
                                path = "/api/cloud/v1/asks/ask-1",
                                headers = mapOf("X-Device-Id" to "dev-123"),
                            ),
                        )
                    assertEquals(200, cancelRes.statusCode)
                    assertEquals("DELETE", recorded[2].method)

                    val pamRes =
                        transport.assessPronunciation(
                            CloudHttpRequest(
                                method = "POST",
                                path = "/api/cloud/v1/pronunciation-assessments",
                                headers = mapOf("X-Device-Id" to "dev-123"),
                                fields = mapOf("reference_term" to "cup", "target_language" to "en"),
                                audioUri = tempAudio.toURI().toString(),
                            ),
                        )
                    assertEquals(200, pamRes.statusCode)
                    assertTrue(recorded[3].body.contains("name=\"audio\""))
                    assertTrue(recorded[3].body.contains("RIFFAUDIO"))

                    val momentsRes =
                        transport.execute(
                            MomentsRawHttpRequest(
                                method = "POST",
                                url = "${srv.baseUrl}/api/moments/v1/accounts",
                                headers =
                                    mapOf(
                                        "Authorization" to "Bearer tok_1",
                                        "Content-Type" to "application/json",
                                    ),
                                jsonBody = """{"display_name":"Minh"}""",
                            ),
                        )
                    val httpMoments = assertIs<MomentsRawHttpResponse.Http>(momentsRes)
                    assertEquals(201, httpMoments.statusCode)
                    assertEquals("Bearer tok_1", recorded[4].headers["authorization"])
                    assertEquals("""{"display_name":"Minh"}""", recorded[4].body)
                } finally {
                    tempPhoto.delete()
                    tempAudio.delete()
                }
            }
        }

    @Test
    fun `AndroidHttpTransport reports transport error cleanly when host is unreachable`(): Unit =
        runBlocking {
            val transport =
                AndroidHttpTransport(
                    cloudBaseUrl = "http://127.0.0.1:1",
                    connectTimeoutMs = 400,
                    readTimeoutMs = 400,
                )
            val frames =
                transport
                    .streamAsk(
                        CloudHttpRequest(
                            method = "POST",
                            path = "/api/cloud/v1/asks",
                            headers = emptyMap(),
                            fields = mapOf("ask_id" to "ask-unreachable"),
                        ),
                    ).toList()
            val err = assertIs<CloudSseFrame.TransportError>(frames.single())
            assertEquals(CloudTransportErrorKind.NETWORK_UNAVAILABLE, err.kind)

            val momentsErr =
                transport.execute(
                    MomentsRawHttpRequest(
                        method = "GET",
                        url = "http://127.0.0.1:1/api/moments/v1/friends",
                    ),
                )
            assertIs<MomentsRawHttpResponse.NetworkError>(momentsErr)
        }

    @Test
    fun `AndroidBackendFactory defaults offline and wires HybridEngine and HttpMomentsTransport`() {
        val local = LocalEngine.demo()

        val offlineWiring =
            AndroidBackendFactory.build(
                localEngine = local,
                config = WordwayEndpointConfig.fromRaw(cloudBaseUrl = "", momentsBaseUrl = ""),
                deviceIdProvider = { "11111111-1111-4111-8111-111111111111" },
                devAttestationSecret = "",
            )
        assertSame(local, offlineWiring.engine)
        assertNull(offlineWiring.cloudEngine)
        assertIs<InMemoryDemoMomentsTransport>(offlineWiring.momentsTransport)

        val liveWiring =
            AndroidBackendFactory.build(
                localEngine = local,
                config =
                    WordwayEndpointConfig.fromRaw(
                        cloudBaseUrl = "https://cloud.wordway.app",
                        momentsBaseUrl = "https://moments.wordway.app",
                        appVersion = "1.0.0",
                    ),
                deviceIdProvider = { "11111111-1111-4111-8111-111111111111" },
                devAttestationSecret = "staging-secret",
            )
        assertIs<HybridEngine>(liveWiring.engine)
        assertTrue(liveWiring.cloudEngine != null)
        assertIs<HttpMomentsTransport>(liveWiring.momentsTransport)
    }
}
