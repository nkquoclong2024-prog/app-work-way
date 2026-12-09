# Wordway

Contextual mobile language-learning product where learners photograph real-world objects or text, ask questions by voice, build photo-anchored vocabulary cards, review through unified spaced repetition and minigames, practice pronunciation, and optionally share cards via Moments.

## Language

### Core Learning

**Learner (Người học)**:
A person using Wordway on their device. Has one native language (locked to Vietnamese in v1.0) and one or more Tracks.
_Avoid_: User (when referring to the learning domain), Student

**Track**:
A pair of one native language and one target language belonging to a Learner, owning its own Level, Collection, review schedule, and progress. Only one Track is active at a time.
_Avoid_: Course, LanguagePair, Profile

**Level (Trình độ)**:
The Learner's self-selected proficiency tier within a Track (stored canonically as 5 normalized tiers `A1`–`C1` and projected onto each target language's native proficiency scale: CEFR `A1`–`C1` for English/French, JLPT `N5`–`N1` for Japanese, TOPIK `1`–`5–6` for Korean), used to tailor explanation difficulty, milestones, and Discover ranking.
_Avoid_: Grade, Rank

**Persona (Phong cách gia sư)**:
The Learner-scoped conversational personality for the AI tutor (Buddy, Coach, or Traveler) that shapes the tone of every Response across all Tracks without changing Track Level.
_Avoid_: TutorMode, Character, VoiceStyle

**Ask (Lượt hỏi)**:
A single spoken or typed question submitted by a Learner—typically accompanied by a photo—to receive a bilingual Response.
_Avoid_: Query, Prompt, Request

**AskSession (Phiên hỏi)**:
A live interactive session anchoring a Learner's captured Photo, optional ObjectSticker, follow-up Ask turns, streaming Response playback, and pending CardCandidate or duplicate confirmation until the Learner starts a new capture or switches Track.
_Avoid_: ChatThread, AskState, CaptureFlow

**AskInputStyle (Kiểu hỏi)**:
The Learner's chosen interaction style for composing an Ask on the camera stage: `PHOTO` (Chụp — capture or pick a Photo for direct visual inference), `VOICE` (Nói — anchor a Photo and transcribe spoken Vietnamese into the question input), or `TEXT` (Nhập — attach a Photo thumbnail with typed question text). Never called a "mode" or "chế độ".
_Avoid_: CameraMode, CaptureMode, InputMode

**QueuedAsk (Lượt hỏi chờ xử lý)**:
An Ask captured while offline in Cloud Mode that waits in a bounded local queue with an expiration window until connectivity returns.
_Avoid_: PendingJob, DraftAsk

**Response (Phản hồi)**:
A bilingual answer to an Ask segmented by language so voice playback switches languages smoothly within a single utterance.
_Avoid_: Reply, Completion, Output

**CardCandidate (Thẻ ứng viên)**:
A provisional vocabulary entry extracted from a Response; an Ask may produce zero, one, or many CardCandidates, which become Cards only when saved.
_Avoid_: SuggestedCard, DraftCard

**Card (Thẻ)**:
A saved vocabulary unit pairing one normalized Term with one specific Sense within a Track, owning its own Photos, review schedule, and Mastery. Duplicate Terms with the same Sense merge into one Card with learner confirmation; distinct Senses remain separate Cards.
_Avoid_: Flashcard, VocabularyItem, Word

**Term (Từ)**:
The target-language word or phrase taught by a Card.
_Avoid_: Keyword, Expression

**Sense (Nghĩa)**:
One specific meaning of a Term in context; the same Term with two different Senses produces two distinct Cards.
_Avoid_: Translation, Definition

**Photo (Ảnh)**:
A real-world photograph captured by the Learner and attached to a Card; a Card may accumulate multiple Photos across captures, rotating them during reviews and minigames while keeping one cover Photo in the Collection.
_Avoid_: Image, Snapshot, Picture

**ObjectSticker (Nhãn dán vật thể)**:
A background-removed cutout of the main subject isolated from a captured Photo, used as the default cover Photo of a newly saved Card when available.
_Avoid_: Cutout, StickerAsset, MaskImage

**Difficulty (Độ khó)**:
The estimated complexity tier of a Card's Term (stored canonically as 6 normalized tiers `A1`–`C2` and displayed on the Track's native proficiency scale: CEFR `A1`–`C2`, JLPT `N5`–`N1+`, TOPIK `1`–`6`), editable by the Learner and compared against the Track's Level.
_Avoid_: CardLevel

**IncompleteCard (Thẻ chưa đầy đủ)**:
A saved Card whose background metadata extraction has not finished or succeeded; counted in saved cards but excluded from reviews, minigames, and Moments until complete.
_Avoid_: BrokenCard, PendingCard

**ManualCard (Thẻ tạo tay)**:
A Card created directly by the Learner without an AI Response; behaves like any Card for learning and Direct Moments, but cannot be published as a Public Moment on Discover.
_Avoid_: CustomCard, UserCard

**Collection (Bộ sưu tập)**:
All saved Cards belonging to a single Track.
_Avoid_: Deck, Library, Wordlist

**Trip (Chuyến đi)**:
A Learner-created grouping of Cards with a name and date range; when active, newly saved Cards automatically attach to it.
_Avoid_: Folder, Album, LocationGroup

