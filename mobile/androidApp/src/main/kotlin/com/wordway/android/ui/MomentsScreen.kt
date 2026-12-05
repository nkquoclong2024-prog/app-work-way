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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.platform.AndroidPrivacyBlurProcessor
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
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
    CIRCLE("Vòng bạn bè"),
    DISCOVER("Discover"),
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
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var isProcessingPrivacyBlur by remember { mutableStateOf(false) }

    var provider by remember { mutableStateOf(MomentAuthProvider.EMAIL_OTP) }
    var displayName by remember { mutableStateOf("Minh") }
    var dateOfBirth by remember { mutableStateOf("2003-05-15") }
    var providerToken by remember { mutableStateOf("minh@wordway.app") }
    var attested16Plus by remember { mutableStateOf(false) }

    var latestInviteCode by remember { mutableStateOf<String?>(null) }
    var inviteCodeInput by remember { mutableStateOf("") }
    var shareVisibility by remember { mutableStateOf(MomentVisibility.DIRECT) }
    var selectedCardId by remember(preselectedCardId) { mutableStateOf(preselectedCardId) }
    var selectedFriendIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedTtl by remember { mutableStateOf(DirectMomentTtl.DAYS_7) }
    var applyPrivacyBlur by remember { mutableStateOf(true) }
    var sentMoments by remember { mutableStateOf<List<SentMomentItem>>(emptyList()) }
    var missingTrackPrompt by remember { mutableStateOf<Pair<String, TargetLanguage>?>(null) }

    val eligibleCards =
        remember(uiState.savedCardCount, uiState.activeTrack?.id, shareVisibility) {
            viewModel.momentEligibleCards(publicOnly = shareVisibility == MomentVisibility.PUBLIC)
        }

    LaunchedEffect(eligibleCards, preselectedCardId) {
        val preferred = preselectedCardId?.takeIf { id -> eligibleCards.any { it.id == id } }
        when {
            preferred != null -> selectedCardId = preferred
            selectedCardId == null || eligibleCards.none { it.id == selectedCardId } ->
                selectedCardId = eligibleCards.firstOrNull()?.id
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

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.SunlitCream)) {
        WordwaySceneryBackdrop(
            showCornerBlobs = true,
            showSparkles = true,
            showMeadowHills = false,
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 116.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    WordwayWordmark(fontSize = 26.sp, showRays = true)
                    WordwayText(
                        text = "Gửi thẻ từ vựng tới bạn thân (tối đa 20 bạn) · Không bình luận · Không nhắn tin",
                        style = WordwayDesign.typography.labelChip,
                        color = WordwayColors.InkSecondary,
                    )
                }
            }

            statusBanner?.let { message ->
                item { WordwayNoticeBanner(text = message) }
            }

            if (account.ageGateLockedUnder16) {
                item {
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
                                pose = WordwayMascotPose.BOOK,
                                height = 116.dp,
                                animated = true,
                                showShadow = true,
                                showSparkles = true,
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
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                            WordwayText(
                                text =
                                    "Bạn vẫn dùng đầy đủ Camera Hỏi đáp, Bộ sưu tập, Ôn tập và Minigames " +
                                        "ngoại tuyến mà không cần tài khoản.",
                                style = WordwayDesign.typography.bodyMedium,
                                color = WordwayColors.InkSecondary,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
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
            } else if (!account.isSignedIn) {
                item {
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
                                pose = WordwayMascotPose.CARDS,
                                height = 70.dp,
                                animated = true,
                                showShadow = false,
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                WordwayText(
                                    text = "Bật Moments tùy chọn (16+)",
                                    style = WordwayDesign.typography.titleLarge,
                                )
                                WordwayText(
                                    text = "Gửi thẻ từ vựng lên widget bạn thân và khám phá Discover.",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MomentAuthProvider.entries.forEach { option ->
                                val label =
                                    when (option) {
                                        MomentAuthProvider.EMAIL_OTP -> "Email OTP"
                                        MomentAuthProvider.GOOGLE -> "Google"
                                        MomentAuthProvider.APPLE -> "Apple"
                                    }
                                WordwayTonalChip(
                                    text = label,
                                    selected = provider == option,
                                    onClick = { provider = option },
                                )
                            }
                        }
                        WordwayTextField(
                            value = displayName,
                            onValueChange = { displayName = it },
                            label = "Tên hiển thị",
                        )
                        WordwayTextField(
                            value = providerToken,
                            onValueChange = { providerToken = it },
                            label = "Email hoặc mã xác thực",
                        )
                        WordwayTextField(
                            value = dateOfBirth,
                            onValueChange = { dateOfBirth = it },
                            label = "Ngày sinh (YYYY-MM-DD)",
                        )
                        WordwayCheckboxRow(
                            checked = attested16Plus,
                            label = "Tôi xác nhận mình từ đủ 16 tuổi trở lên.",
                            onCheckedChange = { attested16Plus = it },
                        )
                        val canActivateMoments =
                            attested16Plus &&
                                displayName.isNotBlank() &&
                                providerToken.isNotBlank() &&
                                dateOfBirth.isNotBlank()
                        if (!attested16Plus) {
                            WordwayText(
                                text = "Hãy đánh dấu ô xác nhận đủ 16 tuổi ở trên để bật Moments.",
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkSecondary,
                            )
                        }
                        WordwayPrimaryButton(
                            text = "Bật Wordway Moments",
                            tone = WordwayButtonTone.BURNT_ORANGE,
                            enabled = canActivateMoments,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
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
                }
            } else {
                item {
                    WordwaySegmentedBar(
                        options = MomentsSection.entries.map { it.labelVi },
                        selectedIndex = if (section == MomentsSection.CIRCLE) 0 else 1,
                        onSelectIndex = { idx ->
                            section = if (idx == 0) MomentsSection.CIRCLE else MomentsSection.DISCOVER
                        },
                    )
                }

                if (section == MomentsSection.CIRCLE) {
                    item {
                        WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp), showBottomLip = true) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WordwayText(
                                    text = account.displayName ?: "Hồ sơ Moments",
                                    style = WordwayDesign.typography.titleLarge,
                                )
                                WordwayPillTag(
                                    text = "Vòng bạn ${account.circleCount}/${account.circleLimit}",
                                    background = WordwayColors.ActionGreenSoft,
                                    contentColor = WordwayColors.PamGoodInk,
                                    borderColor = null,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                WordwayPrimaryButton(
                                    text = "Tạo mã mời",
                                    icon = WordwayIconGlyph.PLUS,
                                    tone = WordwayButtonTone.TANGERINE,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        scope.launch {
                                            when (val res = viewModel.createFriendInvite()) {
                                                is CoreResult.Success -> {
                                                    latestInviteCode = res.value.inviteCode
                                                    statusBanner = "Mã mời bạn thân: ${res.value.inviteCode}"
                                                }
                                                is CoreResult.Failure ->
                                                    statusBanner = formatMomentsErrorVi(res.error)
                                            }
                                        }
                                    },
                                )
                                WordwaySecondaryButton(
                                    text = "Đồng bộ",
                                    icon = WordwayIconGlyph.REFRESH,
                                    compact = true,
                                    modifier = Modifier.weight(0.85f),
                                    onClick = {
                                        scope.launch {
                                            val inboxRes = viewModel.refreshMomentsInbox()
                                            val sent = viewModel.listSentMoments()
                                            if (sent is CoreResult.Success) {
                                                sentMoments = sent.value
                                            }
                                            statusBanner =
                                                when (inboxRes) {
                                                    is CoreResult.Success -> "Đã đồng bộ hộp thư và widget Moments."
                                                    is CoreResult.Failure -> formatMomentsErrorVi(inboxRes.error)
                                                }
                                        }
                                    },
                                )
                            }
                            latestInviteCode?.let { code ->
                                WordwayNoticeBanner(text = "Mã mời đang hoạt động: $code")
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                WordwayTextField(
                                    value = inviteCodeInput,
                                    onValueChange = { inviteCodeInput = it },
                                    label = "Nhập mã mời bạn",
                                    placeholder = "Nhập mã (hoặc WW-DEMO-LAN)...",
                                    modifier = Modifier.weight(1f),
                                )
                                WordwayPrimaryButton(
                                    text = "Kết bạn",
                                    tone = WordwayButtonTone.SUCCESS,
                                    compact = true,
                                    enabled = inviteCodeInput.isNotBlank(),
                                    modifier = Modifier.width(112.dp),
                                    onClick = {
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
                                )
                            }
                            if (uiState.circleFriends.isEmpty()) {
                                WordwayText(
                                    text =
                                        "Mẹo thử nhanh: nhập mã WW-DEMO-LAN rồi bấm Kết bạn " +
                                            "để trải nghiệm vòng bạn bè và thẻ nhận được.",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                )
                            }
                            uiState.circleFriends.forEach { friend ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    WordwayText(friend.displayName, style = WordwayDesign.typography.titleSmall)
                                    WordwayGhostButton(
                                        text = "Hủy bạn",
                                        isDanger = true,
                                        onClick = {
                                            scope.launch {
                                                when (val res = viewModel.removeCircleFriend(friend.accountId)) {
                                                    is CoreResult.Success -> {
                                                        selectedFriendIds = selectedFriendIds - friend.accountId
                                                        statusBanner =
                                                            "Đã hủy kết bạn 2 chiều với ${friend.displayName}."
                                                    }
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

                    if (uiState.pendingMomentSends.isNotEmpty()) {
                        item {
                            WordwayNoticeBanner(
                                text = "${uiState.pendingMomentSends.size} khoảnh khắc sẽ tự gửi khi có mạng",
                                actionLabel = "Thử lại",
                                onAction = {
                                    scope.launch {
                                        val res = viewModel.retryPendingMoments()
                                        if (res is CoreResult.Success) {
                                            statusBanner = "Đã gửi lại ${res.value.sentCount} khoảnh khắc."
                                        }
                                    }
                                },
                            )
                        }
                    }

                    item {
                        WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                            WordwayText(
                                text = "Gửi thẻ qua Moments",
                                style = WordwayDesign.typography.titleLarge,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                WordwayTonalChip(
                                    text = "Bạn thân (Widget)",
                                    selected = shareVisibility == MomentVisibility.DIRECT,
                                    onClick = { shareVisibility = MomentVisibility.DIRECT },
                                )
                                WordwayTonalChip(
                                    text = "Công khai Discover",
                                    selected = shareVisibility == MomentVisibility.PUBLIC,
                                    onClick = {
                                        shareVisibility = MomentVisibility.PUBLIC
                                        applyPrivacyBlur = true
                                    },
                                )
                            }
                            if (shareVisibility == MomentVisibility.PUBLIC) {
                                WordwayText(
                                    text =
                                        "Chỉ thẻ chụp bằng camera mới đăng lên Discover. " +
                                            "Ảnh luôn được làm mờ khuôn mặt và biển số trước khi duyệt.",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                )
                            }
                            if (eligibleCards.isEmpty()) {
                                WordwayText(
                                    text =
                                        if (shareVisibility == MomentVisibility.PUBLIC) {
                                            "Chưa có thẻ chụp từ Camera để đăng Discover — " +
                                                "hãy chụp và lưu một thẻ ở tab Camera trước nhé."
                                        } else {
                                            "Chưa có thẻ hoàn chỉnh để gửi — " +
                                                "hãy chụp ảnh hoặc tạo thẻ ở tab Camera/Thẻ trước nhé."
                                        },
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                )
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    eligibleCards.take(8).forEach { card ->
                                        WordwayTonalChip(
                                            text = card.term,
                                            selected = selectedCardId == card.id,
                                            onClick = {
                                                selectedCardId = card.id
                                                onConsumePreselectedCard()
                                            },
                                        )
                                    }
                                }
                            }
                            if (shareVisibility == MomentVisibility.DIRECT) {
                                if (uiState.circleFriends.isEmpty()) {
                                    WordwayText(
                                        text =
                                            "Cần ít nhất 1 bạn trong Vòng bạn bè để gửi trực tiếp " +
                                                "(hoặc chuyển sang Công khai Discover).",
                                        style = WordwayDesign.typography.bodySmall,
                                        color = WordwayColors.InkSecondary,
                                    )
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        uiState.circleFriends.forEach { friend ->
                                            val picked = friend.accountId in selectedFriendIds
                                            WordwayTonalChip(
                                                text = friend.displayName,
                                                selected = picked,
                                                onClick = {
                                                    selectedFriendIds =
                                                        if (picked) {
                                                            selectedFriendIds - friend.accountId
                                                        } else {
                                                            selectedFriendIds + friend.accountId
                                                        }
                                                },
                                            )
                                        }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    DirectMomentTtl.entries.forEach { ttl ->
                                        WordwayTonalChip(
                                            text = ttl.wireValue,
                                            selected = selectedTtl == ttl,
                                            onClick = { selectedTtl = ttl },
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val blurLabel =
                                    if (shareVisibility == MomentVisibility.PUBLIC) {
                                        "Làm mờ khuôn mặt & biển số (bắt buộc)"
                                    } else {
                                        "Làm mờ khuôn mặt & biển số"
                                    }
                                WordwayText(
                                    text = blurLabel,
                                    style = WordwayDesign.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                WordwayToggle(
                                    checked = applyPrivacyBlur || shareVisibility == MomentVisibility.PUBLIC,
                                    enabled = shareVisibility == MomentVisibility.DIRECT,
                                    onCheckedChange = { applyPrivacyBlur = it },
                                )
                            }
                            val canSubmit =
                                !isProcessingPrivacyBlur &&
                                    selectedCardId != null &&
                                    (shareVisibility == MomentVisibility.PUBLIC || selectedFriendIds.isNotEmpty())
                            WordwayPrimaryButton(
                                text =
                                    when {
                                        isProcessingPrivacyBlur -> "Đang làm mờ khuôn mặt & biển số..."
                                        shareVisibility == MomentVisibility.PUBLIC -> "Đăng lên Discover"
                                        else -> "Gửi bạn ngay"
                                    },
                                icon = WordwayIconGlyph.SHARE,
                                tone = WordwayButtonTone.SUCCESS,
                                enabled = canSubmit,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val cardId = selectedCardId ?: return@WordwayPrimaryButton
                                    val sourceCard = eligibleCards.firstOrNull { it.id == cardId }
                                    val shouldBlur =
                                        applyPrivacyBlur || shareVisibility == MomentVisibility.PUBLIC
                                    scope.launch {
                                        isProcessingPrivacyBlur = true
                                        val blurResult =
                                            privacyBlurProcessor.prepareMomentPhoto(
                                                sourceUriString = sourceCard?.coverPhoto?.uri,
                                                fallbackCardId = cardId,
                                                applyPrivacyBlur = shouldBlur,
                                            )
                                        isProcessingPrivacyBlur = false
                                        val blurSummary =
                                            if (shouldBlur && blurResult.totalRegionsBlurred > 0) {
                                                " (đã làm mờ ${blurResult.facesDetected} khuôn mặt, " +
                                                    "${blurResult.platesDetected} biển số)"
                                            } else {
                                                ""
                                            }
                                        if (shareVisibility == MomentVisibility.PUBLIC) {
                                            when (
                                                val res =
                                                    viewModel.publishPublicMoment(cardId, blurResult.payload)
                                            ) {
                                                is CoreResult.Success -> {
                                                    statusBanner =
                                                        when (res.value.moderationStatus) {
                                                            MomentModerationStatus.APPROVED ->
                                                                "Đã đăng thẻ lên Discover$blurSummary."
                                                            MomentModerationStatus.PENDING ->
                                                                "Thẻ đang chờ kiểm duyệt tự động$blurSummary."
                                                            MomentModerationStatus.REJECTED,
                                                            MomentModerationStatus.HIDDEN,
                                                            ->
                                                                "Chưa được duyệt: ${res.value.rejectionReason ?: ""}"
                                                        }
                                                    val sent = viewModel.listSentMoments()
                                                    if (sent is CoreResult.Success) {
                                                        sentMoments = sent.value
                                                    }
                                                }
                                                is CoreResult.Failure ->
                                                    statusBanner = "Không đăng được lên Discover: ${res.error}"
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
                                                                "Ngoại tuyến — thẻ sẽ tự gửi khi có mạng."
                                                        }
                                                    val sent = viewModel.listSentMoments()
                                                    if (sent is CoreResult.Success) {
                                                        sentMoments = sent.value
                                                    }
                                                }
                                                is CoreResult.Failure ->
                                                    statusBanner = "Chưa gửi được thẻ: ${res.error}"
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }

                    item {
                        WordwayText(
                            text = "Thẻ đã nhận (${uiState.inboxMoments.size})",
                            style = WordwayDesign.typography.titleLarge,
                        )
                    }
                    if (uiState.inboxMoments.isEmpty()) {
                        item {
                            WordwayText(
                                text =
                                    "Chưa có thẻ nào từ bạn thân. " +
                                        "Widget chỉ hiển thị thẻ của người trong Vòng bạn bè.",
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkSecondary,
                            )
                        }
                    } else {
                        items(uiState.inboxMoments, key = { it.momentId }) { moment ->
                            WordwayCard(
                                cornerRadius = 20.dp,
                                contentPadding = PaddingValues(16.dp),
                                showBottomLip = true,
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    WordwayText(
                                        text = moment.term,
                                        style = WordwayDesign.typography.headlineSmall,
                                    )
                                    val senderLang = moment.targetLanguage.isoCode.uppercase()
                                    WordwayPillTag(
                                        text = "${moment.senderDisplayName} · $senderLang",
                                        background = WordwayColors.ActionGreenSoft,
                                        contentColor = WordwayColors.PamGoodInk,
                                        borderColor = null,
                                    )
                                }
                                WordwayText(
                                    text = "${moment.sense} · ${moment.phonetic}",
                                    style = WordwayDesign.typography.bodyMedium,
                                    color = WordwayColors.InkSecondary,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    WordwayPrimaryButton(
                                        text = if (moment.savedLocally) "Đã lưu" else "Lưu về bộ thẻ",
                                        icon = WordwayIconGlyph.CHECK,
                                        tone = WordwayButtonTone.SUCCESS,
                                        enabled = !moment.savedLocally,
                                        compact = true,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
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
                                                        statusBanner = "Lỗi lưu thẻ: ${res.error}"
                                                }
                                            }
                                        },
                                    )
                                    WordwaySecondaryButton(
                                        text = "Nghe",
                                        icon = WordwayIconGlyph.SPEAKER,
                                        compact = true,
                                        modifier = Modifier.width(108.dp),
                                        onClick = {
                                            val lang = LanguageCode.fromIsoCode(moment.targetLanguage.isoCode)
                                            scope.launch { ttsOrchestrator.speakWordByWord(moment.term, lang) }
                                        },
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    WordwayGhostButton(
                                        text = "Báo cáo",
                                        icon = WordwayIconGlyph.FLAG,
                                        onClick = {
                                            scope.launch {
                                                viewModel.reportMoment(
                                                    momentId = moment.momentId,
                                                    reason = MomentReportReason.NON_LEARNING_CONTENT,
                                                )
                                                statusBanner = "Đã gửi báo cáo kiểm duyệt."
                                            }
                                        },
                                    )
                                    moment.senderAccountId?.let { senderId ->
                                        WordwayGhostButton(
                                            text = "Chặn người gửi",
                                            isDanger = true,
                                            onClick = {
                                                scope.launch {
                                                    val res = viewModel.blockSender(senderId, moment.senderDisplayName)
                                                    if (res is CoreResult.Success) {
                                                        val anon = res.value.savedCardsAnonymized
                                                        statusBanner =
                                                            "Đã chặn ${moment.senderDisplayName} và ẩn danh $anon thẻ đã lưu."
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (sentMoments.isNotEmpty()) {
                        item {
                            WordwayText(
                                text = "Thẻ đã gửi (${sentMoments.size})",
                                style = WordwayDesign.typography.titleLarge,
                            )
                        }
                        items(sentMoments, key = { it.moment.momentId }) { sent ->
                            WordwayCard(cornerRadius = 18.dp, contentPadding = PaddingValues(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        WordwayText(sent.moment.term, style = WordwayDesign.typography.titleMedium)
                                        WordwayText(
                                            text = "${sent.saveCount} lượt lưu · ${sent.moment.moderationStatus.name}",
                                            style = WordwayDesign.typography.labelNav,
                                            color = WordwayColors.InkSecondary,
                                        )
                                    }
                                    WordwayGhostButton(
                                        text = "Thu hồi",
                                        isDanger = true,
                                        onClick = {
                                            scope.launch {
                                                viewModel.withdrawMoment(sent.moment.momentId)
                                                val refreshed = viewModel.listSentMoments()
                                                if (refreshed is CoreResult.Success) {
                                                    sentMoments = refreshed.value
                                                }
                                                statusBanner = "Đã thu hồi khoảnh khắc."
                                            }
                                        },
                                    )
                                }
                                if (sent.savedByFriends.isNotEmpty()) {
                                    val names = sent.savedByFriends.joinToString { it.displayName }
                                    WordwayText("Bạn đã lưu: $names", style = WordwayDesign.typography.bodySmall)
                                }
                            }
                        }
                    }

                    item {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(WordwayColors.DangerSoft)
                                    .border(
                                        1.5.dp,
                                        WordwayColors.DangerInk.copy(alpha = 0.25f),
                                        RoundedCornerShape(16.dp),
                                    ).clickable {
                                        scope.launch {
                                            when (val res = viewModel.deleteMomentsAccount()) {
                                                is CoreResult.Success -> {
                                                    sentMoments = emptyList()
                                                    selectedFriendIds = emptySet()
                                                    statusBanner =
                                                        "Đã xóa hồ sơ Moments. Thẻ học ngoại tuyến của bạn vẫn giữ nguyên."
                                                }
                                                is CoreResult.Failure ->
                                                    statusBanner = formatMomentsErrorVi(res.error)
                                            }
                                        }
                                    }.padding(vertical = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayText(
                                text = "Xóa hồ sơ Moments",
                                style = WordwayDesign.typography.labelButton,
                                color = WordwayColors.DangerInk,
                            )
                        }
                    }
                } else {
                    item {
                        WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WordwayText(
                                    text = "Discover cộng đồng",
                                    style = WordwayDesign.typography.titleLarge,
                                )
                                WordwayToggle(
                                    checked = account.discoverEnabled,
                                    onCheckedChange = { enabled ->
                                        scope.launch {
                                            when (val res = viewModel.setDiscoverEnabled(enabled)) {
                                                is CoreResult.Success -> {
                                                    if (res.value) {
                                                        val feedRes = viewModel.refreshDiscoverFeed()
                                                        statusBanner =
                                                            when (feedRes) {
                                                                is CoreResult.Success ->
                                                                    "Đã bật Discover và tải ${feedRes.value.items.size} thẻ mới."
                                                                is CoreResult.Failure ->
                                                                    formatMomentsErrorVi(feedRes.error)
                                                            }
                                                    } else {
                                                        statusBanner = "Đã tắt Discover."
                                                    }
                                                }
                                                is CoreResult.Failure ->
                                                    statusBanner = formatMomentsErrorVi(res.error)
                                            }
                                        }
                                    },
                                )
                            }
                            WordwayText(
                                text = "Tắt mặc định. Bộ thẻ luôn ở trên máy bạn — chỉ hỗ trợ Lưu và Báo cáo.",
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkSecondary,
                            )
                            if (account.discoverEnabled) {
                                WordwaySecondaryButton(
                                    text = "Làm mới Discover",
                                    icon = WordwayIconGlyph.REFRESH,
                                    compact = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        scope.launch {
                                            statusBanner =
                                                when (val feedRes = viewModel.refreshDiscoverFeed()) {
                                                    is CoreResult.Success ->
                                                        "Đã làm mới Discover (${feedRes.value.items.size} thẻ)."
                                                    is CoreResult.Failure ->
                                                        formatMomentsErrorVi(feedRes.error)
                                                }
                                        }
                                    },
                                )
                            }
                        }
                    }

                    if (account.discoverEnabled) {
                        if (uiState.discoverFeed.isEmpty()) {
                            item {
                                WordwayNoticeBanner(
                                    text =
                                        uiState.discoverExhaustedNoticeVi
                                            ?: "Chưa có thẻ mới trong Discover — hãy bấm làm mới nhé.",
                                )
                            }
                        } else {
                            val topItem = uiState.discoverFeed.first()
                            item(key = "discover-stack-${topItem.momentId}") {
                                DiscoverCardStack(
                                    item = topItem,
                                    remainingCount = uiState.discoverFeed.size,
                                    onSpeak = {
                                        val lang = LanguageCode.fromIsoCode(topItem.targetLanguage.isoCode)
                                        scope.launch { ttsOrchestrator.speakWordByWord(topItem.term, lang) }
                                    },
                                    onSave = {
                                        scope.launch {
                                            when (val res = viewModel.saveDiscoverMomentAsCard(topItem.momentId)) {
                                                is CoreResult.Success ->
                                                    when (val out = res.value) {
                                                        is SaveDiscoverMomentOutcome.Saved ->
                                                            statusBanner = "Đã lưu thẻ '${out.card.term}' từ Discover."
                                                        is SaveDiscoverMomentOutcome.DuplicateFound ->
                                                            statusBanner = "Thẻ đã có trong Bộ sưu tập."
                                                        is SaveDiscoverMomentOutcome.MomentGone ->
                                                            statusBanner = out.noticeVi
                                                    }
                                                is CoreResult.Failure ->
                                                    statusBanner = "Không lưu được thẻ: ${res.error}"
                                            }
                                        }
                                    },
                                    onNext = {
                                        viewModel.markDiscoverMomentSeen(
                                            momentId = topItem.momentId,
                                            reason = SeenMomentReason.VIEWED,
                                        )
                                    },
                                    onReport = {
                                        scope.launch {
                                            viewModel.reportDiscoverMoment(
                                                momentId = topItem.momentId,
                                                reason = MomentReportReason.NON_LEARNING_CONTENT,
                                            )
                                            statusBanner = "Đã báo cáo và ẩn thẻ khỏi Discover."
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    missingTrackPrompt?.let { (momentId, missingLang) ->
        WordwayDialog(
            title = "Thêm ngôn ngữ ${missingLang.isoCode.uppercase()}?",
            onDismissRequest = { missingTrackPrompt = null },
            confirmText = "Thêm & lưu",
            confirmTone = WordwayButtonTone.SUCCESS,
            onConfirm = {
                missingTrackPrompt = null
                scope.launch {
                    val res = viewModel.saveReceivedMomentAsCard(momentId, createMissingTrack = true)
                    if (res is CoreResult.Success && res.value is SaveMomentOutcome.Saved) {
                        statusBanner =
                            "Đã thêm ngôn ngữ ${missingLang.isoCode.uppercase()} và lưu thẻ."
                    }
                }
            },
            dismissText = "Để sau",
            badgePose = WordwayMascotPose.BOOK,
            headerTint = WordwayColors.HeroMintBg,
        ) {
            WordwayText(
                text =
                    "Thẻ này thuộc ngôn ngữ ${missingLang.isoCode.uppercase()} mà bạn chưa bật học. " +
                        "Wordway sẽ tạo bộ thẻ riêng cho ngôn ngữ này và lưu thẻ ngay.",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
        }
    }
}

@Composable
private fun DiscoverCardStack(
    item: DiscoverMoment,
    remainingCount: Int,
    onSpeak: () -> Unit,
    onSave: () -> Unit,
    onNext: () -> Unit,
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
                            .height(348.dp)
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
                            .height(348.dp)
                            .clip(deckShape)
                            .background(WordwayColors.StackPeekMid)
                            .border(1.5.dp, WordwayColors.BorderCrisp, deckShape),
                )
            }

            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(348.dp)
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
                            text = "$sourceBadge · ${item.topic}",
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkOnDark,
                        )
                    }
                    Box(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(WordwayColors.CameraGlass)
                                .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(16.dp))
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        WordwayText(
                            text = "${item.difficulty.name} · Còn $remainingCount",
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkOnDark,
                        )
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
                    Box(
                        modifier =
                            Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(WordwayColors.CameraGlass)
                                .border(1.dp, WordwayColors.CameraGlassStroke, CircleShape)
                                .clickable(onClick = onSpeak),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.SPEAKER,
                            tint = WordwayColors.InkOnDark,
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
                text = "Lưu về bộ thẻ",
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
        WordwayGhostButton(
            text = "Báo cáo nội dung không phù hợp",
            icon = WordwayIconGlyph.FLAG,
            isDanger = true,
            onClick = onReport,
        )
    }
}

private fun formatMomentsErrorVi(error: CoreError): String =
    when (error) {
        CoreError.MomentsAgeGateLocked ->
            "Moments chỉ dành cho người học từ 16 tuổi trở lên."
        CoreError.MomentsAccountRequired ->
            "Vui lòng bật hồ sơ Moments trước khi sử dụng."
        CoreError.MomentsTransportNotConfigured ->
            "Chưa cấu hình máy chủ Moments."
        CoreError.DiscoverNotEnabled ->
            "Hãy bật Discover trước khi tải danh sách thẻ."
        is CoreError.InvalidMomentInput -> error.reason
        is CoreError.MomentsRequestFailed ->
            if (error.code == "NOT_FOUND") {
                "Mã mời không hợp lệ hoặc đã hết hạn."
            } else {
                "Không thể thực hiện (${error.code}): ${error.reason}"
            }
        is CoreError.CircleLimitReached ->
            "Vòng bạn bè đã đạt tối đa ${error.limit} bạn."
        is CoreError.ManualCardNotEligibleForDiscover ->
            "Chỉ thẻ chụp bằng camera mới có thể đăng lên Discover."
        is CoreError.IncompleteCardNotEligible ->
            "Thẻ chưa đủ nghĩa nên chưa thể gửi qua Moments."
        is CoreError.MomentsAccountSuspended ->
            "Tài khoản Moments đang tạm khóa: ${error.reason}"
        else -> "Chưa thể thực hiện: $error"
    }
