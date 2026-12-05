import SwiftUI
import WordwayShared

struct WordwayRootView: View {
    @ObservedObject var store: WordwayStore

    var body: some View {
        TabView {
            AskTabView(store: store)
                .tabItem { Label("Hỏi đáp", systemImage: "camera.viewfinder") }

            CollectionTabView(store: store)
                .tabItem { Label("Thẻ", systemImage: "rectangle.stack") }

            ReviewTabView(store: store)
                .tabItem { Label("Ôn tập", systemImage: "brain.head.profile") }

            ProgressPlayTabView(store: store)
                .tabItem { Label("Chơi", systemImage: "chart.bar.xaxis") }

            MomentsTabView(store: store)
                .tabItem { Label("Moments", systemImage: "sparkles.rectangle.stack") }

            PacksSettingsTabView(store: store)
                .tabItem { Label("Cài đặt", systemImage: "slider.horizontal.3") }
        }
    }
}

struct AskTabView: View {
    @ObservedObject var store: WordwayStore
    @State private var questionText: String = "Cái cốc này tiếng Anh gọi là gì?"

    var body: some View {
        NavigationStack {
            List {
                Section("Tình huống Demo ngoại tuyến (F-30)") {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack {
                            ForEach(OfflineDemoBundle.shared.demoPrompts, id: \.id) { fixture in
                                Button(fixture.title) {
                                    store.endScenario()
                                    store.selectedPhotoUri = fixture.photoUri
                                    questionText = fixture.questionText
                                }
                                .buttonStyle(.bordered)
                            }
                        }
                    }
                }

                Section("Hội thoại tình huống (12 kịch bản — F-14)") {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack {
                            ForEach(store.viewModel.curatedScenarios(), id: \.code) { scenario in
                                Button(scenario.titleVi) {
                                    store.startScenario(scenario)
                                    questionText = scenario.starterQuestionVi
                                }
                                .buttonStyle(.bordered)
                            }
                        }
                    }
                    if store.activeScenarioCode != nil {
                        Button("Kết thúc kịch bản hiện tại", role: .destructive) {
                            store.endScenario()
                        }
                    }
                }

                if store.uiState.queuedAskCount > 0 {
                    Section("Hàng đợi Cloud (F-39)") {
                        HStack {
                            Text("\(store.uiState.queuedAskCount) lượt chờ gửi lại")
                            Spacer()
                            Button("Gửi lại") { store.drainQueuedAsks() }
                                .buttonStyle(.bordered)
                        }
                    }
                }

                Section("Câu hỏi (F-04)") {
                    TextField("Nhập câu hỏi...", text: $questionText)
                    Button(store.isStreaming ? "Đang suy luận..." : "Hỏi Wordway") {
                        store.streamAsk(questionText: questionText)
                    }
                    .disabled(store.isStreaming)
                }

                if let notice = store.statusNotice {
                    Section { Text(notice).font(.footnote) }
                }

                if !store.streamedSegments.isEmpty {
                    Section("Phản hồi song ngữ (F-08)") {
                        ForEach(store.streamedSegments, id: \.seq) { seg in
                            Text("[\(seg.lang.isoCode)] \(seg.text)")
                        }
                        if let resp = store.completedResponse {
                            HStack {
                                Button("Nghe lại") { store.tts.speakResponse(resp, slow: false) }
                                Button("Đọc chậm") { store.tts.speakResponse(resp, slow: true) }
                                Button("Dừng") { store.tts.stop() }
                            }
                            .buttonStyle(.bordered)
                        }
                    }
                }

                if !store.candidates.isEmpty {
                    Section("Thẻ ứng viên (F-21)") {
                        ForEach(store.candidates, id: \.canonicalTerm) { candidate in
                            VStack(alignment: .leading, spacing: 6) {
                                Text("\(candidate.term) • \(candidate.difficulty.name)")
                                    .font(.headline)
                                Text(candidate.phonetic).font(.caption)
                                Text("Nghĩa: \(candidate.sense)")
                                Text("VD: \(candidate.example.target)").font(.footnote)
                                Button("Lưu thẻ") { store.saveCandidate(candidate) }
                                    .buttonStyle(.borderedProminent)
                            }
                        }
                    }
                }
            }
            .navigationTitle("Wordway (\(store.uiState.processingMode.name))")
        }
    }
}

