package com.wordway.android.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.wordway.android.BuildConfig
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.shared.contracts.ModelPackTier
import com.wordway.shared.core.CorePackActivationOutcome
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.LearnerMutationOutcome
import com.wordway.shared.core.Level
import com.wordway.shared.core.Persona
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.TrackMutationOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.packs.BenchmarkTriggerOutcome
import com.wordway.shared.core.packs.BenchmarkUiState
import com.wordway.shared.core.packs.ModelPackArchiveFormat
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.packs.PackPrompt
import com.wordway.shared.core.packs.PackPromptChoice
import com.wordway.shared.core.packs.PackRemoveOutcome
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.speech.CompositeNeuralTextToSpeechPort
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

internal fun ttsEngineDisplayLabelVi(engineId: String?): String? =
    when (engineId) {
        null -> null
        ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID -> "ONNX Supertonic 3"
        CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS -> "Hệ thống"
        else -> WordwayDisplayLabels.offlinePackFriendlyTitleVi(engineId)
    }

internal fun resolvePackStatusDetailVi(item: ModelPackItemUi): String? {
    val stageDetail =
        when (val stage = item.stage) {
            is PackStage.Downloading -> stage.statusDetailVi
            is PackStage.Verifying -> stage.statusDetailVi
            else -> null
        }
    return stageDetail?.trim()?.takeIf { it.isNotEmpty() }
        ?: item.statusDetailVi?.trim()?.takeIf { it.isNotEmpty() }
}

internal fun formatPackDownloadStatusVi(item: ModelPackItemUi): String {
    val downloadedLabel = WordwayDisplayLabels.formatBytesVi(item.downloadedBytes)
    val totalLabel = WordwayDisplayLabels.formatBytesVi(item.totalBytes)
    val detail = resolvePackStatusDetailVi(item)
    if (detail != null) {
        return "${item.percent}% · $downloadedLabel / $totalLabel · $detail"
    }
    val etaLabel = WordwayDisplayLabels.formatEtaVi(item.etaSeconds)
    val etaText = if (etaLabel.isNotEmpty()) " · còn $etaLabel" else ""
    val speedLabel = WordwayDisplayLabels.formatTransferSpeedVi(item.speedBytesPerSec)
    return "${item.percent}% · $downloadedLabel / $totalLabel · $speedLabel$etaText"
}

