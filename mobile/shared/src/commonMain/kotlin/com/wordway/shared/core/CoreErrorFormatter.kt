package com.wordway.shared.core

import com.wordway.shared.core.engine.EngineFailure

/**
 * Exhaustive user-facing Vietnamese error formatter shared across Android & iOS (M10-T1).
 * Ensures raw Kotlin class names / stack traces never leak to production learners.
 */
object CoreErrorFormatter {
    fun formatVi(error: CoreError): String =
        when (error) {
            CoreError.CloudConsentRequired ->
                "Vui lòng đồng ý bật AI đám mây trong Cài đặt trước khi sử dụng."
            is CoreError.TrackAlreadyExists ->
                "Lộ trình học ${error.targetLanguage.isoCode.uppercase()} đã tồn tại."
            is CoreError.TrackNotFound ->
                "Không tìm thấy lộ trình học này."
            is CoreError.InvalidDailyReviewCap ->
                "Giới hạn ôn tập mỗi ngày chưa hợp lệ (${error.dailyReviewCap})."
            is CoreError.InvalidModelPack ->
                "Gói mô hình chưa hợp lệ: ${error.reason}"
            is CoreError.ModelPackNotFound ->
                "Không tìm thấy gói mô hình được yêu cầu."
            is CoreError.WifiRequiredForModelPack ->
                "Cần kết nối Wi-Fi để tải gói mô hình này (hoặc bật cho phép tải qua 4G/5G trong Cài đặt)."
            is CoreError.InsufficientStorageForModelPack -> {
                val neededMb = (error.requiredBytes / (1024L * 1024L)).coerceAtLeast(1L)
                val freeMb = (error.availableBytes / (1024L * 1024L)).coerceAtLeast(0L)
                "Dung lượng trống không đủ (cần ~$neededMb MB, hiện trống $freeMb MB)."
            }
            is CoreError.ModelPackChecksumMismatch ->
                "Tệp mô hình tải về không toàn vẹn (sai SHA-256). Hãy thử tải lại nhé."
            CoreError.NoActiveTrack ->
                "Chưa có lộ trình ngôn ngữ đang hoạt động."
            CoreError.EngineNotConfigured ->
                "Bộ xử lý AI chưa sẵn sàng. Hãy tải mô hình ngoại tuyến trong Cài đặt."
            is CoreError.InvalidAsk ->
                "Câu hỏi chưa hợp lệ: ${error.reason}"
            is CoreError.InvalidPronunciationAttempt ->
                "Chưa thể chấm phát âm: ${error.reason}"
            is CoreError.QueuedAskLimitReached ->
                "Hàng đợi ngoại tuyến đã đầy (${error.maxQueuedAsks} câu). Hãy gửi bớt khi có mạng."
            is CoreError.QueuedAskNotFound ->
                "Không tìm thấy câu hỏi đang chờ gửi."
            is CoreError.AskNotFound ->
                "Không tìm thấy lượt hỏi đáp này."
            is CoreError.ScenarioSessionNotFound ->
                "Không tìm thấy phiên hội thoại tình huống."
            is CoreError.InvalidScenarioSession ->
                "Phiên hội thoại chưa hợp lệ: ${error.reason}"
            is CoreError.EngineRequestFailed ->
                formatEngineFailureVi(error.failure)
            is CoreError.TrackLanguageMismatch ->
                "Thẻ thuộc ngôn ngữ ${error.candidateLanguage.isoCode.uppercase()}, khác với lộ trình " +
                    "${error.activeTrackLanguage.isoCode.uppercase()} đang bật."
            is CoreError.CardNotFound ->
                "Không tìm thấy thẻ từ vựng này."
            is CoreError.PhotoNotFound ->
                "Không tìm thấy ảnh của thẻ từ vựng."
            is CoreError.TripNotFound ->
                "Không tìm thấy chuyến đi này."
            is CoreError.InvalidCardInput ->
                "Thông tin thẻ chưa đầy đủ: ${error.reason}"
            is CoreError.InvalidTrip ->
                "Thông tin chuyến đi chưa hợp lệ: ${error.reason}"
            is CoreError.InvalidTopic ->
                "Tên chủ đề chưa hợp lệ: ${error.reason}"
            is CoreError.IncompleteCardNotEligible ->
                "Thẻ chưa đủ từ và nghĩa nên chưa thể dùng trong mục này."
            is CoreError.InvalidRecall ->
                "Không thể ghi nhận lượt ôn tập: ${error.reason}"
            is CoreError.ClockRollbackDetected ->
                "Đồng hồ thiết bị vừa bị lùi thời gian. Hãy bật cập nhật giờ tự động của hệ thống."
            CoreError.MomentsAgeGateLocked ->
                "Moments chỉ dành cho người học từ 16 tuổi trở lên."
            CoreError.MomentsAccountRequired ->
                "Vui lòng bật hồ sơ Moments trước khi sử dụng."
            CoreError.MomentsTransportNotConfigured ->
                "Tính năng Moments hiện chưa được kết nối máy chủ."
            is CoreError.MomentsAccountSuspended ->
                "Tài khoản Moments đang tạm khóa: ${error.reason}"
            is CoreError.CircleLimitReached ->
                "Vòng bạn bè đã đạt tối đa ${error.limit} bạn."
            is CoreError.MomentNotFound ->
                "Không tìm thấy khoảnh khắc này."
            is CoreError.InvalidMomentInput ->
                "Thông tin chưa hợp lệ: ${error.reason}"
            is CoreError.MomentsRequestFailed ->
                if (error.code == "NOT_FOUND") {
                    "Mã mời không hợp lệ hoặc đã hết hạn."
                } else {
                    "Không thể kết nối Moments (${error.code}). Hãy thử lại sau."
                }
            CoreError.DiscoverNotEnabled ->
                "Hãy bật Khám phá trong Cài đặt Moments để xem thẻ mới."
            is CoreError.ManualCardNotEligibleForDiscover ->
                "Chỉ thẻ chụp từ Camera mới có thể đăng lên Khám phá."
        }

