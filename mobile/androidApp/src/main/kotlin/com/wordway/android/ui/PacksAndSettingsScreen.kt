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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wordway.shared.core.ConsentDecision
import com.wordway.shared.core.ConsentType
import com.wordway.shared.core.Level
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.packs.NetworkPolicy
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch

@Composable
fun PacksAndSettingsScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    freeStorageBytesProvider: () -> Long,
) {
    val scope = rememberCoroutineScope()
    val ttsPrefs by ttsOrchestrator.preferences.collectAsState()
    var showCloudConsentDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Thiết bị, Gói mô hình & Cài đặt", style = MaterialTheme.typography.titleLarge)
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val assessment = uiState.deviceAssessment
                    val tierLabel = uiState.deviceTier?.name ?: "Chưa đo"
                    Text(
                        text = "Nhóm thiết bị: $tierLabel • Đề xuất: ${uiState.recommendedProcessingMode.name}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (assessment != null) {
                        val caps = assessment.capabilities
                        Text(
                            text =
                                "RAM: ${caps.totalRamMb} MB • Trống: ${caps.freeStorageMb} MB " +
                                    "• NPU: ${caps.hasNpuOrNeuralEngine}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (assessment.limitations.isNotEmpty()) {
                            Text(
                                text = "Lưu ý cấu hình (F-28): ${assessment.limitations.joinToString()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Track đang học (F-29)", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TargetLanguage.entries.forEach { lang ->
                            val existing = uiState.tracks.firstOrNull { it.targetLanguage == lang }
                            FilterChip(
                                selected = uiState.activeTrack?.targetLanguage == lang,
                                onClick = {
                                    if (existing != null) {
                                        viewModel.switchActiveTrack(existing.id)
                                    } else {
                                        viewModel.createTrack(targetLanguage = lang, level = Level.A2)
                                    }
                                },
                                label = { Text(lang.isoCode.uppercase()) },
                            )
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Chế độ xử lý (ProcessingMode — F-33/F-34)", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = uiState.processingMode == ProcessingMode.OFFLINE,
                            onClick = { viewModel.selectProcessingMode(ProcessingMode.OFFLINE) },
                            label = { Text("OFFLINE (100% trên máy)") },
                        )
                        FilterChip(
                            selected = uiState.processingMode == ProcessingMode.CLOUD,
                            onClick = {
                                if (uiState.isCloudConsentActive) {
                                    viewModel.selectProcessingMode(ProcessingMode.CLOUD)
                                } else {
                                    showCloudConsentDialog = true
                                }
                            },
                            label = { Text("CLOUD (cần đồng ý)") },
                        )
                    }
                    if (uiState.isCloudConsentActive) {
                        TextButton(
                            onClick = {
                                scope.launch { viewModel.withdrawCloudConsent() }
                            },
                        ) {
                            Text("Rút đồng ý Cloud & quay về Offline (EC-27)")
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Tùy chọn học tập", style = MaterialTheme.typography.titleMedium)
                    ToggleRow(
                        label = "Tự lưu Thẻ ứng viên đơn (F-25)",
                        checked = uiState.learner.autoSave,
                        onCheckedChange = { viewModel.updateSettings(autoSave = it) },
                    )
                    ToggleRow(
                        label = "Tiết kiệm pin — nén ảnh 720px (F-31)",
                        checked = uiState.learner.batterySaver,
                        onCheckedChange = { viewModel.updateSettings(batterySaver = it) },
                    )
                    ToggleRow(
                        label = "Tự động đọc Phản hồi (F-20)",
                        checked = ttsPrefs.autoPlay,
                        onCheckedChange = { ttsOrchestrator.updatePreferences(autoPlay = it) },
                    )
                }
            }
        }

        item {
            Text("Quản lý Gói mô hình 3 lớp (F-27)", style = MaterialTheme.typography.titleMedium)
        }

        items(uiState.modelPackCatalog, key = { it.descriptor.id }) { entry ->
            val desc = entry.descriptor
            val sizeMb = desc.sizeBytes / (1024L * 1024L)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "${desc.displayName} ($sizeMb MB)",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "Lớp: ${desc.tier.name} • Trạng thái: ${entry.status.name}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (entry.status == ModelPackStatus.DOWNLOADING || entry.status == ModelPackStatus.PAUSED) {
                        LinearProgressIndicator(
                            progress = { entry.progressFraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (entry.status) {
                            ModelPackStatus.NOT_DOWNLOADED, ModelPackStatus.FAILED -> {
                                Button(
                                    onClick = {
                                        viewModel.startModelPackDownload(
                                            packId = desc.id,
                                            freeStorageBytes = freeStorageBytesProvider(),
                                            networkPolicy = NetworkPolicy(isOnWifi = true),
                                        )
                                    },
                                ) {
                                    Text("Tải (Wi-Fi)")
                                }
                            }
                            ModelPackStatus.DOWNLOADING -> {
                                OutlinedButton(onClick = { viewModel.pauseModelPackDownload(desc.id) }) {
                                    Text("Tạm dừng")
                                }
                                Button(
                                    onClick = {
                                        viewModel.completeModelPackDownload(desc.id, desc.checksumSha256)
                                    },
                                ) {
                                    Text("Xác nhận cài")
                                }
                            }
                            ModelPackStatus.PAUSED -> {
                                Button(
                                    onClick = {
                                        viewModel.startModelPackDownload(
                                            packId = desc.id,
                                            freeStorageBytes = freeStorageBytesProvider(),
                                            networkPolicy = NetworkPolicy(isOnWifi = true),
                                        )
                                    },
                                ) {
                                    Text("Tiếp tục")
                                }
                            }
                            ModelPackStatus.INSTALLED -> {
                                OutlinedButton(onClick = { viewModel.removeModelPack(desc.id) }) {
                                    Text("Gỡ gói")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCloudConsentDialog) {
        AlertDialog(
            onDismissRequest = { showCloudConsentDialog = false },
            title = { Text("Đồng ý xử lý Cloud (F-34)") },
            text = {
                Text(
                    "Ở Chế độ Cloud, ảnh đã nén và âm thanh câu hỏi được gửi tạm tới máy chủ suy luận " +
                        "và bị xóa ngay sau khi phản hồi (stateless, không lưu lịch sử). Bạn đồng ý bật Cloud?",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                        viewModel.selectProcessingMode(ProcessingMode.CLOUD)
                        showCloudConsentDialog = false
                    },
                ) {
                    Text("Đồng ý & bật Cloud")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCloudConsentDialog = false }) {
                    Text("Giữ Offline")
                }
            },
        )
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
