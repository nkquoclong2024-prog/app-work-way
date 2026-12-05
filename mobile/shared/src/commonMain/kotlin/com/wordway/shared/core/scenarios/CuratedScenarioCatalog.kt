package com.wordway.shared.core.scenarios

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.LanguageCode
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.TargetLanguageCode
import com.wordway.shared.core.TargetLanguage
import kotlinx.serialization.Serializable

/**
 * Offline ASR handling per target language (PRD F-14, F-54):
 * English runs LiteRT on-device ASR; Japanese/Korean/Chinese/French fall back to OS offline ASR
 * or keyboard input while still playing bilingual TTS.
 */
@Serializable
enum class OfflineAsrStrategy {
    LITERT_ON_DEVICE,
    OS_OFFLINE_OR_KEYBOARD_FALLBACK,
}

@Serializable
data class CuratedScenario(
    val code: String,
    val titleVi: String,
    val objectiveVi: String,
    val starterQuestionVi: String,
    val recommendedMinTurns: Int = DEFAULT_MIN_TURNS,
    val maxTurns: Int = DEFAULT_MAX_TURNS,
    val topic: String,
    val sampleTerms: Map<TargetLanguageCode, ScenarioSampleTerm>,
) {
    companion object {
        const val DEFAULT_MIN_TURNS = 8
        const val DEFAULT_MAX_TURNS = 10
    }
}

@Serializable
data class ScenarioSampleTerm(
    val term: String,
    val canonicalTerm: String,
    val phonetic: String,
    val senseVi: String,
    val exampleTarget: String,
    val exampleNative: String,
    val difficulty: Difficulty = Difficulty.A2,
) {
    fun toCardCandidate(
        targetLanguage: TargetLanguageCode,
        topic: String,
    ): CardCandidate =
        CardCandidate(
            term = term,
            canonicalTerm = canonicalTerm,
            partOfSpeech = PartOfSpeech.PHRASE,
            sense = senseVi,
            phonetic = phonetic,
            example = CardExample(target = exampleTarget, native = exampleNative),
            topic = topic,
            difficulty = difficulty,
            targetLanguage = targetLanguage,
            nativeLanguage = LanguageCode.VI,
            confidence = 0.94,
        )
}

/**
 * 12 curated real-life conversation Scenarios for Wordway v1.0 (PRD F-14, M2).
 * No arbitrary free-form system prompts are exposed in v1.0.
 */
