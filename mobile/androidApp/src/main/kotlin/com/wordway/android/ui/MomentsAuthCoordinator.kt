package com.wordway.android.ui

import com.wordway.android.platform.AndroidGoogleSignInResult
import com.wordway.shared.core.EmailOtpChallengeOutcome
import com.wordway.shared.core.MomentsAccountOutcome
import com.wordway.shared.core.MomentsSignUpEligibilityOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.moments.MomentAuthProvider

enum class MomentsAuthTab(
    val labelVi: String,
) {
    SIGN_UP("Tạo tài khoản Moments (16+)"),
    SIGN_IN("Đăng nhập"),
}

enum class EmailOtpStep {
    ENTER_EMAIL,
    VERIFY_CODE,
}

data class MomentsAuthNotice(
    val messageVi: String,
    val isError: Boolean = true,
    val suggestedTab: MomentsAuthTab? = null,
)

sealed interface MomentsGoogleFlowResult {
    data class AccountOutcome(
        val outcome: MomentsAccountOutcome,
    ) : MomentsGoogleFlowResult

    data object Cancelled : MomentsGoogleFlowResult

    data class BlockedBeforeOAuth(
        val messageVi: String,
        val lockedUnder16: Boolean,
    ) : MomentsGoogleFlowResult

    data class ProviderError(
        val messageVi: String,
    ) : MomentsGoogleFlowResult
}

sealed interface MomentsEmailOtpRequestResult {
    data class ChallengeOutcome(
        val outcome: EmailOtpChallengeOutcome,
    ) : MomentsEmailOtpRequestResult

    data class BlockedBeforeOtp(
        val messageVi: String,
        val lockedUnder16: Boolean,
    ) : MomentsEmailOtpRequestResult
}

sealed interface MomentsEmailOtpSubmitResult {
    data class AccountOutcome(
        val outcome: MomentsAccountOutcome,
    ) : MomentsEmailOtpSubmitResult

    data class BlockedBeforeSubmit(
        val messageVi: String,
        val lockedUnder16: Boolean,
    ) : MomentsEmailOtpSubmitResult
}

/**
 * Pure Kotlin Android auth coordinator enforcing the pre-OAuth 16+ eligibility gate before
 * Google Credential Manager or Email OTP calls and mapping exhaustive [MomentsAccountOutcome]
 * results to Vietnamese notices and one-tap tab switch actions (ADR-0009).
 */
object MomentsAuthCoordinator {
    suspend fun submitGoogle(
        core: WordwayCore,
        tab: MomentsAuthTab,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
        requestGoogleSignIn: suspend () -> AndroidGoogleSignInResult,
    ): MomentsGoogleFlowResult {
        if (tab == MomentsAuthTab.SIGN_UP) {
            when (
                val eligibility =
                    core.moments.validateSignUpEligibility(
                        displayName = displayName,
                        dateOfBirth = dateOfBirth,
                        ageAttested16Plus = ageAttested16Plus,
                    )
            ) {
                MomentsSignUpEligibilityOutcome.Eligible -> Unit
                is MomentsSignUpEligibilityOutcome.LockedUnder16 ->
                    return MomentsGoogleFlowResult.BlockedBeforeOAuth(
                        messageVi = eligibility.messageVi,
                        lockedUnder16 = true,
                    )
                is MomentsSignUpEligibilityOutcome.InvalidInput ->
                    return MomentsGoogleFlowResult.BlockedBeforeOAuth(
                        messageVi = eligibility.messageVi,
                        lockedUnder16 = false,
                    )
            }
        }

        return when (val googleResult = requestGoogleSignIn()) {
            AndroidGoogleSignInResult.Cancelled -> MomentsGoogleFlowResult.Cancelled
            is AndroidGoogleSignInResult.Unavailable ->
                MomentsGoogleFlowResult.ProviderError(googleResult.messageVi)
            is AndroidGoogleSignInResult.Failed ->
                MomentsGoogleFlowResult.ProviderError(googleResult.messageVi)
            is AndroidGoogleSignInResult.Success -> {
                val outcome =
                    when (tab) {
                        MomentsAuthTab.SIGN_UP ->
                            core.moments.createAccount(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = googleResult.idToken,
                                displayName = displayName,
                                dateOfBirth = dateOfBirth,
                                ageAttested16Plus = ageAttested16Plus,
                                providerNonce = googleResult.rawNonce,
                            )
                        MomentsAuthTab.SIGN_IN ->
                            core.moments.signInAccount(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = googleResult.idToken,
                                providerNonce = googleResult.rawNonce,
                            )
                    }
                MomentsGoogleFlowResult.AccountOutcome(outcome)
            }
        }
    }

