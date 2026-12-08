package com.wordway.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.platform.AndroidGoogleSignInResult
import com.wordway.android.platform.AndroidPrivacyBlurProcessor
import com.wordway.android.platform.PrivacyBlurOutcome
import com.wordway.shared.core.BlockSenderActionOutcome
import com.wordway.shared.core.CircleFriendOutcome
import com.wordway.shared.core.DeleteMomentsAccountOutcome
import com.wordway.shared.core.DirectMomentSendOutcome
import com.wordway.shared.core.DiscoverFeedOutcome
import com.wordway.shared.core.DiscoverToggleOutcome
import com.wordway.shared.core.EmailOtpChallengeOutcome
import com.wordway.shared.core.FriendInviteOutcome
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.MomentReportOutcome
import com.wordway.shared.core.MomentsAccountOutcome
import com.wordway.shared.core.MomentsActionOutcome
import com.wordway.shared.core.MomentsInboxOutcome
import com.wordway.shared.core.PublishPublicMomentOutcome
import com.wordway.shared.core.RetryPendingMomentsOutcome
import com.wordway.shared.core.SaveDiscoverActionOutcome
import com.wordway.shared.core.SaveReceivedMomentOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.moments.CachedMoment
import com.wordway.shared.core.moments.CircleFriend
import com.wordway.shared.core.moments.DirectMomentTtl
import com.wordway.shared.core.moments.DiscoverMoment
import com.wordway.shared.core.moments.MomentModerationStatus
import com.wordway.shared.core.moments.MomentReportReason
import com.wordway.shared.core.moments.MomentVisibility
import com.wordway.shared.core.moments.SeenMomentReason
import com.wordway.shared.core.moments.SentMomentItem
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class MomentsSection(
    val labelVi: String,
) {
    CIRCLE("Bạn bè"),
    DISCOVER("Khám phá"),
}

private enum class MomentsSheet {
    NONE,
    SEND,
    FRIENDS,
    SETTINGS,
}