    fun formatEngineFailureVi(failure: EngineFailure): String =
        when (failure) {
            is EngineFailure.ModelUnavailable ->
                "Chưa tải mô hình AI ngoại tuyến (Gemma 4 E2B). Hãy mở Cài đặt để tải mô hình qua Wi-Fi."
            is EngineFailure.NetworkUnavailable ->
                "Không có kết nối mạng. Hãy kiểm tra Wi-Fi/4G hoặc chuyển sang chế độ Ngoại tuyến."
            is EngineFailure.Timeout ->
                "AI phản hồi lâu hơn dự kiến. Hãy thử chụp gần vật thể hơn hoặc hỏi ngắn gọn lại nhé."
            is EngineFailure.ServerUnavailable ->
                "Máy chủ AI đám mây đang tạm bận. Bạn có thể thử lại sau ít phút hoặc dùng Ngoại tuyến."
            is EngineFailure.Cancelled ->
                "Đã hủy lượt hỏi đáp."
            is EngineFailure.PolicyViolation ->
                "Nội dung này không phù hợp với tiêu chuẩn an toàn học tập của Wordway."
            is EngineFailure.QuotaExceeded ->
                "Bạn đã dùng hết lượt AI đám mây hôm nay. Chuyển sang Ngoại tuyến để học tiếp không giới hạn nhé!"
            is EngineFailure.ApiVersionUnsupported ->
                "Phiên bản ứng dụng đã cũ. Vui lòng cập nhật Wordway mới nhất trên kho ứng dụng."
            is EngineFailure.AttestationFailed ->
                "Không thể xác thực thiết bị cho AI đám mây. Hãy kiểm tra Google Play Services hoặc dùng Ngoại tuyến."
            is EngineFailure.InvalidRequest ->
                "Không thể xử lý câu hỏi này. Hãy thử chụp rõ hơn hoặc diễn đạt lại nhé."
        }
}
