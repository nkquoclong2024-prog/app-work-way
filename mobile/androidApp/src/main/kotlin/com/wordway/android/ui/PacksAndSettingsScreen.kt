package com.wordway.android.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.BuildConfig
import com.wordway.android.platform.AndroidModelPackDownloader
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
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PacksAndSettingsScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    modelPackDownloader: AndroidModelPackDownloader,
    freeStorageBytesProvider: () -> Long,
    isCloudConfigured: Boolean = false,
    showBackButton: Boolean = true,
    onRunModelBenchmark: suspend (packId: String) -> OfflineBenchmarkMetrics? = { null },
    onNavigateBack: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val ttsPrefs by ttsOrchestrator.preferences.collectAsState()
    val transferMetricsByPackId by modelPackDownloader.transferMetrics.collectAsState()
    val allowCellularDownload by modelPackDownloader.allowCellularDownload.collectAsState()
    var showCloudConsentDialog by remember { mutableStateOf(false) }
    var showOssLicensesSheet by remember { mutableStateOf(false) }
    var benchmarkingPackId by remember { mutableStateOf<String?>(null) }
    var benchmarkNotice by remember { mutableStateOf<String?>(null) }
    val activeCoreDescriptor = viewModel.activeCoreModelPackDescriptor()
    val visibleModelPacks =
        remember(uiState.modelPackCatalog) {
            uiState.modelPackCatalog.filter { ModelPackCatalog.isVisibleInV1Release(it.descriptor) }
        }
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
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed))
            context.startActivity(intent)
        }
    }

    fun triggerBenchmark(packId: String) {
        if (benchmarkingPackId != null) return
        benchmarkingPackId = packId
        benchmarkNotice = null
        scope.launch {
            val metrics = onRunModelBenchmark(packId)
            benchmarkingPackId = null
            benchmarkNotice =
                if (metrics != null) {
                    val statusVi =
                        if (metrics.passedLatencyThreshold()) {
                            "đạt chuẩn ngoại tuyến"
                        } else {
                            "nên bật AI đám mây khi cần nhanh"
                        }
                    "Đo xong: TTFT ${metrics.ttftMs} ms · ${
                        String.format(Locale.US, "%.1f", metrics.decodeTokensPerSec)
                    } tok/s ($statusVi)."
                } else {
                    "Chưa thể đo Benchmark — đảm bảo mô hình lõi đã tải hoàn chỉnh trên thiết bị."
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
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showBackButton) {
                        WordwayTonalChip(
                            text = "Quay lại",
                            icon = WordwayIconGlyph.BACK,
                            onClick = onNavigateBack,
                        )
                    }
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

                    // M9-T6: Real persisted LiteRT-LM Benchmark readout + trigger
                    val lastBench = uiState.learner.lastBenchmark
                    if (lastBench != null) {
                        val passed = lastBench.passedLatencyThreshold()
                        WordwayDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayText(
                                text = "Kết quả Benchmark thực tế",
                                style = WordwayDesign.typography.titleSmall,
                            )
                            WordwayPillTag(
                                text = if (passed) "Đạt chuẩn" else "Hơi chậm",
                                background =
                                    if (passed) {
                                        WordwayColors.ActionGreenSoft
                                    } else {
                                        WordwayColors.SurfaceTonal
                                    },
                                contentColor =
                                    if (passed) {
                                        WordwayColors.PamGoodInk
                                    } else {
                                        WordwayColors.ActionOrangeInk
                                    },
                                borderColor = null,
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WordwayPillTag(
                                text = "TTFT ${lastBench.ttftMs} ms",
                                background = WordwayColors.CanvasCream,
                                contentColor = WordwayColors.InkPrimary,
                                borderColor = WordwayColors.BorderCrisp,
                            )
                            WordwayPillTag(
                                text = "Decode ${String.format(Locale.US, "%.1f", lastBench.decodeTokensPerSec)} tok/s",
                                background = WordwayColors.CanvasCream,
                                contentColor = WordwayColors.InkPrimary,
                                borderColor = WordwayColors.BorderCrisp,
                            )
                            WordwayPillTag(
                                text = "Prefill ${String.format(
                                    Locale.US,
                                    "%.1f",
                                    lastBench.prefillTokensPerSec,
                                )} tok/s",
                                background = WordwayColors.CanvasCream,
                                contentColor = WordwayColors.InkPrimary,
                                borderColor = WordwayColors.BorderCrisp,
                            )
                            WordwayPillTag(
                                text = "RAM ~${lastBench.ramUsedMb} MB",
                                background = WordwayColors.CanvasCream,
                                contentColor = WordwayColors.InkSecondary,
                                borderColor = WordwayColors.BorderCrisp,
                            )
                        }
                    }

                    benchmarkNotice?.let { notice ->
                        WordwayNoticeBanner(text = notice)
                    }

                    if (activeCoreDescriptor != null) {
                        val isBenchRunning = benchmarkingPackId != null
                        WordwaySecondaryButton(
                            text =
                                if (isBenchRunning) {
                                    "Đang đo hiệu năng LiteRT-LM..."
                                } else {
                                    "Chạy Benchmark (${activeCoreDescriptor.displayName})"
                                },
                            icon = WordwayIconGlyph.SPARKLE,
                            compact = true,
                            enabled = !isBenchRunning,
                            onClick = { triggerBenchmark(activeCoreDescriptor.id) },
                            modifier = Modifier.fillMaxWidth(),
                        )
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
                            selected = uiState.processingMode == ProcessingMode.OFFLINE || !isCloudConfigured,
                            selectedBg = WordwayColors.ActionGreenSoft,
                            selectedInk = WordwayColors.PamGoodInk,
                            onClick = { viewModel.selectProcessingMode(ProcessingMode.OFFLINE) },
                        )
                        if (isCloudConfigured) {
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
                    }
                    if (!isCloudConfigured) {
                        WordwayText(
                            text =
                                "Bản phát hành ngoại tuyến ưu tiên quyền riêng tư: " +
                                    "mọi ảnh và giọng nói được xử lý trực tiếp trên máy.",
                            style = WordwayDesign.typography.bodySmall,
                            color = WordwayColors.InkSecondary,
                        )
                    } else if (uiState.isCloudConsentActive) {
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
                    WordwayDivider()
                    ToggleRow(
                        label = "Cho phép tải gói model qua 4G/5G",
                        checked = allowCellularDownload,
                        onCheckedChange = { modelPackDownloader.setAllowCellularDownload(it) },
                    )
                }
            }

            item {
                WordwayText(
                    text = "Mô hình AI ngoại tuyến (Gemma 4)",
                    style = WordwayDesign.typography.titleLarge,
                )
            }

            items(visibleModelPacks, key = { it.descriptor.id }) { entry ->
                val desc = entry.descriptor
                val sizeMb = desc.sizeBytes / (1024L * 1024L)
                val metrics = transferMetricsByPackId[desc.id]
                val isVerifying = metrics?.isVerifying == true
                val totalBytes = metrics?.totalBytes?.takeIf { it > 0L } ?: desc.sizeBytes
                val downloadedBytes =
                    when {
                        entry.status == ModelPackStatus.DOWNLOADING && metrics != null -> metrics.downloadedBytes
                        entry.status == ModelPackStatus.PAUSED && entry.downloadedBytes > 0L -> entry.downloadedBytes
                        metrics != null && metrics.downloadedBytes > 0L -> metrics.downloadedBytes
                        else -> entry.downloadedBytes
                    }
                val progress =
                    if (totalBytes > 0L) {
                        (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                    } else {
                        entry.progressFraction
                    }
                val percent = (progress * 100f).roundToInt().coerceIn(0, 100)
                val needsCustomMirror =
                    desc.requiresCustomMirror &&
                        desc.resolveDownloadUrl(modelPackDownloader.mirrorBaseUrl) == null &&
                        entry.status != ModelPackStatus.INSTALLED
                val noticeReason =
                    entry.lastErrorReason?.takeIf { it.isNotBlank() }
                        ?: metrics?.errorMessage?.takeIf { it.isNotBlank() }
                        ?: if (needsCustomMirror) desc.customMirrorNoticeVi else null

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
                            if (desc.id == ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID) {
                                WordwayText(
                                    text = "Bản chất lượng cao · Khuyến nghị máy nhóm A (RAM ≥ 8 GB)",
                                    style = WordwayDesign.typography.labelNav,
                                    color = WordwayColors.ActionOrangeInk,
                                )
                            } else if (desc.id == ModelPackCatalog.CORE_OFFLINE_PACK_ID) {
                                WordwayText(
                                    text = "Mặc định nhẹ & nhanh · Hỗ trợ Ảnh + Giọng nói + Văn bản",
                                    style = WordwayDesign.typography.labelNav,
                                    color = WordwayColors.PamGoodInk,
                                )
                            }
                        }
                        val statusVi =
                            when {
                                entry.status == ModelPackStatus.INSTALLED -> "Đã cài · $sizeMb MB"
                                isVerifying -> "Kiểm tra SHA-256"
                                entry.status == ModelPackStatus.DOWNLOADING -> "Đang tải"
                                entry.status == ModelPackStatus.PAUSED -> "Tạm dừng"
                                entry.status == ModelPackStatus.FAILED -> "Lỗi tải"
                                else -> "Chưa tải"
                            }
                        val pillBg =
                            when (entry.status) {
                                ModelPackStatus.INSTALLED -> WordwayColors.ActionGreenSoft
                                ModelPackStatus.FAILED -> WordwayColors.DangerSoft
                                else -> WordwayColors.SurfaceTonal
                            }
                        val pillInk =
                            when (entry.status) {
                                ModelPackStatus.INSTALLED -> WordwayColors.PamGoodInk
                                ModelPackStatus.FAILED -> WordwayColors.DangerInk
                                else -> WordwayColors.ActionOrangeInk
                            }
                        WordwayPillTag(
                            text = statusVi,
                            background = pillBg,
                            contentColor = pillInk,
                            borderColor = null,
                        )
                    }

                    if (entry.status == ModelPackStatus.DOWNLOADING || isVerifying) {
                        val barFillColor =
                            if (isVerifying) {
                                WordwayColors.ActionGreenPrimary
                            } else {
                                WordwayColors.BrandTangerine
                            }
                        WordwayProgressBar(
                            progress = progress,
                            fillColor = barFillColor,
                        )
                        val telemetryText =
                            if (isVerifying) {
                                "Đang kiểm tra toàn vẹn SHA-256..."
                            } else {
                                "$percent% · ${formatMb(downloadedBytes)} / ${formatMb(totalBytes)} MB · " +
                                    formatSpeed(metrics?.bytesPerSecond ?: 0L)
                            }
                        WordwayText(
                            text = telemetryText,
                            style = WordwayDesign.typography.labelChip,
                            color = if (isVerifying) WordwayColors.PamGoodInk else WordwayColors.InkSecondary,
                        )
                    } else if (entry.status == ModelPackStatus.PAUSED) {
                        WordwayProgressBar(
                            progress = progress,
                            fillColor = WordwayColors.BrandTangerine,
                        )
                        WordwayText(
                            text = "$percent% · Đã lưu ${formatMb(downloadedBytes)} / ${formatMb(totalBytes)} MB",
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkSecondary,
                        )
                    }

                    if (noticeReason != null) {
                        val isErrorNotice = entry.status == ModelPackStatus.FAILED || metrics?.errorMessage != null
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (isErrorNotice) WordwayColors.DangerSoft else WordwayColors.SurfaceTonal,
                                    ).border(
                                        width = 1.dp,
                                        color =
                                            if (isErrorNotice) {
                                                WordwayColors.DangerInk.copy(alpha = 0.25f)
                                            } else {
                                                WordwayColors.BorderTonal
                                            },
                                        shape = RoundedCornerShape(12.dp),
                                    ).padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            WordwayText(
                                text = noticeReason,
                                style = WordwayDesign.typography.bodySmall,
                                color = if (isErrorNotice) WordwayColors.DangerInk else WordwayColors.ActionOrangeInk,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when {
                            entry.status == ModelPackStatus.DOWNLOADING || isVerifying -> {
                                WordwaySecondaryButton(
                                    text = "Tạm dừng",
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = { modelPackDownloader.pause(desc.id, viewModel) },
                                )
                            }
                            entry.status == ModelPackStatus.PAUSED -> {
                                WordwayPrimaryButton(
                                    text = "Tiếp tục tải",
                                    tone = WordwayButtonTone.TANGERINE,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        modelPackDownloader.startOrResume(
                                            descriptor = desc,
                                            viewModel = viewModel,
                                            freeStorageBytes = freeStorageBytesProvider(),
                                            allowCellularDownload = allowCellularDownload,
                                        )
                                    },
                                )
                                WordwayGhostButton(
                                    text = "Hủy & xóa tạm",
                                    isDanger = true,
                                    onClick = { modelPackDownloader.removePack(desc, viewModel) },
                                )
                            }
                            entry.status == ModelPackStatus.INSTALLED -> {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (desc.tier == ModelPackTier.CORE_OFFLINE) {
                                        val isActiveCore = activeCoreDescriptor?.id == desc.id
                                        val isRunningThis = benchmarkingPackId == desc.id
                                        if (isActiveCore) {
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
                                                onClick = { viewModel.selectActiveCorePack(desc.id) },
                                            )
                                        }
                                        WordwaySecondaryButton(
                                            text = if (isRunningThis) "Đang đo..." else "Benchmark",
                                            compact = true,
                                            enabled = benchmarkingPackId == null,
                                            onClick = { triggerBenchmark(desc.id) },
                                        )
                                    }
                                    WordwayGhostButton(
                                        text = "Gỡ gói",
                                        icon = WordwayIconGlyph.TRASH,
                                        isDanger = true,
                                        onClick = { modelPackDownloader.removePack(desc, viewModel) },
                                    )
                                }
                            }
                            else -> {
                                val ctaLabel =
                                    when {
                                        entry.status == ModelPackStatus.FAILED -> "Thử tải lại"
                                        allowCellularDownload -> "Tải xuống"
                                        else -> "Tải qua Wi-Fi"
                                    }
                                WordwayPrimaryButton(
                                    text = ctaLabel,
                                    tone = WordwayButtonTone.TANGERINE,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        modelPackDownloader.startOrResume(
                                            descriptor = desc,
                                            viewModel = viewModel,
                                            freeStorageBytes = freeStorageBytesProvider(),
                                            allowCellularDownload = allowCellularDownload,
                                        )
                                    },
                                )
                            }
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
