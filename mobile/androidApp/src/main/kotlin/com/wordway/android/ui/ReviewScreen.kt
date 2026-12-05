package com.wordway.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.cards.CardPhoto
import com.wordway.shared.core.speech.PronunciationCapability
import com.wordway.shared.core.speech.PronunciationFeedback
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch

@Composable
fun ReviewScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
) {
    val scope = rememberCoroutineScope()
    var refreshNonce by remember { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf(false) }
    var activePhotoCue by remember { mutableStateOf<CardPhoto?>(null) }
    var spokenWordCheck by remember { mutableStateOf("") }
    var pronunciationNotice by remember { mutableStateOf<String?>(null) }

    val pronunciationCapability =
        remember(uiState.activeTrack?.targetLanguage, uiState.processingMode, uiState.modelPacks) {
            viewModel.pronunciationCapability()
        }

    val queue =
        remember(uiState.dueReviewCount, uiState.activeTrack?.id, refreshNonce) {
            viewModel.reviewQueue()
        }
    val currentCard = queue.firstOrNull()

    LaunchedEffect(currentCard?.id) {
        revealed = false
        spokenWordCheck = ""
        pronunciationNotice = null
        activePhotoCue =
            currentCard?.let { card ->
                when (val photoRes = viewModel.nextReviewPhoto(card.id)) {
                    is CoreResult.Success -> photoRes.value
                    is CoreResult.Failure -> card.coverPhoto
                }
            }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Ôn tập FSRS-5 (${queue.size} thẻ đến hạn)",
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            text = "Chuỗi ngày học: ${uiState.streakCount} ngày (kỷ lục ${uiState.longestStreakCount})",
            style = MaterialTheme.typography.bodyMedium,
        )

        if (currentCard == null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Tuyệt vời! Hiện không có thẻ đến hạn.", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Hãy lưu thêm thẻ ở tab Hỏi đáp hoặc Bộ sưu tập để bắt đầu lịch ôn tập lặp lại ngắt quãng.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        } else {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Gợi ý thẻ (${currentCard.mastery.name})",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = activePhotoCue?.uri ?: "Chưa có ảnh gắn kèm (nhớ theo ngữ cảnh từ vựng)",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = currentCard.term,
                        style = MaterialTheme.typography.headlineMedium,
                    )

                    if (!revealed) {
                        Button(
                            onClick = { revealed = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Hiện đáp án & ví dụ")
                        }
                    } else {
                        currentCard.phonetic?.takeIf { it.isNotBlank() }?.let { phonetic ->
                            Text(phonetic, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(
                            text = "Nghĩa: ${currentCard.sense.orEmpty()}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        currentCard.example?.let { example ->
                            Text("VD: ${example.target}", style = MaterialTheme.typography.bodyMedium)
                            Text("→ ${example.native}", style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedButton(
                            onClick = {
                                val lang =
                                    uiState.activeTrack?.targetLanguage?.isoCode?.let {
                                        LanguageCode.fromIsoCode(it)
                                    } ?: LanguageCode.EN
                                scope.launch { ttsOrchestrator.speakWordByWord(currentCard.term, lang) }
                            },
                        ) {
                            Text("Nghe phát âm mẫu")
                        }
                        when (pronunciationCapability) {
                            PronunciationCapability.CALIBRATED_PAM_CLOUD,
                            PronunciationCapability.CALIBRATED_PAM_OFFLINE,
                            -> {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            when (
                                                val res =
                                                    viewModel.evaluateCardPronunciation(
                                                        cardId = currentCard.id,
                                                        audioUri = "file:///tmp/practice.wav",
                                                    )
                                            ) {
                                                is CoreResult.Success -> {
                                                    pronunciationNotice =
                                                        when (val fb = res.value) {
                                                            is PronunciationFeedback.BandEvaluated -> {
                                                                val fixes =
                                                                    fb.phonemesToPractice
                                                                        .mapNotNull { it.expected }
                                                                        .joinToString(", ")
                                                                val fixNote =
                                                                    if (fixes.isNotEmpty()) {
                                                                        " • Âm cần sửa: $fixes"
                                                                    } else {
                                                                        ""
                                                                    }
                                                                "Mức phát âm (F-63): ${fb.bandLabelVi}$fixNote"
                                                            }
                                                            is PronunciationFeedback.WrongWordSpoken ->
                                                                fb.messageVi
                                                            is PronunciationFeedback.AudioQualityRejected ->
                                                                fb.messageVi
                                                            is PronunciationFeedback.OutOfLexicon ->
                                                                fb.messageVi
                                                            is PronunciationFeedback.LanguageNotCalibrated ->
                                                                fb.messageVi
                                                            is PronunciationFeedback.OfflinePamUnavailable ->
                                                                fb.messageVi
                                                        }
                                                }
                                                is CoreResult.Failure -> {
                                                    pronunciationNotice = "Không chấm được phát âm: ${res.error}"
                                                }
                                            }
                                        }
                                    },
                                ) {
                                    Text("Đọc thử (PAM tiếng Anh)")
                                }
                            }
                            PronunciationCapability.WORD_CHECK_ONLY_OFFLINE -> {
                                OutlinedTextField(
                                    value = spokenWordCheck,
                                    onValueChange = { spokenWordCheck = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("WordCheck Offline (F-68 — không chấm Mức)") },
                                )
                                OutlinedButton(
                                    onClick = {
                                        when (val wc = viewModel.evaluateWordCheck(currentCard.id, spokenWordCheck)) {
                                            is CoreResult.Success -> {
                                                pronunciationNotice =
                                                    if (wc.value.matched) {
                                                        "WordCheck: Khớp từ '${currentCard.term}'!"
                                                    } else {
                                                        "WordCheck: Chưa khớp từ '${currentCard.term}', thử lại nhé."
                                                    }
                                                refreshNonce += 1
                                            }
                                            is CoreResult.Failure -> {
                                                pronunciationNotice = "Lỗi WordCheck: ${wc.error}"
                                            }
                                        }
                                    },
                                ) {
                                    Text("Kiểm tra từ (WordCheck)")
                                }
                            }
                            PronunciationCapability.LISTEN_AND_REPEAT_ONLY -> {
                                // AC-06.3 / EC-35: hide PAM grading button for non-English languages.
                                Text(
                                    text = "Chấm điểm phát âm v1.0 chỉ hỗ trợ tiếng Anh — nghe mẫu và nhắc lại nhé.",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        pronunciationNotice?.let { notice ->
                            Text(notice, style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    viewModel.recordRecall(
                                        cardId = currentCard.id,
                                        source = RecallSource.REVIEW,
                                        passed = false,
                                    )
                                    refreshNonce += 1
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Quên — Ôn lại")
                            }
                            Button(
                                onClick = {
                                    viewModel.recordRecall(
                                        cardId = currentCard.id,
                                        source = RecallSource.REVIEW,
                                        passed = true,
                                    )
                                    refreshNonce += 1
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Nhớ rồi")
                            }
                        }
                    }
                }
            }
        }
    }
}
