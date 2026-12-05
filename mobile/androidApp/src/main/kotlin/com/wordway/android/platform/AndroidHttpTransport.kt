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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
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
    MomentsRawHttpClient {
    private val cloudOrigin: String =
        WordwayEndpointConfig.normalizeCloudBaseUrl(cloudBaseUrl)
            ?: cloudBaseUrl.trim().trimEnd('/')

    override fun streamAsk(request: CloudHttpRequest): Flow<CloudSseFrame> =
        flow {
            val targetUrl = resolveCloudUrl(request.path)
            val connection = openCloudConnection(targetUrl, request.method, request.headers)
            try {
                if (request.jsonBody != null) {
                    writeJsonBody(connection, request.jsonBody!!)
                } else {
                    writeMultipartBody(connection, request)
                }

                val statusCode = connection.responseCode
                if (statusCode !in 200..299) {
                    val errorBody = readBodyText(connection.errorStream ?: connection.inputStream)
                    emit(CloudSseFrame.HttpError(statusCode = statusCode, body = errorBody))
                    return@flow
                }

                val stream = connection.inputStream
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

                    while (true) {
                        val line = reader.readLine() ?: break
                        when {
                            line.isEmpty() -> flushEvent()
                            line.startsWith("event:") -> currentEvent = line.removePrefix("event:").trim()
                            line.startsWith("data:") -> dataLines.add(line.removePrefix("data:").trim())
                        }
                    }
                    flushEvent()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (timeout: SocketTimeoutException) {
                emit(
                    CloudSseFrame.TransportError(
                        kind = CloudTransportErrorKind.TIMEOUT,
                        message = timeout.message ?: "Cloud request timed out",
                    ),
                )
            } catch (io: IOException) {
                emit(
                    CloudSseFrame.TransportError(
                        kind = CloudTransportErrorKind.NETWORK_UNAVAILABLE,
                        message = io.message ?: "Cloud network unavailable",
                    ),
                )
            } finally {
                connection.disconnect()
            }
        }.flowOn(ioDispatcher)

    override suspend fun cancelAsk(request: CloudHttpRequest): CloudHttpResponse =
        withContext(ioDispatcher) {
            val connection = openCloudConnection(resolveCloudUrl(request.path), request.method, request.headers)
            try {
                val statusCode = connection.responseCode
                val body = readResponseBody(connection, statusCode)
                CloudHttpResponse(statusCode = statusCode, body = body)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (io: IOException) {
                CloudHttpResponse(
                    statusCode = 0,
                    body = """{"code":"SERVICE_UNAVAILABLE","message":"${escapeJson(
                        io.message ?: "Network error",
                    )}"}""",
                )
            } finally {
                connection.disconnect()
            }
        }

    override suspend fun assessPronunciation(request: CloudHttpRequest): CloudHttpResponse =
        withContext(ioDispatcher) {
            val connection = openCloudConnection(resolveCloudUrl(request.path), request.method, request.headers)
            try {
                if (request.jsonBody != null) {
                    writeJsonBody(connection, request.jsonBody!!)
                } else {
                    writeMultipartBody(connection, request)
                }
                val statusCode = connection.responseCode
                val body = readResponseBody(connection, statusCode)
                CloudHttpResponse(statusCode = statusCode, body = body)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (io: IOException) {
                CloudHttpResponse(
                    statusCode = 503,
                    body = """{"code":"SERVICE_UNAVAILABLE","message":"${escapeJson(
                        io.message ?: "Network error",
                    )}"}""",
                )
            } finally {
                connection.disconnect()
            }
        }

    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse =
        withContext(ioDispatcher) {
            val connection =
                try {
                    openConnection(request.url, request.method, request.headers)
                } catch (ex: IOException) {
                    return@withContext MomentsRawHttpResponse.NetworkError(ex.message ?: "Invalid URL")
                } catch (ex: IllegalArgumentException) {
                    return@withContext MomentsRawHttpResponse.NetworkError(ex.message ?: "Invalid URL")
                }

            try {
                val binaryBody = request.binaryBody
                val jsonBody = request.jsonBody
                when {
                    binaryBody != null -> writeBinaryBody(connection, binaryBody)
                    jsonBody != null -> writeJsonBody(connection, jsonBody)
                }
                val statusCode = connection.responseCode
                val body = if (statusCode == 204) "" else readResponseBody(connection, statusCode)
                MomentsRawHttpResponse.Http(statusCode = statusCode, body = body)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (io: IOException) {
                MomentsRawHttpResponse.NetworkError(io.message ?: "Moments network unavailable")
            } finally {
                connection.disconnect()
            }
        }

    override suspend fun uploadPresignedPhoto(
        uploadUrl: String,
        contentType: String,
        bytes: ByteArray,
    ): MomentsRawHttpResponse =
        execute(
            MomentsRawHttpRequest(
                method = "PUT",
                url = uploadUrl,
                headers = mapOf("Content-Type" to contentType),
                binaryBody = bytes,
            ),
        )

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
        val connection = URL(url).openConnection() as HttpURLConnection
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