object CuratedScenarioCatalog {
    val scenarios: List<CuratedScenario> =
        listOf(
            scenario(
                code = "order_restaurant",
                titleVi = "Đặt món ăn tại nhà hàng",
                objectiveVi = "Gọi món chính, hỏi thành phần và điều chỉnh khẩu vị.",
                starterQuestionVi = "Mình muốn gọi một bát phở ít hành thì nói thế nào?",
                topic = "Dining",
                en =
                    ScenarioSampleTerm(
                        "table for two",
                        "table for two",
                        "/ˈteɪ.bəl fɔːr tuː/",
                        "bàn cho hai người",
                        "Could we have a table for two, please?",
                        "Cho chúng tôi một bàn hai người nhé?",
                    ),
                ja =
                    ScenarioSampleTerm(
                        "おすすめは何ですか",
                        "おすすめは何ですか",
                        "osusume wa nan desu ka",
                        "món đặc trưng gợi ý là gì",
                        "今日のおすすめは何ですか？",
                        "Hôm nay món gợi ý là gì ạ?",
                    ),
                ko =
                    ScenarioSampleTerm(
                        "주문할게요",
                        "주문할게요",
                        "jumunhalgeyo",
                        "cho tôi gọi món",
                        "저기요, 여기 주문할게요.",
                        "Xin lỗi, cho tôi gọi món ở bàn này.",
                    ),
                zh =
                    ScenarioSampleTerm(
                        "我要点菜",
                        "我要点菜",
                        "wǒ yào diǎncài",
                        "tôi muốn gọi món",
                        "服务员，我要点菜。",
                        "Phục vụ ơi, tôi muốn gọi món.",
                    ),
                fr =
                    ScenarioSampleTerm(
                        "je voudrais commander",
                        "je voudrais commander",
                        "/ʒə vu.dʁɛ kɔ.mɑ̃.de/",
                        "tôi muốn gọi món",
                        "Excusez-moi, je voudrais commander.",
                        "Xin lỗi, tôi muốn gọi món.",
                    ),
            ),
            scenario(
                code = "order_coffee",
                titleVi = "Gọi cà phê & đồ uống",
                objectiveVi = "Chọn kích cỡ ly, lượng đá, lượng đường và mang đi.",
                starterQuestionVi = "Gọi một ly cà phê sữa đá ít đường mang đi nói sao?",
                topic = "Cafe",
                en =
                    ScenarioSampleTerm(
                        "less sugar",
                        "less sugar",
                        "/les ˈʃʊɡ.ər/",
                        "ít đường",
                        "I'd like an iced latte with less sugar to go.",
                        "Cho tôi một ly latte đá ít đường mang đi.",
                    ),
                ja =
                    ScenarioSampleTerm(
                        "持ち帰り",
                        "持ち帰り",
                        "mochikaeri",
                        "mang đi (takeaway)",
                        "アイスコーヒーを持ち帰りでお願いします。",
                        "Cho tôi một cà phê đá mang đi nhé.",
                    ),
                ko =
                    ScenarioSampleTerm(
                        "덜 달게",
                        "덜 달게",
                        "deol dalge",
                        "ít ngọt hơn",
                        "아이스 라떼 덜 달게 주세요.",
                        "Cho tôi một ly latte đá ít ngọt nhé.",
                    ),
                zh =
                    ScenarioSampleTerm(
                        "少糖少冰",
                        "少糖少冰",
                        "shǎo táng shǎo bīng",
                        "ít đường ít đá",
                        "我要一杯拿铁，少糖少冰。",
                        "Cho tôi một ly latte ít đường ít đá.",
                    ),
                fr =
                    ScenarioSampleTerm(
                        "à emporter",
                        "à emporter",
                        "/a ɑ̃.pɔʁ.te/",
                        "mang đi",
                        "Un café crème à emporter, s'il vous plaît.",
                        "Cho tôi một cà phê sữa mang đi nhé.",
                    ),
            ),
            scenario(
                code = "ask_directions",
                titleVi = "Hỏi đường & chỉ dẫn",
                objectiveVi = "Hỏi khoảng cách, hướng rẽ và ga tàu gần nhất.",
                starterQuestionVi = "Hỏi đường đi tới ga tàu điện gần nhất thế nào?",
                topic = "Transit",
                en =
                    ScenarioSampleTerm(
                        "turn left at the corner",
                        "turn left at the corner",
                        "/tɜːrn left æt ðə ˈkɔːr.nər/",
                        "rẽ trái ở góc đường",
                        "Go straight and turn left at the corner.",
                        "Đi thẳng rồi rẽ trái ở góc đường.",
                    ),
                ja =
                    ScenarioSampleTerm(
                        "まっすぐ行く",
                        "まっすぐ行く",
                        "massugu iku",
                        "đi thẳng",
                        "この道をまっすぐ行ってください。",
                        "Hãy đi thẳng con đường này.",
                    ),
                ko =
                    ScenarioSampleTerm(
                        "직진하세요",
                        "직진하세요",
                        "jikjinhaseyo",
                        "hãy đi thẳng",
                        "여기서 백 미터 직진하세요.",
                        "Từ đây đi thẳng 100 mét nhé.",
                    ),
                zh =
                    ScenarioSampleTerm(
                        "一直往前走",
                        "一直往前走",
                        "yīzhí wǎng qián zǒu",
                        "cứ đi thẳng về phía trước",
                        "一直往前走就到地铁站了。",
                        "Đi thẳng phía trước là tới ga tàu điện ngầm.",
                    ),
                fr =
                    ScenarioSampleTerm(
                        "tout droit",
                        "tout droit",
                        "/tu dʁwa/",
                        "đi thẳng",
                        "Continuez tout droit jusqu'au feu.",
                        "Tiếp tục đi thẳng tới đèn giao thông.",
                    ),
            ),
            scenario(
                code = "airport_checkin",
                titleVi = "Thủ tục sân bay & cửa lên máy bay",
                objectiveVi = "Gửi hành lý, chọn chỗ ngồi và hỏi cửa khởi hành.",
                starterQuestionVi = "Xin ngồi gần cửa sổ khi làm thủ tục bay nói sao?",
                topic = "Travel",
                en =
                    ScenarioSampleTerm(
                        "window seat",
                        "window seat",
                        "/ˈwɪn.doʊ siːt/",
                        "ghế gần cửa sổ",
                        "Could I have a window seat, please?",
                        "Tôi có thể xin ghế gần cửa sổ được không?",
                    ),
                ja =
                    ScenarioSampleTerm(
                        "窓側の席",
                        "窓側の席",
                        "madogawa no seki",
                        "ghế cạnh cửa sổ",
                        "窓側の席をお願いします。",
                        "Cho tôi xin ghế gần cửa sổ nhé.",
                    ),
                ko =
                    ScenarioSampleTerm(
                        "창가 자리",
                        "창가 자리",
                        "changga jari",
                        "chỗ ngồi cạnh cửa sổ",
                        "창가 자리로 부탁드립니다.",
                        "Làm ơn xếp giúp tôi chỗ cạnh cửa sổ.",
                    ),
                zh =
                    ScenarioSampleTerm(
                        "靠窗的座位",
                        "靠窗的座位",
                        "kàochuāng de zuòwèi",
                        "chỗ ngồi gần cửa sổ",
                        "请问可以给我靠窗的座位吗？",
                        "Xin hỏi có thể cho tôi ghế gần cửa sổ không?",
                    ),
                fr =
                    ScenarioSampleTerm(
                        "côté fenêtre",
                        "côté fenêtre",
                        "/ko.te fə.nɛtʁ/",
                        "phía cửa sổ",
                        "Je préfère une place côté fenêtre.",
                        "Tôi thích chỗ ngồi bên cửa sổ hơn.",
                    ),
            ),
            scenario(
                code = "hotel_checkin",
                titleVi = "Nhận phòng khách sạn",
                objectiveVi = "Xác nhận đặt phòng, hỏi Wi-Fi và giờ ăn sáng.",
                starterQuestionVi = "Tôi đã đặt phòng trước và muốn nhận phòng nói thế nào?",
                topic = "Travel",
                en =
                    ScenarioSampleTerm(
                        "check in",
                        "check in",
                        "/tʃek ɪn/",
                        "làm thủ tục nhận phòng",
                        "Hi, I have a reservation and I'd like to check in.",
                        "Chào bạn, tôi có đặt phòng trước và muốn nhận phòng.",
                    ),
                ja =
                    ScenarioSampleTerm(
                        "チェックイン",
                        "チェックイン",
                        "chekku-in",
                        "nhận phòng khách sạn",
                        "予約しているのですが、チェックインをお願いします。",
                        "Tôi có đặt trước, cho tôi nhận phòng nhé.",
                    ),
                ko =
                    ScenarioSampleTerm(
                        "체크인",
                        "체크인",
                        "chekeu-in",
                        "nhận phòng",
                        "예약했는데 체크인하려고요.",
                        "Tôi đã đặt phòng và muốn làm thủ tục nhận phòng.",
                    ),
                zh =
                    ScenarioSampleTerm(
                        "办理入住",
                        "办理入住",
                        "bànlǐ rùzhù",
                        "làm thủ tục nhận phòng",
                        "你好，我要办理入住。",
                        "Xin chào, tôi muốn làm thủ tục nhận phòng.",
                    ),
                fr =
                    ScenarioSampleTerm(
                        "j'ai une réservation",
                        "j'ai une réservation",
                        "/ʒe yn ʁe.zɛʁ.va.sjɔ̃/",
                        "tôi có đặt phòng trước",
                        "Bonjour, j'ai une réservation au nom de Minh.",
                        "Xin chào, tôi có đặt phòng tên Minh.",
                    ),
            ),
            scenario(
                code = "shopping_price",
                titleVi = "Mua sắm & hỏi giá",
                objectiveVi = "Hỏi giá, thử kích cỡ và hỏi chính sách đổi trả.",
                starterQuestionVi = "Hỏi xem chiếc áo này có cỡ lớn hơn không nói sao?",
                topic = "Shopping",
                en =
                    ScenarioSampleTerm(
                        "try it on",
                        "try it on",
                        "/traɪ ɪt ɒn/",
                        "mặc thử",
                        "May I try it on in a larger size?",
                        "Tôi có thể mặc thử cỡ lớn hơn không?",
                    ),
                ja =
                    ScenarioSampleTerm(
                        "試着してもいいですか",
                        "試着してもいいですか",
                        "shichaku shite mo ii desu ka",
                        "tôi mặc thử được không",
                        "これを試着してもいいですか？",
                        "Tôi có thể mặc thử cái này không?",
                    ),
                ko =
                    ScenarioSampleTerm(
                        "입어 봐도 돼요",
                        "입어 봐도 돼요",
                        "ibeo bwado dwaeyo",
                        "tôi mặc thử được không",
                        "이 옷 입어 봐도 돼요?",
                        "Tôi có thể mặc thử chiếc áo này không?",
                    ),
                zh =
                    ScenarioSampleTerm(
                        "试穿一下",
                        "试穿一下",
                        "shìchuān yīxià",
                        "mặc thử một chút",
                        "请问我可以试穿一下吗？",
                        "Xin hỏi tôi có thể mặc thử không?",
                    ),
                fr =
                    ScenarioSampleTerm(
                        "je peux l'essayer",
                        "je peux l'essayer",
                        "/ʒə pø lɛ.sɛ.je/",
                        "tôi có thể thử nó không",
                        "Est-ce que je peux l'essayer en taille M ?",
                        "Tôi có thể thử cái này cỡ M không?",
                    ),
            ),
            scenario(
                code = "pharmacy_clinic",
                titleVi = "Hiệu thuốc & mô tả triệu chứng",
                objectiveVi = "Mô tả đau đầu, cảm cúm, dị ứng và liều dùng thuốc.",
                starterQuestionVi = "Nói với dược sĩ rằng mình bị đau họng nhẹ thì nói sao?",
                topic = "Health",
                en =
                    ScenarioSampleTerm(
                        "sore throat",
                        "sore throat",
                        "/sɔːr θroʊt/",
                        "đau họng",
                        "I have a mild sore throat and a cough.",
                        "Tôi bị đau họng nhẹ và ho.",
                    ),
                ja =
                    ScenarioSampleTerm(
                        "のどが痛い",
                        "のどが痛い",
                        "nodo ga itai",
                        "đau họng",
                        "昨日からのどが痛いです。",
                        "Tôi bị đau họng từ hôm qua.",
                    ),
                ko =
                    ScenarioSampleTerm(
                        "목이 아파요",
                        "목이 아파요",
                        "mogi apayo",
                        "đau họng",
                        "감기 기운이 있어서 목이 아파요.",
                        "Tôi hơi cảm nên bị đau họng.",
                    ),
                zh =
                    ScenarioSampleTerm(
                        "喉咙痛",
                        "喉咙痛",
                        "hóulóng tòng",
                        "đau họng",
                        "我有点喉咙痛，请推荐一种药。",
                        "Tôi hơi đau họng, vui lòng giới thiệu thuốc giúp tôi.",
                    ),
                fr =
                    ScenarioSampleTerm(
                        "mal à la gorge",
                        "mal à la gorge",
                        "/mal a la ɡɔʁʒ/",
                        "đau họng",
                        "J'ai un peu mal à la gorge.",
                        "Tôi hơi bị đau họng.",
                    ),
            ),
            scenario(
                code = "public_transit",
                titleVi = "Mua vé tàu & xe buýt",
                objectiveVi = "Mua vé một chiều/khứ hồi và hỏi sân ga chuyển tuyến.",
                starterQuestionVi = "Mua vé khứ hồi đi trung tâm thành phố nói thế nào?",
                topic = "Transit",
                en =
                    ScenarioSampleTerm(
                        "round-trip ticket",
                        "round-trip ticket",
                        "/ˌraʊndˈtrɪp ˈtɪk.ɪt/",
                        "vé khứ hồi",
                        "One round-trip ticket to downtown, please.",
                        "Cho tôi một vé khứ hồi đi trung tâm thành phố.",
                    ),
                ja =
                    ScenarioSampleTerm(
                        "往復切符",
                        "往復切符",
                        "ōfuku kippu",
                        "vé khứ hồi",
                        "東京駅までの往復切符を一枚ください。",
                        "Cho tôi một vé khứ hồi đến ga Tokyo.",
                    ),
                ko =
                    ScenarioSampleTerm(
                        "왕복 표",
                        "왕복 표",
                        "wangbok pyo",
                        "vé khứ hồi",
                        "시내로 가는 왕복 표 한 장 주세요.",
                        "Cho tôi một vé khứ hồi vào trung tâm.",
                    ),
                zh =
                    ScenarioSampleTerm(
                        "往返票",
                        "往返票",
                        "wǎngfǎn piào",
                        "vé khứ hồi",
                        "我要买一张去市中心的往返票。",
                        "Tôi muốn mua một vé khứ hồi đi trung tâm.",
                    ),
                fr =
                    ScenarioSampleTerm(
                        "un aller-retour",
                        "un aller-retour",
                        "/œ̃.n‿a.le.ʁə.tuʁ/",
                        "một vé khứ hồi",
                        "Je voudrais un aller-retour pour le centre-ville.",
                        "Tôi muốn một vé khứ hồi vào trung tâm thành phố.",
                    ),
            ),
            scenario(
                code = "self_introduction",
                titleVi = "Giới thiệu bản thân & nghề nghiệp",
                objectiveVi = "Chào hỏi tự nhiên, giới thiệu quê quán và sở thích.",
                starterQuestionVi = "Giới thiệu mình đến từ Việt Nam và đang học ngoại ngữ nói sao?",
                topic = "Social",
                en =
                    ScenarioSampleTerm(
                        "nice to meet you",
                        "nice to meet you",
                        "/naɪs tuː miːt juː/",
                        "rất vui được gặp bạn",
                        "Hi, I'm from Vietnam. Nice to meet you!",
                        "Chào bạn, mình đến từ Việt Nam. Rất vui được gặp bạn!",
                    ),
                ja =
                    ScenarioSampleTerm(
                        "はじめまして",
                        "はじめまして",
                        "hajimemashite",
                        "rất vui được làm quen lần đầu",
                        "はじめまして、ベトナムから来ました。",
                        "Rất vui được làm quen, tôi đến từ Việt Nam.",
                    ),
                ko =
                    ScenarioSampleTerm(
                        "만나서 반가워요",
                        "만나서 반가워요",
                        "mannaseo bangawoyo",
                        "rất vui được gặp bạn",
                        "안녕하세요, 만나서 반가워요.",
                        "Xin chào, rất vui được gặp bạn.",
                    ),
                zh =
                    ScenarioSampleTerm(
                        "很高兴认识你",
                        "很高兴认识你",
                        "hěn gāoxìng rènshi nǐ",
                        "rất vui được quen biết bạn",
                        "你好，我来自越南，很高兴认识你。",
                        "Chào bạn, tôi đến từ Việt Nam, rất vui được quen bạn.",
                    ),
                fr =
                    ScenarioSampleTerm(
                        "enchanté",
                        "enchanté",
                        "/ɑ̃.ʃɑ̃.te/",
                        "rất hân hạnh được gặp",
                        "Bonjour, je viens du Vietnam. Enchanté !",
                        "Xin chào, tôi đến từ Việt Nam. Rất hân hạnh!",
                    ),
            ),
            scenario(
                code = "paying_bill",
                titleVi = "Thanh toán & kiểm tra hóa đơn",
                objectiveVi = "Xin hóa đơn, thanh toán thẻ hoặc tiền mặt, chia tiền.",
                starterQuestionVi = "Hỏi xem ở đây có thanh toán bằng thẻ được không nói sao?",
                topic = "Shopping",
                en =
                    ScenarioSampleTerm(
                        "pay by card",
                        "pay by card",
                        "/peɪ baɪ kɑːrd/",
                        "thanh toán bằng thẻ",
                        "Can I pay by card here?",
                        "Tôi có thể trả bằng thẻ ở đây không?",
                    ),
                ja =
                    ScenarioSampleTerm(
                        "カードで払う",
                        "カードで払う",
                        "kādo de harau",
                        "trả bằng thẻ",
                        "クレジットカードで払えますか？",
                        "Tôi có thể trả bằng thẻ tín dụng không?",
                    ),
                ko =
                    ScenarioSampleTerm(
                        "카드로 결제하다",
                        "카드로 결제하다",
                        "kadeuro gyeoljehada",
                        "thanh toán bằng thẻ",
                        "카드로 결제할게요.",
                        "Tôi sẽ thanh toán bằng thẻ nhé.",
                    ),
                zh =
                    ScenarioSampleTerm(
                        "刷卡支付",
                        "刷卡支付",
                        "shuākǎ zhīfù",
                        "quẹt thẻ thanh toán",
                        "请问可以刷卡支付吗？",
                        "Xin hỏi có thể quẹt thẻ thanh toán không?",
                    ),
                fr =
                    ScenarioSampleTerm(
                        "payer par carte",
                        "payer par carte",
                        "/pe.je paʁ kaʁt/",
                        "trả bằng thẻ",
                        "Je peux payer par carte bancaire ?",
                        "Tôi có thể thanh toán bằng thẻ ngân hàng không?",
                    ),
            ),
            scenario(
                code = "making_appointment",
                titleVi = "Hẹn lịch & hỏi giờ mở cửa",
                objectiveVi = "Đặt lịch hẹn, xác nhận ngày giờ và đổi giờ khi cần.",
                starterQuestionVi = "Hỏi quán mở cửa đến mấy giờ tối nói thế nào?",
                topic = "Daily",
                en =
                    ScenarioSampleTerm(
                        "opening hours",
                        "opening hours",
                        "/ˈoʊ.pən.ɪŋ ˈaʊ.ərz/",
                        "giờ mở cửa",
                        "What are your opening hours on Sunday?",
                        "Giờ mở cửa vào Chủ nhật của bạn là mấy giờ?",
                    ),
                ja =
                    ScenarioSampleTerm(
                        "営業時間",
                        "営業時間",
                        "eigyō jikan",
                        "giờ mở cửa kinh doanh",
                        "営業時間は何時までですか？",
                        "Giờ mở cửa đến mấy giờ ạ?",
                    ),
                ko =
                    ScenarioSampleTerm(
                        "영업 시간",
                        "영업 시간",
                        "yeongeop sigan",
                        "giờ hoạt động",
                        "영업 시간이 어떻게 되나요?",
                        "Giờ mở cửa như thế nào ạ?",
                    ),
                zh =
                    ScenarioSampleTerm(
                        "营业时间",
                        "营业时间",
                        "yíngyè shíjiān",
                        "giờ mở cửa",
                        "请问你们的营业时间是几点到几点？",
                        "Xin hỏi giờ mở cửa của các bạn là từ mấy giờ đến mấy giờ?",
                    ),
                fr =
                    ScenarioSampleTerm(
                        "horaires d'ouverture",
                        "horaires d'ouverture",
                        "/ɔ.ʁɛʁ du.vɛʁ.tyʁ/",
                        "giờ mở cửa",
                        "Quels sont vos horaires d'ouverture ?",
                        "Giờ mở cửa của các bạn là mấy giờ?",
                    ),
            ),
            scenario(
                code = "travel_help",
                titleVi = "Nhờ trợ giúp khi gặp sự cố",
                objectiveVi = "Báo thất lạc đồ, hỏi đồn cảnh sát hoặc nhờ người bản địa giúp.",
                starterQuestionVi = "Mình bị thất lạc điện thoại và cần nhờ giúp đỡ thì nói sao?",
                topic = "Travel",
                en =
                    ScenarioSampleTerm(
                        "lost and found",
                        "lost and found",
                        "/ˌlɒst ənd ˈfaʊnd/",
                        "quầy đồ thất lạc",
                        "Where is the lost and found office?",
                        "Phòng tìm đồ thất lạc ở đâu vậy?",
                    ),
                ja =
                    ScenarioSampleTerm(
                        "忘れ物センター",
                        "忘れ物センター",
                        "wasuremono sentā",
                        "trung tâm đồ thất lạc",
                        "忘れ物センターはどこですか？",
                        "Quầy đồ thất lạc ở đâu vậy ạ?",
                    ),
                ko =
                    ScenarioSampleTerm(
                        "분실물 센터",
                        "분실물 센터",
                        "bunsilmul senteo",
                        "trung tâm đồ thất lạc",
                        "분실물 센터가 어디에 있나요?",
                        "Trung tâm đồ thất lạc nằm ở đâu ạ?",
                    ),
                zh =
                    ScenarioSampleTerm(
                        "失物招领处",
                        "失物招领处",
                        "shīwù zhāolǐng chù",
                        "quầy nhận đồ thất lạc",
                        "请问失物招领处在哪里？",
                        "Xin hỏi quầy đồ thất lạc ở đâu?",
                    ),
                fr =
                    ScenarioSampleTerm(
                        "objets trouvés",
                        "objets trouvés",
                        "/ɔb.ʒɛ tʁu.ve/",
                        "quầy đồ thất lạc",
                        "Où se trouve le bureau des objets trouvés ?",
                        "Văn phòng đồ thất lạc ở đâu ạ?",
                    ),
            ),
        )

