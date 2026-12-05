package com.wordway.android.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.DuplicateResolution
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.demo.OfflineDemoBundle
import com.wordway.shared.core.engine.AskStreamEvent
import com.wordway.shared.core.engine.ScenarioSession
import com.wordway.shared.core.scenarios.CuratedScenario
import com.wordway.shared.core.scenarios.OfflineAsrStrategy
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch

private data class PendingDuplicateDialog(
    val candidate: CardCandidate,
    val photoUri: String?,
    val existingCardId: String,
    val existingTerm: String,
    val existingSense: String,
)

@Composable
fun AskScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    selectedPhotoUri: String?,
    onSelectPhotoUri: (String?) -> Unit,
    onPickGalleryPhoto: () -> Unit,
    onResetFollowUp: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val ttsState by ttsOrchestrator.state.collectAsState()

    var questionText by remember { mutableStateOf("Cái cốc này tiếng Anh gọi là gì?") }
    var isStreaming by remember { mutableStateOf(false) }
    var streamedSegments by remember { mutableStateOf<List<ResponseSegment>>(emptyList()) }
    var completedResponse by remember { mutableStateOf<Response?>(null) }
    var candidates by remember { mutableStateOf<List<CardCandidate>>(emptyList()) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var pendingDuplicate by remember { mutableStateOf<PendingDuplicateDialog?>(null) }
    var activeScenario by remember { mutableStateOf<CuratedScenario?>(null) }
    var activeScenarioSession by remember { mutableStateOf<ScenarioSession?>(null) }
    val curatedScenarios = remember { viewModel.curatedScenarios() }

    fun submitStreamingAsk(
        question: String,
        photoUri: String?,
    ) {
        scope.launch {
            isStreaming = true
            streamedSegments = emptyList()
            completedResponse = null
            candidates = emptyList()
            statusNotice = null
            ttsOrchestrator.clearWarnings()

            val activeSessionId = activeScenarioSession?.id
            ttsOrchestrator
                .streamAndSpeak(
                    viewModel.streamAsk(
                        questionText = question,
                        photoUri = if (activeSessionId != null) null else photoUri,
                        scenarioId = activeSessionId,
                    ),
                ).collect { event ->
                    when (event) {
                        is AskStreamEvent.Segment -> {
                            streamedSegments = streamedSegments + event.segment
                        }
                        is AskStreamEvent.ResponseCompleted -> {
                            completedResponse = event.response
                        }
                        is AskStreamEvent.CardCandidatesReady -> {
                            candidates = event.candidates
                        }
                        is AskStreamEvent.Completed -> {
                            completedResponse = event.outcome.response
                            candidates = event.outcome.cardCandidates
                            statusNotice =
                                when (val auto = event.outcome.autoSaveOutcome) {
                                    is AutoSaveOutcome.AutoSaved ->
                                        "Đã tự động lưu thẻ '${auto.card.term}'."
                                    is AutoSaveOutcome.ManualConfirmationRequired ->
                                        "Chọn thẻ bạn muốn lưu bên dưới (${auto.candidates.size} ứng viên)."
                                    null -> null
                                }
                        }
                        is AskStreamEvent.Queued -> {
                            statusNotice = "Đang ngoại tuyến ở Chế độ Cloud — đã xếp vào hàng đợi."
                        }
                        is AskStreamEvent.Failed -> {
                            statusNotice = "Không thể xử lý lượt hỏi: ${event.error}"
                        }
                    }
                }
            isStreaming = false
        }
    }

    fun saveCandidate(
        candidate: CardCandidate,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ) {
        when (
            val result =
                viewModel.saveCardCandidate(
                    candidate = candidate,
                    photoUri = selectedPhotoUri,
                    resolution = resolution,
                )
        ) {
            is CoreResult.Success -> {
                when (val outcome = result.value) {
                    is SaveCardOutcome.Created ->
                        statusNotice = "Đã lưu thẻ mới '${outcome.card.term}'."
                    is SaveCardOutcome.AutoMerged, is SaveCardOutcome.MergedIntoExisting -> {
                        val mergedCard =
                            when (outcome) {
                                is SaveCardOutcome.AutoMerged -> outcome.card
                                is SaveCardOutcome.MergedIntoExisting -> outcome.card
                                else -> null
                            }
                        statusNotice = "Đã thêm ảnh vào thẻ có sẵn '${mergedCard?.term.orEmpty()}'."
                    }
                    is SaveCardOutcome.DuplicateMatch -> {
                        val firstExisting = outcome.existingCards.firstOrNull()
                        if (firstExisting != null) {
                            pendingDuplicate =
                                PendingDuplicateDialog(
                                    candidate = candidate,
                                    photoUri = selectedPhotoUri,
                                    existingCardId = firstExisting.id,
                                    existingTerm = firstExisting.term,
                                    existingSense = firstExisting.sense.orEmpty(),
                                )
                        }
                    }
                }
            }
            is CoreResult.Failure -> {
                statusNotice = "Không thể lưu thẻ: ${result.error}"
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                text = "Hỏi đáp trực quan (${uiState.processingMode.name})",
                style = MaterialTheme.typography.titleLarge,
            )
            if (!uiState.isOfflineCoreReady) {
                Text(
                    text =
                        "Đang dùng Bản demo ngoại tuyến (F-30) — thử ngay hoặc tải Gói lõi Offline " +
                            "trong tab Gói & Cài đặt.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
        }

        item {
            Text("Tình huống mẫu nhanh (Demo F-30)", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OfflineDemoBundle.demoPrompts.forEach { fixture ->
                    FilterChip(
                        selected = activeScenario == null && selectedPhotoUri == fixture.photoUri,
                        onClick = {
                            activeScenario = null
                            activeScenarioSession = null
                            onSelectPhotoUri(fixture.photoUri)
                            questionText = fixture.questionText
                        },
                        label = { Text(fixture.title) },
                    )
                }
            }
        }

        item {
            Text(
                text = "Hội thoại tình huống (${curatedScenarios.size} kịch bản — F-14)",
                style = MaterialTheme.typography.labelLarge,
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                curatedScenarios.forEach { scenario ->
                    FilterChip(
                        selected = activeScenario?.code == scenario.code,
                        onClick = {
                            when (val started = viewModel.startScenarioSession(scenario.code)) {
                                is CoreResult.Success -> {
                                    activeScenario = scenario
                                    activeScenarioSession = started.value
                                    questionText = scenario.starterQuestionVi
                                    statusNotice = "Đã mở kịch bản '${scenario.titleVi}' (không cần ảnh)."
                                }
                                is CoreResult.Failure -> {
                                    statusNotice = "Không mở được kịch bản: ${started.error}"
                                }
                            }
                        },
                        label = { Text(scenario.titleVi) },
                    )
                }
            }
            val currentScenario = activeScenario
            if (currentScenario != null) {
                val targetLang = uiState.activeTrack?.targetLanguage
                val asrNote =
                    if (targetLang != null &&
                        viewModel.offlineAsrStrategyFor(targetLang) ==
                        OfflineAsrStrategy.OS_OFFLINE_OR_KEYBOARD_FALLBACK
                    ) {
                        " • Gợi ý Offline ASR: dùng OS offline ASR hoặc bàn phím (vẫn phát TTS song ngữ)."
                    } else {
                        ""
                    }
                Card(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Kịch bản: ${currentScenario.titleVi} (${currentScenario.maxTurns} lượt)",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = "${currentScenario.objectiveVi}$asrNote",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(
                            onClick = {
                                activeScenarioSession?.let { viewModel.completeScenarioSession(it.id) }
                                activeScenario = null
                                activeScenarioSession = null
                            },
                        ) {
                            Text("Kết thúc kịch bản")
                        }
                    }
                }
            }
        }

        if (uiState.queuedAskCount > 0) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Hàng đợi Cloud: ${uiState.queuedAskCount} lượt chờ (F-39)",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    viewModel.drainQueuedAsks()
                                }
                            },
                        ) {
                            Text("Gửi lại")
                        }
                    }
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onPickGalleryPhoto) {
                    Text("Chọn ảnh thư viện (F-05)")
                }
                OutlinedButton(
                    onClick = {
                        onResetFollowUp()
                        onSelectPhotoUri(null)
                        statusNotice = "Đã đặt lại ngữ cảnh ảnh (F-13)."
                    },
                ) {
                    Text("Phiên ảnh mới")
                }
            }
            if (!selectedPhotoUri.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Ảnh đang dùng: $selectedPhotoUri",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        item {
            OutlinedTextField(
                value = questionText,
                onValueChange = { questionText = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Câu hỏi của bạn (F-04)") },
                placeholder = { Text("Ví dụ: Cái này tiếng Anh gọi là gì?") },
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { submitStreamingAsk(questionText, selectedPhotoUri) },
                enabled = !isStreaming,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (isStreaming) "Đang suy luận & đọc..." else "Hỏi Wordway")
            }
            if (isStreaming) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }

        if (statusNotice != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = statusNotice.orEmpty(),
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        if (ttsState.warnings.isNotEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        ttsState.warnings.forEach { warning ->
                            Text(warning.message, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

        if (streamedSegments.isNotEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Phản hồi song ngữ (F-08)", style = MaterialTheme.typography.titleMedium)
                        streamedSegments.forEach { segment ->
                            Text(
                                text = "[${segment.lang.isoCode}] ${segment.text}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        completedResponse?.followUpSuggestion?.let { suggestion ->
                            AssistChip(
                                onClick = { questionText = suggestion },
                                label = { Text("Hỏi tiếp: $suggestion") },
                            )
                        }
                        val resp = completedResponse
                        if (resp != null) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(onClick = { scope.launch { ttsOrchestrator.replayResponse(resp) } }) {
                                    Text("Nghe lại")
                                }
                                OutlinedButton(
                                    onClick = { scope.launch { ttsOrchestrator.replayResponse(resp, slow = true) } },
                                ) {
                                    Text("Đọc chậm 0.75×")
                                }
                                OutlinedButton(
                                    onClick = {
                                        val enSeg = resp.segments.firstOrNull { it.lang != LanguageCode.VI }
                                        if (enSeg != null) {
                                            scope.launch {
                                                ttsOrchestrator.speakWordByWord(enSeg.text, enSeg.lang)
                                            }
                                        }
                                    },
                                ) {
                                    Text("Đọc từng từ")
                                }
                                TextButton(onClick = { ttsOrchestrator.stop() }) {
                                    Text("Dừng")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (candidates.isNotEmpty()) {
            item {
                Text(
                    text = "Thẻ ứng viên (${candidates.size}) — F-21",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            items(candidates) { candidate ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text =
                                "${candidate.term} (${candidate.partOfSpeech.name.lowercase()}) " +
                                    "• ${candidate.difficulty.name}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(candidate.phonetic, style = MaterialTheme.typography.bodySmall)
                        Text("Nghĩa: ${candidate.sense}", style = MaterialTheme.typography.bodyMedium)
                        Text("VD: ${candidate.example.target}", style = MaterialTheme.typography.bodySmall)
                        Text("→ ${candidate.example.native}", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { saveCandidate(candidate) }) {
                                Text("Lưu thẻ")
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        ttsOrchestrator.speakWordByWord(
                                            candidate.term,
                                            LanguageCode.fromIsoCode(candidate.targetLanguage.isoCode),
                                        )
                                    }
                                },
                            ) {
                                Text("Nghe từ")
                            }
                        }
                    }
                }
            }
        }
    }

    val dup = pendingDuplicate
    if (dup != null) {
        AlertDialog(
            onDismissRequest = { pendingDuplicate = null },
            title = { Text("Trùng từ '${dup.existingTerm}' (EC-11)") },
            text = {
                Text(
                    "Thẻ sẵn có đang mang nghĩa '${dup.existingSense}'. " +
                        "Bạn muốn thêm ảnh vào thẻ cũ hay tạo thẻ nghĩa mới '${dup.candidate.sense}'?",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        saveCandidate(
                            dup.candidate,
                            DuplicateResolution.MergeIntoExisting(dup.existingCardId),
                        )
                        pendingDuplicate = null
                    },
                ) {
                    Text("Thêm ảnh vào thẻ cũ")
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        saveCandidate(dup.candidate, DuplicateResolution.CreateSeparateSense)
                        pendingDuplicate = null
                    },
                ) {
                    Text("Tạo thẻ nghĩa mới")
                }
            },
        )
    }
}
