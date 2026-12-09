package com.wordway.shared.core.demo

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.LanguageCode
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.TargetLanguage

/**
 * Curated starter vocabulary cards seeded once onto an empty [com.wordway.shared.core.Track]
 * upon completing first-run onboarding (Spec A US-3) so learners can explore Collection,
 * Review, and Minigames immediately while any offline ModelPack downloads in the background.
 */
object StarterCardCatalog {
    fun cardsFor(targetLanguage: TargetLanguage): List<CardCandidate> =
        when (targetLanguage) {
            TargetLanguage.EN -> englishStarterCards
            TargetLanguage.JA -> japaneseStarterCards
            TargetLanguage.KO -> koreanStarterCards
            TargetLanguage.ZH -> chineseStarterCards
            TargetLanguage.FR -> frenchStarterCards
        }

    private val englishStarterCards: List<CardCandidate> =
        listOf(
            CardCandidate(
                term = "coffee cup",
                canonicalTerm = "coffee cup",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "cốc cà phê",
                phonetic = "/ˈkɒf.i kʌp/",
                example =
                    CardExample(
                        target = "Could I have a warm coffee cup, please?",
                        native = "Cho mình xin một chiếc cốc cà phê ấm nhé?",
                    ),
                topic = "Đời sống",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.EN,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "notebook",
                canonicalTerm = "notebook",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "quyển sổ tay",
                phonetic = "/ˈnəʊt.bʊk/",
                example =
                    CardExample(
                        target = "I write new words in my notebook every day.",
                        native = "Mình ghi từ mới vào quyển sổ tay mỗi ngày.",
                    ),
                topic = "Học tập",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.EN,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "boarding pass",
                canonicalTerm = "boarding pass",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "thẻ lên máy bay",
                phonetic = "/ˈbɔː.dɪŋ pɑːs/",
                example =
                    CardExample(
                        target = "Please keep your boarding pass ready at the gate.",
                        native = "Vui lòng chuẩn bị sẵn thẻ lên máy bay tại cửa ra máy bay.",
                    ),
                topic = "Du lịch",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.EN,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "backpack",
                canonicalTerm = "backpack",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "ba lô",
                phonetic = "/ˈbæk.pæk/",
                example =
                    CardExample(
                        target = "Put your water bottle inside the backpack.",
                        native = "Hãy cất chai nước vào trong ba lô nhé.",
                    ),
                topic = "Đời sống",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.EN,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
        )

    private val japaneseStarterCards: List<CardCandidate> =
        listOf(
            CardCandidate(
                term = "コーヒー",
                canonicalTerm = "コーヒー",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "cà phê",
                phonetic = "kōhī",
                example =
                    CardExample(
                        target = "温かいコーヒーをください。",
                        native = "Cho tôi một ly cà phê nóng nhé.",
                    ),
                topic = "Ẩm thực",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.JA,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "ノート",
                canonicalTerm = "ノート",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "quyển sổ tay",
                phonetic = "nōto",
                example =
                    CardExample(
                        target = "毎日ノートに新しい言葉をメモします。",
                        native = "Mỗi ngày tôi đều ghi từ mới vào sổ tay.",
                    ),
                topic = "Học tập",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.JA,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "駅",
                canonicalTerm = "駅",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "nhà ga",
                phonetic = "えき / eki",
                example =
                    CardExample(
                        target = "一番近い駅はどこですか？",
                        native = "Nhà ga gần nhất ở đâu vậy?",
                    ),
                topic = "Du lịch",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.JA,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "傘",
                canonicalTerm = "傘",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "cái ô, cây dù",
                phonetic = "かさ / kasa",
                example =
                    CardExample(
                        target = "雨が降りそうなので、傘を持って行きます。",
                        native = "Trời sắp mưa nên tôi mang theo ô.",
                    ),
                topic = "Đời sống",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.JA,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
        )

    private val koreanStarterCards: List<CardCandidate> =
        listOf(
            CardCandidate(
                term = "커피",
                canonicalTerm = "커피",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "cà phê",
                phonetic = "keopi",
                example =
                    CardExample(
                        target = "아이스 커피 한 잔 주세요.",
                        native = "Cho tôi một ly cà phê đá nhé.",
                    ),
                topic = "Ẩm thực",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.KO,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "공책",
                canonicalTerm = "공책",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "quyển vở, sổ tay",
                phonetic = "gongchaek",
                example =
                    CardExample(
                        target = "공책에 새 단어를 적어요.",
                        native = "Mình viết từ mới vào quyển vở.",
                    ),
                topic = "Học tập",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.KO,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "지하철",
                canonicalTerm = "지하철",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "tàu điện ngầm",
                phonetic = "jihacheol",
                example =
                    CardExample(
                        target = "지하철역이 여기에서 가까워요.",
                        native = "Ga tàu điện ngầm ở gần đây.",
                    ),
                topic = "Du lịch",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.KO,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "우산",
                canonicalTerm = "우산",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "cái ô, cây dù",
                phonetic = "usan",
                example =
                    CardExample(
                        target = "비가 오니까 우산을 챙기세요.",
                        native = "Trời đang mưa nên nhớ mang theo ô nhé.",
                    ),
                topic = "Đời sống",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.KO,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
        )

    private val chineseStarterCards: List<CardCandidate> =
        listOf(
            CardCandidate(
                term = "咖啡",
                canonicalTerm = "咖啡",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "cà phê",
                phonetic = "kāfēi",
                example =
                    CardExample(
                        target = "请给我一杯冰咖啡。",
                        native = "Làm ơn cho tôi một ly cà phê đá.",
                    ),
                topic = "Ẩm thực",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.ZH,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "笔记本",
                canonicalTerm = "笔记本",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "quyển sổ tay",
                phonetic = "bǐjìběn",
                example =
                    CardExample(
                        target = "我把生词写在笔记本里。",
                        native = "Mình ghi từ mới vào quyển sổ tay.",
                    ),
                topic = "Học tập",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.ZH,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "地铁",
                canonicalTerm = "地铁",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "tàu điện ngầm",
                phonetic = "dìtiě",
                example =
                    CardExample(
                        target = "请问最近的地铁站在哪儿？",
                        native = "Xin hỏi ga tàu điện ngầm gần nhất ở đâu?",
                    ),
                topic = "Du lịch",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.ZH,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "雨伞",
                canonicalTerm = "雨伞",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "cái ô, cây dù",
                phonetic = "yǔsǎn",
                example =
                    CardExample(
                        target = "外面下雨了，记得带雨伞。",
                        native = "Ngoài trời đang mưa rồi, nhớ mang theo ô nhé.",
                    ),
                topic = "Đời sống",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.ZH,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
        )

    private val frenchStarterCards: List<CardCandidate> =
        listOf(
            CardCandidate(
                term = "tasse de café",
                canonicalTerm = "tasse de café",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "tách cà phê",
                phonetic = "/tas də ka.fe/",
                example =
                    CardExample(
                        target = "Je voudrais une tasse de café, s'il vous plaît.",
                        native = "Tôi muốn một tách cà phê, làm ơn.",
                    ),
                topic = "Ẩm thực",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.FR,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "carnet",
                canonicalTerm = "carnet",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "quyển sổ tay",
                phonetic = "/kaʁ.nɛ/",
                example =
                    CardExample(
                        target = "Je note les nouveaux mots dans mon carnet.",
                        native = "Tôi ghi lại các từ mới vào quyển sổ tay.",
                    ),
                topic = "Học tập",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.FR,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "billet",
                canonicalTerm = "billet",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "vé tàu, vé máy bay",
                phonetic = "/bi.jɛ/",
                example =
                    CardExample(
                        target = "Voici mon billet et mon passeport.",
                        native = "Đây là vé và hộ chiếu của tôi.",
                    ),
                topic = "Du lịch",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.FR,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
            CardCandidate(
                term = "parapluie",
                canonicalTerm = "parapluie",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "cái ô, cây dù",
                phonetic = "/pa.ʁa.plɥi/",
                example =
                    CardExample(
                        target = "N'oubliez pas votre parapluie, il va pleuvoir.",
                        native = "Đừng quên mang theo ô nhé, trời sắp mưa rồi.",
                    ),
                topic = "Đời sống",
                difficulty = Difficulty.A1,
                targetLanguage = TargetLanguage.FR,
                nativeLanguage = LanguageCode.VI,
                confidence = 1.0,
            ),
        )
}