struct CollectionTabView: View {
    @ObservedObject var store: WordwayStore
    @State private var manualTerm: String = ""
    @State private var manualSense: String = ""

    var body: some View {
        NavigationStack {
            let cards = store.viewModel.collection(filter: CollectionFilter(tripId: nil, topicId: nil, mastery: nil, completeness: nil))
            List {
                Section("Tạo thẻ tay (ManualCard — F-22)") {
                    TextField("Từ vựng", text: $manualTerm)
                    TextField("Nghĩa tiếng Việt", text: $manualSense)
                    Button("Lưu thẻ tay") {
                        _ = store.viewModel.createManualCard(
                            input: ManualCardInput(
                                term: manualTerm,
                                sense: manualSense,
                                partOfSpeech: PartOfSpeech.noun,
                                phonetic: nil,
                                example: nil,
                                topicName: "General",
                                tripId: nil,
                                difficulty: Difficulty.a2,
                                photoUri: nil
                            ),
                            resolution: DuplicateResolutionPromptOnSenseMismatch.shared
                        )
                        manualTerm = ""
                        manualSense = ""
                    }
                }

                Section("Bộ sưu tập (\(store.uiState.savedCardCount) thẻ)") {
                    ForEach(cards, id: \.id) { card in
                        VStack(alignment: .leading, spacing: 4) {
                            Text("\(card.term) • \(card.mastery.name)").font(.headline)
                            Text(card.sense ?? "").font(.subheadline)
                            Text("Nguồn: \(card.origin.name) • Ảnh: \(card.photos.count)")
                                .font(.caption)
                        }
                    }
                }
            }
            .navigationTitle("Bộ sưu tập")
        }
    }
}

struct ReviewTabView: View {
    @ObservedObject var store: WordwayStore
    @State private var revealed: Bool = false
    @State private var wordCheckInput: String = ""
    @State private var pronunciationMessage: String?

    var body: some View {
        NavigationStack {
            let queue = store.viewModel.reviewQueue(limit: nil)
            let capability = store.viewModel.pronunciationCapability()
            VStack(spacing: 16) {
                Text("Chuỗi ngày học: \(store.uiState.streakCount) ngày • Đến hạn: \(queue.count)")
                    .font(.subheadline)

                if let card = queue.first {
                    VStack(spacing: 10) {
                        Text(card.term).font(.largeTitle.bold())
                        if revealed {
                            if let phonetic = card.phonetic, !phonetic.isEmpty {
                                Text(phonetic).font(.caption)
                            }
                            Text("Nghĩa: \(card.sense ?? "")").font(.title3)

                            if capability == PronunciationCapability.listenAndRepeatOnly {
                                Text("Chấm điểm phát âm v1.0 chỉ bật cho tiếng Anh — nghe mẫu và nhắc lại.")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            } else if capability == PronunciationCapability.wordCheckOnlyOffline {
                                TextField("WordCheck Offline (F-68)...", text: $wordCheckInput)
                                    .textFieldStyle(.roundedBorder)
                                Button("Kiểm tra từ (WordCheck)") {
                                    let wc = store.viewModel.evaluateWordCheck(
                                        cardId: card.id,
                                        spokenTranscript: wordCheckInput
                                    )
                                    if let ok = wc as? CoreResultSuccess<WordCheckOutcome>, let value = ok.value {
                                        pronunciationMessage = value.matched
                                            ? "WordCheck: Khớp từ '\(card.term)'!"
                                            : "WordCheck: Chưa khớp từ '\(card.term)'."
                                    }
                                }
                                .buttonStyle(.bordered)
                            } else {
                                Text("Sẵn sàng chấm phát âm PAM tiếng Anh (F-63 — chỉ hiển thị Mức).")
                                    .font(.caption)
                            }
                            if let msg = pronunciationMessage {
                                Text(msg).font(.footnote)
                            }

                            HStack(spacing: 12) {
                                Button("Quên — Ôn lại") {
                                    _ = store.viewModel.recordRecall(
                                        cardId: card.id,
                                        source: RecallSource.review,
                                        passed: false
                                    )
                                    revealed = false
                                    pronunciationMessage = nil
                                }
                                .buttonStyle(.bordered)

                                Button("Nhớ rồi") {
                                    _ = store.viewModel.recordRecall(
                                        cardId: card.id,
                                        source: RecallSource.review,
                                        passed: true
                                    )
                                    revealed = false
                                    pronunciationMessage = nil
                                }
                                .buttonStyle(.borderedProminent)
                            }
                        } else {
                            Button("Hiện đáp án") { revealed = true }
                                .buttonStyle(.borderedProminent)
                        }
                    }
                    .padding()
                } else {
                    Text("Hiện không có thẻ đến hạn ôn tập.")
                        .foregroundStyle(.secondary)
                }
                Spacer()
            }
            .padding()
            .navigationTitle("Ôn tập FSRS-5")
        }
    }
}

