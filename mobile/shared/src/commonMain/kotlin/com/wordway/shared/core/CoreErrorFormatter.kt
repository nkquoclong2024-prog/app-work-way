package com.wordway.shared.core

import com.wordway.shared.core.engine.EngineFailure

/**
 * Exhaustive learner-facing Vietnamese error formatter shared across Android & iOS.
 * Ensures raw Kotlin class names, stack traces, and internal English validation strings never leak.
 */
object CoreErrorFormatter {
    fun formatVi(error: CoreError): String =
        when (error) {
            CoreError.CloudConsentRequired ->
                "Vui lòng đồng ý bật AI đám mây trong Cài đặt trước khi sử dụng."
            is CoreError.TrackAlreadyExists ->
                "Lộ trình học ${WordwayDisplayLabels.targetLanguageNameVi(error.targetLanguage)} đã tồn tại."
            is CoreError.TrackNotFound ->
                "Không tìm thấy lộ trình học này."
            is CoreError.InvalidDailyReviewCap ->
                "Giới hạn ôn tập mỗi ngày chưa hợp lệ (${error.dailyReviewCap})."
            is CoreError.InvalidDailyGoalMinutes ->
                "Mục tiêu học mỗi ngày chưa hợp lệ (${error.minutes} phút). Hãy chọn 5, 10, 15 hoặc 20 phút."
            is CoreError.InvalidModelPack ->
                "Gói AI ngoại tuyến chưa hợp lệ. Hãy thử tải lại trong Cài đặt."
            is CoreError.ModelPackNotFound ->
                "Không tìm thấy gói AI được yêu cầu."
            is CoreError.WifiRequiredForModelPack ->
                "Cần kết nối Wi-Fi để tải gói AI này, hoặc bật tải qua 4G/5G trong Cài đặt."
            is CoreError.InsufficientStorageForModelPack -> {
                val neededMb = (error.requiredBytes / (1024L * 1024L)).coerceAtLeast(1L)
                val freeMb = (error.availableBytes / (1024L * 1024L)).coerceAtLeast(0L)
                "Bộ nhớ thiết bị không đủ (cần khoảng $neededMb MB, hiện còn $freeMb MB)."
            }
            is CoreError.ModelPackChecksumMismatch ->
                "Tệp tải về bị hỏng hoặc chưa đầy đủ. Hãy thử tải lại nhé."
            CoreError.NoActiveTrack ->
                "Chưa có lộ trình ngôn ngữ đang hoạt động."
            CoreError.EngineNotConfigured ->
                "AI ngoại tuyến chưa sẵn sàng. Hãy tải gói AI trong Cài đặt."
            is CoreError.InvalidAsk ->
                "Vui lòng nhập câu hỏi hoặc chụp ảnh rõ hơn trước khi gửi."
            is CoreError.InvalidPronunciationAttempt ->
                "Chưa thể chấm phát âm cho lượt thu âm này. Hãy thử đọc lại gần micro hơn."
            is CoreError.QueuedAskLimitReached ->
                "Hàng đợi câu hỏi ngoại tuyến đã đầy (${error.maxQueuedAsks} câu). Hãy gửi bớt khi có mạng."
            is CoreError.QueuedAskNotFound ->
                "Không tìm thấy câu hỏi đang chờ gửi."
            is CoreError.AskNotFound ->
                "Không tìm thấy lượt hỏi đáp này."
            is CoreError.ScenarioSessionNotFound ->
                "Không tìm thấy phiên hội thoại tình huống."
            is CoreError.InvalidScenarioSession ->
                "Phiên hội thoại tình huống hiện chưa khả dụng. Hãy thử mở lại."
            is CoreError.EngineRequestFailed ->
                formatEngineFailureVi(error.failure)
            is CoreError.TrackLanguageMismatch ->
                "Thẻ thuộc ${WordwayDisplayLabels.targetLanguageNameVi(error.candidateLanguage)}, " +
                    "khác với lộ trình ${WordwayDisplayLabels.targetLanguageNameVi(
                        error.activeTrackLanguage,
                    )} đang bật."
            is CoreError.CardNotFound ->
                "Không tìm thấy thẻ từ vựng này."
            is CoreError.PhotoNotFound ->
                "Không tìm thấy ảnh của thẻ từ vựng."
            is CoreError.TripNotFound ->
                "Không tìm thấy chuyến đi này."
            is CoreError.InvalidCardInput ->
                "Vui lòng nhập đầy đủ từ vựng và nghĩa trước khi lưu thẻ."
            is CoreError.InvalidTrip ->
                "Thông tin chuyến đi chưa hợp lệ. Hãy kiểm tra lại tên và ngày bắt đầu."
            is CoreError.InvalidTopic ->
                "Tên chủ đề không được để trống."
            is CoreError.IncompleteCardNotEligible ->
                "Thẻ chưa có đủ từ và nghĩa nên chưa thể dùng ở mục này."
            is CoreError.InvalidRecall ->
                "Không thể ghi nhận lượt ôn tập này. Hãy thử lại."
            is CoreError.ClockRollbackDetected ->
                "Đồng hồ thiết bị vừa thay đổi lùi thời gian. Hãy bật cập nhật giờ tự động của máy."
            CoreError.MomentsAgeGateLocked ->
                "Moments chỉ dành cho người học từ 16 tuổi trở lên."
            CoreError.MomentsAccountRequired ->
                "Vui lòng bật hồ sơ Moments trước khi sử dụng."
            CoreError.MomentsSessionExpired ->
                "Phiên đăng nhập Moments đã hết hạn. Vui lòng đăng nhập lại."
            CoreError.MomentsAccountNotFound ->
                "Chưa tìm thấy tài khoản Moments với thông tin này. Hãy chuyển sang Tạo tài khoản."
            CoreError.MomentsAccountAlreadyExists ->
                "Tài khoản Moments này đã tồn tại. Hãy chuyển sang Đăng nhập."
            is CoreError.MomentsRateLimited ->
                if (error.retryAfterSeconds != null && error.retryAfterSeconds > 0) {
                    "Bạn thao tác quá nhanh. Vui lòng thử lại sau ${error.retryAfterSeconds} giây."
                } else {
                    "Bạn thao tác quá nhanh. Vui lòng thử lại sau ít phút."
                }
            is CoreError.MomentsUnauthorized ->
                "Xác thực thất bại hoặc mã xác nhận không đúng. Vui lòng thử lại."
            CoreError.MomentsTransportNotConfigured ->
                "Tính năng Moments hiện chưa sẵn sàng trên phiên bản này."
            is CoreError.MomentsAccountSuspended ->
                "Tài khoản Moments hiện đang tạm khóa do vi phạm tiêu chuẩn cộng đồng."
            is CoreError.CircleLimitReached ->
                "Vòng bạn bè đã đạt tối đa ${error.limit} bạn."
            is CoreError.MomentNotFound ->
                "Không tìm thấy Moment này."
            is CoreError.InvalidMomentInput ->
                "Vui lòng kiểm tra lại thông tin đã nhập (tên hiển thị, ngày sinh hoặc bạn nhận)."
            is CoreError.MomentsRequestFailed ->
                if (error.code == "NOT_FOUND") {
                    "Mã mời không hợp lệ hoặc đã hết hạn."
                } else {
                    "Không thể kết nối Moments lúc này. Vui lòng thử lại sau."
                }
            CoreError.DiscoverNotEnabled ->
                "Hãy bật Khám phá trong Cài đặt Moments để xem thẻ mới."
            is CoreError.ManualCardNotEligibleForDiscover ->
                "Chỉ thẻ chụp từ Camera mới có thể chia sẻ lên Khám phá."
        }

    fun formatEngineFailureVi(failure: EngineFailure): String =
        when (failure) {
            is EngineFailure.ModelUnavailable ->
                "Chưa tải gói AI ngoại tuyến. Hãy mở Cài đặt để tải một lần qua Wi-Fi."
            is EngineFailure.NetworkUnavailable ->
                "Không có kết nối mạng. Hãy kiểm tra Wi-Fi/4G hoặc dùng chế độ Ngoại tuyến."
            is EngineFailure.Timeout ->
                "AI phản hồi lâu hơn dự kiến. Hãy chụp gần vật thể hơn hoặc hỏi ngắn gọn lại nhé."
            is EngineFailure.ServerUnavailable ->
                "Máy chủ AI đám mây đang tạm bận. Bạn có thể thử lại sau ít phút hoặc dùng Ngoại tuyến."
            is EngineFailure.Cancelled ->
                "Đã hủy lượt hỏi."
            is EngineFailure.PolicyViolation ->
                "Nội dung này không phù hợp với tiêu chuẩn an toàn học tập của Wordway."
            is EngineFailure.QuotaExceeded ->
                "Bạn đã dùng hết lượt AI đám mây hôm nay. Chuyển sang Ngoại tuyến để học tiếp nhé."
            is EngineFailure.ApiVersionUnsupported ->
                "Phiên bản ứng dụng đã cũ. Vui lòng cập nhật Wordway mới nhất trên kho ứng dụng."
            is EngineFailure.AttestationFailed ->
                "Không thể xác thực thiết bị cho AI đám mây. Hãy thử lại hoặc chuyển sang Ngoại tuyến."
            is EngineFailure.InvalidRequest ->
                "Không thể xử lý câu hỏi này. Hãy thử chụp rõ hơn hoặc diễn đạt lại nhé."
        }
}
