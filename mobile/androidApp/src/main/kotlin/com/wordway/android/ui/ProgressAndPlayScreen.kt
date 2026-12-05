package com.wordway.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.minigame.MinigameRound
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch

@Composable
fun ProgressAndPlayScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
) {
    val scope = rememberCoroutineScope()
    var refreshNonce by remember { mutableIntStateOf(0) }
    var activeRound by remember { mutableStateOf<MinigameRound?>(null) }
    var questionIndex by remember { mutableIntStateOf(0) }
    var roundNotice by remember { mutableStateOf<String?>(null) }

    val snapshot =
        remember(uiState.savedCardCount, uiState.dueReviewCount, uiState.streakCount, refreshNonce) {
            viewModel.progressSnapshot()
        }
    val availability =
        remember(uiState.savedCardCount, uiState.activeTrack?.id, uiState.processingMode, refreshNonce) {
            viewModel.minigameAvailability()
        }
    val dailyPoints = remember(refreshNonce) { viewModel.minigameDailyPoints() }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Tiến độ học & Minigame (M3)", style = MaterialTheme.typography.titleLarge)
        }

        item {
            val activeDays30 = snapshot.heatmapLast30Days.count { it.isLearningDay }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Chuỗi: ${snapshot.streak.currentCount} ngày (kỷ lục ${snapshot.streak.longestCount})",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text =
                            "Thẻ: ${snapshot.savedCardsTotal} (Mới ${snapshot.newCardsCount} " +
                                "• Đang học ${snapshot.learningCardsCount} • Thuộc ${snapshot.masteredCardsCount})",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text =
                            "Lượt nhớ: hôm nay ${snapshot.todayRecallsCount} • tuần ${snapshot.weekRecallsCount} " +
                                "• tháng ${snapshot.monthRecallsCount} • 30 ngày hoạt động: $activeDays30",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val goalLabel = if (snapshot.dailyGoalMet) "Đạt mục tiêu hôm nay" else "Chưa đạt mục tiêu ngày"
                    Text(
                        text =
                            "$goalLabel (${snapshot.todaySavedCards}/${snapshot.dailyGoal.targetNewCardsPerDay} thẻ " +
                                "hoặc ${snapshot.todayRecallsCount}/${snapshot.dailyGoal.targetRecallsPerDay} lượt nhớ)",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = "Ước lượng CEFR (F-50): ${snapshot.cefrEstimate.rangeLabel}",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(snapshot.cefrEstimate.disclaimerVi, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        snapshot.weakestTopic?.let { weak ->
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text =
                            "Chủ đề cần ôn nhanh (F-48): ${weak.topicName} " +
                                "(${weak.dueCards} thẻ đến hạn / ${weak.totalCards} thẻ)",
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Cột mốc cá nhân (F-47 — không bảng xếp hạng)", style = MaterialTheme.typography.titleSmall)
                    snapshot.milestones.forEach { m ->
                        val mark = if (m.unlocked) "✓" else "○"
                        Text(
                            text = "$mark ${m.titleVi} (${m.currentValue}/${m.targetValue})",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        val currentRound = activeRound
        if (currentRound != null) {
            val question = currentRound.questions.getOrNull(questionIndex)
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val demoLabel = if (currentRound.isDemoRound) " [DEMO EC-29]" else ""
                        Text(
                            text = "${currentRound.kind.titleVi}$demoLabel",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (question == null) {
                            Text("Hoàn thành ván chơi! Điểm hôm nay: $dailyPoints/${MinigameRound.DAILY_POINTS_CAP}")
                            Button(onClick = { activeRound = null }) { Text("Quay lại danh sách") }
                        } else {
                            val qNum = questionIndex + 1
                            Text(
                                text = "Câu $qNum/${currentRound.questions.size}: ${question.promptText}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            question.blankSentence?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
                            if (question.scrambledLetters.isNotEmpty()) {
                                Text(
                                    text = "Chữ cái: ${question.scrambledLetters.joinToString(" ")}",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                            }
                            if (question.kind == MinigameKind.LISTEN_AND_PICK) {
                                OutlinedButton(
                                    onClick = {
                                        val lang =
                                            uiState.activeTrack?.targetLanguage?.isoCode?.let {
                                                LanguageCode.fromIsoCode(it)
                                            } ?: LanguageCode.EN
                                        scope.launch { ttsOrchestrator.speakWordByWord(question.targetTerm, lang) }
                                    },
                                ) {
                                    Text("Nghe từ cần chọn")
                                }
                            }
                            if (question.choices.isNotEmpty()) {
                                question.choices.forEach { choice ->
                                    OutlinedButton(
                                        onClick = {
                                            val isCorrect = choice.cardId == question.targetCardId
                                            val outcome = viewModel.submitMinigameAnswer(question, isCorrect)
                                            roundNotice =
                                                if (isCorrect) {
                                                    "Đúng rồi! +${outcome.pointsAwarded} điểm."
                                                } else {
                                                    "Chưa chính xác — đáp án đúng là '${question.targetTerm}'."
                                                }
                                            questionIndex += 1
                                            refreshNonce += 1
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("${choice.term} — ${choice.sense}")
                                    }
                                }
                            } else {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            viewModel.submitMinigameAnswer(question, correct = true)
                                            roundNotice = "Đã ghi nhận Lượt nhớ đạt!"
                                            questionIndex += 1
                                            refreshNonce += 1
                                        },
                                    ) {
                                        Text("Tôi trả lời đúng")
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            viewModel.submitMinigameAnswer(question, correct = false)
                                            roundNotice = "Đáp án: ${question.targetTerm}"
                                            questionIndex += 1
                                            refreshNonce += 1
                                        },
                                    ) {
                                        Text("Cần ôn thêm")
                                    }
                                }
                            }
                            TextButton(onClick = { activeRound = null }) { Text("Thoát ván") }
                        }
                    }
                }
            }
        }

        if (roundNotice != null) {
            item {
                Text(roundNotice.orEmpty(), style = MaterialTheme.typography.bodyMedium)
            }
        }

        item {
            Text(
                text = "Minigame ôn từ (Điểm hôm nay: $dailyPoints/${MinigameRound.DAILY_POINTS_CAP})",
                style = MaterialTheme.typography.titleMedium,
            )
        }

        items(availability, key = { it.kind.name }) { entry ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(entry.titleVi, style = MaterialTheme.typography.titleSmall)
                    if (entry.isAvailable) {
                        Button(
                            onClick = {
                                activeRound = viewModel.startMinigameRound(entry.kind)
                                questionIndex = 0
                                roundNotice = null
                            },
                        ) {
                            Text("Chơi ngay")
                        }
                    } else {
                        entry.lockMessageVi?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        if (entry.canTryWithDemoCards) {
                            OutlinedButton(
                                onClick = {
                                    activeRound = viewModel.startDemoMinigameRound(entry.kind)
                                    questionIndex = 0
                                    roundNotice = null
                                },
                            ) {
                                Text("Chơi thử bằng thẻ Demo (EC-29)")
                            }
                        }
                    }
                }
            }
        }
    }
}