struct ProgressPlayTabView: View {
    @ObservedObject var store: WordwayStore
    @State private var activeRound: MinigameRound?
    @State private var questionIndex: Int = 0
    @State private var roundNotice: String?

    var body: some View {
        NavigationStack {
            let snap = store.viewModel.progressSnapshot()
            let availability = store.viewModel.minigameAvailability(
                osOfflineAsrAvailable: true,
                remainingCloudAsks: nil
            )
            List {
                Section("Tiến độ học (EPIC-04)") {
                    Text("Chuỗi: \(snap.streak.currentCount) ngày • Đã lưu: \(snap.savedCardsTotal) • Thuộc: \(snap.masteredCardsCount)")
                    Text("Ước lượng CEFR (F-50): \(snap.cefrEstimate.rangeLabel)")
                        .font(.subheadline.bold())
                    Text(snap.cefrEstimate.disclaimerVi).font(.caption)
                    if let weak = snap.weakestTopic {
                        Text("Chủ đề cần ôn nhanh: \(weak.topicName) (\(weak.dueCards) thẻ đến hạn)")
                            .font(.footnote)
                    }
                }

                Section("Cột mốc cá nhân (F-47)") {
                    ForEach(snap.milestones, id: \.id) { milestone in
                        Text("\(milestone.unlocked ? "✓" : "○") \(milestone.titleVi) (\(milestone.currentValue)/\(milestone.targetValue))")
                            .font(.footnote)
                    }
                }

                if let round = activeRound {
                    Section("Ván đang chơi: \(round.kind.titleVi)") {
                        if questionIndex < round.questions.count {
                            let q = round.questions[questionIndex]
                            Text(q.promptText).font(.headline)
                            ForEach(q.choices, id: \.cardId) { choice in
                                Button("\(choice.term) — \(choice.sense)") {
                                    let ok = choice.cardId == q.targetCardId
                                    _ = store.viewModel.submitMinigameAnswer(question: q, correct: ok)
                                    roundNotice = ok ? "Đúng rồi!" : "Đáp án đúng: \(q.targetTerm)"
                                    questionIndex += 1
                                }
                            }
                        } else {
                            Text("Hoàn thành ván chơi!")
                            Button("Đóng ván") { activeRound = nil }
                        }
                        if let notice = roundNotice {
                            Text(notice).font(.caption)
                        }
                    }
                }

                Section("Minigames (EPIC-05)") {
                    ForEach(availability, id: \.kind) { entry in
                        VStack(alignment: .leading, spacing: 6) {
                            Text(entry.titleVi).font(.subheadline.bold())
                            if entry.isAvailable {
                                Button("Chơi ngay") {
                                    activeRound = store.viewModel.startMinigameRound(kind: entry.kind, maxQuestions: 5)
                                    questionIndex = 0
                                    roundNotice = nil
                                }
                                .buttonStyle(.borderedProminent)
                            } else {
                                if let reason = entry.lockMessageVi {
                                    Text(reason).font(.caption)
                                }
                                if entry.canTryWithDemoCards {
                                    Button("Chơi thử bằng thẻ Demo (EC-29)") {
                                        activeRound = store.viewModel.startDemoMinigameRound(kind: entry.kind, maxQuestions: 4)
                                        questionIndex = 0
                                        roundNotice = nil
                                    }
                                    .buttonStyle(.bordered)
                                }
                            }
                        }
                    }
                }
            }
            .navigationTitle("Tiến độ & Chơi")
        }
    }
}

