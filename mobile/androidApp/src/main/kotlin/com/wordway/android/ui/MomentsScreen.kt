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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.platform.AndroidPrivacyBlurProcessor
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreErrorFormatter
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.moments.CachedMoment
import com.wordway.shared.core.moments.CircleFriend
import com.wordway.shared.core.moments.DirectMomentTtl
import com.wordway.shared.core.moments.DiscoverMoment
import com.wordway.shared.core.moments.MomentAuthProvider
import com.wordway.shared.core.moments.MomentModerationStatus
import com.wordway.shared.core.moments.MomentReportReason
import com.wordway.shared.core.moments.MomentVisibility
import com.wordway.shared.core.moments.SaveDiscoverMomentOutcome
import com.wordway.shared.core.moments.SaveMomentOutcome
import com.wordway.shared.core.moments.SeenMomentReason
import com.wordway.shared.core.moments.SendMomentOutcome
import com.wordway.shared.core.moments.SentMomentItem
import com.wordway.shared.core.speech.TtsOrchestrator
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
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    privacyBlurProcessor: AndroidPrivacyBlurProcessor,
    preselectedCardId: String? = null,
    onConsumePreselectedCard: () -> Unit = {},
    onOpenCamera: () -> Unit = {},
    onOpenPlay: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val account = uiState.momentsAccount
    var section by remember { mutableStateOf(MomentsSection.CIRCLE) }
    var activeSheet by remember { mutableStateOf(MomentsSheet.NONE) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var isProcessingPrivacyBlur by remember { mutableStateOf(false) }

    // Onboarding fields (shown only when !account.isSignedIn)
    var provider by remember { mutableStateOf(MomentAuthProvider.EMAIL_OTP) }
    var displayName by remember { mutableStateOf("") }
    var dateOfBirth by remember { mutableStateOf("") }
    var providerToken by remember { mutableStateOf("") }
    var attested16Plus by remember { mutableStateOf(false) }

    // Feed filter + composer state
    var filterFriendId by remember { mutableStateOf<String?>(null) }
    var latestInviteCode by remember { mutableStateOf<String?>(null) }
    var inviteCodeInput by remember { mutableStateOf("") }
    var shareVisibility by remember { mutableStateOf(MomentVisibility.DIRECT) }
    var selectedCardId by remember(preselectedCardId) { mutableStateOf(preselectedCardId) }
    var selectedFriendIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedTtl by remember { mutableStateOf(DirectMomentTtl.DAYS_7) }
    var applyPrivacyBlur by remember { mutableStateOf(true) }
    var showAdvancedSendOptions by remember { mutableStateOf(false) }
    var sentMoments by remember { mutableStateOf<List<SentMomentItem>>(emptyList()) }
    var safetyActionMoment by remember { mutableStateOf<CachedMoment?>(null) }
    var showDeleteAccountConfirm by remember { mutableStateOf(false) }
    var missingTrackPrompt by remember { mutableStateOf<Pair<String, TargetLanguage>?>(null) }

    val eligibleCards =
        remember(uiState.savedCardCount, uiState.activeTrack?.id, shareVisibility) {
            viewModel.momentEligibleCards(publicOnly = shareVisibility == MomentVisibility.PUBLIC)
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
    LaunchedEffect(uiState.circleFriends) {
        val validIds = uiState.circleFriends.map { it.accountId }.toSet()
        val pruned = selectedFriendIds.intersect(validIds)
        selectedFriendIds =
            if (pruned.isEmpty() && uiState.circleFriends.size == 1) {
                setOf(uiState.circleFriends.first().accountId)
            } else {
                pruned
            }
        if (filterFriendId != null && filterFriendId !in validIds) {
            filterFriendId = null
        }
    }

    LaunchedEffect(account.isSignedIn) {
        if (account.isSignedIn) {
            viewModel.refreshMomentsInbox()
            val sent = viewModel.listSentMoments()
            if (sent is CoreResult.Success) {
                sentMoments = sent.value
            }
            if (account.discoverEnabled && uiState.discoverFeed.isEmpty()) {
                viewModel.refreshDiscoverFeed()
            }
        }
    }

    fun syncMoments() {
        scope.launch {
            val inboxRes = viewModel.refreshMomentsInbox()
            val sent = viewModel.listSentMoments()
            if (sent is CoreResult.Success) {
                sentMoments = sent.value
            }
            statusBanner =
                when (inboxRes) {
                    is CoreResult.Success -> "Đã đồng bộ khoảnh khắc mới nhất."
                    is CoreResult.Failure -> formatMomentsErrorVi(inboxRes.error)
                }
        }
    }

    val visibleInboxMoments =
        remember(uiState.inboxMoments, filterFriendId) {
            val fid = filterFriendId
            if (fid == null) {
                uiState.inboxMoments
            } else {
                uiState.inboxMoments.filter { it.senderAccountId == fid }
            }
        }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.SunlitCream)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding =
                PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 14.dp,
                    bottom = if (account.isSignedIn && section == MomentsSection.CIRCLE) 182.dp else 118.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. Compact Header — clean title + 2 icon/pill actions (Friends & Settings)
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
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(WordwayColors.SurfaceElevated)
                                        .border(1.5.dp, WordwayColors.BorderCrisp, RoundedCornerShape(20.dp))
                                        .clickable { activeSheet = MomentsSheet.FRIENDS }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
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
                                        style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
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
                    MomentsOnboardingCard(
                        provider = provider,
                        displayName = displayName,
                        providerToken = providerToken,
                        dateOfBirth = dateOfBirth,
                        attested16Plus = attested16Plus,
                        onProviderChange = { provider = it },
                        onDisplayNameChange = { displayName = it },
                        onProviderTokenChange = { providerToken = it },
                        onDateOfBirthChange = { dateOfBirth = it },
                        onAttestedChange = { attested16Plus = it },
                        onActivate = {
                            scope.launch {
                                when (
                                    val res =
                                        viewModel.createMomentsAccount(
                                            provider = provider,
                                            providerToken = providerToken,
                                            displayName = displayName,
                                            dateOfBirth = dateOfBirth,
                                            ageAttested16Plus = attested16Plus,
                                        )
                                ) {
                                    is CoreResult.Success ->
                                        statusBanner = "Đã mở Moments cho ${res.value.displayName}."
                                    is CoreResult.Failure ->
                                        statusBanner = formatMomentsErrorVi(res.error)
                                }
                            }
                        },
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

                if (uiState.pendingMomentSends.isNotEmpty()) {
                    item {
                        WordwayNoticeBanner(
                            text = "${uiState.pendingMomentSends.size} thẻ đang chờ gửi khi có mạng",
                            actionLabel = "Thử lại",
                            onAction = {
                                scope.launch {
                                    when (val res = viewModel.retryPendingMoments()) {
                                        is CoreResult.Success ->
                                            statusBanner = "Đã gửi lại ${res.value.sentCount} thẻ."
                                        is CoreResult.Failure ->
                                            statusBanner = formatMomentsErrorVi(res.error)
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
                            friends = uiState.circleFriends,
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
                                friends = uiState.circleFriends,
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
                                                viewModel.saveReceivedMomentAsCard(
                                                    momentId = moment.momentId,
                                                    createMissingTrack = false,
                                                )
                                        ) {
                                            is CoreResult.Success ->
                                                when (val outcome = res.value) {
                                                    is SaveMomentOutcome.Saved ->
                                                        statusBanner = "Đã lưu thẻ '${outcome.card.term}'."
                                                    is SaveMomentOutcome.DuplicateFound ->
                                                        statusBanner = "Thẻ đã có trong Bộ sưu tập."
                                                    is SaveMomentOutcome.TrackRequired ->
                                                        missingTrackPrompt =
                                                            outcome.momentId to outcome.targetLanguage
                                                }
                                            is CoreResult.Failure ->
                                                statusBanner = formatMomentsErrorVi(res.error)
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
                                        when (val res = viewModel.setDiscoverEnabled(true)) {
                                            is CoreResult.Success -> {
                                                val feedRes = viewModel.refreshDiscoverFeed()
                                                statusBanner =
                                                    when (feedRes) {
                                                        is CoreResult.Success ->
                                                            "Đã bật Khám phá (${feedRes.value.items.size} thẻ)."
                                                        is CoreResult.Failure ->
                                                            formatMomentsErrorVi(feedRes.error)
                                                    }
                                            }
                                            is CoreResult.Failure ->
                                                statusBanner = formatMomentsErrorVi(res.error)
                                        }
                                    }
                                },
                            )
                        }
                    } else if (uiState.discoverFeed.isEmpty()) {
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
                                            uiState.discoverExhaustedNoticeVi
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
                                                    when (val feedRes = viewModel.refreshDiscoverFeed()) {
                                                        is CoreResult.Success ->
                                                            "Đã tải ${feedRes.value.items.size} thẻ mới."
                                                        is CoreResult.Failure ->
                                                            formatMomentsErrorVi(feedRes.error)
                                                    }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        val topItem = uiState.discoverFeed.first()
                        item(key = "discover-stack-${topItem.momentId}") {
                            DiscoverCardStack(
                                item = topItem,
                                remainingCount = uiState.discoverFeed.size,
                                onSpeak = {
                                    val lang = LanguageCode.fromIsoCode(topItem.targetLanguage.isoCode)
                                    scope.launch { ttsOrchestrator.speakText(topItem.term, lang, slow = false) }
                                },
                                onSave = {
                                    scope.launch {
                                        when (val res = viewModel.saveDiscoverMomentAsCard(topItem.momentId)) {
                                            is CoreResult.Success ->
                                                when (val out = res.value) {
                                                    is SaveDiscoverMomentOutcome.Saved ->
                                                        statusBanner = "Đã lưu thẻ '${out.card.term}'."
                                                    is SaveDiscoverMomentOutcome.DuplicateFound ->
                                                        statusBanner = "Thẻ đã có trong Bộ sưu tập."
                                                    is SaveDiscoverMomentOutcome.MomentGone ->
                                                        statusBanner = out.noticeVi
                                                }
                                            is CoreResult.Failure ->
                                                statusBanner = formatMomentsErrorVi(res.error)
                                        }
                                    }
                                },
                                onNext = {
                                    viewModel.markDiscoverMomentSeen(
                                        momentId = topItem.momentId,
                                        reason = SeenMomentReason.VIEWED,
                                    )
                                },
                                onRefresh = {
                                    scope.launch {
                                        statusBanner =
                                            when (val feedRes = viewModel.refreshDiscoverFeed()) {
                                                is CoreResult.Success ->
                                                    "Đã làm mới (${feedRes.value.items.size} thẻ)."
                                                is CoreResult.Failure ->
                                                    formatMomentsErrorVi(feedRes.error)
                                            }
                                    }
                                },
                                onReport = {
                                    scope.launch {
                                        when (
                                            val res =
                                                viewModel.reportDiscoverMoment(
                                                    momentId = topItem.momentId,
                                                    reason = MomentReportReason.NON_LEARNING_CONTENT,
                                                )
                                        ) {
                                            is CoreResult.Success ->
                                                statusBanner = "Đã báo cáo và ẩn thẻ khỏi Khám phá."
                                            is CoreResult.Failure ->
                                                statusBanner = formatMomentsErrorVi(res.error)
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
                        .padding(end = 18.dp, bottom = 112.dp),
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
            friends = uiState.circleFriends,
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
                    val blurResult =
                        privacyBlurProcessor.prepareMomentPhoto(
                            sourceUriString = sourceCard?.coverPhoto?.uri,
                            fallbackCardId = cardId,
                            applyPrivacyBlur = shouldBlur,
                        )
                    isProcessingPrivacyBlur = false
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
                        when (val res = viewModel.publishPublicMoment(cardId, blurResult.payload)) {
                            is CoreResult.Success -> {
                                statusBanner =
                                    when (res.value.moderationStatus) {
                                        MomentModerationStatus.APPROVED ->
                                            "Đã đăng thẻ lên Khám phá$blurSummary."
                                        MomentModerationStatus.PENDING ->
                                            "Thẻ đang chờ kiểm duyệt tự động$blurSummary."
                                        MomentModerationStatus.REJECTED,
                                        MomentModerationStatus.HIDDEN,
                                        -> "Chưa được duyệt: ${res.value.rejectionReason ?: ""}"
                                    }
                                val sent = viewModel.listSentMoments()
                                if (sent is CoreResult.Success) sentMoments = sent.value
                                activeSheet = MomentsSheet.NONE
                            }
                            is CoreResult.Failure ->
                                statusBanner = formatMomentsErrorVi(res.error)
                        }
                    } else {
                        when (
                            val res =
                                viewModel.sendDirectMoment(
                                    cardId = cardId,
                                    photo = blurResult.payload,
                                    recipientAccountIds = selectedFriendIds.toList(),
                                    ttl = selectedTtl,
                                )
                        ) {
                            is CoreResult.Success -> {
                                statusBanner =
                                    when (res.value) {
                                        is SendMomentOutcome.Sent ->
                                            "Đã gửi thẻ tới bạn thân$blurSummary."
                                        is SendMomentOutcome.QueuedOffline ->
                                            "Đang ngoại tuyến. Thẻ sẽ tự gửi khi có mạng."
                                    }
                                val sent = viewModel.listSentMoments()
                                if (sent is CoreResult.Success) sentMoments = sent.value
                                activeSheet = MomentsSheet.NONE
                            }
                            is CoreResult.Failure ->
                                statusBanner = formatMomentsErrorVi(res.error)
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
            friends = uiState.circleFriends,
            latestInviteCode = latestInviteCode,
            inviteCodeInput = inviteCodeInput,
            onInviteInputChange = { inviteCodeInput = it },
            onCreateInvite = {
                scope.launch {
                    when (val res = viewModel.createFriendInvite()) {
                        is CoreResult.Success -> {
                            latestInviteCode = res.value.inviteCode
                            statusBanner = "Mã mời của bạn: ${res.value.inviteCode}"
                        }
                        is CoreResult.Failure ->
                            statusBanner = formatMomentsErrorVi(res.error)
                    }
                }
            },
            onAcceptInvite = {
                scope.launch {
                    when (val res = viewModel.acceptFriendInvite(inviteCodeInput)) {
                        is CoreResult.Success -> {
                            inviteCodeInput = ""
                            selectedFriendIds = selectedFriendIds + res.value.accountId
                            viewModel.refreshMomentsInbox()
                            statusBanner = "Đã kết bạn 2 chiều với ${res.value.displayName}."
                        }
                        is CoreResult.Failure ->
                            statusBanner = formatMomentsErrorVi(res.error)
                    }
                }
            },
            onRemoveFriend = { friend ->
                scope.launch {
                    when (val res = viewModel.removeCircleFriend(friend.accountId)) {
                        is CoreResult.Success -> {
                            selectedFriendIds = selectedFriendIds - friend.accountId
                            statusBanner = "Đã hủy kết bạn với ${friend.displayName}."
                        }
                        is CoreResult.Failure ->
                            statusBanner = formatMomentsErrorVi(res.error)
                    }
                }
            },
            onDismiss = { activeSheet = MomentsSheet.NONE },
        )
    }

    // SHEET C: Moments Settings, Sent History & Account Controls
    if (activeSheet == MomentsSheet.SETTINGS) {
        MomentsSettingsSheet(
            displayName = account.displayName ?: "Hồ sơ Moments",
            circleCount = account.circleCount,
            circleLimit = account.circleLimit,
            discoverEnabled = account.discoverEnabled,
            sentMoments = sentMoments,
            onToggleDiscover = { enabled ->
                scope.launch {
                    when (val res = viewModel.setDiscoverEnabled(enabled)) {
                        is CoreResult.Success -> {
                            if (res.value) {
                                viewModel.refreshDiscoverFeed()
                                statusBanner = "Đã bật Khám phá cộng đồng."
                            } else {
                                statusBanner = "Đã tắt Khám phá cộng đồng."
                            }
                        }
                        is CoreResult.Failure ->
                            statusBanner = formatMomentsErrorVi(res.error)
                    }
                }
            },
            onSync = { syncMoments() },
            onWithdrawMoment = { momentId ->
                scope.launch {
                    when (val res = viewModel.withdrawMoment(momentId)) {
                        is CoreResult.Success -> {
                            val refreshed = viewModel.listSentMoments()
                            if (refreshed is CoreResult.Success) sentMoments = refreshed.value
                            statusBanner = "Đã thu hồi thẻ đã gửi."
                        }
                        is CoreResult.Failure ->
                            statusBanner = formatMomentsErrorVi(res.error)
                    }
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
                                viewModel.reportMoment(
                                    momentId = mId,
                                    reason = MomentReportReason.NON_LEARNING_CONTENT,
                                )
                        ) {
                            is CoreResult.Success -> statusBanner = "Đã gửi báo cáo."
                            is CoreResult.Failure -> statusBanner = formatMomentsErrorVi(res.error)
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
                            when (val res = viewModel.blockSender(senderId, name)) {
                                is CoreResult.Success ->
                                    statusBanner =
                                        "Đã chặn $name và ẩn danh ${res.value.savedCardsAnonymized} thẻ đã lưu."
                                is CoreResult.Failure ->
                                    statusBanner = formatMomentsErrorVi(res.error)
                            }
                        }
                    },
                )
            }
        }
    }

    // Confirmation dialog before deleting Moments profile
    if (showDeleteAccountConfirm) {
        WordwayDialog(
            title = "Xóa hồ sơ Moments?",
            onDismissRequest = { showDeleteAccountConfirm = false },
            confirmText = "Xóa hồ sơ",
            confirmTone = WordwayButtonTone.BURNT_ORANGE,
            onConfirm = {
                showDeleteAccountConfirm = false
                scope.launch {
                    when (val res = viewModel.deleteMomentsAccount()) {
                        is CoreResult.Success -> {
                            sentMoments = emptyList()
                            selectedFriendIds = emptySet()
                            filterFriendId = null
                            statusBanner =
                                "Đã xóa hồ sơ Moments. Bộ thẻ học ngoại tuyến của bạn vẫn giữ nguyên."
                        }
                        is CoreResult.Failure ->
                            statusBanner = formatMomentsErrorVi(res.error)
                    }
                }
            },
            dismissText = "Giữ lại",
            badgePose = WordwayMascotPose.WAVE_BYE,
            headerTint = WordwayColors.DangerSoft,
        ) {
            WordwayText(
                text =
                    "Hồ sơ, vòng bạn bè và các thẻ đã gửi qua Moments sẽ bị xóa. " +
                        "Toàn bộ thẻ từ vựng ngoại tuyến trong Bộ sưu tập của bạn không bị ảnh hưởng.",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
        }
    }

    missingTrackPrompt?.let { (momentId, missingLang) ->
        val missingLangName = WordwayDisplayLabels.targetLanguageNameVi(missingLang)
        WordwayDialog(
            title = "Thêm $missingLangName?",
            onDismissRequest = { missingTrackPrompt = null },
            confirmText = "Thêm & lưu",
            confirmTone = WordwayButtonTone.SUCCESS,
            onConfirm = {
                missingTrackPrompt = null
                scope.launch {
                    when (val res = viewModel.saveReceivedMomentAsCard(momentId, createMissingTrack = true)) {
                        is CoreResult.Success ->
                            if (res.value is SaveMomentOutcome.Saved) {
                                statusBanner = "Đã thêm $missingLangName và lưu thẻ."
                            }
                        is CoreResult.Failure ->
                            statusBanner = formatMomentsErrorVi(res.error)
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
                        text = "${moment.sense} · ${moment.phonetic}",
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
                        text = "Chưa có khoảnh khắc mới",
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
        title = "Gửi khoảnh khắc",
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
    onRequestDeleteAccount: () -> Unit,
    onDismiss: () -> Unit,
) {
    WordwayBottomSheet(
        title = "Cài đặt Moments",
        subtitle = "$displayName · Vòng bạn $circleCount/$circleLimit",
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
        WordwayGhostButton(
            text = "Xóa hồ sơ Moments",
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
                    "Bạn vẫn dùng đầy đủ Camera Hỏi đáp, Bộ sưu tập, Ôn tập và Minigames " +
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
                    text = "Chơi game",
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

@Composable
private fun MomentsOnboardingCard(
    provider: MomentAuthProvider,
    displayName: String,
    providerToken: String,
    dateOfBirth: String,
    attested16Plus: Boolean,
    onProviderChange: (MomentAuthProvider) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onProviderTokenChange: (String) -> Unit,
    onDateOfBirthChange: (String) -> Unit,
    onAttestedChange: (Boolean) -> Unit,
    onActivate: () -> Unit,
) {
    WordwayCard(
        cornerRadius = 24.dp,
        contentPadding = PaddingValues(20.dp),
        showBottomLip = true,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WordwayMascotView(
                pose = WordwayMascotPose.FRIENDS,
                height = 72.dp,
                animated = true,
                showShadow = false,
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = "Bật Moments",
                    style = WordwayDesign.typography.titleLarge,
                )
                WordwayText(
                    text = "Gửi ảnh từ vựng lên widget nhóm bạn thân (tối đa 20 bạn).",
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MomentAuthProvider.entries.forEach { option ->
                val label =
                    when (option) {
                        MomentAuthProvider.EMAIL_OTP -> "Email"
                        MomentAuthProvider.GOOGLE -> "Google"
                        MomentAuthProvider.APPLE -> "Apple"
                    }
                WordwayTonalChip(
                    text = label,
                    selected = provider == option,
                    onClick = { onProviderChange(option) },
                )
            }
        }
        WordwayTextField(
            value = displayName,
            onValueChange = onDisplayNameChange,
            label = "Tên hiển thị",
        )
        WordwayTextField(
            value = providerToken,
            onValueChange = onProviderTokenChange,
            label = "Email hoặc mã xác thực",
        )
        WordwayTextField(
            value = dateOfBirth,
            onValueChange = onDateOfBirthChange,
            label = "Ngày sinh",
            placeholder = "VD: 2004-08-15",
        )
        WordwayCheckboxRow(
            checked = attested16Plus,
            label = "Tôi xác nhận mình từ đủ 16 tuổi trở lên.",
            onCheckedChange = onAttestedChange,
        )
        val canActivate =
            attested16Plus &&
                displayName.isNotBlank() &&
                providerToken.isNotBlank() &&
                dateOfBirth.isNotBlank()
        WordwayPrimaryButton(
            text = "Bật Wordway Moments",
            tone = WordwayButtonTone.BURNT_ORANGE,
            enabled = canActivate,
            modifier = Modifier.fillMaxWidth(),
            onClick = onActivate,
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
                            text = "${item.sense} · ${item.phonetic}",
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

private fun formatMomentsErrorVi(error: CoreError): String = CoreErrorFormatter.formatVi(error)
