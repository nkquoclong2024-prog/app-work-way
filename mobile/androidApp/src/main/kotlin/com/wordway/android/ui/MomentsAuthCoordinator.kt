package com.wordway.android.ui

import com.wordway.android.platform.AndroidGoogleSignInResult
import com.wordway.shared.core.EmailOtpChallengeOutcome
import com.wordway.shared.core.MomentsAccountOutcome
import com.wordway.shared.core.MomentsSignUpEligibilityOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.moments.MomentAuthProvider
import java.util.Locale

enum class MomentsAuthTab(
    val labelVi: String,
    val shortTabLabelVi: String,
) {
    SIGN_UP(
        labelVi = "Tạo tài khoản Moments (16+)",
        shortTabLabelVi = "Đăng ký (16+)",
    ),
    SIGN_IN(
        labelVi = "Đăng nhập",
        shortTabLabelVi = "Đăng nhập",
    ),
}

/**
 * Formats separate Vietnamese numeric day / month / year fields into canonical ISO `YYYY-MM-DD`,
 * validating real calendar dates including leap years (`ADR-0011`). Returns `null` when invalid.
 */
fun formatDateOfBirthIso(
    day: String,
    month: String,
    year: String,
): String? {
    val dText = day.trim()
    val mText = month.trim()
    val yText = year.trim()
    if (dText.isEmpty() || mText.isEmpty() || yText.length != 4) return null
    if (!dText.all { it.isDigit() } || !mText.all { it.isDigit() } || !yText.all { it.isDigit() }) {
        return null
    }
    val d = dText.toIntOrNull() ?: return null
    val m = mText.toIntOrNull() ?: return null
    val y = yText.toIntOrNull() ?: return null
    if (y !in 1900..2100 || m !in 1..12) return null
    val isLeapYear = (y % 4 == 0 && y % 100 != 0) || (y % 400 == 0)
    val maxDay =
        when (m) {
            1, 3, 5, 7, 8, 10, 12 -> 31
            4, 6, 9, 11 -> 30
            2 -> if (isLeapYear) 29 else 28
            else -> return null
        }
    if (d !in 1..maxDay) return null
    return String.format(Locale.US, "%04d-%02d-%02d", y, m, d)
}

data class MomentsAuthDraft(
    val tab: MomentsAuthTab,
    val displayName: String = "",
    val dateOfBirth: String = "",
    val ageAttested16Plus: Boolean = false,
)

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

private data class SignUpEligibilityBlocker(
    val messageVi: String,
    val lockedUnder16: Boolean,
)

/**
 * Pure Kotlin Android auth coordinator enforcing the pre-OAuth 16+ eligibility gate before
 * Google Credential Manager or Email OTP calls and mapping exhaustive [MomentsAccountOutcome]
 * results to Vietnamese notices and one-tap tab switch actions (ADR-0009).
 */
object MomentsAuthCoordinator {
    private suspend fun ensureSignUpEligibleIfNeeded(
        core: WordwayCore,
        draft: MomentsAuthDraft,
    ): SignUpEligibilityBlocker? {
        if (draft.tab != MomentsAuthTab.SIGN_UP) return null
        return when (
            val eligibility =
                core.moments.validateSignUpEligibility(
                    displayName = draft.displayName,
                    dateOfBirth = draft.dateOfBirth,
                    ageAttested16Plus = draft.ageAttested16Plus,
                )
        ) {
            MomentsSignUpEligibilityOutcome.Eligible -> null
            is MomentsSignUpEligibilityOutcome.LockedUnder16 ->
                SignUpEligibilityBlocker(
                    messageVi = eligibility.messageVi,
                    lockedUnder16 = true,
                )
            is MomentsSignUpEligibilityOutcome.InvalidInput ->
                SignUpEligibilityBlocker(
                    messageVi = eligibility.messageVi,
                    lockedUnder16 = false,
                )
        }
    }

    suspend fun submitGoogle(
        core: WordwayCore,
        draft: MomentsAuthDraft,
        requestGoogleSignIn: suspend () -> AndroidGoogleSignInResult,
    ): MomentsGoogleFlowResult {
        ensureSignUpEligibleIfNeeded(core, draft)?.let { blocker ->
            return MomentsGoogleFlowResult.BlockedBeforeOAuth(
                messageVi = blocker.messageVi,
                lockedUnder16 = blocker.lockedUnder16,
            )
        }

        return when (val googleResult = requestGoogleSignIn()) {
            AndroidGoogleSignInResult.Cancelled -> MomentsGoogleFlowResult.Cancelled
            is AndroidGoogleSignInResult.Unavailable ->
                MomentsGoogleFlowResult.ProviderError(googleResult.messageVi)
            is AndroidGoogleSignInResult.Failed ->
                MomentsGoogleFlowResult.ProviderError(googleResult.messageVi)
            is AndroidGoogleSignInResult.Success -> {
                val outcome =
                    when (draft.tab) {
                        MomentsAuthTab.SIGN_UP ->
                            core.moments.createAccount(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = googleResult.idToken,
                                displayName = draft.displayName,
                                dateOfBirth = draft.dateOfBirth,
                                ageAttested16Plus = draft.ageAttested16Plus,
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
        draft: MomentsAuthDraft,
        email: String,
    ): MomentsEmailOtpRequestResult {
        ensureSignUpEligibleIfNeeded(core, draft)?.let { blocker ->
            return MomentsEmailOtpRequestResult.BlockedBeforeOtp(
                messageVi = blocker.messageVi,
                lockedUnder16 = blocker.lockedUnder16,
            )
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
        draft: MomentsAuthDraft,
        email: String,
        code: String,
        challengeId: String?,
    ): MomentsEmailOtpSubmitResult {
        ensureSignUpEligibleIfNeeded(core, draft)?.let { blocker ->
            return MomentsEmailOtpSubmitResult.BlockedBeforeSubmit(
                messageVi = blocker.messageVi,
                lockedUnder16 = blocker.lockedUnder16,
            )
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
            when (draft.tab) {
                MomentsAuthTab.SIGN_UP ->
                    core.moments.createAccount(
                        provider = MomentAuthProvider.EMAIL_OTP,
                        providerToken = encodedToken,
                        displayName = draft.displayName,
                        dateOfBirth = draft.dateOfBirth,
                        ageAttested16Plus = draft.ageAttested16Plus,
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