struct PacksSettingsTabView: View {
    @ObservedObject var store: WordwayStore
    @State private var showCloudConsentAlert: Bool = false

    var body: some View {
        NavigationStack {
            List {
                Section("Đánh giá thiết bị (F-32/F-33)") {
                    Text("Nhóm: \(store.uiState.deviceTier?.name ?? "Chưa đo") • Đề xuất: \(store.uiState.recommendedProcessingMode.name)")
                    if let assessment = store.uiState.deviceAssessment {
                        Text("RAM: \(assessment.capabilities.totalRamMb) MB • Jetsam: \(assessment.capabilities.availableMemoryMb) MB")
                            .font(.caption)
                    }
                }

                Section("Chế độ xử lý (ProcessingMode)") {
                    Button("Chuyển sang OFFLINE") {
                        store.viewModel.selectProcessingMode(mode: ProcessingMode.offline)
                    }
                    Button("Chuyển sang CLOUD (cần đồng ý F-34)") {
                        if store.uiState.isCloudConsentActive {
                            store.viewModel.selectProcessingMode(mode: ProcessingMode.cloud)
                        } else {
                            showCloudConsentAlert = true
                        }
                    }
                }

                Section("Gói mô hình 3 lớp (F-27)") {
                    ForEach(store.uiState.modelPackCatalog, id: \.descriptor.id) { entry in
                        VStack(alignment: .leading, spacing: 4) {
                            Text(entry.descriptor.displayName).font(.subheadline.bold())
                            Text("\(entry.descriptor.tier.name) • \(entry.status.name)")
                                .font(.caption)
                            HStack {
                                Button("Tải (Wi-Fi)") {
                                    _ = store.viewModel.startModelPackDownload(
                                        packId: entry.descriptor.id,
                                        freeStorageBytes: store.freeStorageBytes(),
                                        networkPolicy: NetworkPolicy(isOnWifi: true, allowCellularDownload: false)
                                    )
                                }
                                Button("Xác nhận cài") {
                                    _ = store.viewModel.completeModelPackDownload(
                                        packId: entry.descriptor.id,
                                        actualChecksumSha256: entry.descriptor.checksumSha256
                                    )
                                }
                            }
                            .buttonStyle(.bordered)
                        }
                    }
                }
            }
            .navigationTitle("Gói & Cài đặt")
            .alert("Đồng ý xử lý Cloud (F-34)", isPresented: $showCloudConsentAlert) {
                Button("Đồng ý & bật Cloud") {
                    store.viewModel.recordConsent(
                        type: ConsentType.cloudProcessing,
                        decision: ConsentDecision.granted,
                        policyVersion: WordwayCore.companion.DEFAULT_CONSENT_POLICY_VERSION
                    )
                    store.viewModel.selectProcessingMode(mode: ProcessingMode.cloud)
                }
                Button("Giữ Offline", role: .cancel) {}
            } message: {
                Text("Ảnh đã nén và âm thanh câu hỏi được gửi tạm tới máy chủ stateless để trả lời và bị xóa ngay sau phản hồi.")
            }
        }
    }
}

