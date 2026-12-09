package com.wordway.android.ui

import com.wordway.android.platform.AndroidGoogleSignInResult
import com.wordway.shared.core.EmailOtpChallengeOutcome
import com.wordway.shared.core.MomentsAccountOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.moments.MomentAuthProvider

data class MomentsAuthNotice(
    val messageVi: String,
    val isError: Boolean = true,
)

sealed interface MomentsGoogleFlowResult {
    data class AccountOutcome(
        val outcome: MomentsAccountOutcome,
    ) : MomentsGoogleFlowResult

    data object Cancelled : MomentsGoogleFlowResult

    data class ProviderError(
        val messageVi: String,
    ) : MomentsGoogleFlowResult
}

sealed interface MomentsEmailOtpRequestResult {
    data class ChallengeOutcome(
        val outcome: EmailOtpChallengeOutcome,
    ) : MomentsEmailOtpRequestResult

    data class InvalidInput(
        val messageVi: String,
    ) : MomentsEmailOtpRequestResult
}

sealed interface MomentsEmailOtpSubmitResult {
    data class AccountOutcome(
        val outcome: MomentsAccountOutcome,
    ) : MomentsEmailOtpSubmitResult

    data class InvalidInput(
        val messageVi: String,
    ) : MomentsEmailOtpSubmitResult
}

/**
 * Pure Kotlin Android Moments auth coordinator routing both Google Credential Manager and
 * Email OTP through unified atomic find-or-create (`MomentsModule.signInWithProvider`, ADR-0012).
 */
object MomentsAuthCoordinator {
    suspend fun submitGoogle(
        core: WordwayCore,
        requestGoogleSignIn: suspend () -> AndroidGoogleSignInResult,
        displayName: String? = null,
    ): MomentsGoogleFlowResult =
        when (val googleResult = requestGoogleSignIn()) {
            AndroidGoogleSignInResult.Cancelled -> MomentsGoogleFlowResult.Cancelled
            is AndroidGoogleSignInResult.Unavailable ->
                MomentsGoogleFlowResult.ProviderError(googleResult.messageVi)
            is AndroidGoogleSignInResult.Failed ->
                MomentsGoogleFlowResult.ProviderError(googleResult.messageVi)
            is AndroidGoogleSignInResult.Success -> {
                val outcome =
                    core.moments.signInWithProvider(
                        provider = MomentAuthProvider.GOOGLE,
                        providerToken = googleResult.idToken,
                        providerNonce = googleResult.rawNonce,
                        displayName = displayName?.trim()?.takeIf { it.isNotEmpty() },
                    )
                MomentsGoogleFlowResult.AccountOutcome(outcome)
            }
        }

    suspend fun requestEmailOtp(
        core: WordwayCore,
        email: String,
    ): MomentsEmailOtpRequestResult {
        val normalizedEmail = email.trim()
        if (normalizedEmail.isEmpty() || !normalizedEmail.contains("@")) {
            return MomentsEmailOtpRequestResult.InvalidInput(
                messageVi = "Hãy nhập địa chỉ email hợp lệ để nhận mã 6 số.",
            )
        }
        return MomentsEmailOtpRequestResult.ChallengeOutcome(
            core.moments.requestEmailOtp(normalizedEmail),
        )
    }

    suspend fun submitEmailOtp(
        core: WordwayCore,
        email: String,
        code: String,
        challengeId: String?,
        displayName: String? = null,
    ): MomentsEmailOtpSubmitResult {
        val normalizedEmail = email.trim()
        val normalizedCode = code.trim()
        if (normalizedEmail.isEmpty() || !normalizedEmail.contains("@")) {
            return MomentsEmailOtpSubmitResult.InvalidInput(
                messageVi = "Hãy nhập địa chỉ email hợp lệ.",
            )
        }
        if (normalizedCode.length != 6 || !normalizedCode.all { it.isDigit() }) {
            return MomentsEmailOtpSubmitResult.InvalidInput(
                messageVi = "Hãy nhập đủ 6 chữ số từ email xác thực.",
            )
        }

        val encodedToken =
            core.moments.encodeEmailOtpToken(
                email = normalizedEmail,
                code = normalizedCode,
                challengeId = challengeId?.trim()?.takeIf { it.isNotEmpty() },
            )
        val outcome =
            core.moments.signInWithProvider(
                provider = MomentAuthProvider.EMAIL_OTP,
                providerToken = encodedToken,
                displayName = displayName?.trim()?.takeIf { it.isNotEmpty() },
            )
        return MomentsEmailOtpSubmitResult.AccountOutcome(outcome)
    }

    fun noticeForAccountOutcome(outcome: MomentsAccountOutcome): MomentsAuthNotice? =
        when (outcome) {
            is MomentsAccountOutcome.Connected -> null
            is MomentsAccountOutcome.AccountNotFound ->
                MomentsAuthNotice(messageVi = outcome.messageVi, isError = true)
            is MomentsAccountOutcome.AccountAlreadyExists ->
                MomentsAuthNotice(messageVi = outcome.messageVi, isError = true)
            is MomentsAccountOutcome.RateLimited ->
                MomentsAuthNotice(messageVi = outcome.messageVi, isError = true)
            is MomentsAccountOutcome.Unauthorized ->
                MomentsAuthNotice(messageVi = outcome.messageVi, isError = true)
            is MomentsAccountOutcome.Failed ->
                MomentsAuthNotice(messageVi = outcome.messageVi, isError = true)
        }
}
