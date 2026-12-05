package com.wordway.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import com.wordway.shared.contracts.ModelPackTier
import com.wordway.shared.core.ConsentDecision
import com.wordway.shared.core.ConsentType
import com.wordway.shared.core.Level
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.packs.DeviceLimitation
import com.wordway.shared.core.packs.NetworkPolicy
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PacksAndSettingsScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    freeStorageBytesProvider: () -> Long,
    onNavigateBack: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val ttsPrefs by ttsOrchestrator.preferences.collectAsState()
    var showCloudConsentDialog by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.SunlitCream)) {
        WordwaySceneryBackdrop(
            showCornerBlobs = true,
            showSparkles = true,
            showMeadowHills = false,
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayTonalChip(
                        text = "Quay lại",
                        icon = WordwayIconGlyph.BACK,
                        onClick = onNavigateBack,
                    )
                    WordwayWordmark(fontSize = 22.sp, showRays = true)
                    WordwayPillTag(
                        text = "Cài đặt",
                        background = WordwayColors.ActionGreenSoft,
                        contentColor = WordwayColors.PamGoodInk,
                        borderColor = null,
                    )
                }
            }

            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    val assessment = uiState.deviceAssessment
                    val tierLabel = uiState.deviceTier?.name ?: "Chưa đo"
                    val recLabel =
                        if (uiState.recommendedProcessingMode == ProcessingMode.OFFLINE) "Ngoại tuyến" else "AI đám mây"
                    WordwayText(
                        text = "Thiết bị nhóm $tierLabel · Đề xuất $recLabel",
                        style = WordwayDesign.typography.titleMedium,
                    )
                    if (assessment != null) {
                        val caps = assessment.capabilities
                        WordwayText(
                            text =
                                "RAM ${caps.totalRamMb} MB · Trống ${caps.freeStorageMb} MB · " +
                                    if (caps.hasNpuOrNeuralEngine) "Có NPU" else "CPU chuẩn",
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkSecondary,
                        )
                        if (assessment.limitations.isNotEmpty()) {
                            val friendlyLimitations =
                                assessment.limitations.joinToString(" · ") { deviceLimitationVi(it) }
                            WordwayText(
                                text = "Lưu ý cho máy của bạn: $friendlyLimitations",
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.DangerInk,
                            )
                        }
                    }
                }
            }

            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    WordwayText(
                        text = "Ngôn ngữ đang học",
                        style = WordwayDesign.typography.titleMedium,
                    )
                    WordwayText(
                        text = "Ngôn ngữ gốc: Tiếng Việt",
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TargetLanguage.entries.forEach { lang ->
                            val existing = uiState.tracks.firstOrNull { it.targetLanguage == lang }
                            WordwayTonalChip(
                                text = targetLanguageNameVi(lang),
                                selected = uiState.activeTrack?.targetLanguage == lang,
                                onClick = {
                                    if (existing != null) {
                                        viewModel.switchActiveTrack(existing.id)
                                    } else {
                                        viewModel.createTrack(targetLanguage = lang, level = Level.A2)
                                    }
                                },
                            )
                        }
                    }
                }
            }

            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    WordwayText(
                        text = "Chế độ xử lý AI",
                        style = WordwayDesign.typography.titleMedium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WordwayTonalChip(
                            text = "Ngoại tuyến (trên máy)",
                            selected = uiState.processingMode == ProcessingMode.OFFLINE,
                            selectedBg = WordwayColors.ActionGreenSoft,
                            selectedInk = WordwayColors.PamGoodInk,
                            onClick = { viewModel.selectProcessingMode(ProcessingMode.OFFLINE) },
                        )
                        WordwayTonalChip(
                            text = "AI đám mây",
                            selected = uiState.processingMode == ProcessingMode.CLOUD,
                            onClick = {
                                if (uiState.isCloudConsentActive) {
                                    viewModel.selectProcessingMode(ProcessingMode.CLOUD)
                                } else {
                                    showCloudConsentDialog = true
                                }
                            },
                        )
                    }
                    if (uiState.isCloudConsentActive) {
                        WordwayGhostButton(
                            text = "Tắt AI đám mây & chỉ dùng ngoại tuyến",
                            isDanger = true,
                            onClick = { scope.launch { viewModel.withdrawCloudConsent() } },
                        )
                    }
                }
            }

            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    WordwayText(
                        text = "Tùy chọn học tập",
                        style = WordwayDesign.typography.titleMedium,
                    )
                    ToggleRow(
                        label = "Tự lưu khi chỉ gợi ý 1 từ",
                        checked = uiState.learner.autoSave,
                        onCheckedChange = { viewModel.updateSettings(autoSave = it) },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Tiết kiệm pin khi xử lý ảnh",
                        checked = uiState.learner.batterySaver,
                        onCheckedChange = { viewModel.updateSettings(batterySaver = it) },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Tự động đọc câu trả lời",
                        checked = ttsPrefs.autoPlay,
                        onCheckedChange = { ttsOrchestrator.updatePreferences(autoPlay = it) },
                    )
                }
            }

            item {
                WordwayText(
                    text = "Gói học ngoại tuyến",
                    style = WordwayDesign.typography.titleLarge,
                )
            }

            items(uiState.modelPackCatalog, key = { it.descriptor.id }) { entry ->
                val desc = entry.descriptor
                val sizeMb = desc.sizeBytes / (1024L * 1024L)
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp), showBottomLip = true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            WordwayText(
                                text = desc.displayName,
                                style = WordwayDesign.typography.titleSmall,
                            )
                            WordwayText(
                                text = "$sizeMb MB · ${modelPackTierVi(desc.tier)}",
                                style = WordwayDesign.typography.labelNav,
                                color = WordwayColors.InkSecondary,
                            )
                        }
                        val statusVi =
                            when (entry.status) {
                                ModelPackStatus.INSTALLED -> "Đã cài"
                                ModelPackStatus.DOWNLOADING -> "Đang tải"
                                ModelPackStatus.PAUSED -> "Tạm dừng"
                                ModelPackStatus.FAILED -> "Thử lại"
                                ModelPackStatus.NOT_DOWNLOADED -> "Chưa tải"
                            }
                        WordwayPillTag(
                            text = statusVi,
                            background =
                                if (entry.status == ModelPackStatus.INSTALLED) {
                                    WordwayColors.ActionGreenSoft
                                } else {
                                    WordwayColors.SurfaceTonal
                                },
                            contentColor =
                                if (entry.status == ModelPackStatus.INSTALLED) {
                                    WordwayColors.PamGoodInk
                                } else {
                                    WordwayColors.ActionOrangeInk
                                },
                            borderColor = null,
                        )
                    }
                    if (entry.status == ModelPackStatus.DOWNLOADING || entry.status == ModelPackStatus.PAUSED) {
                        WordwayProgressBar(
                            progress = entry.progressFraction,
                            fillColor = WordwayColors.BrandTangerine,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        when (entry.status) {
                            ModelPackStatus.NOT_DOWNLOADED, ModelPackStatus.FAILED -> {
                                WordwayPrimaryButton(
                                    text = "Tải qua Wi-Fi",
                                    tone = WordwayButtonTone.TANGERINE,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        viewModel.startModelPackDownload(
                                            packId = desc.id,
                                            freeStorageBytes = freeStorageBytesProvider(),
                                            networkPolicy = NetworkPolicy(isOnWifi = true),
                                        )
                                    },
                                )
                            }
                            ModelPackStatus.DOWNLOADING -> {
                                WordwaySecondaryButton(
                                    text = "Tạm dừng",
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = { viewModel.pauseModelPackDownload(desc.id) },
                                )
                                WordwayPrimaryButton(
                                    text = "Hoàn tất cài",
                                    icon = WordwayIconGlyph.CHECK,
                                    tone = WordwayButtonTone.SUCCESS,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        viewModel.completeModelPackDownload(desc.id, desc.checksumSha256)
                                    },
                                )
                            }
                            ModelPackStatus.PAUSED -> {
                                WordwayPrimaryButton(
                                    text = "Tiếp tục tải",
                                    tone = WordwayButtonTone.TANGERINE,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        viewModel.startModelPackDownload(
                                            packId = desc.id,
                                            freeStorageBytes = freeStorageBytesProvider(),
                                            networkPolicy = NetworkPolicy(isOnWifi = true),
                                        )
                                    },
                                )
                            }
                            ModelPackStatus.INSTALLED -> {
                                WordwayGhostButton(
                                    text = "Gỡ gói",
                                    icon = WordwayIconGlyph.TRASH,
                                    isDanger = true,
                                    onClick = { viewModel.removeModelPack(desc.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCloudConsentDialog) {
        WordwayDialog(
            title = "Bật xử lý AI đám mây?",
            onDismissRequest = { showCloudConsentDialog = false },
            confirmText = "Đồng ý bật",
            confirmTone = WordwayButtonTone.BURNT_ORANGE,
            onConfirm = {
                viewModel.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                viewModel.selectProcessingMode(ProcessingMode.CLOUD)
                showCloudConsentDialog = false
            },
            dismissText = "Giữ ngoại tuyến",
            badgeIcon = WordwayIconGlyph.SPARKLE,
            headerTint = WordwayColors.HeroPeachBg,
        ) {
            WordwayText(
                text =
                    "Ảnh đã nén và câu hỏi được gửi tạm tới máy chủ Wordway để trả lời nhanh hơn, " +
                        "không lưu lại lịch sử ảnh của bạn.",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(WordwayColors.HeroMintBg)
                        .border(1.dp, WordwayColors.ActionGreenPrimary.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.CHECK,
                    tint = WordwayColors.ActionGreenPrimary,
                    modifier = Modifier.size(16.dp),
                )
                WordwayText(
                    text = "Ảnh xóa ngay sau khi xử lý · Có thể đổi lại bất kỳ lúc nào",
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.PamGoodInk,
                )
            }
        }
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
        WordwayText(
            text = label,
            style = WordwayDesign.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        WordwayToggle(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun targetLanguageNameVi(lang: TargetLanguage): String =
    when (lang) {
        TargetLanguage.EN -> "Tiếng Anh"
        TargetLanguage.JA -> "Tiếng Nhật"
        TargetLanguage.KO -> "Tiếng Hàn"
        TargetLanguage.ZH -> "Tiếng Trung"
        TargetLanguage.FR -> "Tiếng Pháp"
    }

private fun deviceLimitationVi(limitation: DeviceLimitation): String =
    when (limitation) {
        DeviceLimitation.INSUFFICIENT_RAM -> "RAM chưa đủ cho AI trên máy"
        DeviceLimitation.INSUFFICIENT_JETSAM_HEADROOM -> "Bộ nhớ khả dụng thấp"
        DeviceLimitation.INSUFFICIENT_STORAGE -> "Dung lượng trống chưa đủ"
        DeviceLimitation.NO_NPU_ACCELERATOR -> "Chưa có bộ tăng tốc NPU"
        DeviceLimitation.BENCHMARK_LATENCY_HIGH -> "Tốc độ xử lý trên máy còn chậm"
        DeviceLimitation.OS_VERSION_UNSUPPORTED -> "Phiên bản hệ điều hành chưa hỗ trợ"
    }

private fun modelPackTierVi(tier: ModelPackTier): String =
    when (tier) {
        ModelPackTier.CORE_OFFLINE -> "Gói lõi ngoại tuyến"
        ModelPackTier.TARGET_LANGUAGE -> "Gói ngôn ngữ"
        ModelPackTier.PRONUNCIATION_PAM -> "Gói chấm phát âm"
    }