**Topic (Chủ đề)**:
A semantic category assigned to a Card (editable by the Learner), used for filtering, weak-area review suggestions, and on-device Discover ranking.
_Avoid_: Tag, Category

**Recall (Lượt nhớ)**:
A single graded right/wrong memory event on a Card tagged with its source (`REVIEW`, `MINIGAME`, or `PRONUNCIATION`). All Recalls feed one unified review schedule with source-specific weights, advancing intervals only when the Card is due.
_Avoid_: Attempt, ReviewLog, ScoreEvent

**Mastery (Mức thuộc)**:
The Learner's retention state for a Card (`NEW`, `LEARNING`, or `MASTERED`). Reaching `MASTERED` requires an interval of at least 21 days and at least one passing Recall outside `PRONUNCIATION`.
_Avoid_: Proficiency, Familiarity, ProgressState

**LearningDay (Ngày học)**:
A local calendar day on which the Learner records at least one Recall or saves at least one Card; asking without saving does not count.
_Avoid_: ActiveDay, SessionDay

**Streak (Chuỗi ngày học)**:
The count of consecutive LearningDays for a Learner across all Tracks combined.
_Avoid_: Combo, Chain

**XpProgress (Tiến trình XP)**:
A Learner's persisted cumulative experience points across saved Cards, passing Recalls, and Minigames, mapped to progressive integer levels (`Cấp 1, 2, 3...`) independently from a Track's self-selected CEFR `Level` (`A1`–`C1`).
_Avoid_: Rank, Grade, ScoreLevel

### Processing, Pronunciation & Devices

**ProcessingMode (Chế độ xử lý)**:
Where an Ask is processed: `OFFLINE` (on-device by default) or `CLOUD` (on Wordway servers, opt-in only). This is the only concept in Wordway called a "chế độ" ("mode").
_Avoid_: Mode (for any other setting such as BatterySaver or HandsFree)

**DeviceTier (Nhóm thiết bị)**:
Hardware capability classification (`A`, `B`, or `C`) used solely to recommend a ProcessingMode, never to override the Learner's choice.
_Avoid_: DeviceClass, PerformanceProfile

**ModelPack (Gói mô hình)**:
An installable bundle of on-device AI weights (core offline language-vision model, per-language speech pack, or optional pronunciation model) downloaded, checksum-verified, and activated on the Learner's device.
_Avoid_: ModelBundle, AssetPack, WeightsFile

**PronunciationAttempt (Đọc thử)**:
A single recording of the Learner speaking a Card's Term for evaluation.
_Avoid_: VoiceTest, SpeakingQuiz

**PronunciationAssessment (Chấm phát âm)**:
Phoneme-level evaluation of a PronunciationAttempt against the expected Term, strictly decoupled from ASR transcription confidence.
_Avoid_: SpeechScore, AccentTest

**Band (Mức phát âm)**:
The learner-facing qualitative outcome of a PronunciationAssessment: `GOOD` (Tốt), `CLOSE` (Gần đúng), or `NEEDS_PRACTICE` (Cần luyện).
_Avoid_: Grade, Rating, RawScore

**WordCheck (Kiểm tra nhận từ)**:
A fallback check that only verifies whether the spoken word matches the expected Term; never produces a Band or phoneme feedback.
_Avoid_: LitePronunciation, BasicScoring

**BatterySaver (Tiết kiệm pin)**:
A setting that lowers capture resolution and selects lighter inference options to reduce power and heat.
_Avoid_: EcoMode, PowerMode

**HandsFree (Rảnh tay)**:
A voice-only interaction setting (with optional wake word) for learners who cannot touch the screen.
_Avoid_: VoiceMode, AudioMode

### Moments & Social

**Account (Tài khoản)**:
A server-side identity required solely to enable Moments; never required for core learning or Cloud Mode.
_Avoid_: UserProfile, Login

**Moments**:
The optional social layer for sending and receiving vocabulary Cards; always carries learning content and stays strictly separate from offline core learning.
_Avoid_: SocialFeed, Community

**Moment**:
An immutable snapshot of one Card (Term, Sense, and one chosen Photo, without Mastery or sender voice recordings; pronunciation is rendered via TTS on the recipient's device) sent through Moments. Saving a Moment creates an independent Card for the recipient.
_Avoid_: Post, Share, CardShare

**DirectMoment (Moment trực tiếp)**:
A Moment sent to selected friends inside the sender's Circle with a finite display lifetime that surfaces on their home-screen widget.
_Avoid_: PrivatePost, DM, FriendPost

**PublicMoment (Moment công khai)**:
A Moment explicitly marked public by the sender from a non-manual Card, eligible to appear in Discover after automated moderation and mandatory face/plate blurring until retired by inactivity or withdrawn.
_Avoid_: GlobalPost, CommunityCard

**Circle (Vòng bạn bè)**:
The symmetric, mutual two-way friendship set of an Account (invite-only, capped around 20 friends); adding or removing a friend applies equally to both sides.
_Avoid_: Group, FollowerList, ContactList

**Discover**:
An opt-in tab inside Moments showing moderated PublicMoments from non-friends (plus clearly badged official seed moments during cold start), ranked strictly on-device by Topic overlap and Level proximity without sending the Learner's Collection to the server.
_Avoid_: ExploreFeed, PublicFeed, Marketplace
