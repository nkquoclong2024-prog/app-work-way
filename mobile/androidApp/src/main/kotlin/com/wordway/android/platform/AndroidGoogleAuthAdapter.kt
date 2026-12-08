package com.wordway.android.platform

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

sealed interface AndroidGoogleSignInResult {
    data class Success(
        val idToken: String,
        val rawNonce: String,
    ) : AndroidGoogleSignInResult

    data object Cancelled : AndroidGoogleSignInResult

    data class Unavailable(
        val messageVi: String,
    ) : AndroidGoogleSignInResult

    data class Failed(
        val messageVi: String,
    ) : AndroidGoogleSignInResult
}

fun interface GoogleCredentialFetcher {
    suspend fun fetchGoogleIdToken(
        webClientId: String,
        hashedNonce: String,
    ): String
}

internal class CredentialManagerGoogleCredentialFetcher(
    private val activityContext: Context,
) : GoogleCredentialFetcher {
    override suspend fun fetchGoogleIdToken(
        webClientId: String,
        hashedNonce: String,
    ): String {
        val googleIdOption =
            GetGoogleIdOption
                .Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(webClientId)
                .setNonce(hashedNonce)
                .build()
        val request =
            GetCredentialRequest
                .Builder()
                .addCredentialOption(googleIdOption)
                .build()
        val credentialManager = CredentialManager.create(activityContext)
        val response = credentialManager.getCredential(context = activityContext, request = request)
        val credential = response.credential
        if (credential is CustomCredential &&
            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) {
            return GoogleIdTokenCredential.createFrom(credential.data).idToken
        }
        throw GoogleIdTokenParsingException(
            IllegalArgumentException("Unexpected credential type: ${credential.type}"),
        )
    }
}

/**
 * Native Android Google Sign-In adapter backed by AndroidX `CredentialManager` + `googleid`.
 * Generates a fresh 32-byte `rawNonce`, passes lowercase hex `SHA-256(rawNonce)` to Google, and
 * returns `(idToken, rawNonce)` so Moments backend can enforce JWT `nonce` anti-replay (ADR-0009).
 */
class AndroidGoogleAuthAdapter(
    private val webClientId: String,
    private val credentialFetcher: GoogleCredentialFetcher,
    private val rawNonceGenerator: () -> String = ::generateRawNonce,
) {
    constructor(
        activityContext: Context,
        webClientId: String,
    ) : this(
        webClientId = webClientId,
        credentialFetcher = CredentialManagerGoogleCredentialFetcher(activityContext),
    )

    suspend fun signIn(): AndroidGoogleSignInResult {
        val normalizedClientId = webClientId.trim()
        if (!MomentsReleaseGate.isValidGoogleWebClientId(normalizedClientId)) {
            return AndroidGoogleSignInResult.Unavailable(
                "Đăng nhập Google chưa được cấu hình trên bản dựng này. Hãy dùng Email OTP để tiếp tục.",
            )
        }

        val rawNonce = rawNonceGenerator().trim()
        if (rawNonce.isEmpty()) {
            return AndroidGoogleSignInResult.Failed(
                "Không thể khởi tạo phiên xác thực Google. Hãy thử lại.",
            )
        }
        val hashedNonce = sha256Hex(rawNonce)

        return try {
            val idToken =
                credentialFetcher
                    .fetchGoogleIdToken(
                        webClientId = normalizedClientId,
                        hashedNonce = hashedNonce,
                    ).trim()
            if (idToken.isEmpty()) {
                AndroidGoogleSignInResult.Failed("Không thể đọc mã xác thực Google. Hãy thử lại.")
            } else {
                AndroidGoogleSignInResult.Success(idToken = idToken, rawNonce = rawNonce)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: GetCredentialCancellationException) {
            AndroidGoogleSignInResult.Cancelled
        } catch (_: NoCredentialException) {
            AndroidGoogleSignInResult.Unavailable(
                "Không tìm thấy tài khoản Google khả dụng trên thiết bị này. " +
                    "Hãy đăng nhập Google trên máy hoặc dùng Email OTP.",
            )
        } catch (_: GetCredentialProviderConfigurationException) {
            AndroidGoogleSignInResult.Unavailable(
                "Thiết bị này chưa hỗ trợ Google Play Services cho Đăng nhập Google. Hãy dùng Email OTP.",
            )
        } catch (_: GetCredentialUnsupportedException) {
            AndroidGoogleSignInResult.Unavailable(
                "Thiết bị này chưa hỗ trợ Credential Manager cho Đăng nhập Google. Hãy dùng Email OTP.",
            )
        } catch (_: GetCredentialInterruptedException) {
            AndroidGoogleSignInResult.Failed("Quá trình đăng nhập Google bị gián đoạn. Hãy thử lại.")
        } catch (_: GoogleIdTokenParsingException) {
            AndroidGoogleSignInResult.Failed("Không thể đọc mã xác thực Google. Hãy thử lại.")
        } catch (_: GetCredentialException) {
            AndroidGoogleSignInResult.Failed(
                "Không thể đăng nhập Google lúc này. Hãy thử lại hoặc dùng Email OTP.",
            )
        } catch (_: Throwable) {
            AndroidGoogleSignInResult.Failed(
                "Không thể đăng nhập Google lúc này. Hãy thử lại hoặc dùng Email OTP.",
            )
        }
    }

    companion object {
        private const val RAW_NONCE_BYTES = 32
        private val secureRandom = SecureRandom()

        fun generateRawNonce(): String {
            val bytes = ByteArray(RAW_NONCE_BYTES)
            secureRandom.nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        fun sha256Hex(rawNonce: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(rawNonce.toByteArray(Charsets.UTF_8))
            return digest.joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        }
    }
}
