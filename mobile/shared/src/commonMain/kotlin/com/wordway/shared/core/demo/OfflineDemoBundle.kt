package com.wordway.shared.core.demo

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.LanguageCode
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.ProcessingMode
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.contracts.TargetLanguageCode

data class DemoPromptFixture(
    val id: String,
    val title: String,
    val questionText: String,
    val photoUri: String,
    val keywords: List<String>,
    val response: Response,
    val cardCandidates: List<CardCandidate>,
)

/**
 * Bundled offline demo deck & static Ask/Response fixtures (PRD F-30) so learners can
 * experience Capture -> Streaming Response -> TTS -> Card Save -> Review immediately
 * while downloading the ~3 GB CORE_OFFLINE ModelPack.
 */
object OfflineDemoBundle {
    private const val MODEL_VERSION = "wordway-demo-bundle-1.0"

    val demoPrompts: List<DemoPromptFixture> =
        listOf(
            DemoPromptFixture(
                id = "demo-cup",
                title = "Cốc cà phê (1 vật thể)",
                questionText = "Cái cốc này tiếng Anh gọi là gì?",
                photoUri = "demo://photos/cup.jpg",
                keywords = listOf("cốc", "ly", "cup", "coffee"),
                response =
                    Response(
                        responseId = "demo-resp-cup",
                        askId = "demo-ask-cup",
                        nativeLanguage = LanguageCode.VI,
                        targetLanguage = TargetLanguageCode.EN,
                        processingMode = ProcessingMode.OFFLINE,
                        confidence = 0.96,
                        isLowConfidence = false,
                        modelVersion = MODEL_VERSION,
                        segments =
                            listOf(
                                ResponseSegment(0, LanguageCode.VI, "Đây là một chiếc cốc, trong tiếng Anh gọi là"),
                                ResponseSegment(1, LanguageCode.EN, "a cup"),
                                ResponseSegment(2, LanguageCode.VI, "Ví dụ:"),
                                ResponseSegment(3, LanguageCode.EN, "Could I have a cup of hot tea, please?"),
                            ),
                        followUpSuggestion = "Bạn có muốn hỏi thêm về loại cốc có quai hay vật bên cạnh không?",
                    ),
                cardCandidates =
                    listOf(
                        CardCandidate(
                            term = "cup",
                            canonicalTerm = "cup",
                            partOfSpeech = PartOfSpeech.NOUN,
                            sense = "cái cốc, tách",
                            phonetic = "/kʌp/",
                            example =
                                CardExample(
                                    target = "Could I have a cup of hot tea, please?",
                                    native = "Cho tôi một tách trà nóng nhé?",
                                ),
                            topic = "Dining",
                            difficulty = Difficulty.A1,
                            targetLanguage = TargetLanguageCode.EN,
                            nativeLanguage = LanguageCode.VI,
                            confidence = 0.96,
                        ),
                    ),
            ),
            DemoPromptFixture(
                id = "demo-menu",
                title = "Thực đơn quán ăn (3 món — nhiều ứng viên)",
                questionText = "Thực đơn này có những món gì?",
                photoUri = "demo://photos/menu.jpg",
                keywords = listOf("thực đơn", "menu", "món", "phở", "bánh mì"),
                response =
                    Response(
                        responseId = "demo-resp-menu",
                        askId = "demo-ask-menu",
                        nativeLanguage = LanguageCode.VI,
                        targetLanguage = TargetLanguageCode.EN,
                        processingMode = ProcessingMode.OFFLINE,
                        confidence = 0.92,
                        isLowConfidence = false,
                        modelVersion = MODEL_VERSION,
                        segments =
                            listOf(
                                ResponseSegment(0, LanguageCode.VI, "Trên thực đơn có ba món nổi bật:"),
                                ResponseSegment(1, LanguageCode.EN, "noodle soup, baguette, and iced coffee."),
                                ResponseSegment(2, LanguageCode.VI, "Hãy chọn từ bạn muốn lưu bên dưới nhé."),
                            ),
                        followUpSuggestion = "Bạn muốn luyện câu gọi món bằng tiếng Anh không?",
                    ),
                cardCandidates =
                    listOf(
                        CardCandidate(
                            term = "noodle soup",
                            canonicalTerm = "noodle soup",
                            partOfSpeech = PartOfSpeech.NOUN,
                            sense = "phở, món bún/mì nước",
                            phonetic = "/ˈnuː.dəl suːp/",
                            example =
                                CardExample(
                                    target = "I would like a bowl of beef noodle soup.",
                                    native = "Tôi muốn một bát phở bò.",
                                ),
                            topic = "Food",
                            difficulty = Difficulty.A2,
                            targetLanguage = TargetLanguageCode.EN,
                            nativeLanguage = LanguageCode.VI,
                            confidence = 0.93,
                        ),
                        CardCandidate(
                            term = "baguette",
                            canonicalTerm = "baguette",
                            partOfSpeech = PartOfSpeech.NOUN,
                            sense = "bánh mì ổ dài",
                            phonetic = "/bæˈɡet/",
                            example =
                                CardExample(
                                    target = "This crispy baguette smells amazing.",
                                    native = "Ổ bánh mì giòn này thơm quá.",
                                ),
                            topic = "Food",
                            difficulty = Difficulty.A2,
                            targetLanguage = TargetLanguageCode.EN,
                            nativeLanguage = LanguageCode.VI,
                            confidence = 0.91,
                        ),
                        CardCandidate(
                            term = "iced coffee",
                            canonicalTerm = "iced coffee",
                            partOfSpeech = PartOfSpeech.NOUN,
                            sense = "cà phê đá",
                            phonetic = "/aɪst ˈkɒf.i/",
                            example =
                                CardExample(
                                    target = "Vietnamese iced coffee keeps me awake.",
                                    native = "Cà phê đá Việt Nam giúp tôi tỉnh táo.",
                                ),
                            topic = "Food",
                            difficulty = Difficulty.A1,
                            targetLanguage = TargetLanguageCode.EN,
                            nativeLanguage = LanguageCode.VI,
                            confidence = 0.94,
                        ),
                    ),
            ),
            DemoPromptFixture(
                id = "demo-blurry",
                title = "Ảnh mờ/thiếu sáng (EC-02 tự tin thấp)",
                questionText = "Cái vật bị mờ này là gì vậy?",
                photoUri = "demo://photos/blurry.jpg",
                keywords = listOf("mờ", "tối", "blurry", "không rõ"),
                response =
                    Response(
                        responseId = "demo-resp-blurry",
                        askId = "demo-ask-blurry",
                        nativeLanguage = LanguageCode.VI,
                        targetLanguage = TargetLanguageCode.EN,
                        processingMode = ProcessingMode.OFFLINE,
                        confidence = 0.28,
                        isLowConfidence = true,
                        modelVersion = MODEL_VERSION,
                        segments =
                            listOf(
                                ResponseSegment(
                                    0,
                                    LanguageCode.VI,
                                    "Ảnh hơi mờ và thiếu sáng nên mình chưa chắc chắn. Bạn đưa máy gần hơn hoặc chụp lại ở góc sáng hơn nhé.",
                                ),
                            ),
                        followUpSuggestion = "Chụp lại rõ nét hơn để mình trích xuất thẻ từ chính xác.",
                    ),
                cardCandidates = emptyList(),
            ),
            DemoPromptFixture(
                id = "demo-kettle",
                title = "Ấm đun nước",
                questionText = "Cái ấm đun nước này đọc thế nào?",
                photoUri = "demo://photos/kettle.jpg",
                keywords = listOf("ấm", "kettle", "nước sôi"),
                response =
                    Response(
                        responseId = "demo-resp-kettle",
                        askId = "demo-ask-kettle",
                        nativeLanguage = LanguageCode.VI,
                        targetLanguage = TargetLanguageCode.EN,
                        processingMode = ProcessingMode.OFFLINE,
                        confidence = 0.95,
                        isLowConfidence = false,
                        modelVersion = MODEL_VERSION,
                        segments =
                            listOf(
                                ResponseSegment(0, LanguageCode.VI, "Ấm đun nước trong tiếng Anh là"),
                                ResponseSegment(1, LanguageCode.EN, "kettle"),
                                ResponseSegment(2, LanguageCode.VI, "Câu ví dụ:"),
                                ResponseSegment(3, LanguageCode.EN, "Please put the kettle on for tea."),
                            ),
                    ),
                cardCandidates =
                    listOf(
                        CardCandidate(
                            term = "kettle",
                            canonicalTerm = "kettle",
                            partOfSpeech = PartOfSpeech.NOUN,
                            sense = "ấm đun nước",
                            phonetic = "/ˈket.əl/",
                            example =
                                CardExample(
                                    target = "Please put the kettle on for tea.",
                                    native = "Làm ơn bật ấm đun nước pha trà nhé.",
                                ),
                            topic = "Home",
                            difficulty = Difficulty.A2,
                            targetLanguage = TargetLanguageCode.EN,
                            nativeLanguage = LanguageCode.VI,
                            confidence = 0.95,
                        ),
                    ),
            ),
            DemoPromptFixture(
                id = "demo-boarding-pass",
                title = "Thẻ lên máy bay",
                questionText = "Tờ thẻ lên máy bay này tiếng Anh là gì?",
                photoUri = "demo://photos/boarding-pass.jpg",
                keywords = listOf("máy bay", "vé", "boarding", "sân bay"),
                response =
                    Response(
                        responseId = "demo-resp-boarding-pass",
                        askId = "demo-ask-boarding-pass",
                        nativeLanguage = LanguageCode.VI,
                        targetLanguage = TargetLanguageCode.EN,
                        processingMode = ProcessingMode.OFFLINE,
                        confidence = 0.94,
                        isLowConfidence = false,
                        modelVersion = MODEL_VERSION,
                        segments =
                            listOf(
                                ResponseSegment(0, LanguageCode.VI, "Thẻ lên máy bay gọi là"),
                                ResponseSegment(1, LanguageCode.EN, "boarding pass"),
                                ResponseSegment(2, LanguageCode.VI, "Ví dụ tại cổng sân bay:"),
                                ResponseSegment(3, LanguageCode.EN, "May I see your boarding pass and passport?"),
                            ),
                    ),
                cardCandidates =
                    listOf(
                        CardCandidate(
                            term = "boarding pass",
                            canonicalTerm = "boarding pass",
                            partOfSpeech = PartOfSpeech.NOUN,
                            sense = "thẻ lên máy bay",
                            phonetic = "/ˈbɔː.dɪŋ pɑːs/",
                            example =
                                CardExample(
                                    target = "May I see your boarding pass and passport?",
                                    native = "Tôi có thể xem thẻ lên máy bay và hộ chiếu của bạn không?",
                                ),
                            topic = "Travel",
                            difficulty = Difficulty.B1,
                            targetLanguage = TargetLanguageCode.EN,
                            nativeLanguage = LanguageCode.VI,
                            confidence = 0.94,
                        ),
                    ),
            ),
            DemoPromptFixture(
                id = "demo-crosswalk",
                title = "Vạch sang đường",
                questionText = "Vạch sang đường này gọi là gì?",
                photoUri = "demo://photos/crosswalk.jpg",
                keywords = listOf("đường", "vạch", "crosswalk", "sang đường"),
                response =
                    Response(
                        responseId = "demo-resp-crosswalk",
                        askId = "demo-ask-crosswalk",
                        nativeLanguage = LanguageCode.VI,
                        targetLanguage = TargetLanguageCode.EN,
                        processingMode = ProcessingMode.OFFLINE,
                        confidence = 0.93,
                        isLowConfidence = false,
                        modelVersion = MODEL_VERSION,
                        segments =
                            listOf(
                                ResponseSegment(0, LanguageCode.VI, "Vạch dành cho người đi bộ sang đường là"),
                                ResponseSegment(1, LanguageCode.EN, "crosswalk"),
                                ResponseSegment(2, LanguageCode.VI, "Ví dụ:"),
                                ResponseSegment(3, LanguageCode.EN, "Wait for the green light at the crosswalk."),
                            ),
                    ),
                cardCandidates =
                    listOf(
                        CardCandidate(
                            term = "crosswalk",
                            canonicalTerm = "crosswalk",
                            partOfSpeech = PartOfSpeech.NOUN,
                            sense = "vạch sang đường cho người đi bộ",
                            phonetic = "/ˈkrɒs.wɔːk/",
                            example =
                                CardExample(
                                    target = "Wait for the green light at the crosswalk.",
                                    native = "Hãy chờ đèn xanh ở vạch sang đường.",
                                ),
                            topic = "Transit",
                            difficulty = Difficulty.A2,
                            targetLanguage = TargetLanguageCode.EN,
                            nativeLanguage = LanguageCode.VI,
                            confidence = 0.93,
                        ),
                    ),
            ),
            DemoPromptFixture(
                id = "demo-receipt",
                title = "Hóa đơn thanh toán",
                questionText = "Tờ hóa đơn này đọc sao?",
                photoUri = "demo://photos/receipt.jpg",
                keywords = listOf("hóa đơn", "receipt", "thanh toán", "bill"),
                response =
                    Response(
                        responseId = "demo-resp-receipt",
                        askId = "demo-ask-receipt",
                        nativeLanguage = LanguageCode.VI,
                        targetLanguage = TargetLanguageCode.EN,
                        processingMode = ProcessingMode.OFFLINE,
                        confidence = 0.95,
                        isLowConfidence = false,
                        modelVersion = MODEL_VERSION,
                        segments =
                            listOf(
                                ResponseSegment(0, LanguageCode.VI, "Hóa đơn biên nhận phát âm chú ý âm p câm:"),
                                ResponseSegment(1, LanguageCode.EN, "receipt"),
                                ResponseSegment(2, LanguageCode.VI, "Ví dụ:"),
                                ResponseSegment(3, LanguageCode.EN, "Would you like a printed receipt?"),
                            ),
                    ),
                cardCandidates =
                    listOf(
                        CardCandidate(
                            term = "receipt",
                            canonicalTerm = "receipt",
                            partOfSpeech = PartOfSpeech.NOUN,
                            sense = "hóa đơn, biên lai",
                            phonetic = "/rɪˈsiːt/",
                            example =
                                CardExample(
                                    target = "Would you like a printed receipt?",
                                    native = "Bạn có muốn lấy hóa đơn in không?",
                                ),
                            topic = "Shopping",
                            difficulty = Difficulty.A2,
                            targetLanguage = TargetLanguageCode.EN,
                            nativeLanguage = LanguageCode.VI,
                            confidence = 0.95,
                        ),
                    ),
            ),
            DemoPromptFixture(
                id = "demo-chopsticks",
                title = "Đôi đũa",
                questionText = "Đôi đũa này gọi là gì?",
                photoUri = "demo://photos/chopsticks.jpg",
                keywords = listOf("đũa", "chopsticks"),
                response =
                    Response(
                        responseId = "demo-resp-chopsticks",
                        askId = "demo-ask-chopsticks",
                        nativeLanguage = LanguageCode.VI,
                        targetLanguage = TargetLanguageCode.EN,
                        processingMode = ProcessingMode.OFFLINE,
                        confidence = 0.97,
                        isLowConfidence = false,
                        modelVersion = MODEL_VERSION,
                        segments =
                            listOf(
                                ResponseSegment(0, LanguageCode.VI, "Đôi đũa thường dùng ở dạng số nhiều là"),
                                ResponseSegment(1, LanguageCode.EN, "chopsticks"),
                                ResponseSegment(2, LanguageCode.VI, "Ví dụ:"),
                                ResponseSegment(3, LanguageCode.EN, "Could I have a pair of chopsticks, please?"),
                            ),
                    ),
                cardCandidates =
                    listOf(
                        CardCandidate(
                            term = "chopsticks",
                            canonicalTerm = "chopsticks",
                            partOfSpeech = PartOfSpeech.NOUN,
                            sense = "đôi đũa",
                            phonetic = "/ˈtʃɒp.stɪks/",
                            example =
                                CardExample(
                                    target = "Could I have a pair of chopsticks, please?",
                                    native = "Cho tôi xin một đôi đũa nhé?",
                                ),
                            topic = "Dining",
                            difficulty = Difficulty.A1,
                            targetLanguage = TargetLanguageCode.EN,
                            nativeLanguage = LanguageCode.VI,
                            confidence = 0.97,
                        ),
                    ),
            ),
        )

    val demoCards: List<CardCandidate> =
        demoPrompts
            .flatMap { it.cardCandidates }
            .distinctBy { it.canonicalTerm }

    fun matchPrompt(
        questionText: String?,
        photoUri: String?,
    ): DemoPromptFixture {
        if (!photoUri.isNullOrBlank()) {
            demoPrompts.firstOrNull { it.photoUri.equals(photoUri.trim(), ignoreCase = true) }?.let {
                return it
            }
        }
        val normalizedQuestion = questionText?.trim()?.lowercase().orEmpty()
        if (normalizedQuestion.isNotEmpty()) {
            demoPrompts
                .firstOrNull { fixture ->
                    fixture.keywords.any { keyword -> normalizedQuestion.contains(keyword) }
                }?.let { return it }
        }
        return demoPrompts.first()
    }
}
