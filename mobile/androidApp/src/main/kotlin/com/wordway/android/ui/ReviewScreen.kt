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

    val queue =
        remember(uiState.dueReviewCount, uiState.activeTrack?.id, refreshNonce) {
            viewModel.reviewQueue()
        }
    val currentCard = queue.firstOrNull()

    LaunchedEffect(currentCard?.id) {
        revealed = false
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
                            Text("Nghe phát âm")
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
