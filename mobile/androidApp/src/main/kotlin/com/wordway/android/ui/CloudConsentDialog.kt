package com.wordway.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.wordway.shared.core.ConsentDecision
import com.wordway.shared.core.ConsentType
import com.wordway.shared.core.LearnerMutationOutcome
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.WordwayCore

enum class CloudFallbackRequestOutcome {
    SHOW_DISCLOSURE_DIALOG,
    SWITCHED_TO_CLOUD,
    FAILED,
}

object CloudConsentGate {
    fun requestCloudProcessing(
        core: WordwayCore,
        onError: (String) -> Unit = {},
    ): CloudFallbackRequestOutcome {
        if (!core.learner.state.value.isCloudConsentActive) {
            return CloudFallbackRequestOutcome.SHOW_DISCLOSURE_DIALOG
        }
        return when (val res = core.learner.setProcessingMode(ProcessingMode.CLOUD)) {
            is LearnerMutationOutcome.Succeeded -> CloudFallbackRequestOutcome.SWITCHED_TO_CLOUD
            is LearnerMutationOutcome.Failed -> {
                onError(res.messageVi)
                CloudFallbackRequestOutcome.FAILED
            }
        }
    }

    fun confirmDisclosureAndEnableCloud(
        core: WordwayCore,
        onError: (String) -> Unit = {},
    ): Boolean {
        core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
        return when (val res = core.learner.setProcessingMode(ProcessingMode.CLOUD)) {
            is LearnerMutationOutcome.Succeeded -> true
            is LearnerMutationOutcome.Failed -> {
                onError(res.messageVi)
                false
            }
        }
    }
}

@Composable
fun WordwayCloudConsentDialog(
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
) {
    WordwayDialog(
        title = "Bật xử lý AI đám mây?",
        onDismissRequest = onDismissRequest,
        confirmText = "Đồng ý bật",
        confirmTone = WordwayButtonTone.BURNT_ORANGE,
        onConfirm = onConfirm,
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
