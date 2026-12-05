package com.wordway.android.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wordway.android.platform.AndroidMomentPhotoProcessor
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.moments.DirectMomentTtl
import com.wordway.shared.core.moments.MomentAuthProvider
import com.wordway.shared.core.moments.MomentModerationStatus
import com.wordway.shared.core.moments.MomentReportReason
import com.wordway.shared.core.moments.MomentVisibility
import com.wordway.shared.core.moments.SaveDiscoverMomentOutcome
import com.wordway.shared.core.moments.SaveMomentOutcome
import com.wordway.shared.core.moments.SeenMomentReason
import com.wordway.shared.core.moments.SendMomentOutcome
import com.wordway.shared.core.moments.SentMomentItem
import com.wordway.shared.core.moments.SquarePhotoPayload
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch

@Composable
fun MomentsScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    preselectedCardId: String? = null,
    onConsumePreselectedCard: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val account = uiState.momentsAccount
    var statusBanner by remember { mutableStateOf<String?>(null) }

    // Onboarding state (F-71, F-84)
    var provider by remember { mutableStateOf(MomentAuthProvider.EMAIL_OTP) }
    var displayName by remember { mutableStateOf("Minh") }
    var dateOfBirth by remember { mutableStateOf("2003-05-15") }
    var providerToken by remember { mutableStateOf("minh@wordway.app") }
    var attested16Plus by remember { mutableStateOf(false) }

    // Circle & send state (F-72, F-76, F-78, F-81, F-86, F-91)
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

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Wordway Moments (EPIC-07)", style = MaterialTheme.typography.titleLarge)
            Text(
                text = "Chia sẻ thẻ qua nhóm bạn thân đối xứng (tối đa 20 bạn) • Không bình luận • Không DM.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        statusBanner?.let { message ->
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(message, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        if (account.ageGateLockedUnder16) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "Moments chỉ dành cho người học từ 16 tuổi trở lên (F-84)",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text =
                                "Bạn vẫn có thể dùng toàn bộ Hỏi đáp, Bộ sưu tập, Ôn tập FSRS-5 " +
                                    "và Minigames ngoại tuyến mà không cần tài khoản.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        } else if (!account.isSignedIn) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Tạo tài khoản Moments tùy chọn (16+)", style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MomentAuthProvider.entries.forEach { option ->
                                FilterChip(
                                    selected = provider == option,
                                    onClick = { provider = option },
                                    label = { Text(option.name) },
                                )
                            }
                        }
                        OutlinedTextField(
                            value = displayName,
                            onValueChange = { displayName = it },
                            label = { Text("Tên hiển thị") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = providerToken,
                            onValueChange = { providerToken = it },
                            label = { Text("Email OTP / Mã xác thực") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = dateOfBirth,
                            onValueChange = { dateOfBirth = it },
                            label = { Text("Ngày sinh (YYYY-MM-DD)") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = attested16Plus,
                                onCheckedChange = { attested16Plus = it },
                            )
                            Text("Tôi xác nhận mình từ đủ 16 tuổi trở lên.")
                        }
                        Button(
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
                                            statusBanner = "Không thể kích hoạt Moments: ${res.error}"
                                    }
                                }
                            },
                        ) {
                            Text("Bật Wordway Moments")
                        }
                    }
                }
            }
        } else {
            // Signed-in account summary + symmetric Circle (F-76, EC-40)
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text =
                                "Tài khoản: ${account.displayName} • " +
                                    "Circle ${account.circleCount}/${account.circleLimit}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        val res = viewModel.createFriendInvite()
                                        if (res is CoreResult.Success) {
                                            latestInviteCode = res.value.inviteCode
                                            statusBanner = "Mã mời Circle: ${res.value.inviteCode}"
                                        }
                                    }
                                },
                            ) {
                                Text("Tạo mã mời bạn")
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        viewModel.refreshMomentsInbox()
                                        val sent = viewModel.listSentMoments()
                                        if (sent is CoreResult.Success) {
                                            sentMoments = sent.value
                                        }
                                        statusBanner = "Đã đồng bộ hộp thư & widget Moments."
                                    }
                                },
                            ) {
                                Text("Đồng bộ")
                            }
                        }
                        latestInviteCode?.let { code ->
                            Text("Mã mời đang hoạt động: $code", style = MaterialTheme.typography.bodySmall)
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = inviteCodeInput,
                                onValueChange = { inviteCodeInput = it },
                                label = { Text("Nhập mã mời bạn") },
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = {
                                    scope.launch {
                                        val res = viewModel.acceptFriendInvite(inviteCodeInput)
                                        if (res is CoreResult.Success) {
                                            inviteCodeInput = ""
                                            statusBanner = "Đã kết bạn 2 chiều với ${res.value.displayName}."
                                        }
                                    }
                                },
                            ) {
                                Text("Kết bạn")
                            }
                        }
                        uiState.circleFriends.forEach { friend ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("• ${friend.displayName}", style = MaterialTheme.typography.bodyMedium)
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            viewModel.removeCircleFriend(friend.accountId)
                                            statusBanner = "Đã hủy kết bạn 2 chiều với ${friend.displayName}."
                                        }
                                    },
                                ) {
                                    Text("Hủy bạn")
                                }
                            }
                        }
                    }
                }
            }

            // Offline send outbox retry banner (EC-36)
            if (uiState.pendingMomentSends.isNotEmpty()) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${uiState.pendingMomentSends.size} Moment chờ gửi lại (EC-36)")
                            Button(
                                onClick = {
                                    scope.launch {
                                        val res = viewModel.retryPendingMoments()
                                        if (res is CoreResult.Success) {
                                            statusBanner = "Đã gửi lại ${res.value.sentCount} Moment."
                                        }
                                    }
                                },
                            ) {
                                Text("Thử gửi lại")
                            }
                        }
                    }
                }
            }

            // Quick Send DirectMoment / PublicMoment composer (F-72, F-73, F-78, F-81, F-86, F-91)
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Gửi Moment (Mặc định: Nhóm bạn thân)", style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = shareVisibility == MomentVisibility.DIRECT,
                                onClick = { shareVisibility = MomentVisibility.DIRECT },
                                label = { Text("Bạn thân (F-72)") },
                            )
                            FilterChip(
                                selected = shareVisibility == MomentVisibility.PUBLIC,
                                onClick = {
                                    shareVisibility = MomentVisibility.PUBLIC
                                    applyPrivacyBlur = true
                                },
                                label = { Text("Công khai Discover (F-86)") },
                            )
                        }
                        if (shareVisibility == MomentVisibility.PUBLIC) {
                            Text(
                                text =
                                    "ManualCard không thể đăng công khai. " +
                                        "Bắt buộc làm mờ khuôn mặt/biển số & qua kiểm duyệt tự động (F-91).",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            eligibleCards.take(8).forEach { card ->
                                FilterChip(
                                    selected = selectedCardId == card.id,
                                    onClick = {
                                        selectedCardId = card.id
                                        onConsumePreselectedCard()
                                    },
                                    label = { Text(card.term) },
                                )
                            }
                        }
                        if (shareVisibility == MomentVisibility.DIRECT) {
                            if (uiState.circleFriends.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    uiState.circleFriends.forEach { friend ->
                                        val picked = friend.accountId in selectedFriendIds
                                        FilterChip(
                                            selected = picked,
                                            onClick = {
                                                selectedFriendIds =
                                                    if (picked) {
                                                        selectedFriendIds - friend.accountId
                                                    } else {
                                                        selectedFriendIds + friend.accountId
                                                    }
                                            },
                                            label = { Text(friend.displayName) },
                                        )
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                DirectMomentTtl.entries.forEach { ttl ->
                                    FilterChip(
                                        selected = selectedTtl == ttl,
                                        onClick = { selectedTtl = ttl },
                                        label = { Text("TTL ${ttl.wireValue}") },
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
                                    "Làm mờ khuôn mặt / biển số (Bắt buộc — F-91)"
                                } else {
                                    "Làm mờ khuôn mặt / biển số (F-81)"
                                }
                            Text(blurLabel, style = MaterialTheme.typography.bodySmall)
                            Switch(
                                checked = applyPrivacyBlur || shareVisibility == MomentVisibility.PUBLIC,
                                enabled = shareVisibility == MomentVisibility.DIRECT,
                                onCheckedChange = { applyPrivacyBlur = it },
                            )
                        }
                        val canSubmit =
                            selectedCardId != null &&
                                (shareVisibility == MomentVisibility.PUBLIC || selectedFriendIds.isNotEmpty())
                        Button(
                            enabled = canSubmit,
                            onClick = {
                                val cardId = selectedCardId ?: return@Button
                                scope.launch {
                                    val demoPhoto =
                                        SquarePhotoPayload(
                                            localUri = "demo://moments/square_$cardId.webp",
                                            contentType = "image/webp",
                                            widthPx = 1080,
                                            heightPx = 1080,
                                            byteSize = 64_000,
                                            sha256 = AndroidMomentPhotoProcessor.sha256Hex(cardId.encodeToByteArray()),
                                            exifStripped = true,
                                            facePlateBlurApplied =
                                                applyPrivacyBlur || shareVisibility == MomentVisibility.PUBLIC,
                                        )
                                    if (shareVisibility == MomentVisibility.PUBLIC) {
                                        when (val res = viewModel.publishPublicMoment(cardId, demoPhoto)) {
                                            is CoreResult.Success -> {
                                                val status = res.value.moderationStatus
                                                statusBanner =
                                                    when (status) {
                                                        MomentModerationStatus.APPROVED ->
                                                            "Đã đăng PublicMoment lên Discover (90 ngày không lưu tự rút)."
                                                        MomentModerationStatus.PENDING ->
                                                            "PublicMoment đang chờ kiểm duyệt tự động (AC-08.3)."
                                                        MomentModerationStatus.REJECTED,
                                                        MomentModerationStatus.HIDDEN,
                                                        ->
                                                            "Không được duyệt: ${res.value.rejectionReason ?: ""}"
                                                    }
                                                val sent = viewModel.listSentMoments()
                                                if (sent is CoreResult.Success) {
                                                    sentMoments = sent.value
                                                }
                                            }
                                            is CoreResult.Failure ->
                                                statusBanner = "Không đăng được PublicMoment: ${res.error}"
                                        }
                                    } else {
                                        when (
                                            val res =
                                                viewModel.sendDirectMoment(
                                                    cardId = cardId,
                                                    photo = demoPhoto,
                                                    recipientAccountIds = selectedFriendIds.toList(),
                                                    ttl = selectedTtl,
                                                )
                                        ) {
                                            is CoreResult.Success -> {
                                                statusBanner =
                                                    when (res.value) {
                                                        is SendMomentOutcome.Sent ->
                                                            "Đã gửi DirectMoment (ảnh vuông, không gửi Mastery/audio)."
                                                        is SendMomentOutcome.QueuedOffline ->
                                                            "Ngoại tuyến — đã lưu Moment vào hàng đợi gửi lại."
                                                    }
                                                val sent = viewModel.listSentMoments()
                                                if (sent is CoreResult.Success) {
                                                    sentMoments = sent.value
                                                }
                                            }
                                            is CoreResult.Failure ->
                                                statusBanner = "Không gửi được Moment: ${res.error}"
                                        }
                                    }
                                }
                            },
                        ) {
                            Text(
                                if (shareVisibility == MomentVisibility.PUBLIC) {
                                    "Đăng công khai lên Discover"
                                } else {
                                    "Gửi bạn ngay"
                                },
                            )
                        }
                    }
                }
            }

            // Inbox Moments from Circle friends (F-74, F-75, F-77, F-83, AC-07.1..07.5)
            item {
                Text(
                    text = "Hộp thư từ bạn thân (${uiState.inboxMoments.size})",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (uiState.inboxMoments.isEmpty()) {
                item {
                    Text(
                        text =
                            "Chưa có DirectMoment nào trong hộp thư. " +
                                "Widget chỉ hiển thị thẻ từ bạn trong Circle.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            } else {
                items(uiState.inboxMoments, key = { it.momentId }) { moment ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "${moment.term} • ${moment.targetLanguage.isoCode.uppercase()}",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text("Nghĩa: ${moment.sense} • ${moment.phonetic}")
                            Text("Từ: ${moment.senderDisplayName}", style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        val lang = LanguageCode.fromIsoCode(moment.targetLanguage.isoCode)
                                        scope.launch { ttsOrchestrator.speakWordByWord(moment.term, lang) }
                                    },
                                ) {
                                    Text("Nghe TTS")
                                }
                                Button(
                                    enabled = !moment.savedLocally,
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
                                                            statusBanner = "Đã lưu thẻ độc lập '${outcome.card.term}'."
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
                                ) {
                                    Text(if (moment.savedLocally) "Đã lưu" else "Lưu thẻ")
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            viewModel.reportMoment(
                                                momentId = moment.momentId,
                                                reason = MomentReportReason.NON_LEARNING_CONTENT,
                                            )
                                            statusBanner = "Đã gửi báo cáo tới hàng đợi MODERATOR."
                                        }
                                    },
                                ) {
                                    Text("Báo cáo")
                                }
                                moment.senderAccountId?.let { senderId ->
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                val res = viewModel.blockSender(senderId, moment.senderDisplayName)
                                                if (res is CoreResult.Success) {
                                                    val anon = res.value.savedCardsAnonymized
                                                    statusBanner =
                                                        "Đã chặn ${moment.senderDisplayName}, gỡ widget " +
                                                        "và ẩn danh $anon thẻ đã lưu."
                                                }
                                            }
                                        },
                                    ) {
                                        Text("Chặn người gửi")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Sent Moments with save status & withdraw (F-78, F-79, AC-07.1)
            if (sentMoments.isNotEmpty()) {
                item {
                    Text("Đã gửi (${sentMoments.size})", style = MaterialTheme.typography.titleMedium)
                }
                items(sentMoments, key = { it.moment.momentId }) { sent ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text("${sent.moment.term} • Lưu: ${sent.saveCount} • ${sent.moment.moderationStatus.name}")
                            if (sent.savedByFriends.isNotEmpty()) {
                                val names = sent.savedByFriends.joinToString { it.displayName }
                                Text("Bạn đã lưu: $names", style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        viewModel.withdrawMoment(sent.moment.momentId)
                                        val refreshed = viewModel.listSentMoments()
                                        if (refreshed is CoreResult.Success) {
                                            sentMoments = refreshed.value
                                        }
                                        statusBanner = "Đã thu hồi Moment (ảnh sẽ xóa cứng trong 24h)."
                                    }
                                },
                            ) {
                                Text("Thu hồi Moment")
                            }
                        }
                    }
                }
            }

            // Discover Public Feed (EPIC-08: F-87..F-90, EC-41, EC-42, AC-08.1..08.4)
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Discover Cộng đồng (F-87)", style = MaterialTheme.typography.titleMedium)
                            Switch(
                                checked = account.discoverEnabled,
                                onCheckedChange = { enabled ->
                                    scope.launch {
                                        val res = viewModel.setDiscoverEnabled(enabled)
                                        if (res is CoreResult.Success && res.value) {
                                            viewModel.refreshDiscoverFeed()
                                        }
                                    }
                                },
                            )
                        }
                        Text(
                            text =
                                "Tắt mặc định. Xếp hạng hoàn toàn trên thiết bị theo Chủ đề & Trình độ " +
                                    "— Bộ sưu tập không rời máy (F-89). Chỉ có Lưu & Báo cáo (F-90).",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (account.discoverEnabled) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        viewModel.refreshDiscoverFeed()
                                        statusBanner = "Đã tải lô Discover và xếp hạng cục bộ."
                                    }
                                },
                            ) {
                                Text("Tải & xếp hạng Discover")
                            }
                        }
                    }
                }
            }

            if (account.discoverEnabled) {
                if (uiState.discoverFeed.isEmpty()) {
                    uiState.discoverExhaustedNoticeVi?.let { notice ->
                        item {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = notice,
                                    modifier = Modifier.padding(12.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                } else {
                    items(uiState.discoverFeed, key = { "disc-${it.momentId}" }) { item ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val sourceBadge =
                                    if (item.isOfficialSeed) {
                                        "Từ Wordway"
                                    } else {
                                        item.senderDisplayName
                                    }
                                Text(
                                    text = "${item.term} • ${item.difficulty.name} • $sourceBadge",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text("Nghĩa: ${item.sense} • ${item.phonetic}")
                                Text(
                                    text = "Chủ đề: ${item.topic} • Lượt lưu: ${item.saveCount}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            val lang = LanguageCode.fromIsoCode(item.targetLanguage.isoCode)
                                            scope.launch { ttsOrchestrator.speakWordByWord(item.term, lang) }
                                        },
                                    ) {
                                        Text("Nghe TTS")
                                    }
                                    Button(
                                        onClick = {
                                            scope.launch {
                                                when (val res = viewModel.saveDiscoverMomentAsCard(item.momentId)) {
                                                    is CoreResult.Success ->
                                                        when (val out = res.value) {
                                                            is SaveDiscoverMomentOutcome.Saved ->
                                                                statusBanner =
                                                                    "Đã lưu thẻ '${out.card.term}' từ Discover."
                                                            is SaveDiscoverMomentOutcome.DuplicateFound ->
                                                                statusBanner = "Thẻ đã có trong Bộ sưu tập."
                                                            is SaveDiscoverMomentOutcome.MomentGone ->
                                                                statusBanner = out.noticeVi
                                                        }
                                                    is CoreResult.Failure ->
                                                        statusBanner = "Lỗi lưu từ Discover: ${res.error}"
                                                }
                                            }
                                        },
                                    ) {
                                        Text("Lưu thẻ")
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(
                                        onClick = {
                                            viewModel.markDiscoverMomentSeen(
                                                momentId = item.momentId,
                                                reason = SeenMomentReason.VIEWED,
                                            )
                                        },
                                    ) {
                                        Text("Bỏ qua")
                                    }
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                viewModel.reportDiscoverMoment(
                                                    momentId = item.momentId,
                                                    reason = MomentReportReason.NON_LEARNING_CONTENT,
                                                )
                                                statusBanner = "Đã báo cáo và ẩn Moment khỏi Discover."
                                            }
                                        },
                                    ) {
                                        Text("Báo cáo")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Account deletion (F-85)
            item {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val res = viewModel.deleteMomentsAccount()
                            if (res is CoreResult.Success) {
                                sentMoments = emptyList()
                                statusBanner =
                                    "Đã xóa tài khoản Moments (ảnh xóa cứng trong ${res.value}h). " +
                                    "Thẻ ngoại tuyến vẫn còn nguyên."
                            }
                        }
                    },
                ) {
                    Text("Xóa tài khoản Moments (F-85)")
                }
            }
        }
    }

    missingTrackPrompt?.let { (momentId, missingLang) ->
        AlertDialog(
            onDismissRequest = { missingTrackPrompt = null },
            title = { Text("Tạo Lộ trình ${missingLang.isoCode.uppercase()} mới? (AC-07.3)") },
            text = {
                Text(
                    "Thẻ từ Moment này thuộc ngôn ngữ ${missingLang.isoCode.uppercase()} " +
                        "mà bạn chưa tạo Lộ trình. Tạo Lộ trình mới và lưu thẻ ngay?",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        missingTrackPrompt = null
                        scope.launch {
                            val res = viewModel.saveReceivedMomentAsCard(momentId, createMissingTrack = true)
                            if (res is CoreResult.Success && res.value is SaveMomentOutcome.Saved) {
                                statusBanner =
                                    "Đã tạo Lộ trình ${missingLang.isoCode.uppercase()} và lưu thẻ độc lập."
                            }
                        }
                    },
                ) {
                    Text("Tạo & Lưu")
                }
            },
            dismissButton = {
                TextButton(onClick = { missingTrackPrompt = null }) { Text("Để sau") }
            },
        )
    }
}