    fun byCode(code: String): CuratedScenario? =
        scenarios.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) }

    fun offlineAsrStrategy(targetLanguage: TargetLanguage): OfflineAsrStrategy =
        when (targetLanguage) {
            TargetLanguageCode.EN -> OfflineAsrStrategy.LITERT_ON_DEVICE
            TargetLanguageCode.JA,
            TargetLanguageCode.KO,
            TargetLanguageCode.ZH,
            TargetLanguageCode.FR,
            -> OfflineAsrStrategy.OS_OFFLINE_OR_KEYBOARD_FALLBACK
        }

    private fun scenario(
        code: String,
        titleVi: String,
        objectiveVi: String,
        starterQuestionVi: String,
        topic: String,
        en: ScenarioSampleTerm,
        ja: ScenarioSampleTerm,
        ko: ScenarioSampleTerm,
        zh: ScenarioSampleTerm,
        fr: ScenarioSampleTerm,
    ): CuratedScenario =
        CuratedScenario(
            code = code,
            titleVi = titleVi,
            objectiveVi = objectiveVi,
            starterQuestionVi = starterQuestionVi,
            topic = topic,
            sampleTerms =
                mapOf(
                    TargetLanguageCode.EN to en,
                    TargetLanguageCode.JA to ja,
                    TargetLanguageCode.KO to ko,
                    TargetLanguageCode.ZH to zh,
                    TargetLanguageCode.FR to fr,
                ),
        )
}