internal fun formatPackVerifyStatusVi(item: ModelPackItemUi): String {
    val detail = resolvePackStatusDetailVi(item)
    if (detail != null) return detail
    val totalBytes = (item.stage as? PackStage.Verifying)?.totalBytes ?: item.totalBytes
    val totalLabel = WordwayDisplayLabels.formatBytesVi(totalBytes)
    return when (item.descriptor.archiveFormat) {
        ModelPackArchiveFormat.ZIP_ARCHIVE ->
            "Đang xác minh & giải nén ($totalLabel)..."
        ModelPackArchiveFormat.MULTI_FILE_MANIFEST ->
            "Đang xác minh & hoàn tất gói ($totalLabel)..."
        ModelPackArchiveFormat.SINGLE_FILE ->
            "Đang xác minh tệp tải về ($totalLabel)..."
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PacksAndSettingsScreen(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    isCloudConfigured: Boolean = false,
    enableMoments: Boolean = true,
    onOpenMoments: () -> Unit = {},
    onShowError: (String) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val view = LocalView.current
    val learnerState by core.learner.state.collectAsState()
    val modelPacksState by core.modelPacks.state.collectAsState()
    val ttsPrefs by ttsOrchestrator.preferences.collectAsState()
    val lastTtsEngineUsed by core.lastTtsEngineUsed.collectAsState()
    val lastOnnxTtsFallbackReason by core.lastOnnxTtsFallbackReason.collectAsState()
    val lastAsrEngineUsed by core.lastAsrEngineUsed.collectAsState()
    val lastOnnxAsrFallbackReason by core.lastOnnxAsrFallbackReason.collectAsState()
    val learner = learnerState.learner
    val activeTrack = learnerState.activeTrack
    val hapticsEnabled = learner.hapticsEnabled

    var showCloudConsentDialog by remember { mutableStateOf(false) }
    var showOssLicensesSheet by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var isTestingTts by remember { mutableStateOf(false) }
    var legalLinkNotice by remember { mutableStateOf<String?>(null) }
    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    val cameraPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            cameraGranted =
                granted ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        }
    val micPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            micGranted =
                granted ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        }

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
                    "ONNX Runtime (MIT), Kotlin Multiplatform, Jetpack Compose, SQLDelight, " +
                    "Nunito & Be Vietnam Pro (SIL OFL 1.1)."
            }
        }

    fun playTapFeedback() {
        core.playSoundEffect(SoundCue.TAP)
        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
    }

    fun openAppSettings() {
        runCatching {
            val intent =
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                )
            context.startActivity(intent)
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
                    bottom = 24.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                WordwayText(
                    text = "Cài đặt",
                    style = WordwayDesign.typography.headlineLarge,
                    color = WordwayColors.InkPrimary,
                )
            }

            // Group 1: Học tập
            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    WordwayText(
                        text = "Học tập",
                        style = WordwayDesign.typography.titleLarge,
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
                                selected = activeTrack?.targetLanguage == lang,
                                onClick = {
                                    playTapFeedback()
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

                    WordwayDivider()

                    WordwayText(
                        text = "Trình độ",
                        style = WordwayDesign.typography.titleSmall,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Level.entries.forEach { level ->
                            WordwayTonalChip(
                                text = level.name,
                                selected = activeTrack?.level == level,
                                onClick = {
                                    val trackId = activeTrack?.id ?: return@WordwayTonalChip
                                    playTapFeedback()
                                    when (val res = core.learner.updateTrackLevel(trackId, level)) {
                                        is TrackMutationOutcome.Succeeded -> Unit
                                        is TrackMutationOutcome.Failed -> onShowError(res.messageVi)
                                    }
                                },
                            )
                        }
                    }

                    WordwayDivider()

                    WordwayText(
                        text = "Phong cách gia sư",
                        style = WordwayDesign.typography.titleSmall,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Persona.entries.forEach { persona ->
                            WordwayTonalChip(
                                text = persona.displayNameVi,
                                selected = learner.persona == persona,
                                onClick = {
                                    playTapFeedback()
                                    core.learner.setPersona(persona)
                                },
                            )
                        }
                    }

                    WordwayDivider()

                    WordwayText(
                        text = "Mục tiêu hằng ngày",
                        style = WordwayDesign.typography.titleSmall,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(5, 10, 15, 20).forEach { minutes ->
                            WordwayTonalChip(
                                text = "$minutes phút",
                                selected = learner.dailyGoalMinutes == minutes,
                                onClick = {
                                    playTapFeedback()
                                    when (val res = core.learner.setDailyGoalMinutes(minutes)) {
                                        is LearnerMutationOutcome.Succeeded -> Unit
                                        is LearnerMutationOutcome.Failed -> onShowError(res.messageVi)
                                    }
                                },
                            )
                        }
                    }
                }
            }

            // Group 2: Âm thanh & Trải nghiệm
            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    WordwayText(
                        text = "Âm thanh & Trải nghiệm",
                        style = WordwayDesign.typography.titleLarge,
                    )
                    ToggleRow(
                        label = "Hiệu ứng âm thanh",
                        checked = learner.soundEffectsEnabled,
                        onCheckedChange = { enabled ->
                            core.learner.setAudioPreferences(
                                soundEffectsEnabled = enabled,
                                backgroundMusicEnabled = learner.backgroundMusicEnabled,
                                hapticsEnabled = learner.hapticsEnabled,
                            )
                            if (enabled) {
                                core.playSoundEffect(SoundCue.TAP)
                            }
                        },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Nhạc nền vui nhộn",
                        checked = learner.backgroundMusicEnabled,
                        onCheckedChange = { enabled ->
                            core.learner.setAudioPreferences(
                                soundEffectsEnabled = learner.soundEffectsEnabled,
                                backgroundMusicEnabled = enabled,
                                hapticsEnabled = learner.hapticsEnabled,
                            )
                        },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Rung phản hồi",
                        checked = learner.hapticsEnabled,
                        onCheckedChange = { enabled ->
                            core.learner.setAudioPreferences(
                                soundEffectsEnabled = learner.soundEffectsEnabled,
                                backgroundMusicEnabled = learner.backgroundMusicEnabled,
                                hapticsEnabled = enabled,
                            )
                            if (enabled) {
                                WordwayAndroidHaptics.performSuccess(view, enabled = true)
                            }
                        },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Tự động phát âm",
                        checked = learner.ttsAutoPlay && ttsPrefs.autoPlay,
                        onCheckedChange = { enabled ->
                            core.learner.setTtsPreferences(
                                speechRate = learner.ttsSpeechRate,
                                autoPlay = enabled,
                            )
                        },
                    )
                    WordwayDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        WordwayText(
                            text = "Tốc độ đọc TTS",
                            style = WordwayDesign.typography.titleSmall,
                        )
                        val speedChoices =
                            listOf(
                                0.75f to "0.75×",
                                1.0f to "1.0×",
                                1.25f to "1.25×",
                            )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            speedChoices.forEach { (rate, label) ->
                                WordwayTonalChip(
                                    text = label,
                                    selected = abs(learner.ttsSpeechRate - rate) < 0.06f,
                                    onClick = {
                                        playTapFeedback()
                                        core.learner.setTtsPreferences(
                                            speechRate = rate,
                                            autoPlay = learner.ttsAutoPlay,
                                        )
                                    },
                                )
                            }
                        }
                    }
                    WordwayDivider()
                    ToggleRow(
                        label = "Rảnh tay",
                        checked = learner.handsFree,
                        onCheckedChange = { core.learner.setHandsFree(it) },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Tự lưu thẻ",
                        checked = learner.autoSave,
                        onCheckedChange = { core.learner.setAutoSave(it) },
                    )
                }
            }

            // Group 3: AI & Gói ngoại tuyến
            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    WordwayText(
                        text = "AI & Gói ngoại tuyến",
                        style = WordwayDesign.typography.titleLarge,
                    )
                    WordwayText(
                        text = "Chế độ xử lý",
                        style = WordwayDesign.typography.titleSmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WordwayTonalChip(
                            text = "Ngoại tuyến (trên máy)",
                            selected = learnerState.processingMode == ProcessingMode.OFFLINE || !isCloudConfigured,
                            selectedBg = WordwayColors.ActionGreenSoft,
                            selectedInk = WordwayColors.PamGoodInk,
                            onClick = {
                                playTapFeedback()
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
                                    playTapFeedback()
                                    if (CloudConsentGate.requestCloudProcessing(core = core, onError = onShowError) ==
                                        CloudFallbackRequestOutcome.SHOW_DISCLOSURE_DIALOG
                                    ) {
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

                    WordwayDivider()
                    ToggleRow(
                        label = "Tiết kiệm pin khi xử lý ảnh",
                        checked = learner.batterySaver,
                        onCheckedChange = { core.learner.setBatterySaver(it) },
                    )
                    WordwayDivider()
                    ToggleRow(
                        label = "Cho phép tải gói bằng 4G/5G",
                        checked = modelPacksState.allowCellularDownload,
                        onCheckedChange = { core.modelPacks.setAllowCellularDownload(it) },
                    )

                    if (modelPacksState.visibleV1Items.isNotEmpty()) {
                        WordwayDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            modelPacksState.visibleV1Items.forEach { packItem ->
                                OfflineModelPackRowCard(
                                    item = packItem,
                                    isRecommended = packItem.descriptor.id == learnerState.recommendedOfflinePackId,
                                    isPreferredTts = false,
                                    allowCellularDownload = modelPacksState.allowCellularDownload,
                                    onDownload = { startPackDownload(packItem.descriptor.id) },
                                    onPause = { core.modelPacks.pauseDownload(packItem.descriptor.id) },
                                    onActivate = {
                                        when (val res = core.modelPacks.activateCorePack(packItem.descriptor.id)) {
                                            is CorePackActivationOutcome.Activated -> Unit
                                            is CorePackActivationOutcome.Failed -> onShowError(res.messageVi)
                                        }
                                    },
                                    onRemove = { removePack(packItem.descriptor.id) },
                                )
                            }
                        }
                    }

                    if (modelPacksState.speechPackItems.isNotEmpty()) {
                        WordwayDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            WordwayText(
                                text = "Gói giọng nói ngoại tuyến (ONNX)",
                                style = WordwayDesign.typography.titleSmall,
                            )
                            WordwayText(
                                text =
                                    "Tùy chọn tải giọng đọc và nhận dạng giọng nói ngay trên máy. " +
                                        "Khi chưa tải hoặc bộ nhớ thấp, ứng dụng tự động dùng giọng đọc và nhận dạng hệ thống.",
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkSecondary,
                            )
                            modelPacksState.speechPackItems.forEach { speechItem ->
                                val isTtsPack = speechItem.descriptor.packRole == ModelPackRole.SPEECH_TTS
                                OfflineModelPackRowCard(
                                    item = speechItem,
                                    isRecommended = false,
                                    isPreferredTts =
                                        isTtsPack && learner.preferredTtsPackId == speechItem.descriptor.id,
                                    allowCellularDownload = modelPacksState.allowCellularDownload,
                                    ttsEngineStatusLabel =
                                        if (isTtsPack) ttsEngineDisplayLabelVi(lastTtsEngineUsed) else null,
                                    ttsEngineIsOnnx =
                                        isTtsPack &&
                                            lastTtsEngineUsed == ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                                    ttsFallbackReason =
                                        if (isTtsPack) lastOnnxTtsFallbackReason else null,
                                    isTestingTts = isTtsPack && isTestingTts,
                                    onTestSpeak =
                                        if (isTtsPack) {
                                            {
                                                playTapFeedback()
                                                val sampleLang =
                                                    activeTrack?.targetLanguage?.languageCode ?: LanguageCode.VI
                                                val sampleText = WordwayDisplayLabels.ttsSamplePhrase(sampleLang)
                                                scope.launch {
                                                    isTestingTts = true
                                                    try {
                                                        ttsOrchestrator.speakText(
                                                            text = sampleText,
                                                            language = sampleLang,
                                                            slow = false,
                                                        )
                                                    } finally {
                                                        isTestingTts = false
                                                    }
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                    onDownload = { startPackDownload(speechItem.descriptor.id) },
                                    onPause = { core.modelPacks.pauseDownload(speechItem.descriptor.id) },
                                    onActivate = {
                                        if (isTtsPack) {
                                            playTapFeedback()
                                            core.learner.setPreferredTtsPackId(speechItem.descriptor.id)
                                        }
                                    },
                                    onRemove = { removePack(speechItem.descriptor.id) },
                                )
                            }
                        }
                    }
                }
            }

            // Group 4: Moments & Quyền riêng tư
            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    WordwayText(
                        text = "Moments & Quyền riêng tư",
                        style = WordwayDesign.typography.titleLarge,
                    )
                    if (enableMoments) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                WordwayText(
                                    text = "Moments & Vòng bạn bè",
                                    style = WordwayDesign.typography.titleSmall,
                                )
                                WordwayText(
                                    text = "Chia sẻ thẻ từ vựng với vòng tròn bạn bè (tùy chọn).",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                )
                            }
                            WordwayTonalChip(
                                text = "Mở Moments",
                                icon = WordwayIconGlyph.HEART,
                                selected = true,
                                onClick = {
                                    playTapFeedback()
                                    onOpenMoments()
                                },
                            )
                        }
                        WordwayDivider()
                    }

                    PermissionStatusRow(
                        label = "Quyền Camera",
                        granted = cameraGranted,
                        onRequest = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                        onOpenSettings = { openAppSettings() },
                    )
                    WordwayDivider()
                    PermissionStatusRow(
                        label = "Quyền Micro",
                        granted = micGranted,
                        onRequest = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onOpenSettings = { openAppSettings() },
                    )
                }
            }

            // Group 5: Thông tin & Pháp lý + Collapsed Chẩn đoán thiết bị (Nâng cao)
            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Thông tin & Pháp lý",
                            style = WordwayDesign.typography.titleLarge,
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
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        LegalLinkRow(
                            text = "Chính sách bảo mật",
                            onClick = { openExternalUrl(BuildConfig.WORDWAY_PRIVACY_POLICY_URL) },
                        )
                        WordwayDivider()
                        LegalLinkRow(
                            text = "Điều khoản sử dụng",
                            onClick = { openExternalUrl(BuildConfig.WORDWAY_TERMS_URL) },
                        )
                    }

                    WordwayDivider()

                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .clickable { showDiagnostics = !showDiagnostics },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            WordwayText(
                                text = "Chẩn đoán thiết bị (Nâng cao)",
                                style = WordwayDesign.typography.titleSmall,
                            )
                            WordwayText(
                                text = "Thông số RAM, độ trễ và đo tốc độ xử lý AI trên máy",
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
                        val lastBench = learner.lastBenchmark
                        if (assessment != null) {
                            val caps = assessment.capabilities
                            WordwayText(
                                text =
                                    "RAM ${caps.totalRamMb} MB · Trống ${caps.freeStorageMb} MB · " +
                                        if (caps.hasNpuOrNeuralEngine) "Có tăng tốc phần cứng" else "CPU chuẩn",
                                style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                                color = WordwayColors.InkSecondary,
                            )
                            if (assessment.limitations.isNotEmpty()) {
                                val friendlyLimitations =
                                    assessment.limitations.joinToString(", ") {
                                        WordwayDisplayLabels.deviceLimitationVi(it)
                                    }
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
                                style = WordwayDesign.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = WordwayColors.InkPrimary,
                            )
                        }
                        val ttsEngineLabel = ttsEngineDisplayLabelVi(lastTtsEngineUsed) ?: "Chưa chạy"
                        val asrEngineLabel =
                            lastAsrEngineUsed?.let { engineId ->
                                if (engineId == "system") {
                                    "Hệ thống"
                                } else {
                                    WordwayDisplayLabels.offlinePackFriendlyTitleVi(engineId)
                                }
                            } ?: "Chưa chạy"
                        WordwayText(
                            text = "TTS gần nhất: $ttsEngineLabel · ASR gần nhất: $asrEngineLabel",
                            style = WordwayDesign.typography.bodySmall,
                            color = WordwayColors.InkSecondary,
                        )
                        lastOnnxTtsFallbackReason?.let { reason ->
                            PackNoticeBox(
                                text = "TTS dự phòng: $reason",
                                isError = true,
                            )
                        }
                        lastOnnxAsrFallbackReason?.let { reason ->
                            PackNoticeBox(
                                text = "ASR dự phòng: $reason",
                                isError = true,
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
                            val packName =
                                WordwayDisplayLabels.offlinePackFriendlyTitleVi(activeCoreDescriptor.id)
                            WordwaySecondaryButton(
                                text =
                                    if (isBenchRunning) {
                                        "Đang đo tốc độ AI trên máy..."
                                    } else {
                                        "Đo tốc độ ($packName)"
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
        }
    }

    if (showOssLicensesSheet) {
        WordwayBottomSheet(
            title = "Giấy phép mã nguồn mở",
            subtitle = "Gemma 4, LiteRT-LM, ONNX Runtime (MIT), mô hình & bộ chữ",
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
        WordwayCloudConsentDialog(
            onDismissRequest = { showCloudConsentDialog = false },
            onConfirm = {
                CloudConsentGate.confirmDisclosureAndEnableCloud(core = core, onError = onShowError)
                showCloudConsentDialog = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfflineModelPackRowCard(
    item: ModelPackItemUi,
    isRecommended: Boolean,
    isPreferredTts: Boolean,
    allowCellularDownload: Boolean,
    ttsEngineStatusLabel: String? = null,
    ttsEngineIsOnnx: Boolean = false,
    ttsFallbackReason: String? = null,
    isTestingTts: Boolean = false,
    onTestSpeak: (() -> Unit)? = null,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onActivate: () -> Unit,
    onRemove: () -> Unit,
) {
    val desc = item.descriptor
    val sizeLabel = WordwayDisplayLabels.formatBytesVi(desc.sizeBytes)
    val extractedSizeLabel = desc.extractedSizeBytes?.let(WordwayDisplayLabels::formatBytesVi)
    val speechSizeSummary =
        when {
            desc.archiveFormat == ModelPackArchiveFormat.MULTI_FILE_MANIFEST && desc.remoteFiles.isNotEmpty() ->
                "$sizeLabel · ${desc.remoteFiles.size} tệp"
            desc.archiveFormat == ModelPackArchiveFormat.ZIP_ARCHIVE && extractedSizeLabel != null ->
                "Tải $sizeLabel · Giải nén ~$extractedSizeLabel"
            else -> sizeLabel
        }
    val stage = item.stage
    val isSpeechPack = ModelPackCatalog.isSpeechPack(desc)
    val friendlyTitle = WordwayDisplayLabels.offlinePackFriendlyTitleVi(desc.id)
    val friendlySubtitle = WordwayDisplayLabels.offlinePackFriendlySubtitleVi(desc.id)

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(if (isRecommended) WordwayColors.HeroPeachBg else WordwayColors.CanvasCream)
                .border(
                    width = if (isRecommended) 1.8.dp else 1.2.dp,
                    color = if (isRecommended) WordwayColors.BrandTangerine else WordwayColors.BorderCrisp,
                    shape = RoundedCornerShape(18.dp),
                ).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (isRecommended) {
            WordwayPillTag(
                text = "Khuyên dùng cho máy này",
                icon = WordwayIconGlyph.SPARKLE,
                background = WordwayColors.ActionGreenSoft,
                contentColor = WordwayColors.PamGoodInk,
                borderColor = null,
            )
        } else if (isSpeechPack) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val isAsr = desc.packRole == ModelPackRole.SPEECH_ASR
                WordwayPillTag(
                    text = if (isAsr) "Nhận dạng ASR" else "Giọng đọc TTS",
                    icon = if (isAsr) WordwayIconGlyph.MIC else WordwayIconGlyph.SPEAKER,
                    background = WordwayColors.HeroMintBg,
                    contentColor = WordwayColors.PamGoodInk,
                    borderColor = null,
                )
                if (desc.licenseSpdx.isNotBlank()) {
                    WordwayPillTag(
                        text = desc.licenseSpdx,
                        background = WordwayColors.SurfaceTonal,
                        contentColor = WordwayColors.ActionOrangeInk,
                        borderColor = null,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = friendlyTitle,
                    style = WordwayDesign.typography.titleSmall,
                )
                if (isSpeechPack) {
                    WordwayText(
                        text = speechSizeSummary,
                        style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                        color = WordwayColors.InkSecondary,
                    )
                    WordwayText(
                        text = friendlySubtitle,
                        style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                        color = WordwayColors.InkSecondary,
                    )
                } else {
                    WordwayText(
                        text = "$sizeLabel · $friendlySubtitle",
                        style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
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
                    is PackStage.MirrorUnavailable -> "Chưa khả dụng"
                    PackStage.NotDownloaded -> "Chưa tải"
                }
            val pillBg =
                when (stage) {
                    is PackStage.Installed -> WordwayColors.ActionGreenSoft
                    is PackStage.Failed -> WordwayColors.DangerSoft
                    else -> WordwayColors.SurfaceElevated
                }
            val pillInk =
                when (stage) {
                    is PackStage.Installed -> WordwayColors.PamGoodInk
                    is PackStage.Failed -> WordwayColors.DangerInk
                    else -> WordwayColors.ActionOrangeInk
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
                WordwayText(
                    text = formatPackDownloadStatusVi(item),
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
            }
            is PackStage.Verifying -> {
                WordwayProgressBar(
                    progress = 1f,
                    fillColor = WordwayColors.ActionGreenPrimary,
                )
                WordwayText(
                    text = formatPackVerifyStatusVi(item),
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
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
                        "${item.percent}% · Đã lưu " +
                            "${WordwayDisplayLabels.formatBytesVi(item.downloadedBytes)} / " +
                            WordwayDisplayLabels.formatBytesVi(item.totalBytes),
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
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
                        onClick = onPause,
                    )
                }
                is PackStage.Paused -> {
                    WordwayPrimaryButton(
                        text = "Tiếp tục tải",
                        tone = WordwayButtonTone.TANGERINE,
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = onDownload,
                    )
                    WordwayGhostButton(
                        text = "Hủy & xóa tạm",
                        isDanger = true,
                        onClick = onRemove,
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
                                    onClick = onActivate,
                                )
                            }
                        } else if (desc.packRole == ModelPackRole.SPEECH_TTS) {
                            if (isPreferredTts) {
                                WordwayPillTag(
                                    text = "Đang chọn",
                                    icon = WordwayIconGlyph.CHECK,
                                    background = WordwayColors.ActionGreenSoft,
                                    contentColor = WordwayColors.PamGoodInk,
                                    borderColor = WordwayColors.ActionGreenPrimary,
                                )
                            } else {
                                WordwayPrimaryButton(
                                    text = "Chọn giọng đọc",
                                    tone = WordwayButtonTone.SUCCESS,
                                    compact = true,
                                    onClick = onActivate,
                                )
                            }
                            if (onTestSpeak != null) {
                                WordwaySecondaryButton(
                                    text = if (isTestingTts) "Đang phát..." else "Nghe thử",
                                    icon = WordwayIconGlyph.SPEAKER,
                                    compact = true,
                                    enabled = !isTestingTts,
                                    onClick = onTestSpeak,
                                )
                            }
                        } else if (desc.packRole == ModelPackRole.SPEECH_ASR) {
                            WordwayPillTag(
                                text = "Sẵn sàng",
                                icon = WordwayIconGlyph.CHECK,
                                background = WordwayColors.ActionGreenSoft,
                                contentColor = WordwayColors.PamGoodInk,
                                borderColor = WordwayColors.ActionGreenPrimary,
                            )
                        }
                        WordwayGhostButton(
                            text = "Gỡ gói",
                            icon = WordwayIconGlyph.TRASH,
                            isDanger = true,
                            onClick = onRemove,
                        )
                    }
                }
                is PackStage.Failed -> {
                    WordwayPrimaryButton(
                        text = "Thử tải lại",
                        tone = WordwayButtonTone.TANGERINE,
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = onDownload,
                    )
                }
                is PackStage.MirrorUnavailable -> {
                    WordwaySecondaryButton(
                        text = "Chưa khả dụng",
                        compact = true,
                        enabled = false,
                        modifier = Modifier.weight(1f),
                        onClick = {},
                    )
                }
                PackStage.NotDownloaded -> {
                    val downloadCtaLabel =
                        when {
                            isSpeechPack && !desc.requiresCustomMirror -> "Tải về"
                            allowCellularDownload -> "Tải xuống"
                            else -> "Tải qua Wi-Fi"
                        }
                    WordwayPrimaryButton(
                        text = downloadCtaLabel,
                        tone = WordwayButtonTone.TANGERINE,
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = onDownload,
                    )
                }
            }
        }
        if (stage is PackStage.Installed && desc.packRole == ModelPackRole.SPEECH_TTS) {
            if (ttsEngineStatusLabel != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayPillTag(
                        text = "Động cơ vừa phát: $ttsEngineStatusLabel",
                        icon = if (ttsEngineIsOnnx) WordwayIconGlyph.SPARKLE else WordwayIconGlyph.SPEAKER,
                        background =
                            if (ttsEngineIsOnnx) {
                                WordwayColors.ActionGreenSoft
                            } else {
                                WordwayColors.SurfaceTonal
                            },
                        contentColor =
                            if (ttsEngineIsOnnx) {
                                WordwayColors.PamGoodInk
                            } else {
                                WordwayColors.ActionOrangeInk
                            },
                        borderColor = null,
                    )
                }
            }
            if (!ttsFallbackReason.isNullOrBlank()) {
                PackNoticeBox(
                    text = "Dự phòng sang giọng hệ thống: $ttsFallbackReason",
                    isError = true,
                )
            }
        }
    }
}

@Composable
private fun PermissionStatusRow(
    label: String,
    granted: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            WordwayText(
                text = label,
                style = WordwayDesign.typography.bodyMedium,
            )
            WordwayText(
                text = if (granted) "Đã cấp quyền" else "Chưa cấp quyền",
                style = WordwayDesign.typography.labelNav,
                color = if (granted) WordwayColors.PamGoodInk else WordwayColors.ActionOrangeInk,
            )
        }
        if (granted) {
            WordwayPillTag(
                text = "Đã bật",
                icon = WordwayIconGlyph.CHECK,
                background = WordwayColors.ActionGreenSoft,
                contentColor = WordwayColors.PamGoodInk,
                borderColor = null,
                onClick = onOpenSettings,
            )
        } else {
            WordwayTonalChip(
                text = "Cấp quyền",
                selected = true,
                onClick = onRequest,
            )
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
            val remainingLabel = WordwayDisplayLabels.formatBytesVi(prompt.remainingBytes)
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
                val friendlyPackName = WordwayDisplayLabels.offlinePackFriendlyTitleVi(prompt.packId)
                WordwayText(
                    text = "$friendlyPackName còn cần tải khoảng $remainingLabel.",
                    style = WordwayDesign.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
            }
        }
        is PackPrompt.InsufficientStorage -> {
            val requiredLabel = WordwayDisplayLabels.formatBytesVi(prompt.requiredBytes)
            val availableLabel = WordwayDisplayLabels.formatBytesVi(prompt.availableBytes)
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
                val friendlyPackName = WordwayDisplayLabels.offlinePackFriendlyTitleVi(prompt.packId)
                WordwayText(
                    text =
                        "$friendlyPackName cần $requiredLabel, " +
                            "hiện thiết bị còn $availableLabel trống.",
                    style = WordwayDesign.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
            }
        }
    }
}

@Composable
private fun LegalLinkRow(
    text: String,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WordwayText(
            text = text,
            style = WordwayDesign.typography.labelButton,
            color = WordwayColors.ActionOrangePrimary,
            modifier = Modifier.weight(1f),
        )
        WordwayIcon(
            glyph = WordwayIconGlyph.FORWARD,
            tint = WordwayColors.ActionOrangePrimary,
            modifier = Modifier.size(16.dp),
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
        WordwayText(
            text = label,
            style = WordwayDesign.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        WordwayToggle(checked = checked, onCheckedChange = onCheckedChange)
    }
}
