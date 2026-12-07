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
import com.wordway.android.platform.AndroidModelPackDownloader
import com.wordway.shared.contracts.ModelPackTier
import com.wordway.shared.core.ConsentDecision
import com.wordway.shared.core.ConsentType
import com.wordway.shared.core.CorePackActivationOutcome
import com.wordway.shared.core.LearnerMutationOutcome
import com.wordway.shared.core.Level
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.TrackMutationOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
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
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    modelPackDownloader: AndroidModelPackDownloader,
    freeStorageBytesProvider: () -> Long,
    isCloudConfigured: Boolean = false,
    showBackButton: Boolean = true,
    onRunModelBenchmark: suspend (packId: String) -> OfflineBenchmarkMetrics? = { null },
    onShowError: (String) -> Unit = {},
    onNavigateBack: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val learnerState by core.learner.state.collectAsState()
    val modelPacksState by core.modelPacks.state.collectAsState()
    val ttsPrefs by ttsOrchestrator.preferences.collectAsState()
    val transferMetricsByPackId by modelPackDownloader.transferMetrics.collectAsState()
    val allowCellularDownload by modelPackDownloader.allowCellularDownload.collectAsState()
    var showCloudConsentDialog by remember { mutableStateOf(false) }
    var showOssLicensesSheet by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var benchmarkingPackId by remember { mutableStateOf<String?>(null) }
    var benchmarkNotice by remember { mutableStateOf<String?>(null) }
    var legalLinkNotice by remember { mutableStateOf<String?>(null) }
    val activeCoreDescriptor = modelPacksState.activeCorePackDescriptor
    val visibleModelPacks =
        remember(modelPacksState.catalog) {
            modelPacksState.catalog.filter { ModelPackCatalog.isVisibleInV1Release(it.descriptor) }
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
                            "chạy mượt ngoại tuyến"
                        } else {
                            "phản hồi hơi chậm trên máy này"
                        }
                    "Đo xong: phản hồi đầu ${metrics.ttftMs} ms · ${
                        String.format(Locale.US, "%.1f", metrics.decodeTokensPerSec)
                    } tok/s ($statusVi)."
                } else {
                    "Chưa thể đo tốc độ. Hãy đảm bảo gói AI ngoại tuyến đã tải xong."
                }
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
                        checked = allowCellularDownload,
                        onCheckedChange = { modelPackDownloader.setAllowCellularDownload(it) },
                    )
                }
            }

            item {
                WordwayText(
                    text = "Gói AI ngoại tuyến",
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
                            when {
                                entry.status == ModelPackStatus.INSTALLED -> "Đã cài"
                                isVerifying -> "Đang xác minh"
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
                                "Đang xác minh tệp tải về..."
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
                                    onClick = { modelPackDownloader.pause(desc.id, core.modelPacks) },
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
                                            modelPacks = core.modelPacks,
                                            freeStorageBytes = freeStorageBytesProvider(),
                                            allowCellularDownload = allowCellularDownload,
                                        )
                                    },
                                )
                                WordwayGhostButton(
                                    text = "Hủy & xóa tạm",
                                    isDanger = true,
                                    onClick = { modelPackDownloader.removePack(desc, core.modelPacks) },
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
                                                onClick = {
                                                    when (val res = core.modelPacks.selectActiveCorePack(desc.id)) {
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
                                        onClick = { modelPackDownloader.removePack(desc, core.modelPacks) },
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
                                            modelPacks = core.modelPacks,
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
                        benchmarkNotice?.let { notice ->
                            WordwayNoticeBanner(text = notice)
                        }
                        if (activeCoreDescriptor != null) {
                            val isBenchRunning = benchmarkingPackId != null
                            WordwaySecondaryButton(
                                text =
                                    if (isBenchRunning) {
                                        "Đang đo tốc độ AI trên máy..."
                                    } else {
                                        "Đo tốc độ (${activeCoreDescriptor.displayName})"
                                    },
                                compact = true,
                                enabled = !isBenchRunning,
                                onClick = { triggerBenchmark(activeCoreDescriptor.id) },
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