    suspend fun requestEmailOtp(
        core: WordwayCore,
        tab: MomentsAuthTab,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
        email: String,
    ): MomentsEmailOtpRequestResult {
        if (tab == MomentsAuthTab.SIGN_UP) {
            when (
                val eligibility =
                    core.moments.validateSignUpEligibility(
                        displayName = displayName,
                        dateOfBirth = dateOfBirth,
                        ageAttested16Plus = ageAttested16Plus,
                    )
            ) {
                MomentsSignUpEligibilityOutcome.Eligible -> Unit
                is MomentsSignUpEligibilityOutcome.LockedUnder16 ->
                    return MomentsEmailOtpRequestResult.BlockedBeforeOtp(
                        messageVi = eligibility.messageVi,
                        lockedUnder16 = true,
                    )
                is MomentsSignUpEligibilityOutcome.InvalidInput ->
                    return MomentsEmailOtpRequestResult.BlockedBeforeOtp(
                        messageVi = eligibility.messageVi,
                        lockedUnder16 = false,
                    )
            }
        }

        val normalizedEmail = email.trim()
        if (normalizedEmail.isEmpty() || !normalizedEmail.contains("@")) {
            return MomentsEmailOtpRequestResult.BlockedBeforeOtp(
                messageVi = "Hãy nhập địa chỉ email hợp lệ để nhận mã 6 số.",
                lockedUnder16 = false,
            )
        }

        return MomentsEmailOtpRequestResult.ChallengeOutcome(
            core.moments.requestEmailOtp(normalizedEmail),
        )
    }

    suspend fun submitEmailOtp(
        core: WordwayCore,
        tab: MomentsAuthTab,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
        email: String,
        code: String,
        challengeId: String?,
    ): MomentsEmailOtpSubmitResult {
        if (tab == MomentsAuthTab.SIGN_UP) {
            when (
                val eligibility =
                    core.moments.validateSignUpEligibility(
                        displayName = displayName,
                        dateOfBirth = dateOfBirth,
                        ageAttested16Plus = ageAttested16Plus,
                    )
            ) {
                MomentsSignUpEligibilityOutcome.Eligible -> Unit
                is MomentsSignUpEligibilityOutcome.LockedUnder16 ->
                    return MomentsEmailOtpSubmitResult.BlockedBeforeSubmit(
                        messageVi = eligibility.messageVi,
                        lockedUnder16 = true,
                    )
                is MomentsSignUpEligibilityOutcome.InvalidInput ->
                    return MomentsEmailOtpSubmitResult.BlockedBeforeSubmit(
                        messageVi = eligibility.messageVi,
                        lockedUnder16 = false,
                    )
            }
        }

        val normalizedEmail = email.trim()
        val normalizedCode = code.trim()
        if (normalizedEmail.isEmpty() || !normalizedEmail.contains("@")) {
            return MomentsEmailOtpSubmitResult.BlockedBeforeSubmit(
                messageVi = "Hãy nhập địa chỉ email hợp lệ.",
                lockedUnder16 = false,
            )
        }
        if (normalizedCode.length != 6 || !normalizedCode.all { it.isDigit() }) {
            return MomentsEmailOtpSubmitResult.BlockedBeforeSubmit(
                messageVi = "Hãy nhập đủ 6 chữ số từ email xác thực.",
                lockedUnder16 = false,
            )
        }

        val encodedToken =
            core.moments.encodeEmailOtpToken(
                email = normalizedEmail,
                code = normalizedCode,
                challengeId = challengeId?.trim()?.takeIf { it.isNotEmpty() },
            )
        val outcome =
            when (tab) {
                MomentsAuthTab.SIGN_UP ->
                    core.moments.createAccount(
                        provider = MomentAuthProvider.EMAIL_OTP,
                        providerToken = encodedToken,
                        displayName = displayName,
                        dateOfBirth = dateOfBirth,
                        ageAttested16Plus = ageAttested16Plus,
                    )
                MomentsAuthTab.SIGN_IN ->
                    core.moments.signInAccount(
                        provider = MomentAuthProvider.EMAIL_OTP,
                        providerToken = encodedToken,
                    )
            }
        return MomentsEmailOtpSubmitResult.AccountOutcome(outcome)
    }

    fun noticeForAccountOutcome(outcome: MomentsAccountOutcome): MomentsAuthNotice? =
        when (outcome) {
            is MomentsAccountOutcome.Connected -> null
            is MomentsAccountOutcome.AccountNotFound ->
                MomentsAuthNotice(
                    messageVi = outcome.messageVi,
                    isError = true,
                    suggestedTab = MomentsAuthTab.SIGN_UP,
                )
            is MomentsAccountOutcome.AccountAlreadyExists ->
                MomentsAuthNotice(
                    messageVi = outcome.messageVi,
                    isError = true,
                    suggestedTab = MomentsAuthTab.SIGN_IN,
                )
            is MomentsAccountOutcome.AgeGateUnder16 ->
                MomentsAuthNotice(
                    messageVi = outcome.messageVi,
                    isError = true,
                )
            is MomentsAccountOutcome.RateLimited ->
                MomentsAuthNotice(
                    messageVi = outcome.messageVi,
                    isError = true,
                )
            is MomentsAccountOutcome.Unauthorized ->
                MomentsAuthNotice(
                    messageVi = outcome.messageVi,
                    isError = true,
                )
            is MomentsAccountOutcome.Failed ->
                MomentsAuthNotice(
                    messageVi = outcome.messageVi,
                    isError = true,
                )
        }
}
