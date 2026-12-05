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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.cards.CardCompleteness
import com.wordway.shared.core.cards.CollectionFilter
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch

@Composable
fun CollectionScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    onShareCardToFriends: (String) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var selectedMastery by remember { mutableStateOf<Mastery?>(null) }
    var onlyIncomplete by remember { mutableStateOf(false) }
    var filterByActiveTrip by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showTripDialog by remember { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    val activeTrip = uiState.activeTrip
    val filter =
        CollectionFilter(
            tripId = if (filterByActiveTrip) activeTrip?.id else null,
            mastery = selectedMastery,
            completeness = if (onlyIncomplete) CardCompleteness.INCOMPLETE else null,
        )
    val cards =
        remember(uiState.savedCardCount, uiState.activeTrack?.id, filter, refreshNonce) {
            viewModel.collection(filter)
        }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                text = "Bộ sưu tập (${uiState.savedCardCount} thẻ • Đã thuộc ${uiState.masteredCardCount})",
                style = MaterialTheme.typography.titleLarge,
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showManualDialog = true }) {
                    Text("+ Thẻ tạo tay (F-22)")
                }
                OutlinedButton(onClick = { showTripDialog = true }) {
                    Text(if (activeTrip != null) "Chuyến đi: ${activeTrip.name}" else "+ Chuyến đi (F-24)")
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = selectedMastery == null && !onlyIncomplete && !filterByActiveTrip,
                    onClick = {
                        selectedMastery = null
                        onlyIncomplete = false
                        filterByActiveTrip = false
                    },
                    label = { Text("Tất cả") },
                )
                Mastery.entries.forEach { mastery ->
                    FilterChip(
                        selected = selectedMastery == mastery,
                        onClick = {
                            selectedMastery = if (selectedMastery == mastery) null else mastery
                            onlyIncomplete = false
                        },
                        label = { Text(mastery.name) },
                    )
                }
                FilterChip(
                    selected = onlyIncomplete,
                    onClick = {
                        onlyIncomplete = !onlyIncomplete
                        if (onlyIncomplete) selectedMastery = null
                    },
                    label = { Text("Chưa đầy đủ (EC-10)") },
                )
                if (activeTrip != null) {
                    FilterChip(
                        selected = filterByActiveTrip,
                        onClick = { filterByActiveTrip = !filterByActiveTrip },
                        label = { Text("Chuyến đi: ${activeTrip.name}") },
                    )
                }
            }
        }

        if (cards.isEmpty()) {
            item {
                Text(
                    text = "Chưa có thẻ phù hợp. Hãy chụp/hỏi ở tab Hỏi đáp hoặc tạo thẻ tay.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            items(cards, key = { it.id }) { card ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val incompleteTag = if (card.isIncomplete) " • CHƯA ĐẦY ĐỦ" else ""
                        Text(
                            text = "${card.term} • ${card.mastery.name}$incompleteTag",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        card.phonetic?.takeIf { it.isNotBlank() }?.let { phonetic ->
                            Text(phonetic, style = MaterialTheme.typography.bodySmall)
                        }
                        card.sense?.takeIf { it.isNotBlank() }?.let { sense ->
                            Text("Nghĩa: $sense", style = MaterialTheme.typography.bodyMedium)
                        }
                        val topicLabel = card.topic?.name ?: "—"
                        Text(
                            text = "Nguồn: ${card.origin.name} • Ảnh: ${card.photos.size} • Chủ đề: $topicLabel",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val lang =
                                        uiState.activeTrack?.targetLanguage?.isoCode?.let {
                                            LanguageCode.fromIsoCode(it)
                                        } ?: LanguageCode.EN
                                    scope.launch { ttsOrchestrator.speakWordByWord(card.term, lang) }
                                },
                            ) {
                                Text("Nghe")
                            }
                            if (card.isEligibleForDirectMoment) {
                                OutlinedButton(onClick = { onShareCardToFriends(card.id) }) {
                                    Text("Gửi bạn")
                                }
                            }
                            TextButton(
                                onClick = {
                                    viewModel.deleteCard(card.id)
                                    refreshNonce += 1
                                },
                            ) {
                                Text("Xóa")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showManualDialog) {
        var term by remember { mutableStateOf("") }
        var sense by remember { mutableStateOf("") }
        var topic by remember { mutableStateOf("General") }
        AlertDialog(
            onDismissRequest = { showManualDialog = false },
            title = { Text("Tạo thẻ tay (ManualCard)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = term, onValueChange = { term = it }, label = { Text("Từ vựng") })
                    OutlinedTextField(
                        value = sense,
                        onValueChange = { sense = it },
                        label = { Text("Nghĩa tiếng Việt") },
                    )
                    OutlinedTextField(value = topic, onValueChange = { topic = it }, label = { Text("Chủ đề") })
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.createManualCard(
                            ManualCardInput(
                                term = term,
                                sense = sense,
                                topicName = topic.ifBlank { null },
                            ),
                        )
                        refreshNonce += 1
                        showManualDialog = false
                    },
                ) {
                    Text("Lưu")
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualDialog = false }) { Text("Hủy") }
            },
        )
    }

    if (showTripDialog) {
        var name by remember { mutableStateOf("") }
        var startDate by remember { mutableStateOf("2026-12-05") }
        AlertDialog(
            onDismissRequest = { showTripDialog = false },
            title = { Text("Bật Chuyến đi mới (Trip)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Tên chuyến đi") })
                    OutlinedTextField(
                        value = startDate,
                        onValueChange = { startDate = it },
                        label = { Text("Ngày bắt đầu (YYYY-MM-DD)") },
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.createTrip(name = name, startDate = startDate, activate = true)
                        refreshNonce += 1
                        showTripDialog = false
                    },
                ) {
                    Text("Kích hoạt")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTripDialog = false }) { Text("Hủy") }
            },
        )
    }
}