struct MomentsTabView: View {
    @ObservedObject var store: WordwayStore
    @State private var provider: MomentAuthProvider = .emailOtp
    @State private var displayName: String = "Minh"
    @State private var providerToken: String = "minh@wordway.app"
    @State private var dateOfBirth: String = "2003-05-15"
    @State private var attested16Plus: Bool = false
    @State private var inviteCodeInput: String = ""
    @State private var selectedCardId: String?
    @State private var selectedFriendId: String?
    @State private var selectedTtl: DirectMomentTtl = .days7
    @State private var applyPrivacyBlur: Bool = true
    @State private var publishToDiscover: Bool = false

    var body: some View {
        NavigationStack {
            let account = store.uiState.momentsAccount
            let eligibleCards = store.viewModel.momentEligibleCards(publicOnly: publishToDiscover)
            List {
                if let notice = store.statusNotice {
                    Section { Text(notice).font(.footnote) }
                }

                if account.ageGateLockedUnder16 {
                    Section("Cổng tuổi 16+ (F-84)") {
                        Text("Wordway Moments chỉ dành cho người học từ 16 tuổi trở lên.")
                            .font(.headline)
                        Text("Toàn bộ Hỏi đáp, Bộ sưu tập, Ôn tập FSRS-5 và Minigames ngoại tuyến vẫn hoạt động đầy đủ không cần tài khoản.")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                } else if !account.isSignedIn {
                    Section("Tạo tài khoản Moments tùy chọn (16+, F-71)") {
                        Picker("Đăng nhập qua", selection: $provider) {
                            Text("Email OTP").tag(MomentAuthProvider.emailOtp)
                            Text("Google").tag(MomentAuthProvider.google)
                            Text("Apple").tag(MomentAuthProvider.apple)
                        }
                        TextField("Tên hiển thị", text: $displayName)
                        TextField("Email OTP / Mã xác thực", text: $providerToken)
                        TextField("Ngày sinh (YYYY-MM-DD)", text: $dateOfBirth)
                        Toggle("Tôi xác nhận mình từ đủ 16 tuổi trở lên", isOn: $attested16Plus)
                        Button("Bật Wordway Moments") {
                            store.createMomentsAccount(
                                provider: provider,
                                providerToken: providerToken,
                                displayName: displayName,
                                dateOfBirth: dateOfBirth,
                                ageAttested16Plus: attested16Plus
                            )
                        }
                        .buttonStyle(.borderedProminent)
                    }
                } else {
                    Section("Nhóm bạn thân đối xứng (Circle \(account.circleCount)/\(account.circleLimit) — F-76)") {
                        HStack {
                            Button("Tạo mã mời") { store.createFriendInvite() }
                            Button("Đồng bộ") { store.refreshMoments() }
                        }
                        .buttonStyle(.bordered)

                        if let code = store.latestInviteCode {
                            Text("Mã mời hiện tại: \(code)").font(.caption)
                        }

                        HStack {
                            TextField("Nhập mã mời bạn...", text: $inviteCodeInput)
                            Button("Kết bạn") {
                                store.acceptFriendInvite(code: inviteCodeInput)
                                inviteCodeInput = ""
                            }
                            .buttonStyle(.bordered)
                        }

                        ForEach(store.uiState.circleFriends, id: \.accountId) { friend in
                            HStack {
                                Text(friend.displayName)
                                Spacer()
                                Button("Hủy bạn", role: .destructive) {
                                    store.removeCircleFriend(accountId: friend.accountId)
                                }
                            }
                        }
                    }

                    if !store.uiState.pendingMomentSends.isEmpty {
                        Section("Hàng đợi gửi ngoại tuyến (EC-36)") {
                            HStack {
                                Text("\(store.uiState.pendingMomentSends.count) Moment chờ gửi lại")
                                Spacer()
                                Button("Thử gửi lại") { store.retryPendingMoments() }
                                    .buttonStyle(.bordered)
                            }
                        }
                    }

                    Section("Gửi Moment (Mặc định: Nhóm bạn thân)") {
                        Toggle("Đăng công khai lên Discover (F-86)", isOn: $publishToDiscover)
                        if publishToDiscover {
                            Text("ManualCard không thể đăng công khai. Bắt buộc làm mờ khuôn mặt/biển số & qua kiểm duyệt tự động (F-91).")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Picker("Chọn thẻ", selection: Binding(
                            get: { selectedCardId ?? eligibleCards.first?.id ?? "" },
                            set: { selectedCardId = $0 }
                        )) {
                            ForEach(eligibleCards.prefix(8), id: \.id) { card in
                                Text(card.term).tag(card.id)
                            }
                        }
                        if !publishToDiscover {
                            Picker("Người nhận (Circle)", selection: Binding(
                                get: { selectedFriendId ?? store.uiState.circleFriends.first?.accountId ?? "" },
                                set: { selectedFriendId = $0 }
                            )) {
                                ForEach(store.uiState.circleFriends, id: \.accountId) { friend in
                                    Text(friend.displayName).tag(friend.accountId)
                                }
                            }
                            Picker("Thời hạn hiển thị (TTL)", selection: $selectedTtl) {
                                Text("24h").tag(DirectMomentTtl.hours24)
                                Text("7 ngày").tag(DirectMomentTtl.days7)
                                Text("30 ngày").tag(DirectMomentTtl.days30)
                            }
                            Toggle("Làm mờ khuôn mặt / biển số (F-81)", isOn: $applyPrivacyBlur)
                        }
                        Button(publishToDiscover ? "Đăng công khai lên Discover" : "Gửi bạn ngay") {
                            if let cId = selectedCardId ?? eligibleCards.first?.id {
                                if publishToDiscover {
                                    store.publishPublicMoment(cardId: cId)
                                } else if let fId = selectedFriendId ?? store.uiState.circleFriends.first?.accountId {
                                    store.sendDirectMoment(
                                        cardId: cId,
                                        recipientIds: [fId],
                                        ttl: selectedTtl,
                                        applyBlur: applyPrivacyBlur
                                    )
                                }
                            }
                        }
                        .disabled(eligibleCards.isEmpty || (!publishToDiscover && store.uiState.circleFriends.isEmpty))
                    }

                    Section("Hộp thư từ bạn thân (\(store.uiState.inboxMoments.count))") {
                        ForEach(store.uiState.inboxMoments, id: \.momentId) { moment in
                            VStack(alignment: .leading, spacing: 6) {
                                Text("\(moment.term) • \(moment.targetLanguage.isoCode.uppercased())")
                                    .font(.headline)
                                Text("Nghĩa: \(moment.sense) • \(moment.phonetic)")
                                Text("Từ: \(moment.senderDisplayName)").font(.caption)
                                HStack {
                                    Button("Nghe TTS") {
                                        let lang = LanguageCode.companion.fromIsoCode(isoCode: moment.targetLanguage.isoCode)
                                        store.tts.speak(text: moment.term, language: lang)
                                    }
                                    Button(moment.savedLocally ? "Đã lưu" : "Lưu thẻ") {
                                        store.saveReceivedMoment(momentId: moment.momentId)
                                    }
                                    .disabled(moment.savedLocally)
                                    Button("Báo cáo") { store.reportMoment(momentId: moment.momentId) }
                                    if let senderId = moment.senderAccountId {
                                        Button("Chặn", role: .destructive) {
                                            store.blockSender(accountId: senderId, displayName: moment.senderDisplayName)
                                        }
                                    }
                                }
                                .buttonStyle(.bordered)
                            }
                        }
                    }

                    if !store.sentMoments.isEmpty {
                        Section("Đã gửi (\(store.sentMoments.count))") {
                            ForEach(store.sentMoments, id: \.moment.momentId) { sent in
                                VStack(alignment: .leading, spacing: 4) {
                                    Text("\(sent.moment.term) • Lưu: \(sent.saveCount) • \(sent.moment.moderationStatus.name)")
                                    Button("Thu hồi Moment", role: .destructive) {
                                        store.withdrawMoment(momentId: sent.moment.momentId)
                                    }
                                    .font(.caption)
                                }
                            }
                        }
                    }

                    Section("Discover Cộng đồng (EPIC-08 — F-87..F-90)") {
                        Toggle(
                            "Bật Discover (tắt mặc định)",
                            isOn: Binding(
                                get: { account.discoverEnabled },
                                set: { store.setDiscoverEnabled($0) }
                            )
                        )
                        Text("Xếp hạng hoàn toàn trên thiết bị — Bộ sưu tập và Trình độ không rời máy (F-89). Chỉ có Lưu & Báo cáo.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        if account.discoverEnabled {
                            Button("Tải & xếp hạng Discover") { store.refreshDiscoverFeed() }
                                .buttonStyle(.bordered)
                            if store.uiState.discoverFeed.isEmpty, let emptyNotice = store.uiState.discoverExhaustedNoticeVi {
                                Text(emptyNotice)
                                    .font(.footnote)
                                    .foregroundStyle(.secondary)
                            } else {
                                ForEach(store.uiState.discoverFeed, id: \.momentId) { item in
                                    VStack(alignment: .leading, spacing: 6) {
                                        let badge = item.isOfficialSeed ? "Từ Wordway" : item.senderDisplayName
                                        Text("\(item.term) • \(item.difficulty.name) • \(badge)")
                                            .font(.headline)
                                        Text("Nghĩa: \(item.sense) • \(item.phonetic)")
                                        Text("Chủ đề: \(item.topic) • Lượt lưu: \(item.saveCount)")
                                            .font(.caption)
                                        HStack {
                                            Button("Nghe TTS") {
                                                let lang = LanguageCode.companion.fromIsoCode(isoCode: item.targetLanguage.isoCode)
                                                store.tts.speak(text: item.term, language: lang)
                                            }
                                            Button("Lưu thẻ") { store.saveDiscoverMoment(momentId: item.momentId) }
                                            Button("Bỏ qua") { store.markDiscoverSeen(momentId: item.momentId) }
                                            Button("Báo cáo", role: .destructive) {
                                                store.reportDiscoverMoment(momentId: item.momentId)
                                            }
                                        }
                                        .buttonStyle(.bordered)
                                    }
                                }
                            }
                        }
                    }

                    Section("Quản lý tài khoản (F-85)") {
                        Button("Xóa tài khoản Moments (xóa ảnh trong 24h)", role: .destructive) {
                            store.deleteMomentsAccount()
                        }
                    }
                }
            }
            .navigationTitle("Moments")
            .alert(
                "Tạo Lộ trình mới? (AC-07.3)",
                isPresented: Binding(
                    get: { store.missingTrackMomentId != nil },
                    set: { if !$0 { store.missingTrackMomentId = nil } }
                )
            ) {
                Button("Tạo & Lưu") {
                    if let mId = store.missingTrackMomentId {
                        store.saveReceivedMoment(momentId: mId, createMissingTrack: true)
                    }
                }
                Button("Để sau", role: .cancel) {
                    store.missingTrackMomentId = nil
                }
            } message: {
                Text("Thẻ từ Moment này thuộc ngôn ngữ \(store.missingTrackLanguage?.isoCode.uppercased() ?? "") mà bạn chưa tạo Lộ trình.")
            }
        }
    }
}
