package com.wordway.android.platform

import com.wordway.shared.core.WordwayEndpointConfig
import com.wordway.shared.core.engine.CloudEngine
import com.wordway.shared.core.engine.CloudHttpRequest
import com.wordway.shared.core.engine.CloudHttpResponse
import com.wordway.shared.core.engine.CloudHttpTransport
import com.wordway.shared.core.engine.CloudSseFrame
import com.wordway.shared.core.engine.CloudTransportErrorKind
import com.wordway.shared.core.moments.MomentsRawHttpClient
import com.wordway.shared.core.moments.MomentsRawHttpRequest
import com.wordway.shared.core.moments.MomentsRawHttpResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.UUID

/**
 * Native Android `HttpURLConnection` transport implementing both KMP network seams:
 * - [CloudHttpTransport] for stateless `/api/cloud/v1` multipart uploads + SSE streaming (ADR-0003).
 * - [MomentsRawHttpClient] for `/api/moments/v1` JSON API calls (ADR-0004).
 */
class AndroidHttpTransport(
    cloudBaseUrl: String = "",
    private val attestationPlatform: String = CloudEngine.ATTESTATION_PLATFORM_ANDROID,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val localFileBytesLoader: (String) -> ByteArray? = ::readLocalUriBytes,
) : CloudHttpTransport,
    MomentsRawHttpClient,
    AutoCloseable {
    private val disconnectScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val cloudOrigin: String =
        WordwayEndpointConfig.normalizeCloudBaseUrl(cloudBaseUrl)
            ?: cloudBaseUrl.trim().trimEnd('/')

    override fun close() {
        disconnectScope.cancel()
    }

    override fun streamAsk(request: CloudHttpRequest): Flow<CloudSseFrame> =
        flow {
            var connection: HttpURLConnection? = null
            try {
                val targetUrl = resolveCloudUrl(request.path)
                val conn = openCloudConnection(targetUrl, request.method, request.headers)
                connection = conn
                withCancellationDisconnect(conn) {
                    val jsonBody = request.jsonBody
                    if (jsonBody != null) {
                        writeJsonBody(conn, jsonBody)
                    } else {
                        writeMultipartBody(conn, request)
                    }

                    val statusCode = conn.responseCode
                    if (statusCode !in 200..299) {
                        val errorBody = readBodyText(conn.errorStream ?: conn.inputStream)
                        emit(CloudSseFrame.HttpError(statusCode = statusCode, body = errorBody))
                        return@withCancellationDisconnect
                    }

                    val stream = conn.inputStream
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                        var currentEvent: String? = null
                        val dataLines = mutableListOf<String>()

                        suspend fun flushEvent() {
                            val ev = currentEvent
                            if (!ev.isNullOrBlank() && dataLines.isNotEmpty()) {
                                emit(
                                    CloudSseFrame.Event(
                                        event = ev,
                                        data = dataLines.joinToString("\n"),
                                    ),
                                )
                            }
                            currentEvent = null
                            dataLines.clear()
                        }

                        while (currentCoroutineContext().isActive) {
                            val line = reader.readLine() ?: break
                            when {
                                line.isEmpty() -> flushEvent()
                                line.startsWith("event:") -> currentEvent = line.removePrefix("event:").trim()
                                line.startsWith("data:") -> dataLines.add(line.removePrefix("data:").trim())
                            }
                        }
                        if (currentCoroutineContext().isActive) {
                            flushEvent()
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (timeout: SocketTimeoutException) {
                if (!currentCoroutineContext().isActive) throw CancellationException("Cloud SSE cancelled")
                emit(
                    CloudSseFrame.TransportError(
                        kind = CloudTransportErrorKind.TIMEOUT,
                        message = timeout.message ?: "Cloud request timed out",
                    ),
                )
            } catch (io: IOException) {
                if (!currentCoroutineContext().isActive) throw CancellationException("Cloud SSE cancelled")
                emit(
                    CloudSseFrame.TransportError(
                        kind = CloudTransportErrorKind.NETWORK_UNAVAILABLE,
                        message = io.message ?: "Cloud network unavailable",
                    ),
                )
            } catch (invalid: IllegalArgumentException) {
                emit(
                    CloudSseFrame.TransportError(
                        kind = CloudTransportErrorKind.NETWORK_UNAVAILABLE,
                        message = invalid.message ?: "Invalid Cloud URL",
                    ),
                )
            } finally {
                connection?.let { conn -> runCatching { conn.disconnect() } }
            }
        }.flowOn(ioDispatcher)

    override suspend fun cancelAsk(request: CloudHttpRequest): CloudHttpResponse =
        withContext(ioDispatcher) {
            var connection: HttpURLConnection? = null
            try {
                val conn = openCloudConnection(resolveCloudUrl(request.path), request.method, request.headers)
                connection = conn
                withCancellationDisconnect(conn) {
                    val statusCode = conn.responseCode
                    val body = readResponseBody(conn, statusCode)
                    CloudHttpResponse(statusCode = statusCode, body = body)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (io: IOException) {
                if (!currentCoroutineContext().isActive) throw CancellationException("Cloud cancelAsk cancelled")
                CloudHttpResponse(
                    statusCode = 0,
                    body = """{"code":"SERVICE_UNAVAILABLE","message":"${escapeJson(
                        io.message ?: "Network error",
                    )}"}""",
                )
            } catch (invalid: IllegalArgumentException) {
                CloudHttpResponse(
                    statusCode = 0,
                    body = """{"code":"SERVICE_UNAVAILABLE","message":"${escapeJson(
                        invalid.message ?: "Invalid URL",
                    )}"}""",
                )
            } finally {
                connection?.let { conn -> runCatching { conn.disconnect() } }
            }
        }

    override suspend fun assessPronunciation(request: CloudHttpRequest): CloudHttpResponse =
        withContext(ioDispatcher) {
            var connection: HttpURLConnection? = null
            try {
                val conn = openCloudConnection(resolveCloudUrl(request.path), request.method, request.headers)
                connection = conn
                withCancellationDisconnect(conn) {
                    val jsonBody = request.jsonBody
                    if (jsonBody != null) {
                        writeJsonBody(conn, jsonBody)
                    } else {
                        writeMultipartBody(conn, request)
                    }
                    val statusCode = conn.responseCode
                    val body = readResponseBody(conn, statusCode)
                    CloudHttpResponse(statusCode = statusCode, body = body)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (io: IOException) {
                if (!currentCoroutineContext().isActive) throw CancellationException("Cloud pronunciation cancelled")
                CloudHttpResponse(
                    statusCode = 503,
                    body = """{"code":"SERVICE_UNAVAILABLE","message":"${escapeJson(
                        io.message ?: "Network error",
                    )}"}""",
                )
            } catch (invalid: IllegalArgumentException) {
                CloudHttpResponse(
                    statusCode = 503,
                    body = """{"code":"SERVICE_UNAVAILABLE","message":"${escapeJson(
                        invalid.message ?: "Invalid URL",
                    )}"}""",
                )
            } finally {
                connection?.let { conn -> runCatching { conn.disconnect() } }
            }
        }

    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse =
        withContext(ioDispatcher) {
            var connection: HttpURLConnection? = null
            try {
                val conn = openConnection(request.url, request.method, request.headers)
                connection = conn
                withCancellationDisconnect(conn) {
                    val binaryBody = request.binaryBody
                    val jsonBody = request.jsonBody
                    when {
                        binaryBody != null -> writeBinaryBody(conn, binaryBody)
                        jsonBody != null -> writeJsonBody(conn, jsonBody)
                    }
                    val statusCode = conn.responseCode
                    val headers = readResponseHeaders(conn)
                    val body = if (statusCode == 204) "" else readResponseBody(conn, statusCode)
                    MomentsRawHttpResponse.Http(statusCode = statusCode, body = body, headers = headers)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (io: IOException) {
                if (!currentCoroutineContext().isActive) throw CancellationException("Moments HTTP cancelled")
                MomentsRawHttpResponse.NetworkError(io.message ?: "Moments network unavailable")
            } catch (invalid: IllegalArgumentException) {
                MomentsRawHttpResponse.NetworkError(invalid.message ?: "Invalid URL")
            } finally {
                connection?.let { conn -> runCatching { conn.disconnect() } }
            }
        }

    override suspend fun uploadPresignedPhoto(
        uploadUrl: String,
        contentType: String,
        bytes: ByteArray,
        headers: Map<String, String>,
    ): MomentsRawHttpResponse {
        val requestHeaders =
            buildMap {
                headers.forEach { (key, value) ->
                    if (!key.equals("Content-Type", ignoreCase = true) &&
                        !key.equals("Authorization", ignoreCase = true)
                    ) {
                        put(key, value)
                    }
                }
                put("Content-Type", contentType)
            }
        return execute(
            MomentsRawHttpRequest(
                method = "PUT",
                url = uploadUrl,
                headers = requestHeaders,
                binaryBody = bytes,
            ),
        )
    }

    private fun resolveCloudUrl(path: String): String {
        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        return "$cloudOrigin$normalizedPath"
    }

    private fun openCloudConnection(
        url: String,
        method: String,
        headers: Map<String, String>,
    ): HttpURLConnection {
        val hasPlatformHeader =
            headers.keys.any { it.equals(CloudEngine.HEADER_ATTESTATION_PLATFORM, ignoreCase = true) }
        val effectiveHeaders =
            if (hasPlatformHeader || attestationPlatform.isBlank()) {
                headers
            } else {
                headers + (CloudEngine.HEADER_ATTESTATION_PLATFORM to attestationPlatform)
            }
        return openConnection(url, method, effectiveHeaders)
    }

    private fun openConnection(
        url: String,
        method: String,
        headers: Map<String, String>,
    ): HttpURLConnection {
        val opened = URL(url).openConnection()
        val connection =
            (opened as? HttpURLConnection)
                ?: throw IllegalArgumentException("Unsupported URL scheme for HTTP transport: $url")
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.useCaches = false
        connection.doInput = true
        val upperMethod = method.uppercase()
        try {
            connection.requestMethod = upperMethod
        } catch (ex: ProtocolException) {
            if (upperMethod == "PATCH") {
                connection.requestMethod = "POST"
                connection.setRequestProperty("X-HTTP-Method-Override", "PATCH")
            } else {
                throw ex
            }
        }
        headers.forEach { (key, value) ->
            connection.setRequestProperty(key, value)
        }
        return connection
    }

    private suspend inline fun <T> withCancellationDisconnect(
        connection: HttpURLConnection,
        crossinline block: suspend () -> T,
    ): T =
        coroutineScope {
            var completedNormally = false
            val cancelWatcher =
                launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!completedNormally) {
                            disconnectAsync(connection)
                        }
                    }
                }
            try {
                val result = block()
                completedNormally = true
                result
            } finally {
                cancelWatcher.cancel()
            }
        }

    private fun disconnectAsync(connection: HttpURLConnection) {
        if (disconnectScope.isActive) {
            disconnectScope.launch {
                runCatching { connection.disconnect() }
            }
        } else {
            runCatching { connection.disconnect() }
        }
    }

    private fun writeBinaryBody(
        connection: HttpURLConnection,
        payload: ByteArray,
    ) {
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(payload.size)
        connection.outputStream.use { out ->
            out.write(payload)
            out.flush()
        }
    }

    private fun writeJsonBody(
        connection: HttpURLConnection,
        jsonBody: String,
    ) {
        if (connection.getRequestProperty("Content-Type") == null) {
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        val payload = jsonBody.toByteArray(Charsets.UTF_8)
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(payload.size)
        connection.outputStream.use { out ->
            out.write(payload)
            out.flush()
        }
    }

    private fun writeMultipartBody(
        connection: HttpURLConnection,
        request: CloudHttpRequest,
    ) {
        val boundary = "----WordwayBoundary${UUID.randomUUID().toString().replace("-", "")}"
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

        val bodyBytes = buildMultipartBytes(boundary, request)
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(bodyBytes.size)
        connection.outputStream.use { out ->
            out.write(bodyBytes)
            out.flush()
        }
    }

    private fun buildMultipartBytes(
        boundary: String,
        request: CloudHttpRequest,
    ): ByteArray {
        val buffer = ByteArrayOutputStream()

        fun writeUtf8(text: String) {
            buffer.write(text.toByteArray(Charsets.UTF_8))
        }

        request.fields.forEach { (name, value) ->
            writeUtf8("--$boundary\r\n")
            writeUtf8("Content-Disposition: form-data; name=\"$name\"\r\n")
            writeUtf8("Content-Type: text/plain; charset=utf-8\r\n\r\n")
            writeUtf8(value)
            writeUtf8("\r\n")
        }

        request.photoUri?.let { uri ->
            val bytes = localFileBytesLoader(uri)
            if (bytes != null && bytes.isNotEmpty()) {
                val (fileName, mimeType) = inferPhotoMetadata(uri)
                writeUtf8("--$boundary\r\n")
                writeUtf8("Content-Disposition: form-data; name=\"photo\"; filename=\"$fileName\"\r\n")
                writeUtf8("Content-Type: $mimeType\r\n\r\n")
                buffer.write(bytes)
                writeUtf8("\r\n")
            }
        }

        request.audioUri?.let { uri ->
            val bytes = localFileBytesLoader(uri)
            if (bytes != null && bytes.isNotEmpty()) {
                val (fileName, mimeType) = inferAudioMetadata(uri)
                writeUtf8("--$boundary\r\n")
                writeUtf8("Content-Disposition: form-data; name=\"audio\"; filename=\"$fileName\"\r\n")
                writeUtf8("Content-Type: $mimeType\r\n\r\n")
                buffer.write(bytes)
                writeUtf8("\r\n")
            }
        }

        writeUtf8("--$boundary--\r\n")
        return buffer.toByteArray()
    }

    private fun readResponseHeaders(connection: HttpURLConnection): Map<String, String> =
        buildMap {
            connection.headerFields.forEach { (rawKey, values) ->
                val key = rawKey?.trim()?.lowercase(Locale.US).orEmpty()
                val value = values?.firstOrNull { !it.isNullOrBlank() }?.trim()
                if (key.isNotEmpty() && !value.isNullOrEmpty()) {
                    put(key, value)
                }
            }
        }

    private fun readResponseBody(
        connection: HttpURLConnection,
        statusCode: Int,
    ): String {
        val stream =
            if (statusCode in 200..299) {
                runCatching { connection.inputStream }.getOrNull()
            } else {
                connection.errorStream ?: runCatching { connection.inputStream }.getOrNull()
            }
        return readBodyText(stream)
    }

    private fun readBodyText(stream: InputStream?): String {
        if (stream == null) return ""
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        const val DEFAULT_READ_TIMEOUT_MS = 45_000

        fun readLocalUriBytes(uriString: String): ByteArray? {
            val trimmed = uriString.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("demo://")) return null
            val file =
                when {
                    trimmed.startsWith("file:", ignoreCase = true) ->
                        runCatching { File(URI(trimmed)) }.getOrNull()
                    else -> File(trimmed)
                } ?: return null
            return if (file.isFile && file.canRead()) {
                runCatching { file.readBytes() }.getOrNull()
            } else {
                null
            }
        }

        private fun inferPhotoMetadata(uri: String): Pair<String, String> {
            val lower = uri.lowercase()
            return when {
                lower.endsWith(".webp") -> "photo.webp" to "image/webp"
                lower.endsWith(".png") -> "photo.png" to "image/png"
                else -> "photo.jpg" to "image/jpeg"
            }
        }

        private fun inferAudioMetadata(uri: String): Pair<String, String> {
            val lower = uri.lowercase()
            return when {
                lower.endsWith(".m4a") || lower.endsWith(".mp4") -> "audio.m4a" to "audio/mp4"
                lower.endsWith(".ogg") || lower.endsWith(".opus") -> "audio.ogg" to "audio/ogg"
                else -> "audio.wav" to "audio/wav"
            }
        }

        private fun escapeJson(value: String): String =
            value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", " ")
                .replace("\r", " ")
    }
}
