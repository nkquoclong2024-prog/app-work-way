package com.wordway.android.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.wordway.android.BuildConfig
import com.wordway.shared.contracts.ModelPackTier
import com.wordway.shared.core.ConsentDecision
import com.wordway.shared.core.ConsentType
import com.wordway.shared.core.CorePackActivationOutcome
import com.wordway.shared.core.LearnerMutationOutcome
import com.wordway.shared.core.Level
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.TrackMutationOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.packs.BenchmarkTriggerOutcome
import com.wordway.shared.core.packs.BenchmarkUiState
import com.wordway.shared.core.packs.DeviceLimitation
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.packs.PackPrompt
import com.wordway.shared.core.packs.PackPromptChoice
import com.wordway.shared.core.packs.PackRemoveOutcome
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PacksAndSettingsScreen(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    isCloudConfigured: Boolean = false,
    showBackButton: Boolean = true,
    onShowError: (String) -> Unit = {},
    onNavigateBack: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val learnerState by core.learner.state.collectAsState()
    val modelPacksState by core.modelPacks.state.collectAsState()
    val ttsPrefs by ttsOrchestrator.preferences.collectAsState()
    var showCloudConsentDialog by remember { mutableStateOf(false) }
    var showOssLicensesSheet by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var legalLinkNotice by remember { mutableStateOf<String?>(null) }
    val activeCoreDescriptor = modelPacksState.activeCorePackDescriptor
    val ossNoticeText =
        remember(context) {
            runCatching {
                context.assets
                    .open("THIRD_PARTY_NOTICE.txt")
                    .bufferedReader()
                    .use { it.readText() }
            }.getOrElse {
                "Wordway sử dụng Gemma 4 (Apache 2.0), Google AI Edge LiteRT-LM (Apache 2.0), " +
                    "Kotlin Multiplatform, Jetpack Compose, SQLDelight, Nunito & Be Vietnam Pro (SIL OFL 1.1)."
            }
        }

    fun openExternalUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        val opened =
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed))
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        if (!opened) {
            legalLinkNotice = "Không mở được trình duyệt cho liên kết $trimmed."
        } else {
            legalLinkNotice = null
        }
    }

    fun startPackDownload(packId: String) {
        when (val res = core.modelPacks.downloadPack(packId)) {
            is PackDownloadOutcome.Failed -> onShowError(res.messageVi)
            is PackDownloadOutcome.Started,
            is PackDownloadOutcome.AlreadyInstalled,
            is PackDownloadOutcome.AlreadyDownloading,
            is PackDownloadOutcome.PromptRequired,
            -> Unit
        }
    }

    fun removePack(packId: String) {
        when (val res = core.modelPacks.removePack(packId)) {
            is PackRemoveOutcome.Removed -> Unit
            is PackRemoveOutcome.Failed -> onShowError(res.messageVi)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.CanvasCream)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding =
                PaddingValues(
                    start = 16.dp,
                    top = 16.dp,
                    end = 16.dp,
                    bottom = if (showBackButton) 24.dp else 110.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showBackButton) {
                        WordwayTonalChip(
                            text = "Quay lại",
                            icon = WordwayIconGlyph.BACK,
                            onClick = onNavigateBack,
                        )
                    }
                    WordwayText(
                        text = "Cài đặt",
                        style = WordwayDesign.typography.headlineLarge,
                        color = WordwayColors.InkPrimary,
                    )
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
                            val existing = learnerState.tracks.firstOrNull { it.targetLanguage == lang }
                            WordwayTonalChip(
                                text = WordwayDisplayLabels.targetLanguageNameVi(lang),
                                selected = learnerState.activeTrack?.targetLanguage == lang,
                                onClick = {
                                    val outcome =
                                        if (existing != null) {
                                            core.learner.switchActiveTrack(existing.id)
                                        } else {
                                            core.learner.createTrack(targetLanguage = lang, level = Level.A2)
                                        }
                                    when (outcome) {
                                        is TrackMutationOutcome.Succeeded -> Unit
                                        is TrackMutationOutcome.Failed -> onShowError(outcome.messageVi)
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
                            selected = learnerState.processingMode == ProcessingMode.OFFLINE || !isCloudConfigured,
                            selectedBg = WordwayColors.ActionGreenSoft,
                            selectedInk = WordwayColors.PamGoodInk,
                            onClick = {
                                when (val res = core.learner.setProcessingMode(ProcessingMode.OFFLINE)) {
                                    is LearnerMutationOutcome.Succeeded -> Unit
                                    is LearnerMutationOutcome.Failed -> onShowError(res.messageVi)
                                }
                            },
                        )
                        if (isCloudConfigured) {
                            WordwayTonalChip(
                                text = "AI đám mây",
                                selected = learnerState.processingMode == ProcessingMode.CLOUD,
                                onClick = {
                                    if (learnerState.isCloudConsentActive) {
                                        when (val res = core.learner.setProcessingMode(ProcessingMode.CLOUD)) {
                                            is LearnerMutationOutcome.Succeeded -> Unit
                                            is LearnerMutationOutcome.Failed -> onShowError(res.messageVi)
                                        }
                                    } else {
                                        showCloudConsentDialog = true
                                    }
                                },
                            )
                        }
                    }
                    if (!isCloudConfigured) {
                        WordwayText(
                            text =
                                "Bản phát hành ngoại tuyến ưu tiên quyền riêng tư: " +
                                    "mọi ảnh và giọng nói được xử lý trực tiếp trên máy.",
                            style = WordwayDesign.typography.bodySmall,
                            color = WordwayColors.InkSecondary,
                        )
                    } else if (learnerState.isCloudConsentActive) {
                        WordwayGhostButton(
                            text = "Tắt AI đám mây & chỉ dùng ngoại tuyến",
                            isDanger = true,
                            onClick = { scope.launch { core.learner.withdrawCloudConsent() } },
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
                        checked = learnerState.learner.autoSave,
                        onCheckedChange = { core.learner.setAutoSave(it) },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Tiết kiệm pin khi xử lý ảnh",
                        checked = learnerState.learner.batterySaver,
                        onCheckedChange = { core.learner.setBatterySaver(it) },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Tự động đọc câu trả lời",
                        checked = ttsPrefs.autoPlay,
                        onCheckedChange = { ttsOrchestrator.updatePreferences(autoPlay = it) },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Cho phép tải gói AI qua 4G/5G",
                        checked = modelPacksState.allowCellularDownload,
                        onCheckedChange = { core.modelPacks.setAllowCellularDownload(it) },
                    )
                }
            }

            item {
                WordwayText(
                    text = "Gói AI ngoại tuyến",
                    style = WordwayDesign.typography.titleLarge,
                )
            }

            items(modelPacksState.visibleV1Items, key = { it.descriptor.id }) { item ->
                val desc = item.descriptor
                val sizeMb = desc.sizeBytes / (1024L * 1024L)
                val stage = item.stage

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
                            if (desc.id == ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID) {
                                WordwayText(
                                    text = "$sizeMb MB · Phù hợp máy cấu hình mạnh (từ 8 GB RAM)",
                                    style = WordwayDesign.typography.labelNav,
                                    color = WordwayColors.InkSecondary,
                                )
                            } else if (desc.id == ModelPackCatalog.CORE_OFFLINE_PACK_ID) {
                                WordwayText(
                                    text = "$sizeMb MB · Nhẹ và nhanh, hỗ trợ ảnh, giọng nói và chữ",
                                    style = WordwayDesign.typography.labelNav,
                                    color = WordwayColors.InkSecondary,
                                )
                            } else {
                                WordwayText(
                                    text = "$sizeMb MB · ${modelPackTierVi(desc.tier)}",
                                    style = WordwayDesign.typography.labelNav,
                                    color = WordwayColors.InkSecondary,
                                )
                            }
                        }
                        val statusVi =
                            when (stage) {
                                is PackStage.Installed -> "Đã cài"
                                is PackStage.Verifying -> "Đang xác minh"
                                is PackStage.Downloading -> "Đang tải"
                                is PackStage.Paused -> "Tạm dừng"
                                is PackStage.Failed -> "Lỗi tải"
                                is PackStage.MirrorUnavailable -> "Chưa tải"
                                PackStage.NotDownloaded -> "Chưa tải"
                            }
                        val pillBg =
                            when (stage) {
                                is PackStage.Installed -> WordwayColors.ActionGreenSoft
                                is PackStage.Failed -> WordwayColors.DangerSoft
                                is PackStage.Downloading,
                                is PackStage.Verifying,
                                is PackStage.Paused,
                                is PackStage.MirrorUnavailable,
                                PackStage.NotDownloaded,
                                -> WordwayColors.SurfaceTonal
                            }
                        val pillInk =
                            when (stage) {
                                is PackStage.Installed -> WordwayColors.PamGoodInk
                                is PackStage.Failed -> WordwayColors.DangerInk
                                is PackStage.Downloading,
                                is PackStage.Verifying,
                                is PackStage.Paused,
                                is PackStage.MirrorUnavailable,
                                PackStage.NotDownloaded,
                                -> WordwayColors.ActionOrangeInk
                            }
                        WordwayPillTag(
                            text = statusVi,
                            background = pillBg,
                            contentColor = pillInk,
                            borderColor = null,
                        )
                    }

                    when (stage) {
                        is PackStage.Downloading -> {
                            WordwayProgressBar(
                                progress = item.progressFraction,
                                fillColor = WordwayColors.BrandTangerine,
                            )
                            val etaText = item.etaSeconds?.let { " · còn ${formatEtaVi(it)}" }.orEmpty()
                            WordwayText(
                                text =
                                    "${item.percent}% · ${formatMb(item.downloadedBytes)} / " +
                                        "${formatMb(item.totalBytes)} MB · " +
                                        "${formatSpeed(item.speedBytesPerSec)}$etaText",
                                style = WordwayDesign.typography.labelChip,
                                color = WordwayColors.InkSecondary,
                            )
                        }
                        is PackStage.Verifying -> {
                            WordwayProgressBar(
                                progress = item.progressFraction,
                                fillColor = WordwayColors.ActionGreenPrimary,
                            )
                            WordwayText(
                                text = "Đang xác minh tệp tải về...",
                                style = WordwayDesign.typography.labelChip,
                                color = WordwayColors.PamGoodInk,
                            )
                        }
                        is PackStage.Paused -> {
                            WordwayProgressBar(
                                progress = item.progressFraction,
                                fillColor = WordwayColors.BrandTangerine,
                            )
                            WordwayText(
                                text =
                                    "${item.percent}% · Đã lưu ${formatMb(item.downloadedBytes)} / " +
                                        "${formatMb(item.totalBytes)} MB",
                                style = WordwayDesign.typography.labelChip,
                                color = WordwayColors.InkSecondary,
                            )
                        }
                        is PackStage.Failed -> {
                            PackNoticeBox(
                                text = item.errorMessageVi ?: stage.messageVi,
                                isError = true,
                            )
                        }
                        is PackStage.MirrorUnavailable -> {
                            PackNoticeBox(
                                text = stage.noticeVi,
                                isError = false,
                            )
                        }
                        is PackStage.Installed,
                        PackStage.NotDownloaded,
                        -> Unit
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when (stage) {
                            is PackStage.Downloading,
                            is PackStage.Verifying,
                            -> {
                                WordwaySecondaryButton(
                                    text = "Tạm dừng",
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = { core.modelPacks.pauseDownload(desc.id) },
                                )
                            }
                            is PackStage.Paused -> {
                                WordwayPrimaryButton(
                                    text = "Tiếp tục tải",
                                    tone = WordwayButtonTone.TANGERINE,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = { startPackDownload(desc.id) },
                                )
                                WordwayGhostButton(
                                    text = "Hủy & xóa tạm",
                                    isDanger = true,
                                    onClick = { removePack(desc.id) },
                                )
                            }
                            is PackStage.Installed -> {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (desc.tier == ModelPackTier.CORE_OFFLINE) {
                                        if (item.isActiveCore) {
                                            WordwayPillTag(
                                                text = "Đang dùng",
                                                icon = WordwayIconGlyph.CHECK,
                                                background = WordwayColors.ActionGreenSoft,
                                                contentColor = WordwayColors.PamGoodInk,
                                                borderColor = WordwayColors.ActionGreenPrimary,
                                            )
                                        } else {
                                            WordwayPrimaryButton(
                                                text = "Kích hoạt",
                                                tone = WordwayButtonTone.SUCCESS,
                                                compact = true,
                                                onClick = {
                                                    when (val res = core.modelPacks.activateCorePack(desc.id)) {
                                                        is CorePackActivationOutcome.Activated -> Unit
                                                        is CorePackActivationOutcome.Failed ->
                                                            onShowError(res.messageVi)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                    WordwayGhostButton(
                                        text = "Gỡ gói",
                                        icon = WordwayIconGlyph.TRASH,
                                        isDanger = true,
                                        onClick = { removePack(desc.id) },
                                    )
                                }
                            }
                            is PackStage.Failed -> {
                                WordwayPrimaryButton(
                                    text = "Thử tải lại",
                                    tone = WordwayButtonTone.TANGERINE,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = { startPackDownload(desc.id) },
                                )
                            }
                            is PackStage.MirrorUnavailable,
                            PackStage.NotDownloaded,
                            -> {
                                WordwayPrimaryButton(
                                    text =
                                        if (modelPacksState.allowCellularDownload) {
                                            "Tải xuống"
                                        } else {
                                            "Tải qua Wi-Fi"
                                        },
                                    tone = WordwayButtonTone.TANGERINE,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = { startPackDownload(desc.id) },
                                )
                            }
                        }
                    }
                }
            }

            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { showDiagnostics = !showDiagnostics },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            WordwayText(
                                text = "Chẩn đoán thiết bị",
                                style = WordwayDesign.typography.titleMedium,
                            )
                            WordwayText(
                                text = "Kiểm tra tốc độ xử lý AI trên máy (nâng cao)",
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkSecondary,
                            )
                        }
                        WordwayIcon(
                            glyph = if (showDiagnostics) WordwayIconGlyph.CHEVRON_UP else WordwayIconGlyph.CHEVRON_DOWN,
                            tint = WordwayColors.InkSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    if (showDiagnostics) {
                        val assessment = learnerState.deviceAssessment
                        val lastBench = learnerState.learner.lastBenchmark
                        WordwayDivider()
                        if (assessment != null) {
                            val caps = assessment.capabilities
                            WordwayText(
                                text =
                                    "RAM ${caps.totalRamMb} MB · Trống ${caps.freeStorageMb} MB · " +
                                        if (caps.hasNpuOrNeuralEngine) "Có tăng tốc phần cứng" else "CPU chuẩn",
                                style = WordwayDesign.typography.labelChip,
                                color = WordwayColors.InkSecondary,
                            )
                            if (assessment.limitations.isNotEmpty()) {
                                val friendlyLimitations =
                                    assessment.limitations.joinToString(", ") { deviceLimitationVi(it) }
                                WordwayText(
                                    text = "Lưu ý: $friendlyLimitations.",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.ActionOrangeInk,
                                )
                            }
                        }
                        if (lastBench != null) {
                            val passed = lastBench.passedLatencyThreshold()
                            WordwayText(
                                text =
                                    "Lần đo gần nhất: ${lastBench.ttftMs} ms · " +
                                        "${String.format(Locale.US, "%.1f", lastBench.decodeTokensPerSec)} tok/s · " +
                                        "RAM ~${lastBench.ramUsedMb} MB (${if (passed) "mượt" else "hơi chậm"})",
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkPrimary,
                            )
                        }
                        when (val bench = modelPacksState.benchmark) {
                            BenchmarkUiState.Idle -> Unit
                            is BenchmarkUiState.Running -> {
                                WordwayNoticeBanner(text = "Đang đo tốc độ AI trên máy...")
                            }
                            is BenchmarkUiState.Completed -> {
                                WordwayNoticeBanner(text = bench.summaryVi)
                            }
                            is BenchmarkUiState.Failed -> {
                                WordwayNoticeBanner(text = bench.messageVi, isError = true)
                            }
                        }
                        if (activeCoreDescriptor != null) {
                            val isBenchRunning = modelPacksState.benchmark is BenchmarkUiState.Running
                            WordwaySecondaryButton(
                                text =
                                    if (isBenchRunning) {
                                        "Đang đo tốc độ AI trên máy..."
                                    } else {
                                        "Đo tốc độ (${activeCoreDescriptor.displayName})"
                                    },
                                compact = true,
                                enabled = !isBenchRunning,
                                onClick = {
                                    when (val res = core.modelPacks.runBenchmark(activeCoreDescriptor.id)) {
                                        is BenchmarkTriggerOutcome.Started,
                                        is BenchmarkTriggerOutcome.AlreadyRunning,
                                        -> Unit
                                        is BenchmarkTriggerOutcome.NotInstalled -> onShowError(res.messageVi)
                                        BenchmarkTriggerOutcome.Unavailable ->
                                            onShowError("Chức năng đo tốc độ chưa khả dụng trên thiết bị này.")
                                        is BenchmarkTriggerOutcome.Failed -> onShowError(res.messageVi)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Thông tin & Pháp lý",
                            style = WordwayDesign.typography.titleMedium,
                        )
                        WordwayPillTag(
                            text = "v${BuildConfig.WORDWAY_APP_VERSION}",
                            background = WordwayColors.SurfaceTonal,
                            contentColor = WordwayColors.InkSecondary,
                            borderColor = null,
                        )
                    }
                    WordwayText(
                        text =
                            "Phản hồi AI và chấm phát âm là công cụ hỗ trợ học tập, " +
                                "không thay thế chứng chỉ ngoại ngữ chính thức.",
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                    )
                    legalLinkNotice?.let { notice ->
                        WordwayNoticeBanner(text = notice, isError = true)
                    }
                    WordwaySecondaryButton(
                        text = "Giấy phép mã nguồn mở & Mô hình",
                        compact = true,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { showOssLicensesSheet = true },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        WordwayGhostButton(
                            text = "Chính sách bảo mật",
                            onClick = { openExternalUrl(BuildConfig.WORDWAY_PRIVACY_POLICY_URL) },
                            modifier = Modifier.weight(1f),
                        )
                        WordwayGhostButton(
                            text = "Điều khoản sử dụng",
                            onClick = { openExternalUrl(BuildConfig.WORDWAY_TERMS_URL) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    if (showOssLicensesSheet) {
        WordwayBottomSheet(
            title = "Giấy phép mã nguồn mở",
            subtitle = "Gemma 4, LiteRT-LM, thư viện mã nguồn mở & bộ chữ",
            onDismissRequest = { showOssLicensesSheet = false },
            badgeIcon = WordwayIconGlyph.LIBRARY,
            headerTint = WordwayColors.HeroMintBg,
            footer = {
                WordwayPrimaryButton(
                    text = "Đóng",
                    tone = WordwayButtonTone.TANGERINE,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { showOssLicensesSheet = false },
                )
            },
        ) {
            WordwayText(
                text = ossNoticeText,
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkPrimary,
            )
        }
    }

    ModelPackPromptDialog(
        prompt = modelPacksState.activePrompt,
        onResolve = { choice -> core.modelPacks.resolvePrompt(choice) },
    )

    if (showCloudConsentDialog) {
        WordwayDialog(
            title = "Bật xử lý AI đám mây?",
            onDismissRequest = { showCloudConsentDialog = false },
            confirmText = "Đồng ý bật",
            confirmTone = WordwayButtonTone.BURNT_ORANGE,
            onConfirm = {
                core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                when (val res = core.learner.setProcessingMode(ProcessingMode.CLOUD)) {
                    is LearnerMutationOutcome.Succeeded -> Unit
                    is LearnerMutationOutcome.Failed -> onShowError(res.messageVi)
                }
                showCloudConsentDialog = false
            },
            dismissText = "Giữ ngoại tuyến",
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
                    text = "Ảnh xóa ngay sau khi xử lý. Có thể tắt bất kỳ lúc nào.",
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.PamGoodInk,
                )
            }
        }
    }
}

@Composable
private fun PackNoticeBox(
    text: String,
    isError: Boolean,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (isError) WordwayColors.DangerSoft else WordwayColors.SurfaceTonal)
                .border(
                    width = 1.dp,
                    color =
                        if (isError) {
                            WordwayColors.DangerInk.copy(alpha = 0.25f)
                        } else {
                            WordwayColors.BorderTonal
                        },
                    shape = RoundedCornerShape(12.dp),
                ).padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        WordwayText(
            text = text,
            style = WordwayDesign.typography.bodySmall,
            color = if (isError) WordwayColors.DangerInk else WordwayColors.ActionOrangeInk,
        )
    }
}

@Composable
internal fun ModelPackPromptDialog(
    prompt: PackPrompt?,
    onResolve: (PackPromptChoice) -> Unit,
) {
    when (prompt) {
        null -> Unit
        is PackPrompt.WifiRequired -> {
            val remainingMb = formatMb(prompt.remainingBytes)
            WordwayDialog(
                title = "Chưa kết nối Wi-Fi",
                onDismissRequest = { onResolve(PackPromptChoice.DISMISS) },
                confirmText = "Tải bằng 4G/5G",
                confirmTone = WordwayButtonTone.BURNT_ORANGE,
                onConfirm = { onResolve(PackPromptChoice.ALLOW_CELLULAR_AND_RETRY) },
                dismissText = "Để sau",
                onDismissAction = { onResolve(PackPromptChoice.DISMISS) },
                headerTint = WordwayColors.HeroPeachBg,
            ) {
                WordwayText(
                    text = prompt.messageVi,
                    style = WordwayDesign.typography.bodyMedium,
                    color = WordwayColors.InkPrimary,
                )
                WordwayText(
                    text = "Gói ${prompt.displayName} còn cần tải khoảng $remainingMb MB.",
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
        }
        is PackPrompt.InsufficientStorage -> {
            val requiredMb = formatMb(prompt.requiredBytes)
            val availableMb = formatMb(prompt.availableBytes)
            WordwayDialog(
                title = "Bộ nhớ trống chưa đủ",
                onDismissRequest = { onResolve(PackPromptChoice.DISMISS) },
                confirmText = "Đã hiểu",
                confirmTone = WordwayButtonTone.TANGERINE,
                onConfirm = { onResolve(PackPromptChoice.DISMISS) },
                dismissText = null,
                onDismissAction = null,
                headerTint = WordwayColors.HeroPeachBg,
            ) {
                WordwayText(
                    text = prompt.messageVi,
                    style = WordwayDesign.typography.bodyMedium,
                    color = WordwayColors.InkPrimary,
                )
                WordwayText(
                    text = "Gói ${prompt.displayName} cần $requiredMb MB, hiện thiết bị còn $availableMb MB trống.",
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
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

private fun formatMb(bytes: Long): String {
    val mb = bytes.coerceAtLeast(0L).toDouble() / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f", mb)
}

private fun formatSpeed(bytesPerSecond: Long): String =
    when {
        bytesPerSecond <= 0L -> "Đang kết nối..."
        bytesPerSecond >= 1024L * 1024L ->
            String.format(Locale.US, "%.1f MB/s", bytesPerSecond.toDouble() / (1024.0 * 1024.0))
        else ->
            String.format(Locale.US, "%.0f KB/s", bytesPerSecond.toDouble() / 1024.0)
    }

internal fun formatEtaVi(etaSeconds: Long): String {
    val clamped = etaSeconds.coerceAtLeast(1L)
    val minutes = clamped / 60L
    val seconds = clamped % 60L
    return when {
        minutes >= 60L -> "${minutes / 60L}g ${minutes % 60L}p"
        minutes > 0L -> "${minutes}p ${seconds}s"
        else -> "${seconds}s"
    }
}