@Composable
fun MomentsScreen(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    privacyBlurProcessor: AndroidPrivacyBlurProcessor,
    onRequestGoogleSignIn: suspend () -> AndroidGoogleSignInResult = {
        AndroidGoogleSignInResult.Unavailable(
            "Đăng nhập Google chưa được cấu hình trên bản dựng này. Hãy dùng Email OTP để tiếp tục.",
        )
    },
    preselectedCardId: String? = null,
    onConsumePreselectedCard: () -> Unit = {},
    initialAuthTab: MomentsAuthTab? = null,
    onConsumeInitialAuthTab: () -> Unit = {},
    onOpenCamera: () -> Unit = {},
    onOpenPlay: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val momentsState by core.moments.state.collectAsState()
    val cardsState by core.cards.state.collectAsState()
    val account = momentsState.account
    var section by remember { mutableStateOf(MomentsSection.CIRCLE) }
    var activeSheet by remember { mutableStateOf(MomentsSheet.NONE) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var isProcessingPrivacyBlur by remember { mutableStateOf(false) }

    // Two-tab native auth onboarding state (shown only when !account.isSignedIn)
    var authTab by remember { mutableStateOf(initialAuthTab ?: MomentsAuthTab.SIGN_UP) }
    var displayName by remember { mutableStateOf("") }
    var dobDay by remember { mutableStateOf("") }
    var dobMonth by remember { mutableStateOf("") }
    var dobYear by remember { mutableStateOf("") }
    var attested16Plus by remember { mutableStateOf(false) }
    var otpEmail by remember { mutableStateOf("") }
    var otpCode by remember { mutableStateOf("") }
    var otpChallengeId by remember { mutableStateOf<String?>(null) }
    var otpSent by remember { mutableStateOf(false) }
    var otpResendCooldownSeconds by remember { mutableIntStateOf(0) }
    var isAuthBusy by remember { mutableStateOf(false) }
    var authNotice by remember { mutableStateOf<MomentsAuthNotice?>(null) }

    LaunchedEffect(initialAuthTab) {
        if (initialAuthTab != null) {
            authTab = initialAuthTab
            authNotice = null
            onConsumeInitialAuthTab()
        }
    }

    LaunchedEffect(otpResendCooldownSeconds) {
        if (otpResendCooldownSeconds > 0) {
            delay(1_000L)
            otpResendCooldownSeconds = (otpResendCooldownSeconds - 1).coerceAtLeast(0)
        }
    }

    fun handleAccountOutcome(outcome: MomentsAccountOutcome) {
        when (outcome) {
            is MomentsAccountOutcome.Connected -> {
                displayName = ""
                dobDay = ""
                dobMonth = ""
                dobYear = ""
                attested16Plus = false
                otpEmail = ""
                otpCode = ""
                otpChallengeId = null
                otpSent = false
                otpResendCooldownSeconds = 0
                authNotice = null
                statusBanner = "Đã kết nối Moments cho ${outcome.account.displayName}."
            }
            is MomentsAccountOutcome.RateLimited -> {
                outcome.retryAfterSeconds?.takeIf { it > 0 }?.let { seconds ->
                    otpResendCooldownSeconds = maxOf(otpResendCooldownSeconds, seconds)
                }
                authNotice = MomentsAuthCoordinator.noticeForAccountOutcome(outcome)
            }
            is MomentsAccountOutcome.AccountNotFound,
            is MomentsAccountOutcome.AccountAlreadyExists,
            is MomentsAccountOutcome.AgeGateUnder16,
            is MomentsAccountOutcome.Unauthorized,
            is MomentsAccountOutcome.Failed,
            -> {
                authNotice = MomentsAuthCoordinator.noticeForAccountOutcome(outcome)
            }
        }
    }

    // Feed filter + composer state
    var filterFriendId by remember { mutableStateOf<String?>(null) }
    var inviteCodeInput by remember { mutableStateOf("") }
    var shareVisibility by remember { mutableStateOf(MomentVisibility.DIRECT) }
    var selectedCardId by remember(preselectedCardId) { mutableStateOf(preselectedCardId) }
    var selectedFriendIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedTtl by remember { mutableStateOf(DirectMomentTtl.DAYS_7) }
    var applyPrivacyBlur by remember { mutableStateOf(true) }
    var showAdvancedSendOptions by remember { mutableStateOf(false) }
    var safetyActionMoment by remember { mutableStateOf<CachedMoment?>(null) }
    var showDeleteAccountConfirm by remember { mutableStateOf(false) }

    val eligibleCards =
        remember(cardsState.activeTrackId, cardsState.revision, shareVisibility) {
            core.cards.momentEligibleCards(publicOnly = shareVisibility == MomentVisibility.PUBLIC)
        }

    // Auto-open Send sheet when deep-linked from Collection ("Gửi Moments")
    LaunchedEffect(preselectedCardId, account.isSignedIn) {
        if (preselectedCardId != null && account.isSignedIn) {
            selectedCardId = preselectedCardId
            shareVisibility = MomentVisibility.DIRECT
            activeSheet = MomentsSheet.SEND
            onConsumePreselectedCard()
        }
    }

    LaunchedEffect(eligibleCards, preselectedCardId) {
        val preferred = preselectedCardId?.takeIf { id -> eligibleCards.any { it.id == id } }
        when {
            preferred != null -> selectedCardId = preferred
            selectedCardId == null || eligibleCards.none { it.id == selectedCardId } ->
                selectedCardId = eligibleCards.firstOrNull()?.id
        }
    }

    // Smart default: auto-select friend if user only has 1 friend so sending is 1-tap
    LaunchedEffect(momentsState.circleFriends) {
        val validIds = momentsState.circleFriends.map { it.accountId }.toSet()
        val pruned = selectedFriendIds.intersect(validIds)
        selectedFriendIds =
            if (pruned.isEmpty() && momentsState.circleFriends.size == 1) {
                setOf(momentsState.circleFriends.first().accountId)
            } else {
                pruned
            }
        if (filterFriendId != null && filterFriendId !in validIds) {
            filterFriendId = null
        }
    }

    LaunchedEffect(account.isSignedIn) {
        if (account.isSignedIn) {
            core.moments.refreshInbox()
            core.moments.listSentMoments()
            if (account.discoverEnabled && momentsState.discoverFeed.isEmpty()) {
                core.moments.refreshDiscoverFeed()
            }
        }
    }

    fun syncMoments() {
        scope.launch {
            val inboxRes = core.moments.refreshInbox()
            core.moments.listSentMoments()
            statusBanner =
                when (inboxRes) {
                    is MomentsInboxOutcome.Loaded -> "Đã đồng bộ Moments mới nhất."
                    is MomentsInboxOutcome.Failed -> inboxRes.messageVi
                }
        }
    }

    val visibleInboxMoments =
        remember(momentsState.inboxMoments, filterFriendId) {
            val fid = filterFriendId
            if (fid == null) {
                momentsState.inboxMoments
            } else {
                momentsState.inboxMoments.filter { it.senderAccountId == fid }
            }
        }

    val isUnauthenticatedCanvas = !account.isSignedIn && !account.ageGateLockedUnder16
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(if (isUnauthenticatedCanvas) WordwayColors.CanvasCream else WordwayColors.SunlitCream),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding =
                PaddingValues(
                    start = if (isUnauthenticatedCanvas) 20.dp else 16.dp,
                    end = if (isUnauthenticatedCanvas) 20.dp else 16.dp,
                    top = 14.dp,
                    bottom = if (account.isSignedIn && section == MomentsSection.CIRCLE) 96.dp else 28.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Compact Header (shown when signed in or under-16 locked; unauthenticated auth canvas renders its own hero)
            if (!isUnauthenticatedCanvas) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Moments",
                            style = WordwayDesign.typography.headlineLarge.copy(fontSize = 28.sp),
                            color = WordwayColors.InkPrimary,
                        )
                        if (account.isSignedIn) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // Circle Friends pill button
                                Box(
                                    modifier =
                                        Modifier
                                            .heightIn(min = 44.dp)
                                            .clip(RoundedCornerShape(20.dp))
                                            .background(WordwayColors.SurfaceElevated)
                                            .border(1.5.dp, WordwayColors.BorderCrisp, RoundedCornerShape(20.dp))
                                            .clickable { activeSheet = MomentsSheet.FRIENDS }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        WordwayIcon(
                                            glyph = WordwayIconGlyph.PLUS,
                                            tint = WordwayColors.ActionOrangePrimary,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        WordwayText(
                                            text = "${account.circleCount}/${account.circleLimit} bạn",
                                            style =
                                                WordwayDesign.typography.labelChip.copy(
                                                    fontFeatureSettings = "tnum",
                                                ),
                                            color = WordwayColors.InkPrimary,
                                        )
                                    }
                                }
                                // Compact Settings icon button (tucks away Discover toggle, Sent history, Delete account)
                                WordwayIconButton(
                                    glyph = WordwayIconGlyph.SETTINGS,
                                    onClick = { activeSheet = MomentsSheet.SETTINGS },
                                    size = 44.dp,
                                    cornerRadius = 14.dp,
                                    contentDescription = "Cài đặt Moments",
                                )
                            }
                        }
                    }
                }
            }

            statusBanner?.let { message ->
                item {
                    WordwayNoticeBanner(
                        text = message,
                        actionLabel = "Đóng",
                        onAction = { statusBanner = null },
                    )
                }
            }

            if (account.ageGateLockedUnder16) {
                item {
                    MomentsUnder16Card(
                        onOpenCamera = onOpenCamera,
                        onOpenPlay = onOpenPlay,
                    )
                }
            } else if (!account.isSignedIn) {
                item {
                    val formattedDob = formatDateOfBirthIso(dobDay, dobMonth, dobYear)
                    val authDraft =
                        MomentsAuthDraft(
                            tab = authTab,
                            displayName = displayName,
                            dateOfBirth = formattedDob.orEmpty(),
                            ageAttested16Plus = attested16Plus,
                        )
                    MomentsAuthCanvas(
                        state =
                            MomentsOnboardingState(
                                draft = authDraft,
                                dobDay = dobDay,
                                dobMonth = dobMonth,
                                dobYear = dobYear,
                                otpEmail = otpEmail,
                                otpCode = otpCode,
                                otpSent = otpSent,
                                otpResendCooldownSeconds = otpResendCooldownSeconds,
                                isAuthBusy = isAuthBusy,
                                authNotice = authNotice,
                            ),
                        actions =
                            MomentsOnboardingActions(
                                onSelectAuthTab = { nextTab ->
                                    authTab = nextTab
                                    authNotice = null
                                },
                                onDisplayNameChange = { displayName = it },
                                onDobDayChange = { raw -> dobDay = raw.filter { it.isDigit() }.take(2) },
                                onDobMonthChange = { raw -> dobMonth = raw.filter { it.isDigit() }.take(2) },
                                onDobYearChange = { raw -> dobYear = raw.filter { it.isDigit() }.take(4) },
                                onAttestedChange = { attested16Plus = it },
                                onDismissAuthNotice = { authNotice = null },
                                onContinueWithGoogle = {
                                    if (isAuthBusy) return@MomentsOnboardingActions
                                    if (authTab == MomentsAuthTab.SIGN_UP && formattedDob == null) {
                                        authNotice =
                                            MomentsAuthNotice(
                                                messageVi =
                                                    "Hãy nhập ngày, tháng, năm sinh hợp lệ (VD: 05 / 09 / 2002).",
                                                isError = true,
                                            )
                                        return@MomentsOnboardingActions
                                    }
                                    scope.launch {
                                        isAuthBusy = true
                                        authNotice = null
                                        try {
                                            when (
                                                val res =
                                                    MomentsAuthCoordinator.submitGoogle(
                                                        core = core,
                                                        draft = authDraft,
                                                        requestGoogleSignIn = onRequestGoogleSignIn,
                                                    )
                                            ) {
                                                MomentsGoogleFlowResult.Cancelled -> Unit
                                                is MomentsGoogleFlowResult.BlockedBeforeOAuth ->
                                                    authNotice =
                                                        MomentsAuthNotice(messageVi = res.messageVi, isError = true)
                                                is MomentsGoogleFlowResult.ProviderError ->
                                                    authNotice =
                                                        MomentsAuthNotice(messageVi = res.messageVi, isError = true)
                                                is MomentsGoogleFlowResult.AccountOutcome ->
                                                    handleAccountOutcome(res.outcome)
                                            }
                                        } finally {
                                            isAuthBusy = false
                                        }
                                    }
                                },
                                onOtpEmailChange = { nextEmail ->
                                    if (nextEmail.trim() != otpEmail.trim()) {
                                        otpChallengeId = null
                                        otpSent = false
                                    }
                                    otpEmail = nextEmail
                                },
                                onOtpCodeChange = { raw -> otpCode = raw.filter { it.isDigit() }.take(6) },
                                onRequestEmailOtp = {
                                    if (isAuthBusy || otpResendCooldownSeconds > 0) return@MomentsOnboardingActions
                                    if (authTab == MomentsAuthTab.SIGN_UP && formattedDob == null) {
                                        authNotice =
                                            MomentsAuthNotice(
                                                messageVi =
                                                    "Hãy nhập ngày, tháng, năm sinh hợp lệ (VD: 05 / 09 / 2002).",
                                                isError = true,
                                            )
                                        return@MomentsOnboardingActions
                                    }
                                    scope.launch {
                                        isAuthBusy = true
                                        authNotice = null
                                        try {
                                            when (
                                                val res =
                                                    MomentsAuthCoordinator.requestEmailOtp(
                                                        core = core,
                                                        draft = authDraft,
                                                        email = otpEmail,
                                                    )
                                            ) {
                                                is MomentsEmailOtpRequestResult.BlockedBeforeOtp ->
                                                    authNotice =
                                                        MomentsAuthNotice(messageVi = res.messageVi, isError = true)
                                                is MomentsEmailOtpRequestResult.ChallengeOutcome ->
                                                    when (val outcome = res.outcome) {
                                                        is EmailOtpChallengeOutcome.Sent -> {
                                                            otpChallengeId = outcome.challengeId
                                                            otpSent = true
                                                            otpResendCooldownSeconds = 60
                                                            authNotice =
                                                                MomentsAuthNotice(
                                                                    messageVi =
                                                                        "Đã gửi mã 6 số tới ${otpEmail.trim()}. " +
                                                                            "Hãy kiểm tra hộp thư.",
                                                                    isError = false,
                                                                )
                                                        }
                                                        is EmailOtpChallengeOutcome.RateLimited -> {
                                                            val retrySec =
                                                                outcome.retryAfterSeconds?.takeIf { it > 0 }
                                                            if (retrySec != null) {
                                                                otpResendCooldownSeconds =
                                                                    maxOf(otpResendCooldownSeconds, retrySec)
                                                            }
                                                            authNotice =
                                                                MomentsAuthNotice(
                                                                    messageVi = outcome.messageVi,
                                                                    isError = true,
                                                                )
                                                        }
                                                        is EmailOtpChallengeOutcome.Failed ->
                                                            authNotice =
                                                                MomentsAuthNotice(
                                                                    messageVi = outcome.messageVi,
                                                                    isError = true,
                                                                )
                                                    }
                                            }
                                        } finally {
                                            isAuthBusy = false
                                        }
                                    }
                                },
                                onSubmitEmailOtp = {
                                    if (isAuthBusy) return@MomentsOnboardingActions
                                    if (authTab == MomentsAuthTab.SIGN_UP && formattedDob == null) {
                                        authNotice =
                                            MomentsAuthNotice(
                                                messageVi =
                                                    "Hãy nhập ngày, tháng, năm sinh hợp lệ (VD: 05 / 09 / 2002).",
                                                isError = true,
                                            )
                                        return@MomentsOnboardingActions
                                    }
                                    scope.launch {
                                        isAuthBusy = true
                                        authNotice = null
                                        try {
                                            when (
                                                val res =
                                                    MomentsAuthCoordinator.submitEmailOtp(
                                                        core = core,
                                                        draft = authDraft,
                                                        email = otpEmail,
                                                        code = otpCode,
                                                        challengeId = otpChallengeId,
                                                    )
                                            ) {
                                                is MomentsEmailOtpSubmitResult.BlockedBeforeSubmit ->
                                                    authNotice =
                                                        MomentsAuthNotice(messageVi = res.messageVi, isError = true)
                                                is MomentsEmailOtpSubmitResult.AccountOutcome ->
                                                    handleAccountOutcome(res.outcome)
                                            }
                                        } finally {
                                            isAuthBusy = false
                                        }
                                    }
                                },
                            ),
                    )
                }
            } else {
                // 2. Clean 2-tab Segmented Bar (Bạn bè | Khám phá)
                item {
                    WordwaySegmentedBar(
                        options = MomentsSection.entries.map { it.labelVi },
                        selectedIndex = if (section == MomentsSection.CIRCLE) 0 else 1,
                        onSelectIndex = { idx ->
                            section = if (idx == 0) MomentsSection.CIRCLE else MomentsSection.DISCOVER
                        },
                    )
                }

                if (momentsState.pendingSends.isNotEmpty()) {
                    item {
                        WordwayNoticeBanner(
                            text = "${momentsState.pendingSends.size} thẻ đang chờ gửi khi có mạng",
                            actionLabel = "Thử lại",
                            onAction = {
                                scope.launch {
                                    when (val res = core.moments.retryPendingMoments()) {
                                        is RetryPendingMomentsOutcome.Drained ->
                                            statusBanner = "Đã gửi lại ${res.result.sentCount} thẻ."
                                        is RetryPendingMomentsOutcome.Failed ->
                                            statusBanner = res.messageVi
                                    }
                                }
                            },
                        )
                    }
                }

                if (section == MomentsSection.CIRCLE) {
                    // 3. Compact horizontal friend avatar filter strip
                    item {
                        FriendFilterStrip(
                            friends = momentsState.circleFriends,
                            selectedFriendId = filterFriendId,
                            onSelectFriend = { filterFriendId = it },
                            onOpenFriendsSheet = { activeSheet = MomentsSheet.FRIENDS },
                            onSync = { syncMoments() },
                        )
                    }

                    // 4. Photo-first Moments Feed (immediately visible above the fold!)
                    if (visibleInboxMoments.isEmpty()) {
                        item {
                            MomentsEmptyFeedCard(
                                friends = momentsState.circleFriends,
                                hasFilter = filterFriendId != null,
                                hasEligibleCards = eligibleCards.isNotEmpty(),
                                onClearFilter = { filterFriendId = null },
                                onInviteFriends = { activeSheet = MomentsSheet.FRIENDS },
                                onOpenSendSheet = {
                                    shareVisibility = MomentVisibility.DIRECT
                                    activeSheet = MomentsSheet.SEND
                                },
                                onOpenCamera = onOpenCamera,
                            )
                        }
                    } else {
                        items(visibleInboxMoments, key = { it.momentId }) { moment ->
                            MomentPhotoFeedCard(
                                moment = moment,
                                onSpeak = {
                                    val lang = LanguageCode.fromIsoCode(moment.targetLanguage.isoCode)
                                    scope.launch { ttsOrchestrator.speakText(moment.term, lang, slow = false) }
                                },
                                onSave = {
                                    scope.launch {
                                        when (
                                            val res =
                                                core.moments.saveReceivedMomentAsCard(
                                                    momentId = moment.momentId,
                                                    createMissingTrack = false,
                                                )
                                        ) {
                                            is SaveReceivedMomentOutcome.Saved ->
                                                statusBanner = "Đã lưu thẻ '${res.card.term}'."
                                            is SaveReceivedMomentOutcome.DuplicateFound ->
                                                statusBanner = "Thẻ đã có trong Bộ sưu tập."
                                            is SaveReceivedMomentOutcome.TrackRequired -> Unit
                                            is SaveReceivedMomentOutcome.Failed ->
                                                statusBanner = res.messageVi
                                        }
                                    }
                                },
                                onOpenSafety = { safetyActionMoment = moment },
                            )
                        }
                    }
                } else {
                    // DISCOVER TAB — pure card stack, zero settings clutter on top!
                    if (!account.discoverEnabled) {
                        item {
                            DiscoverOptInEmptyCard(
                                onEnableDiscover = {
                                    scope.launch {
                                        when (val res = core.moments.setDiscoverEnabled(true)) {
                                            is DiscoverToggleOutcome.Updated -> {
                                                statusBanner =
                                                    when (val feedRes = core.moments.refreshDiscoverFeed()) {
                                                        is DiscoverFeedOutcome.Loaded ->
                                                            "Đã bật Khám phá (${feedRes.feedState.items.size} thẻ)."
                                                        is DiscoverFeedOutcome.Failed ->
                                                            feedRes.messageVi
                                                    }
                                            }
                                            is DiscoverToggleOutcome.Failed ->
                                                statusBanner = res.messageVi
                                        }
                                    }
                                },
                            )
                        }
                    } else if (momentsState.discoverFeed.isEmpty()) {
                        item {
                            WordwayCard(
                                cornerRadius = 24.dp,
                                contentPadding = PaddingValues(20.dp),
                                showBottomLip = true,
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    WordwayMascotView(
                                        pose = WordwayMascotPose.EXPLORE,
                                        height = 104.dp,
                                        animated = true,
                                        showShadow = false,
                                    )
                                    WordwayText(
                                        text =
                                            momentsState.discoverExhaustedNoticeVi
                                                ?: "Bạn đã xem hết thẻ mới hôm nay",
                                        style = WordwayDesign.typography.titleMedium,
                                        textAlign = TextAlign.Center,
                                    )
                                    WordwayPrimaryButton(
                                        text = "Tải thêm thẻ mới",
                                        icon = WordwayIconGlyph.REFRESH,
                                        tone = WordwayButtonTone.TANGERINE,
                                        compact = true,
                                        onClick = {
                                            scope.launch {
                                                statusBanner =
                                                    when (val feedRes = core.moments.refreshDiscoverFeed()) {
                                                        is DiscoverFeedOutcome.Loaded ->
                                                            "Đã tải ${feedRes.feedState.items.size} thẻ mới."
                                                        is DiscoverFeedOutcome.Failed ->
                                                            feedRes.messageVi
                                                    }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        val topItem = momentsState.discoverFeed.first()
                        item(key = "discover-stack-${topItem.momentId}") {
                            DiscoverCardStack(
                                item = topItem,
                                remainingCount = momentsState.discoverFeed.size,
                                onSpeak = {
                                    val lang = LanguageCode.fromIsoCode(topItem.targetLanguage.isoCode)
                                    scope.launch { ttsOrchestrator.speakText(topItem.term, lang, slow = false) }
                                },
                                onSave = {
                                    scope.launch {
                                        when (val res = core.moments.saveDiscoverMomentAsCard(topItem.momentId)) {
                                            is SaveDiscoverActionOutcome.Saved ->
                                                statusBanner = "Đã lưu thẻ '${res.card.term}'."
                                            is SaveDiscoverActionOutcome.DuplicateFound ->
                                                statusBanner = "Thẻ đã có trong Bộ sưu tập."
                                            is SaveDiscoverActionOutcome.MomentGone ->
                                                statusBanner = res.noticeVi
                                            is SaveDiscoverActionOutcome.Failed ->
                                                statusBanner = res.messageVi
                                        }
                                    }
                                },
                                onNext = {
                                    core.moments.markDiscoverMomentSeen(
                                        momentId = topItem.momentId,
                                        reason = SeenMomentReason.VIEWED,
                                    )
                                },
                                onRefresh = {
                                    scope.launch {
                                        statusBanner =
                                            when (val feedRes = core.moments.refreshDiscoverFeed()) {
                                                is DiscoverFeedOutcome.Loaded ->
                                                    "Đã làm mới (${feedRes.feedState.items.size} thẻ)."
                                                is DiscoverFeedOutcome.Failed ->
                                                    feedRes.messageVi
                                            }
                                    }
                                },
                                onReport = {
                                    scope.launch {
                                        when (
                                            val res =
                                                core.moments.reportDiscoverMoment(
                                                    momentId = topItem.momentId,
                                                    reason = MomentReportReason.NON_LEARNING_CONTENT,
                                                )
                                        ) {
                                            is MomentReportOutcome.Reported ->
                                                statusBanner = "Đã báo cáo và ẩn thẻ khỏi Khám phá."
                                            is MomentReportOutcome.Failed ->
                                                statusBanner = res.messageVi
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        // 5. Floating Compact Pill CTA ("Gửi thẻ") shown when browsing received moments
        if (account.isSignedIn &&
            !account.ageGateLockedUnder16 &&
            section == MomentsSection.CIRCLE &&
            visibleInboxMoments.isNotEmpty()
        ) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 18.dp, bottom = 18.dp),
            ) {
                WordwayPrimaryButton(
                    text = "Gửi thẻ",
                    icon = WordwayIconGlyph.SHARE,
                    tone = WordwayButtonTone.BURNT_ORANGE,
                    compact = true,
                    modifier = Modifier.width(152.dp),
                    onClick = {
                        shareVisibility = MomentVisibility.DIRECT
                        showAdvancedSendOptions = false
                        activeSheet = MomentsSheet.SEND
                    },
                )
            }
        }
    }

    // SHEET A: Send Moment Composer Sheet
    if (activeSheet == MomentsSheet.SEND) {
        SendMomentSheet(
            eligibleCards = eligibleCards,
            friends = momentsState.circleFriends,
            shareVisibility = shareVisibility,
            selectedCardId = selectedCardId,
            selectedFriendIds = selectedFriendIds,
            selectedTtl = selectedTtl,
            applyPrivacyBlur = applyPrivacyBlur,
            showAdvancedOptions = showAdvancedSendOptions,
            isProcessingPrivacyBlur = isProcessingPrivacyBlur,
            onDismiss = { activeSheet = MomentsSheet.NONE },
            onSelectVisibility = { next ->
                shareVisibility = next
                if (next == MomentVisibility.PUBLIC) applyPrivacyBlur = true
            },
            onSelectCard = { selectedCardId = it },
            onToggleFriend = { fid ->
                selectedFriendIds =
                    if (fid in selectedFriendIds) selectedFriendIds - fid else selectedFriendIds + fid
            },
            onSelectTtl = { selectedTtl = it },
            onToggleBlur = { applyPrivacyBlur = it },
            onToggleAdvanced = { showAdvancedSendOptions = !showAdvancedSendOptions },
            onOpenFriendsSheet = { activeSheet = MomentsSheet.FRIENDS },
            onOpenCamera = {
                activeSheet = MomentsSheet.NONE
                onOpenCamera()
            },
            onSubmit = {
                val cardId = selectedCardId ?: return@SendMomentSheet
                val sourceCard = eligibleCards.firstOrNull { it.id == cardId }
                val shouldBlur = applyPrivacyBlur || shareVisibility == MomentVisibility.PUBLIC
                scope.launch {
                    isProcessingPrivacyBlur = true
                    val blurOutcome =
                        try {
                            privacyBlurProcessor.prepareMomentPhoto(
                                sourceUriString = sourceCard?.coverPhoto?.uri,
                                fallbackCardId = cardId,
                                applyPrivacyBlur = shouldBlur,
                            )
                        } finally {
                            isProcessingPrivacyBlur = false
                        }
                    val blurResult =
                        when (blurOutcome) {
                            is PrivacyBlurOutcome.Failed -> {
                                statusBanner = blurOutcome.messageVi
                                return@launch
                            }
                            is PrivacyBlurOutcome.Ready -> blurOutcome
                        }
                    if (blurResult.usedDemoFallback) {
                        statusBanner =
                            "Không tìm thấy ảnh gốc trên máy để xử lý bảo mật. Hãy chọn thẻ có ảnh chụp thật."
                        return@launch
                    }
                    val blurSummary =
                        if (shouldBlur && blurResult.totalRegionsBlurred > 0) {
                            " (đã làm mờ ${blurResult.facesDetected} khuôn mặt, ${blurResult.platesDetected} biển số)"
                        } else {
                            ""
                        }
                    if (shareVisibility == MomentVisibility.PUBLIC) {
                        when (val res = core.moments.publishPublicMoment(cardId, blurResult.payload)) {
                            is PublishPublicMomentOutcome.Published -> {
                                statusBanner =
                                    when (res.moment.moderationStatus) {
                                        MomentModerationStatus.APPROVED ->
                                            "Đã đăng thẻ lên Khám phá$blurSummary."
                                        MomentModerationStatus.PENDING ->
                                            "Thẻ đang chờ kiểm duyệt tự động$blurSummary."
                                        MomentModerationStatus.REJECTED,
                                        MomentModerationStatus.HIDDEN,
                                        -> "Chưa được duyệt: ${res.moment.rejectionReason ?: ""}"
                                    }
                                core.moments.listSentMoments()
                                activeSheet = MomentsSheet.NONE
                            }
                            is PublishPublicMomentOutcome.Failed ->
                                statusBanner = res.messageVi
                        }
                    } else {
                        when (
                            val res =
                                core.moments.sendDirectMoment(
                                    cardId = cardId,
                                    photo = blurResult.payload,
                                    recipientAccountIds = selectedFriendIds.toList(),
                                    ttl = selectedTtl,
                                )
                        ) {
                            is DirectMomentSendOutcome.Sent -> {
                                statusBanner = "Đã gửi thẻ tới bạn thân$blurSummary."
                                core.moments.listSentMoments()
                                activeSheet = MomentsSheet.NONE
                            }
                            is DirectMomentSendOutcome.QueuedOffline -> {
                                statusBanner = "Đang ngoại tuyến. Thẻ sẽ tự gửi khi có mạng."
                                core.moments.listSentMoments()
                                activeSheet = MomentsSheet.NONE
                            }
                            is DirectMomentSendOutcome.Failed ->
                                statusBanner = res.messageVi
                        }
                    }
                }
            },
        )
    }

    // SHEET B: Circle Friends Management Sheet (Invite code + Add + Remove)
    if (activeSheet == MomentsSheet.FRIENDS) {
        CircleFriendsSheet(
            circleCount = account.circleCount,
            circleLimit = account.circleLimit,
            friends = momentsState.circleFriends,
            latestInviteCode = momentsState.latestInvite?.inviteCode,
            inviteCodeInput = inviteCodeInput,
            onInviteInputChange = { inviteCodeInput = it },
            onCreateInvite = {
                scope.launch {
                    when (val res = core.moments.createFriendInvite()) {
                        is FriendInviteOutcome.Created -> {
                            statusBanner = "Mã mời của bạn: ${res.invite.inviteCode}"
                        }
                        is FriendInviteOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            onAcceptInvite = {
                scope.launch {
                    when (val res = core.moments.acceptFriendInvite(inviteCodeInput)) {
                        is CircleFriendOutcome.Added -> {
                            inviteCodeInput = ""
                            selectedFriendIds = selectedFriendIds + res.friend.accountId
                            core.moments.refreshInbox()
                            statusBanner = "Đã kết bạn 2 chiều với ${res.friend.displayName}."
                        }
                        is CircleFriendOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            onRemoveFriend = { friend ->
                scope.launch {
                    when (val res = core.moments.removeCircleFriend(friend.accountId)) {
                        is MomentsActionOutcome.Succeeded -> {
                            selectedFriendIds = selectedFriendIds - friend.accountId
                            statusBanner = "Đã hủy kết bạn với ${friend.displayName}."
                        }
                        is MomentsActionOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            onDismiss = { activeSheet = MomentsSheet.NONE },
        )
    }

    // SHEET C: Moments Settings, Sent History & Account Controls
    if (activeSheet == MomentsSheet.SETTINGS) {
        MomentsSettingsSheet(
            displayName = account.displayName ?: "Tài khoản Moments",
            circleCount = account.circleCount,
            circleLimit = account.circleLimit,
            discoverEnabled = account.discoverEnabled,
            sentMoments = momentsState.sentMoments,
            onToggleDiscover = { enabled ->
                scope.launch {
                    when (val res = core.moments.setDiscoverEnabled(enabled)) {
                        is DiscoverToggleOutcome.Updated -> {
                            if (res.enabled) {
                                core.moments.refreshDiscoverFeed()
                                statusBanner = "Đã bật Khám phá cộng đồng."
                            } else {
                                statusBanner = "Đã tắt Khám phá cộng đồng."
                            }
                        }
                        is DiscoverToggleOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            onSync = { syncMoments() },
            onWithdrawMoment = { momentId ->
                scope.launch {
                    when (val res = core.moments.withdrawMoment(momentId)) {
                        is MomentsActionOutcome.Succeeded -> {
                            core.moments.listSentMoments()
                            statusBanner = "Đã thu hồi thẻ đã gửi."
                        }
                        is MomentsActionOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            onSignOut = {
                activeSheet = MomentsSheet.NONE
                scope.launch {
                    core.moments.signOut()
                    selectedFriendIds = emptySet()
                    filterFriendId = null
                    authTab = MomentsAuthTab.SIGN_IN
                    authNotice = null
                    statusBanner =
                        "Đã đăng xuất Moments. Bộ thẻ từ vựng và chuỗi ngày học ngoại tuyến của bạn vẫn giữ nguyên."
                }
            },
            onRequestDeleteAccount = {
                activeSheet = MomentsSheet.NONE
                showDeleteAccountConfirm = true
            },
            onDismiss = { activeSheet = MomentsSheet.NONE },
        )
    }

    // Safety Sheet for individual received Moment (Report / Block)
    safetyActionMoment?.let { target ->
        WordwayBottomSheet(
            title = "Tùy chọn an toàn",
            subtitle = "Thẻ '${target.term}' từ ${target.senderDisplayName}",
            badgeIcon = WordwayIconGlyph.FLAG,
            headerTint = WordwayColors.SurfaceTonal,
            onDismissRequest = { safetyActionMoment = null },
        ) {
            WordwaySecondaryButton(
                text = "Báo cáo nội dung không phù hợp",
                icon = WordwayIconGlyph.FLAG,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val mId = target.momentId
                    safetyActionMoment = null
                    scope.launch {
                        when (
                            val res =
                                core.moments.reportMoment(
                                    momentId = mId,
                                    reason = MomentReportReason.NON_LEARNING_CONTENT,
                                )
                        ) {
                            is MomentReportOutcome.Reported -> statusBanner = "Đã gửi báo cáo."
                            is MomentReportOutcome.Failed -> statusBanner = res.messageVi
                        }
                    }
                },
            )
            target.senderAccountId?.let { senderId ->
                WordwayGhostButton(
                    text = "Chặn ${target.senderDisplayName}",
                    isDanger = true,
                    onClick = {
                        val name = target.senderDisplayName
                        safetyActionMoment = null
                        scope.launch {
                            when (val res = core.moments.blockSender(senderId, name)) {
                                is BlockSenderActionOutcome.Blocked ->
                                    statusBanner =
                                        "Đã chặn $name và ẩn danh ${res.outcome.savedCardsAnonymized} thẻ đã lưu."
                                is BlockSenderActionOutcome.Failed ->
                                    statusBanner = res.messageVi
                            }
                        }
                    },
                )
            }
        }
    }

    // Confirmation dialog before deleting Moments account
    if (showDeleteAccountConfirm) {
        WordwayDialog(
            title = "Xóa tài khoản Moments?",
            onDismissRequest = { showDeleteAccountConfirm = false },
            confirmText = "Xóa tài khoản",
            confirmTone = WordwayButtonTone.BURNT_ORANGE,
            onConfirm = {
                showDeleteAccountConfirm = false
                scope.launch {
                    when (val res = core.moments.deleteAccount()) {
                        is DeleteMomentsAccountOutcome.Deleted -> {
                            selectedFriendIds = emptySet()
                            filterFriendId = null
                            statusBanner =
                                "Đã xóa tài khoản Moments. Bộ thẻ học ngoại tuyến của bạn vẫn giữ nguyên."
                        }
                        is DeleteMomentsAccountOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            dismissText = "Giữ lại",
            badgePose = WordwayMascotPose.WAVE_BYE,
            headerTint = WordwayColors.DangerSoft,
        ) {
            WordwayText(
                text =
                    "Tài khoản, Vòng bạn bè và các thẻ đã gửi qua Moments sẽ bị xóa. " +
                        "Toàn bộ thẻ từ vựng ngoại tuyến trong Bộ sưu tập của bạn không bị ảnh hưởng.",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
        }
    }

    momentsState.missingTrackRequirement?.let { req ->
        val missingLangName = WordwayDisplayLabels.targetLanguageNameVi(req.targetLanguage)
        WordwayDialog(
            title = "Thêm $missingLangName?",
            onDismissRequest = { core.moments.dismissMissingTrackRequirement() },
            confirmText = "Thêm & lưu",
            confirmTone = WordwayButtonTone.SUCCESS,
            onConfirm = {
                core.moments.dismissMissingTrackRequirement()
                scope.launch {
                    when (
                        val res =
                            core.moments.saveReceivedMomentAsCard(
                                req.momentId,
                                createMissingTrack = true,
                            )
                    ) {
                        is SaveReceivedMomentOutcome.Saved ->
                            statusBanner = "Đã thêm $missingLangName và lưu thẻ."
                        is SaveReceivedMomentOutcome.DuplicateFound ->
                            statusBanner = "Thẻ đã có trong Bộ sưu tập."
                        is SaveReceivedMomentOutcome.TrackRequired -> Unit
                        is SaveReceivedMomentOutcome.Failed ->
                            statusBanner = res.messageVi
                    }
                }
            },
            dismissText = "Để sau",
            badgePose = WordwayMascotPose.BOOK,
            headerTint = WordwayColors.HeroMintBg,
        ) {
            WordwayText(
                text =
                    "Thẻ này thuộc $missingLangName mà bạn chưa bật học. " +
                        "Wordway sẽ tạo bộ thẻ riêng cho ngôn ngữ này và lưu thẻ ngay.",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
        }
    }
}

@Composable
private fun FriendFilterStrip(
    friends: List<CircleFriend>,
    selectedFriendId: String?,
    onSelectFriend: (String?) -> Unit,
    onOpenFriendsSheet: () -> Unit,
    onSync: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayTonalChip(
                text = "Tất cả",
                selected = selectedFriendId == null,
                onClick = { onSelectFriend(null) },
            )
            friends.forEach { friend ->
                WordwayTonalChip(
                    text = friend.displayName,
                    selected = selectedFriendId == friend.accountId,
                    onClick = { onSelectFriend(friend.accountId) },
                )
            }
            WordwayTonalChip(
                text = "Mời bạn",
                icon = WordwayIconGlyph.PLUS,
                selected = false,
                onClick = onOpenFriendsSheet,
            )
        }
        WordwayIconButton(
            glyph = WordwayIconGlyph.REFRESH,
            onClick = onSync,
            size = 44.dp,
            cornerRadius = 12.dp,
            contentDescription = "Làm mới",
        )
    }
}

@Composable
private fun MomentPhotoFeedCard(
    moment: CachedMoment,
    onSpeak: () -> Unit,
    onSave: () -> Unit,
    onOpenSafety: () -> Unit,
) {
    val cardShape = RoundedCornerShape(26.dp)
    WordwayCard(
        cornerRadius = 26.dp,
        contentPadding = PaddingValues(12.dp),
        showBottomLip = true,
    ) {
        // Large visual square photo hero (Locket × Wordway style)
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(310.dp)
                    .clip(cardShape)
                    .background(WordwayColors.SurfaceTonal)
                    .border(1.5.dp, WordwayColors.BorderCrisp, cardShape),
        ) {
            WordwayPhotoVisual(
                photoUri = moment.photoUrl,
                label = moment.term,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 26.dp,
                containerColor = WordwayColors.SurfaceTonal,
                withBottomScrim = true,
            )

            // Top overlay: Sender + target language on left, subtle safety flag on right
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp).align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(WordwayColors.CameraGlass)
                            .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(16.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    WordwayText(
                        text = "${moment.senderDisplayName} · ${moment.targetLanguage.isoCode.uppercase()}",
                        style = WordwayDesign.typography.labelChip,
                        color = WordwayColors.InkOnDark,
                    )
                }

                Box(
                    modifier =
                        Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(WordwayColors.CameraGlass)
                            .border(1.dp, WordwayColors.CameraGlassStroke, CircleShape)
                            .semantics { contentDescription = "Tùy chọn an toàn và báo cáo" }
                            .clickable(onClick = onOpenSafety),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayIcon(
                        glyph = WordwayIconGlyph.FLAG,
                        tint = WordwayColors.InkOnDark.copy(alpha = 0.86f),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // Bottom overlay: Vocabulary term + sense/phonetic + instant speaker orb
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp).align(Alignment.BottomCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    WordwayText(
                        text = moment.term,
                        style = WordwayDesign.typography.headlineLarge,
                        color = WordwayColors.InkOnDark,
                    )
                    WordwayText(
                        text = formatSenseAndPhonetic(moment.sense, moment.phonetic),
                        style = WordwayDesign.typography.bodyMedium,
                        color = WordwayColors.InkOnDark.copy(alpha = 0.92f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Box(
                    modifier =
                        Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(WordwayColors.BrandTangerine)
                            .border(2.dp, WordwayColors.SurfaceElevated, CircleShape)
                            .semantics { contentDescription = "Nghe phát âm từ" }
                            .clickable(onClick = onSpeak),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayIcon(
                        glyph = WordwayIconGlyph.SPEAKER,
                        tint = WordwayColors.InkPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        // Single clean action footer
        WordwayPrimaryButton(
            text = if (moment.savedLocally) "Đã lưu vào Bộ thẻ" else "Lưu vào Bộ thẻ",
            icon = WordwayIconGlyph.CHECK,
            tone = WordwayButtonTone.SUCCESS,
            enabled = !moment.savedLocally,
            compact = true,
            modifier = Modifier.fillMaxWidth(),
            onClick = onSave,
        )
    }
}

@Composable
private fun MomentsEmptyFeedCard(
    friends: List<CircleFriend>,
    hasFilter: Boolean,
    hasEligibleCards: Boolean,
    onClearFilter: () -> Unit,
    onInviteFriends: () -> Unit,
    onOpenSendSheet: () -> Unit,
    onOpenCamera: () -> Unit,
) {
    WordwayCard(
        cornerRadius = 26.dp,
        containerColor = WordwayColors.HeroPeachBg,
        borderColor = WordwayColors.BorderTonal,
        lipColor = WordwayColors.BlobPeach,
        contentPadding = PaddingValues(22.dp),
        showBottomLip = true,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WordwayMascotView(
                pose = WordwayMascotPose.FRIENDS,
                height = 116.dp,
                animated = true,
                showShadow = true,
                showSparkles = false,
            )
            when {
                hasFilter -> {
                    WordwayText(
                        text = "Bạn này chưa gửi thẻ nào",
                        style = WordwayDesign.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                    WordwaySecondaryButton(
                        text = "Xem tất cả bạn bè",
                        compact = true,
                        onClick = onClearFilter,
                    )
                }
                friends.isEmpty() -> {
                    WordwayText(
                        text = "Học từ cùng nhóm bạn thân",
                        style = WordwayDesign.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                    WordwayText(
                        text =
                            "Mời tối đa 20 người bạn để chia sẻ ảnh từ vựng ngay trên màn hình chính.",
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                        textAlign = TextAlign.Center,
                    )
                    WordwayPrimaryButton(
                        text = "Mời bạn đầu tiên",
                        icon = WordwayIconGlyph.PLUS,
                        tone = WordwayButtonTone.BURNT_ORANGE,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onInviteFriends,
                    )
                }
                else -> {
                    val firstName = friends.first().displayName
                    WordwayText(
                        text = "Chưa có Moment mới",
                        style = WordwayDesign.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                    WordwayText(
                        text =
                            "Hãy mở màn bằng cách gửi 1 thẻ từ vựng kèm ảnh chụp cho $firstName nhé!",
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                        textAlign = TextAlign.Center,
                    )
                    if (hasEligibleCards) {
                        WordwayPrimaryButton(
                            text = "Gửi thẻ cho $firstName",
                            icon = WordwayIconGlyph.SHARE,
                            tone = WordwayButtonTone.BURNT_ORANGE,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = onOpenSendSheet,
                        )
                    } else {
                        WordwayPrimaryButton(
                            text = "Chụp vật đầu tiên",
                            icon = WordwayIconGlyph.CAMERA,
                            tone = WordwayButtonTone.BURNT_ORANGE,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = onOpenCamera,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoverOptInEmptyCard(onEnableDiscover: () -> Unit) {
    WordwayCard(
        cornerRadius = 26.dp,
        containerColor = WordwayColors.HeroMintBg,
        borderColor = WordwayColors.ActionGreenPrimary.copy(alpha = 0.32f),
        lipColor = WordwayColors.BlobSage,
        contentPadding = PaddingValues(22.dp),
        showBottomLip = true,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WordwayMascotView(
                pose = WordwayMascotPose.EXPLORE,
                height = 116.dp,
                animated = true,
                showShadow = true,
                showSparkles = false,
            )
            WordwayText(
                text = "Khám phá từ vựng đời thực",
                style = WordwayDesign.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            WordwayText(
                text =
                    "Lướt xem thẻ ảnh từ cộng đồng Wordway, nghe phát âm và lưu về bộ thẻ. " +
                        "Bộ thẻ của bạn luôn riêng tư trên máy.",
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
                textAlign = TextAlign.Center,
            )
            WordwayPrimaryButton(
                text = "Bật Khám phá",
                icon = WordwayIconGlyph.HEART,
                tone = WordwayButtonTone.SUCCESS,
                modifier = Modifier.fillMaxWidth(),
                onClick = onEnableDiscover,
            )
        }
    }
}

@Composable
private fun SendMomentSheet(
    eligibleCards: List<Card>,
    friends: List<CircleFriend>,
    shareVisibility: MomentVisibility,
    selectedCardId: String?,
    selectedFriendIds: Set<String>,
    selectedTtl: DirectMomentTtl,
    applyPrivacyBlur: Boolean,
    showAdvancedOptions: Boolean,
    isProcessingPrivacyBlur: Boolean,
    onDismiss: () -> Unit,
    onSelectVisibility: (MomentVisibility) -> Unit,
    onSelectCard: (String) -> Unit,
    onToggleFriend: (String) -> Unit,
    onSelectTtl: (DirectMomentTtl) -> Unit,
    onToggleBlur: (Boolean) -> Unit,
    onToggleAdvanced: () -> Unit,
    onOpenFriendsSheet: () -> Unit,
    onOpenCamera: () -> Unit,
    onSubmit: () -> Unit,
) {
    val canSubmit =
        !isProcessingPrivacyBlur &&
            selectedCardId != null &&
            (shareVisibility == MomentVisibility.PUBLIC || selectedFriendIds.isNotEmpty())

    WordwayBottomSheet(
        title = "Gửi Moment",
        subtitle = "Chia sẻ thẻ từ vựng kèm ảnh chụp thực tế",
        badgeIcon = WordwayIconGlyph.SHARE,
        headerTint = WordwayColors.HeroPeachBg,
        onDismissRequest = onDismiss,
        footer = {
            WordwayPrimaryButton(
                text =
                    when {
                        isProcessingPrivacyBlur -> "Đang xử lý làm mờ ảnh..."
                        shareVisibility == MomentVisibility.PUBLIC -> "Đăng lên Khám phá"
                        else -> "Gửi ngay"
                    },
                icon = WordwayIconGlyph.SHARE,
                tone = WordwayButtonTone.SUCCESS,
                enabled = canSubmit,
                modifier = Modifier.fillMaxWidth(),
                onClick = onSubmit,
            )
        },
    ) {
        // 1. Destination pill switcher
        WordwaySegmentedBar(
            options = listOf("Bạn thân", "Khám phá"),
            selectedIndex = if (shareVisibility == MomentVisibility.DIRECT) 0 else 1,
            onSelectIndex = { idx ->
                onSelectVisibility(if (idx == 0) MomentVisibility.DIRECT else MomentVisibility.PUBLIC)
            },
        )

        // 2. Visual Card Picker (thumbnail + term)
        WordwayText(
            text = "Chọn thẻ từ vựng",
            style = WordwayDesign.typography.titleSmall,
        )
        if (eligibleCards.isEmpty()) {
            WordwayCard(cornerRadius = 16.dp, contentPadding = PaddingValues(14.dp)) {
                WordwayText(
                    text =
                        if (shareVisibility == MomentVisibility.PUBLIC) {
                            "Chỉ thẻ chụp từ Camera mới đăng được lên Khám phá."
                        } else {
                            "Chưa có thẻ nào. Hãy chụp vật đầu tiên nhé."
                        },
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
                WordwaySecondaryButton(
                    text = "Mở Camera chụp ngay",
                    icon = WordwayIconGlyph.CAMERA,
                    compact = true,
                    onClick = onOpenCamera,
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                eligibleCards.take(10).forEach { card ->
                    val picked = selectedCardId == card.id
                    val shape = RoundedCornerShape(16.dp)
                    Column(
                        modifier =
                            Modifier
                                .width(104.dp)
                                .clip(shape)
                                .background(
                                    if (picked) WordwayColors.HeroPeachBg else WordwayColors.SurfaceElevated,
                                ).border(
                                    width = if (picked) 2.dp else 1.5.dp,
                                    color =
                                        if (picked) {
                                            WordwayColors.ActionOrangePrimary
                                        } else {
                                            WordwayColors.BorderCrisp
                                        },
                                    shape = shape,
                                ).clickable { onSelectCard(card.id) }
                                .padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        WordwayPhotoVisual(
                            photoUri = card.coverPhoto?.uri,
                            label = card.term,
                            cornerRadius = 10.dp,
                            modifier = Modifier.fillMaxWidth().height(64.dp),
                        )
                        WordwayText(
                            text = card.term,
                            style = WordwayDesign.typography.labelChip,
                            fontWeight = FontWeight.Bold,
                            color = if (picked) WordwayColors.ActionOrangeInk else WordwayColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // 3. Recipients (Direct only)
        if (shareVisibility == MomentVisibility.DIRECT) {
            WordwayText(
                text = "Gửi tới",
                style = WordwayDesign.typography.titleSmall,
            )
            if (friends.isEmpty()) {
                WordwaySecondaryButton(
                    text = "Mời bạn thân vào Vòng bạn bè",
                    icon = WordwayIconGlyph.PLUS,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onOpenFriendsSheet,
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    friends.forEach { friend ->
                        val picked = friend.accountId in selectedFriendIds
                        WordwayTonalChip(
                            text = friend.displayName,
                            icon = if (picked) WordwayIconGlyph.CHECK else null,
                            selected = picked,
                            onClick = { onToggleFriend(friend.accountId) },
                        )
                    }
                }
            }

            // 4. Compact expandable summary for TTL & Privacy Blur
            val ttlVi = WordwayDisplayLabels.directMomentTtlVi(selectedTtl)
            val blurVi = if (applyPrivacyBlur) "Làm mờ mặt/biển số" else "Không làm mờ"
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(WordwayColors.CanvasCream)
                        .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                        .clickable(onClick = onToggleAdvanced)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayText(
                    text = "Tùy chọn: $ttlVi · $blurVi",
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.InkSecondary,
                )
                WordwayIcon(
                    glyph = if (showAdvancedOptions) WordwayIconGlyph.CHEVRON_UP else WordwayIconGlyph.CHEVRON_DOWN,
                    tint = WordwayColors.InkSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }

            if (showAdvancedOptions) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DirectMomentTtl.entries.forEach { ttl ->
                            WordwayTonalChip(
                                text = WordwayDisplayLabels.directMomentTtlVi(ttl),
                                selected = selectedTtl == ttl,
                                onClick = { onSelectTtl(ttl) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Làm mờ khuôn mặt & biển số",
                            style = WordwayDesign.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        WordwayToggle(
                            checked = applyPrivacyBlur,
                            onCheckedChange = onToggleBlur,
                        )
                    }
                }
            }
        } else {
            WordwayText(
                text = "Ảnh đăng lên Khám phá luôn tự động làm mờ khuôn mặt & biển số trước khi duyệt.",
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
            )
        }
    }
}

@Composable
private fun CircleFriendsSheet(
    circleCount: Int,
    circleLimit: Int,
    friends: List<CircleFriend>,
    latestInviteCode: String?,
    inviteCodeInput: String,
    onInviteInputChange: (String) -> Unit,
    onCreateInvite: () -> Unit,
    onAcceptInvite: () -> Unit,
    onRemoveFriend: (CircleFriend) -> Unit,
    onDismiss: () -> Unit,
) {
    WordwayBottomSheet(
        title = "Vòng bạn bè ($circleCount/$circleLimit)",
        subtitle = "Kết nối bằng mã mời để chia sẻ ảnh từ vựng",
        badgeIcon = WordwayIconGlyph.PLUS,
        headerTint = WordwayColors.HeroMintBg,
        onDismissRequest = onDismiss,
    ) {
        WordwayPrimaryButton(
            text = "Tạo mã mời mới",
            icon = WordwayIconGlyph.PLUS,
            tone = WordwayButtonTone.TANGERINE,
            compact = true,
            modifier = Modifier.fillMaxWidth(),
            onClick = onCreateInvite,
        )

        latestInviteCode?.let { code ->
            WordwayNoticeBanner(text = "Mã mời của bạn: $code")
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            WordwayTextField(
                value = inviteCodeInput,
                onValueChange = onInviteInputChange,
                label = "Nhập mã mời bạn",
                placeholder = "Nhập mã mời từ bạn bè",
                modifier = Modifier.weight(1f),
            )
            WordwayPrimaryButton(
                text = "Kết bạn",
                tone = WordwayButtonTone.SUCCESS,
                compact = true,
                enabled = inviteCodeInput.isNotBlank(),
                modifier = Modifier.width(104.dp),
                onClick = onAcceptInvite,
            )
        }

        if (friends.isEmpty()) {
            WordwayText(
                text = "Chia sẻ mã mời của bạn hoặc nhập mã của bạn bè để kết nối vòng tròn.",
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
            )
        } else {
            WordwayDivider()
            friends.forEach { friend ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(WordwayColors.CanvasCream)
                            .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayText(friend.displayName, style = WordwayDesign.typography.titleSmall)
                    WordwayGhostButton(
                        text = "Hủy bạn",
                        isDanger = true,
                        onClick = { onRemoveFriend(friend) },
                    )
                }
            }
        }
    }
}

@Composable
private fun MomentsSettingsSheet(
    displayName: String,
    circleCount: Int,
    circleLimit: Int,
    discoverEnabled: Boolean,
    sentMoments: List<SentMomentItem>,
    onToggleDiscover: (Boolean) -> Unit,
    onSync: () -> Unit,
    onWithdrawMoment: (String) -> Unit,
    onSignOut: () -> Unit,
    onRequestDeleteAccount: () -> Unit,
    onDismiss: () -> Unit,
) {
    WordwayBottomSheet(
        title = "Cài đặt Moments",
        subtitle = "$displayName · Vòng bạn bè $circleCount/$circleLimit",
        badgeIcon = WordwayIconGlyph.SETTINGS,
        headerTint = WordwayColors.SurfaceTonal,
        onDismissRequest = onDismiss,
    ) {
        // Discover toggle tucked cleanly inside Settings sheet
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(WordwayColors.CanvasCream)
                    .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText("Khám phá cộng đồng", style = WordwayDesign.typography.titleSmall)
                WordwayText(
                    "Tắt mặc định. Bộ thẻ cá nhân luôn ở trên máy.",
                    style = WordwayDesign.typography.labelNav,
                    color = WordwayColors.InkSecondary,
                )
            }
            Spacer(Modifier.width(10.dp))
            WordwayToggle(checked = discoverEnabled, onCheckedChange = onToggleDiscover)
        }

        WordwaySecondaryButton(
            text = "Đồng bộ hộp thư & widget",
            icon = WordwayIconGlyph.REFRESH,
            compact = true,
            modifier = Modifier.fillMaxWidth(),
            onClick = onSync,
        )

        if (sentMoments.isNotEmpty()) {
            WordwayDivider()
            WordwayText(
                text = "Thẻ đã gửi (${sentMoments.size})",
                style = WordwayDesign.typography.titleSmall,
            )
            sentMoments.take(6).forEach { sent ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(WordwayColors.CanvasCream)
                            .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        WordwayText(sent.moment.term, style = WordwayDesign.typography.titleSmall)
                        WordwayText(
                            text = "${sent.saveCount} lượt lưu",
                            style = WordwayDesign.typography.labelNav,
                            color = WordwayColors.InkSecondary,
                        )
                    }
                    WordwayGhostButton(
                        text = "Thu hồi",
                        isDanger = true,
                        onClick = { onWithdrawMoment(sent.moment.momentId) },
                    )
                }
            }
        }

        WordwayDivider()
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            WordwaySecondaryButton(
                text = "Đăng xuất Moments",
                icon = WordwayIconGlyph.BACK,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = onSignOut,
            )
            WordwayText(
                text =
                    "Đăng xuất chỉ ngắt phiên Moments trên máy này. Toàn bộ thẻ từ vựng và chuỗi ngày học " +
                        "ngoại tuyến của bạn vẫn được giữ nguyên.",
                style = WordwayDesign.typography.labelNav,
                color = WordwayColors.InkSecondary,
            )
        }

        WordwayDivider()
        WordwayGhostButton(
            text = "Xóa tài khoản Moments",
            icon = WordwayIconGlyph.TRASH,
            isDanger = true,
            onClick = onRequestDeleteAccount,
        )
    }
}

@Composable
private fun MomentsUnder16Card(
    onOpenCamera: () -> Unit,
    onOpenPlay: () -> Unit,
) {
    WordwayCard(
        cornerRadius = 26.dp,
        containerColor = WordwayColors.HeroPeachBg,
        borderColor = WordwayColors.BorderTonal,
        lipColor = WordwayColors.BlobPeach,
        contentPadding = PaddingValues(22.dp),
        showBottomLip = true,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WordwayMascotView(
                pose = WordwayMascotPose.WAVE_BYE,
                height = 116.dp,
                animated = true,
                showShadow = true,
                showSparkles = false,
            )
            WordwayPillTag(
                text = "Bảo vệ người học dưới 16 tuổi",
                background = WordwayColors.DangerSoft,
                contentColor = WordwayColors.DangerInk,
                borderColor = WordwayColors.DangerInk.copy(alpha = 0.25f),
            )
            WordwayText(
                text = "Moments dành cho người học từ 16 tuổi trở lên",
                style = WordwayDesign.typography.titleLarge,
                color = WordwayColors.InkPrimary,
                textAlign = TextAlign.Center,
            )
            WordwayText(
                text =
                    "Bạn vẫn dùng đầy đủ Camera Hỏi đáp, Bộ sưu tập, Ôn tập và Trò chơi " +
                        "ngoại tuyến mà không cần tài khoản.",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
                textAlign = TextAlign.Center,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WordwayPrimaryButton(
                    text = "Mở camera",
                    icon = WordwayIconGlyph.CAMERA,
                    onClick = onOpenCamera,
                    tone = WordwayButtonTone.BURNT_ORANGE,
                    compact = true,
                    modifier = Modifier.weight(1f),
                )
                WordwayPrimaryButton(
                    text = "Trò chơi",
                    icon = WordwayIconGlyph.GAMEPAD,
                    onClick = onOpenPlay,
                    tone = WordwayButtonTone.TANGERINE,
                    compact = true,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private data class MomentsOnboardingState(
    val draft: MomentsAuthDraft,
    val dobDay: String,
    val dobMonth: String,
    val dobYear: String,
    val otpEmail: String,
    val otpCode: String,
    val otpSent: Boolean,
    val otpResendCooldownSeconds: Int,
    val isAuthBusy: Boolean,
    val authNotice: MomentsAuthNotice?,
)

private data class MomentsOnboardingActions(
    val onSelectAuthTab: (MomentsAuthTab) -> Unit,
    val onDisplayNameChange: (String) -> Unit,
    val onDobDayChange: (String) -> Unit,
    val onDobMonthChange: (String) -> Unit,
    val onDobYearChange: (String) -> Unit,
    val onAttestedChange: (Boolean) -> Unit,
    val onDismissAuthNotice: () -> Unit,
    val onContinueWithGoogle: () -> Unit,
    val onOtpEmailChange: (String) -> Unit,
    val onOtpCodeChange: (String) -> Unit,
    val onRequestEmailOtp: () -> Unit,
    val onSubmitEmailOtp: () -> Unit,
)

@Composable
private fun MomentsAuthCanvas(
    state: MomentsOnboardingState,
    actions: MomentsOnboardingActions,
) {
    val authTab = state.draft.tab
    val displayName = state.draft.displayName
    val attested16Plus = state.draft.ageAttested16Plus
    val authTabs = MomentsAuthTab.entries

    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Clean full-canvas hero header (zero nested box borders)
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WordwayMascotView(
                pose = WordwayMascotPose.FRIENDS,
                height = 84.dp,
                animated = true,
                showShadow = false,
            )
            WordwayText(
                text =
                    if (authTab == MomentsAuthTab.SIGN_UP) {
                        MomentsAuthTab.SIGN_UP.labelVi
                    } else {
                        "Chào mừng trở lại"
                    },
                style = WordwayDesign.typography.headlineSmall,
                color = WordwayColors.InkPrimary,
                textAlign = TextAlign.Center,
            )
            WordwayText(
                text = "Gửi ảnh từ vựng cùng vòng tròn bạn thân (tối đa 20 bạn).",
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
                textAlign = TextAlign.Center,
            )
        }

        // Crisp 1-line segmented toggle ("Đăng ký (16+)" | "Đăng nhập")
        WordwaySegmentedBar(
            options = authTabs.map { it.shortTabLabelVi },
            selectedIndex = authTabs.indexOf(authTab).coerceAtLeast(0),
            onSelectIndex = { idx -> actions.onSelectAuthTab(authTabs[idx]) },
        )

        state.authNotice?.let { notice ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WordwayNoticeBanner(
                    text = notice.messageVi,
                    isError = notice.isError,
                    actionLabel = "Đóng",
                    onAction = actions.onDismissAuthNotice,
                )
                when (notice.suggestedTab) {
                    MomentsAuthTab.SIGN_UP ->
                        WordwaySecondaryButton(
                            text = "Chuyển sang Đăng ký (16+)",
                            icon = WordwayIconGlyph.FORWARD,
                            compact = true,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { actions.onSelectAuthTab(MomentsAuthTab.SIGN_UP) },
                        )
                    MomentsAuthTab.SIGN_IN ->
                        WordwaySecondaryButton(
                            text = "Chuyển sang Đăng nhập",
                            icon = WordwayIconGlyph.FORWARD,
                            compact = true,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { actions.onSelectAuthTab(MomentsAuthTab.SIGN_IN) },
                        )
                    null -> Unit
                }
            }
        }

        // Email OTP immediately visible at top (no extra toggle)
        WordwayText(
            text = "Tiếp tục bằng Email OTP",
            style = WordwayDesign.typography.titleSmall,
            color = WordwayColors.InkPrimary,
        )

        if (authTab == MomentsAuthTab.SIGN_UP) {
            WordwayTextField(
                value = displayName,
                onValueChange = actions.onDisplayNameChange,
                label = "Tên hiển thị",
                placeholder = "VD: Minh Anh",
            )

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                WordwayText(
                    text = "Ngày sinh (từ 16 tuổi trở lên)",
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.InkSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WordwayTextField(
                        value = state.dobDay,
                        onValueChange = actions.onDobDayChange,
                        label = "Ngày",
                        placeholder = "DD",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        tabularNums = true,
                        modifier = Modifier.weight(1f),
                    )
                    WordwayTextField(
                        value = state.dobMonth,
                        onValueChange = actions.onDobMonthChange,
                        label = "Tháng",
                        placeholder = "MM",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        tabularNums = true,
                        modifier = Modifier.weight(1f),
                    )
                    WordwayTextField(
                        value = state.dobYear,
                        onValueChange = actions.onDobYearChange,
                        label = "Năm",
                        placeholder = "YYYY",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        tabularNums = true,
                        modifier = Modifier.weight(1.35f),
                    )
                }
            }

            WordwayCheckboxRow(
                checked = attested16Plus,
                label = "Tôi xác nhận mình từ đủ 16 tuổi trở lên.",
                onCheckedChange = actions.onAttestedChange,
            )
        }

        // Email field + inline tactile "Gửi mã" action
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            WordwayTextField(
                value = state.otpEmail,
                onValueChange = actions.onOtpEmailChange,
                label = "Email của bạn",
                placeholder = "minh@example.com",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.weight(1f),
            )
            val sendOtpLabel =
                when {
                    state.otpResendCooldownSeconds > 0 -> "${state.otpResendCooldownSeconds}s"
                    state.otpSent -> "Gửi lại"
                    else -> "Gửi mã"
                }
            WordwaySecondaryButton(
                text = sendOtpLabel,
                enabled = !state.isAuthBusy && state.otpResendCooldownSeconds == 0,
                compact = false,
                modifier = Modifier.width(108.dp),
                onClick = actions.onRequestEmailOtp,
            )
        }

        WordwayTextField(
            value = state.otpCode,
            onValueChange = actions.onOtpCodeChange,
            label = "Mã xác thực 6 số",
            placeholder = "Nhập 6 chữ số từ email",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            tabularNums = true,
        )

        val primarySubmitLabel =
            when {
                state.isAuthBusy -> "Đang xác thực..."
                authTab == MomentsAuthTab.SIGN_UP -> "Đăng ký"
                else -> "Đăng nhập"
            }
        WordwayPrimaryButton(
            text = primarySubmitLabel,
            tone = WordwayButtonTone.BURNT_ORANGE,
            enabled = !state.isAuthBusy,
            modifier = Modifier.fillMaxWidth(),
            onClick = actions.onSubmitEmailOtp,
        )

        // Crisp horizontal "— hoặc —" divider
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(modifier = Modifier.weight(1f).height(1.dp).background(WordwayColors.BorderCrisp))
            WordwayText(
                text = "hoặc",
                style = WordwayDesign.typography.labelChip,
                color = WordwayColors.InkTertiary,
            )
            Box(modifier = Modifier.weight(1f).height(1.dp).background(WordwayColors.BorderCrisp))
        }

        // Separated crisp white 3D tactile Google Sign-In button with authentic 4-color "G" vector
        WordwayGoogleSignInButton(
            text = if (state.isAuthBusy) "Đang xác thực..." else "Tiếp tục với Google",
            enabled = !state.isAuthBusy,
            modifier = Modifier.fillMaxWidth(),
            onClick = actions.onContinueWithGoogle,
        )

        WordwayText(
            text =
                if (authTab == MomentsAuthTab.SIGN_UP) {
                    "Độ tuổi 16+ được kiểm tra trực tiếp trên máy. Bộ thẻ học ngoại tuyến luôn ở lại trên thiết bị."
                } else {
                    "Bộ thẻ từ vựng và chuỗi ngày học ngoại tuyến trên máy luôn được giữ nguyên."
                },
            style = WordwayDesign.typography.labelNav,
            color = WordwayColors.InkTertiary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun DiscoverCardStack(
    item: DiscoverMoment,
    remainingCount: Int,
    onSpeak: () -> Unit,
    onSave: () -> Unit,
    onNext: () -> Unit,
    onRefresh: () -> Unit,
    onReport: () -> Unit,
) {
    val sourceBadge = if (item.isOfficialSeed) "Từ Wordway" else item.senderDisplayName
    val deckShape = RoundedCornerShape(28.dp)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            if (remainingCount >= 3) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp)
                            .padding(top = 22.dp)
                            .height(372.dp)
                            .clip(deckShape)
                            .background(WordwayColors.StackPeekBack)
                            .border(1.5.dp, WordwayColors.BorderCrisp, deckShape),
                )
            }
            if (remainingCount >= 2) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(top = 11.dp)
                            .height(372.dp)
                            .clip(deckShape)
                            .background(WordwayColors.StackPeekMid)
                            .border(1.5.dp, WordwayColors.BorderCrisp, deckShape),
                )
            }

            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(372.dp)
                        .clip(deckShape)
                        .background(WordwayColors.SurfaceElevated)
                        .border(2.dp, WordwayColors.BorderCrisp, deckShape),
            ) {
                WordwayPhotoVisual(
                    photoUri = item.photoUrl,
                    label = item.topic,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 28.dp,
                    containerColor = WordwayColors.SurfaceTonal,
                    withBottomScrim = true,
                )

                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp).align(Alignment.TopCenter),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(WordwayColors.CameraGlass)
                                .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(16.dp))
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        WordwayText(
                            text = "$sourceBadge · ${item.difficulty.name}",
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkOnDark,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(WordwayColors.CameraGlass)
                                    .border(1.dp, WordwayColors.CameraGlassStroke, CircleShape)
                                    .semantics { contentDescription = "Làm mới Khám phá" }
                                    .clickable(onClick = onRefresh),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.REFRESH,
                                tint = WordwayColors.InkOnDark,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Box(
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(WordwayColors.CameraGlass)
                                    .border(1.dp, WordwayColors.CameraGlassStroke, CircleShape)
                                    .semantics { contentDescription = "Báo cáo thẻ" }
                                    .clickable(onClick = onReport),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.FLAG,
                                tint = WordwayColors.InkOnDark,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(18.dp).align(Alignment.BottomCenter),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        WordwayText(
                            text = item.term,
                            style = WordwayDesign.typography.headlineLarge,
                            color = WordwayColors.InkOnDark,
                        )
                        WordwayText(
                            text = formatSenseAndPhonetic(item.sense, item.phonetic),
                            style = WordwayDesign.typography.bodyMedium,
                            color = WordwayColors.InkOnDark.copy(alpha = 0.9f),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Box(
                        modifier =
                            Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(WordwayColors.BrandTangerine)
                                .border(2.dp, WordwayColors.SurfaceElevated, CircleShape)
                                .semantics { contentDescription = "Nghe phát âm từ" }
                                .clickable(onClick = onSpeak),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.SPEAKER,
                            tint = WordwayColors.InkPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayPrimaryButton(
                text = "Lưu vào Bộ thẻ",
                icon = WordwayIconGlyph.CHECK,
                onClick = onSave,
                tone = WordwayButtonTone.SUCCESS,
                modifier = Modifier.weight(1f),
            )
            WordwaySecondaryButton(
                text = "Thẻ tiếp",
                icon = WordwayIconGlyph.FORWARD,
                onClick = onNext,
                modifier = Modifier.weight(0.75f),
            )
        }
    }
}
