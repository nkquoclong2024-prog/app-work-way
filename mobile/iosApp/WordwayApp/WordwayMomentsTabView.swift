import SwiftUI
import WordwayShared

private enum MomentsFeedSection: String, CaseIterable, Identifiable {
    case circle = "Bạn bè"
    case discover = "Khám phá"

    var id: String { rawValue }
}

private func senseAndPhoneticLine(sense: String, phonetic: String) -> String {
    let cleanSense = sense.trimmingCharacters(in: .whitespacesAndNewlines)
    let cleanPhonetic = phonetic.trimmingCharacters(in: .whitespacesAndNewlines)
    if cleanPhonetic.isEmpty {
        return cleanSense
    }
    if cleanSense.isEmpty {
        return cleanPhonetic
    }
    return "\(cleanSense) · \(cleanPhonetic)"
}

private enum MomentsActiveSheet {
    case none
    case send
    case friends
    case settings
}

private enum MomentsAuthTab: Int, CaseIterable {
    case signUp = 0
    case signIn = 1

    var titleVi: String {
        switch self {
        case .signUp: return "Đăng ký (16+)"
        case .signIn: return "Đăng nhập"
        }
    }
}

private enum MomentsAuthProviderBadgeKind {
    case apple
    case google
}

/// Photo-first, minimal-chrome Moments experience mirroring Android `MomentsScreen.kt`:
/// - Main screen focuses purely on visual vocabulary Moments & Discover card stack.
/// - Clean canvas-first auth screen with always-visible Email OTP + `Ngày / Tháng / Năm` input
///   and equal-prominence white Google (4-color "G") + dark Apple buttons (Apple Guideline 4.8).
/// - All composer, friend-invite, sent-history, Discover-toggle, and delete-account controls
///   live inside 3 clean on-demand bottom sheets (`Gửi thẻ`, `Vòng bạn bè`, `Cài đặt Moments`).
struct MomentsTabView: View {
    var store: WordwayStore
    var initialOpenSignIn: Bool = false
    var onConsumedInitialAuthTab: () -> Void = {}
    var onOpenCamera: () -> Void = {}
    var onOpenPlay: () -> Void = {}
    var onSheetPresentedChanged: (Bool) -> Void = { _ in }

    @State private var section: MomentsFeedSection = .circle
    @State private var activeSheet: MomentsActiveSheet = .none

    // Native OAuth & Email OTP Onboarding
    @State private var authTab: MomentsAuthTab = .signUp
    @State private var displayName: String = ""
    @State private var dobDay: String = ""
    @State private var dobMonth: String = ""
    @State private var dobYear: String = ""
    @State private var attested16Plus: Bool = false
    @State private var emailInput: String = ""
    @State private var otpCodeInput: String = ""
    @State private var activeOtpChallengeId: String? = nil
    @State private var otpEmailSentTo: String? = nil
    @State private var otpCooldownSeconds: Int = 0
    @State private var otpCooldownTask: Task<Void, Never>? = nil
    @State private var otpStatusNotice: String? = nil
    @State private var isAuthBusy: Bool = false
    @State private var authErrorMessage: String? = nil
    @State private var suggestedSwitchTab: MomentsAuthTab? = nil

    private var formattedDateOfBirthIso: String {
        IosMomentsDateOfBirthFormatter.formatIso(
            day: dobDay,
            month: dobMonth,
            year: dobYear
        ) ?? ""
    }

    // Filter + Composer + Safety
    @State private var filterFriendId: String? = nil
    @State private var inviteCodeInput: String = ""
    @State private var publishToDiscover: Bool = false
    @State private var selectedCardId: String? = nil
    @State private var selectedFriendIds: Set<String> = []
    @State private var selectedTtl: DirectMomentTtl = .days7
    @State private var applyPrivacyBlur: Bool = true
    @State private var showAdvancedSendOptions: Bool = false
    @State private var safetyActionMoment: CachedMoment? = nil
    @State private var showDeleteAccountConfirm: Bool = false

    private var anySheetOpen: Bool {
        activeSheet != .none || safetyActionMoment != nil || showDeleteAccountConfirm || store.momentsState.missingTrackRequirement != nil
    }

    var body: some View {
        let _ = store.cardsState.revision
        let account = store.momentsState.account
        let eligibleCards = store.core.cards.momentEligibleCards(publicOnly: publishToDiscover)
        let visibleInbox: [CachedMoment] = {
            guard let fid = filterFriendId else { return store.momentsState.inboxMoments }
            return store.momentsState.inboxMoments.filter { $0.senderAccountId == fid }
        }()

        ZStack {
            (account.isSignedIn ? WordwayColors.sunlitCream : WordwayColors.canvasCream).ignoresSafeArea()

            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    // 1. Compact Header (signed-in or under-16; auth canvas brings its own hero header)
                    if account.isSignedIn || account.ageGateLockedUnder16 {
                        HStack {
                            Text("Moments")
                                .font(WordwayFonts.headlineLarge)
                                .foregroundColor(WordwayColors.inkPrimary)
                            Spacer()
                            if account.isSignedIn {
                                HStack(spacing: 8) {
                                    Button {
                                        WordwayHaptics.selection()
                                        activeSheet = .friends
                                    } label: {
                                        HStack(spacing: 5) {
                                            WordwayIcon(glyph: .plus, tint: WordwayColors.actionOrangePrimary, size: 14)
                                            Text("\(account.circleCount)/\(account.circleLimit) bạn")
                                                .font(WordwayFonts.labelChip)
                                                .monospacedDigit()
                                                .foregroundColor(WordwayColors.inkPrimary)
                                        }
                                        .padding(.horizontal, 12)
                                        .padding(.vertical, 8)
                                        .frame(minHeight: 44)
                                        .background(WordwayColors.surfaceElevated)
                                        .clipShape(Capsule())
                                        .overlay(Capsule().stroke(WordwayColors.borderCrisp, lineWidth: 1.5))
                                    }
                                    .buttonStyle(.plain)
                                    .accessibilityLabel("Quản lý vòng bạn bè, \(account.circleCount) trên \(account.circleLimit) bạn")

                                    WordwayIconButton(
                                        glyph: .settings,
                                        size: 44,
                                        cornerRadius: 14,
                                        accessibilityLabelText: "Cài đặt Moments"
                                    ) {
                                        activeSheet = .settings
                                    }
                                }
                            }
                        }
                    }

                    if let notice = store.statusNotice {
                        WordwayNoticeBanner(text: notice, actionLabel: "Đóng") {
                            store.statusNotice = nil
                        }
                    }

                    if account.ageGateLockedUnder16 {
                        under16Card()
                    } else if !account.isSignedIn {
                        onboardingCard()
                    } else {
                        WordwaySegmentedBar(
                            options: MomentsFeedSection.allCases.map(\.rawValue),
                            selectedIndex: section == .circle ? 0 : 1,
                            onSelectIndex: { idx in
                                section = idx == 0 ? .circle : .discover
                            }
                        )

                        if !store.momentsState.pendingSends.isEmpty {
                            WordwayNoticeBanner(
                                text: "\(store.momentsState.pendingSends.count) thẻ đang chờ gửi khi có mạng",
                                actionLabel: "Thử lại"
                            ) {
                                store.retryPendingMoments()
                            }
                        }

                        if section == .circle {
                            // Compact friend filter strip
                            HStack(spacing: 8) {
                                ScrollView(.horizontal, showsIndicators: false) {
                                    HStack(spacing: 8) {
                                        WordwayTonalChip(text: "Tất cả", selected: filterFriendId == nil) {
                                            filterFriendId = nil
                                        }
                                        ForEach(store.momentsState.circleFriends, id: \.accountId) { friend in
                                            WordwayTonalChip(
                                                text: friend.displayName,
                                                selected: filterFriendId == friend.accountId
                                            ) {
                                                filterFriendId = friend.accountId
                                            }
                                        }
                                        WordwayTonalChip(text: "Mời bạn", icon: .plus, selected: false) {
                                            activeSheet = .friends
                                        }
                                    }
                                }
                                WordwayIconButton(
                                    glyph: .refresh,
                                    size: 44,
                                    cornerRadius: 12,
                                    accessibilityLabelText: "Làm mới"
                                ) {
                                    store.refreshMoments()
                                }
                            }

                            if visibleInbox.isEmpty {
                                emptyFeedCard(hasEligibleCards: !eligibleCards.isEmpty)
                            } else {
                                ForEach(visibleInbox, id: \.momentId) { moment in
                                    photoMomentCard(moment)
                                }
                            }
                        } else {
                            // Discover tab — pure card stack
                            if !account.discoverEnabled {
                                discoverOptInCard()
                            } else if let topItem = store.momentsState.discoverFeed.first {
                                DiscoverCardStackView(
                                    item: topItem,
                                    remainingCount: store.momentsState.discoverFeed.count,
                                    onSpeak: {
                                        let lang = LanguageCode.companion.fromIsoCode(isoCode: topItem.targetLanguage.isoCode)
                                        store.tts.speak(text: topItem.term, language: lang)
                                    },
                                    onSave: { store.saveDiscoverMoment(momentId: topItem.momentId) },
                                    onNext: { store.markDiscoverSeen(momentId: topItem.momentId) },
                                    onRefresh: { store.refreshDiscoverFeed() },
                                    onReport: { store.reportDiscoverMoment(momentId: topItem.momentId) }
                                )
                            } else {
                                WordwayCard(cornerRadius: 24, padding: 20, showBottomLip: true) {
                                    VStack(spacing: 10) {
                                        WordwayMascotView(pose: .explore, height: 104, animated: false, showShadow: false)
                                        Text(store.momentsState.discoverExhaustedNoticeVi ?? "Bạn đã xem hết thẻ mới hôm nay")
                                            .font(WordwayFonts.titleMedium)
                                            .multilineTextAlignment(.center)
                                        WordwayPrimaryButton(text: "Tải thêm thẻ mới", icon: .refresh, tone: .tangerine, compact: true) {
                                            store.refreshDiscoverFeed()
                                        }
                                    }
                                    .frame(maxWidth: .infinity)
                                }
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 14)
                .padding(.bottom, account.isSignedIn && section == .circle ? 154 : 92)
            }

            // Floating compact "+ Gửi thẻ" CTA shown when browsing received moments
            if account.isSignedIn && !account.ageGateLockedUnder16 && section == .circle && !visibleInbox.isEmpty {
                VStack {
                    Spacer()
                    HStack {
                        Spacer()
                        WordwayPrimaryButton(text: "Gửi thẻ", icon: .share, tone: .burntOrange, compact: true) {
                            publishToDiscover = false
                            showAdvancedSendOptions = false
                            if selectedFriendIds.isEmpty, store.momentsState.circleFriends.count == 1,
                               let only = store.momentsState.circleFriends.first {
                                selectedFriendIds = [only.accountId]
                            }
                            activeSheet = .send
                        }
                        .frame(width: 152)
                        .padding(.trailing, 18)
                        .padding(.bottom, 82)
                    }
                }
            }

            // Sheets
            if activeSheet == .send {
                sendMomentSheet(eligibleCards: eligibleCards)
            }
            if activeSheet == .friends {
                circleFriendsSheet(account: account)
            }
            if activeSheet == .settings {
                momentsSettingsSheet(account: account)
            }
            if let safetyMoment = safetyActionMoment {
                safetySheet(for: safetyMoment)
            }
            if showDeleteAccountConfirm {
                WordwayDialogOverlay(
                    title: "Xóa tài khoản Moments?",
                    message: "Tài khoản, vòng bạn bè và các thẻ đã gửi qua Moments sẽ bị xóa. Bộ thẻ học ngoại tuyến của bạn vẫn giữ nguyên.",
                    confirmText: "Xóa tài khoản",
                    confirmTone: .burntOrange,
                    dismissText: "Giữ lại",
                    badgePose: .waveBye,
                    headerTint: WordwayColors.dangerSoft,
                    onConfirm: {
                        showDeleteAccountConfirm = false
                        store.deleteMomentsAccount()
                    },
                    onDismiss: { showDeleteAccountConfirm = false }
                )
            }
            if let missingReq = store.momentsState.missingTrackRequirement {
                let langName = WordwayDisplayLabels.shared.targetLanguageNameVi(language: missingReq.targetLanguage)
                WordwayDialogOverlay(
                    title: "Thêm \(langName)?",
                    message: "Thẻ này thuộc \(langName) mà bạn chưa bật học. Wordway sẽ tạo bộ thẻ riêng và lưu thẻ ngay.",
                    confirmText: "Thêm & lưu",
                    confirmTone: .success,
                    dismissText: "Để sau",
                    badgePose: .book,
                    headerTint: WordwayColors.heroMintBg,
                    onConfirm: { store.saveReceivedMoment(momentId: missingReq.momentId, createMissingTrack: true) },
                    onDismiss: { store.core.moments.dismissMissingTrackRequirement() }
                )
            }
        }
        .onAppear {
            if initialOpenSignIn {
                authTab = .signIn
                onConsumedInitialAuthTab()
            }
        }
        .onChange(of: initialOpenSignIn) { _, openSignIn in
            if openSignIn {
                authTab = .signIn
                onConsumedInitialAuthTab()
            }
        }
        .onChange(of: anySheetOpen) { _, open in
            onSheetPresentedChanged(open)
        }
        .onDisappear {
            otpCooldownTask?.cancel()
            otpCooldownTask = nil
        }
    }

    @ViewBuilder
    private func photoMomentCard(_ moment: CachedMoment) -> some View {
        WordwayCard(cornerRadius: 26, padding: 12, showBottomLip: true) {
            ZStack {
                WordwayPhotoVisual(
                    photoUri: moment.photoUrl,
                    label: moment.term,
                    height: 310,
                    cornerRadius: 26,
                    background: WordwayColors.surfaceTonal,
                    withBottomScrim: true
                )

                VStack {
                    HStack {
                        Text("\(moment.senderDisplayName) · \(moment.targetLanguage.isoCode.uppercased())")
                            .font(WordwayFonts.labelChip)
                            .foregroundColor(WordwayColors.inkOnDark)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(WordwayColors.cameraGlass)
                            .clipShape(Capsule())
                        Spacer()
                        Button { safetyActionMoment = moment } label: {
                            WordwayIcon(glyph: .flag, tint: WordwayColors.inkOnDark.opacity(0.86), size: 17)
                                .frame(width: 44, height: 44)
                                .background(WordwayColors.cameraGlass)
                                .clipShape(Circle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Tùy chọn an toàn")
                    }
                    Spacer()
                    HStack(alignment: .bottom, spacing: 10) {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(moment.term)
                                .font(WordwayFonts.headlineLarge)
                                .foregroundColor(WordwayColors.inkOnDark)
                            Text(senseAndPhoneticLine(sense: moment.sense, phonetic: moment.phonetic))
                                .font(WordwayFonts.bodyMedium)
                                .foregroundColor(WordwayColors.inkOnDark.opacity(0.92))
                                .lineLimit(2)
                        }
                        Spacer()
                        Button {
                            let lang = LanguageCode.companion.fromIsoCode(isoCode: moment.targetLanguage.isoCode)
                            store.tts.speak(text: moment.term, language: lang)
                        } label: {
                            WordwayIcon(glyph: .speaker, tint: WordwayColors.inkPrimary, size: 19)
                                .frame(width: 44, height: 44)
                                .background(WordwayColors.brandTangerine)
                                .clipShape(Circle())
                                .overlay(Circle().stroke(WordwayColors.surfaceElevated, lineWidth: 2))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Nghe phát âm")
                    }
                }
                .padding(14)
            }
            .frame(height: 310)

            WordwayPrimaryButton(
                text: moment.savedLocally ? "Đã lưu vào Bộ thẻ" : "Lưu vào Bộ thẻ",
                icon: .check,
                tone: .success,
                compact: true,
                enabled: !moment.savedLocally
            ) {
                store.saveReceivedMoment(momentId: moment.momentId)
            }
        }
    }

    @ViewBuilder
    private func emptyFeedCard(hasEligibleCards: Bool) -> some View {
        WordwayCard(
            cornerRadius: 26,
            padding: 22,
            background: WordwayColors.heroPeachBg,
            borderColor: WordwayColors.borderTonal,
            showBottomLip: true,
            lipColor: WordwayColors.blobPeach
        ) {
            VStack(spacing: 12) {
                WordwayMascotView(pose: .friends, height: 116, animated: false, showShadow: true, showSparkles: false)
                if filterFriendId != nil {
                    Text("Bạn này chưa gửi thẻ nào").font(WordwayFonts.titleLarge)
                    WordwaySecondaryButton(text: "Xem tất cả bạn bè", compact: true) { filterFriendId = nil }
                } else if store.momentsState.circleFriends.isEmpty {
                    Text("Học từ cùng nhóm bạn thân").font(WordwayFonts.titleLarge)
                    Text("Mời tối đa 20 người bạn để chia sẻ ảnh từ vựng ngay trên màn hình chính.")
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .multilineTextAlignment(.center)
                    WordwayPrimaryButton(text: "Mời bạn đầu tiên", icon: .plus, tone: .burntOrange) {
                        activeSheet = .friends
                    }
                } else {
                    let firstName = store.momentsState.circleFriends.first?.displayName ?? "bạn thân"
                    Text("Chưa có Moment mới").font(WordwayFonts.titleLarge)
                    Text("Hãy mở màn bằng cách gửi 1 thẻ từ vựng kèm ảnh chụp cho \(firstName) nhé!")
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .multilineTextAlignment(.center)
                    if hasEligibleCards {
                        WordwayPrimaryButton(text: "Gửi thẻ cho \(firstName)", icon: .share, tone: .burntOrange) {
                            publishToDiscover = false
                            activeSheet = .send
                        }
                    } else {
                        WordwayPrimaryButton(text: "Chụp vật đầu tiên", icon: .camera, tone: .burntOrange, action: onOpenCamera)
                    }
                }
            }
            .frame(maxWidth: .infinity)
        }
    }

    @ViewBuilder
    private func discoverOptInCard() -> some View {
        WordwayCard(
            cornerRadius: 26,
            padding: 22,
            background: WordwayColors.heroMintBg,
            borderColor: WordwayColors.actionGreenPrimary.opacity(0.32),
            showBottomLip: true,
            lipColor: WordwayColors.blobSage
        ) {
            VStack(spacing: 12) {
                WordwayMascotView(pose: .explore, height: 116, animated: false, showShadow: true, showSparkles: false)
                Text("Khám phá từ vựng đời thực").font(WordwayFonts.titleLarge)
                Text("Lướt xem thẻ ảnh từ cộng đồng Wordway, nghe phát âm và lưu về bộ thẻ. Bộ thẻ của bạn luôn riêng tư trên máy.")
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
                    .multilineTextAlignment(.center)
                WordwayPrimaryButton(text: "Bật Khám phá", icon: .heart, tone: .success) {
                    store.setDiscoverEnabled(true)
                }
            }
            .frame(maxWidth: .infinity)
        }
    }

    // MARK: - Sheets

    @ViewBuilder
    private func sendMomentSheet(eligibleCards: [Card]) -> some View {
        let activeCardId = selectedCardId ?? eligibleCards.first?.id
        let canSend = !store.isProcessingPrivacyBlur && activeCardId != nil && (publishToDiscover || !selectedFriendIds.isEmpty)

        WordwayBottomSheetOverlay(
            title: "Gửi Moment",
            subtitle: "Chia sẻ thẻ từ vựng kèm ảnh chụp thực tế",
            badgeIcon: .share,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: { activeSheet = .none }
        ) {
            WordwaySegmentedBar(
                options: ["Bạn thân", "Khám phá"],
                selectedIndex: publishToDiscover ? 1 : 0,
                onSelectIndex: { idx in
                    publishToDiscover = idx == 1
                    if publishToDiscover { applyPrivacyBlur = true }
                }
            )

            Text("Chọn thẻ từ vựng").font(WordwayFonts.titleSmall)
            if eligibleCards.isEmpty {
                WordwaySecondaryButton(text: "Mở Camera chụp ngay", icon: .camera, compact: true) {
                    activeSheet = .none
                    onOpenCamera()
                }
            } else {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        ForEach(eligibleCards.prefix(10), id: \.id) { card in
                            let picked = activeCardId == card.id
                            Button { selectedCardId = card.id } label: {
                                VStack(spacing: 6) {
                                    WordwayPhotoVisual(photoUri: card.coverPhoto?.uri, label: card.term, height: 64, cornerRadius: 10)
                                    Text(card.term)
                                        .font(WordwayFonts.labelChip)
                                        .foregroundColor(picked ? WordwayColors.actionOrangeInk : WordwayColors.inkPrimary)
                                        .lineLimit(1)
                                }
                                .frame(width: 96)
                                .padding(8)
                                .background(picked ? WordwayColors.heroPeachBg : WordwayColors.surfaceElevated)
                                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .stroke(picked ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp, lineWidth: picked ? 2 : 1.5)
                                )
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }

            if !publishToDiscover {
                Text("Gửi tới").font(WordwayFonts.titleSmall)
                if store.momentsState.circleFriends.isEmpty {
                    WordwaySecondaryButton(text: "Mời bạn thân vào Vòng bạn bè", icon: .plus, compact: true) {
                        activeSheet = .friends
                    }
                } else {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(store.momentsState.circleFriends, id: \.accountId) { friend in
                                let picked = selectedFriendIds.contains(friend.accountId)
                                WordwayTonalChip(text: friend.displayName, icon: picked ? .check : nil, selected: picked) {
                                    if picked { selectedFriendIds.remove(friend.accountId) }
                                    else { selectedFriendIds.insert(friend.accountId) }
                                }
                            }
                        }
                    }
                }

                let ttlVi = WordwayDisplayLabels.shared.directMomentTtlVi(ttl: selectedTtl)
                let blurVi = applyPrivacyBlur ? "Làm mờ mặt/biển số" : "Không làm mờ"
                Button { showAdvancedSendOptions.toggle() } label: {
                    HStack {
                        Text("Tùy chọn: \(ttlVi) · \(blurVi)")
                            .font(WordwayFonts.labelChip)
                            .foregroundColor(WordwayColors.inkSecondary)
                        Spacer()
                        WordwayIcon(glyph: showAdvancedSendOptions ? .chevronUp : .chevronDown, tint: WordwayColors.inkSecondary, size: 15)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(WordwayColors.canvasCream)
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(WordwayColors.borderCrisp, lineWidth: 1))
                }
                .buttonStyle(.plain)

                if showAdvancedSendOptions {
                    HStack(spacing: 8) {
                        WordwayTonalChip(
                            text: WordwayDisplayLabels.shared.directMomentTtlVi(ttl: .hours24),
                            selected: selectedTtl == .hours24
                        ) { selectedTtl = .hours24 }
                        WordwayTonalChip(
                            text: WordwayDisplayLabels.shared.directMomentTtlVi(ttl: .days7),
                            selected: selectedTtl == .days7
                        ) { selectedTtl = .days7 }
                        WordwayTonalChip(
                            text: WordwayDisplayLabels.shared.directMomentTtlVi(ttl: .days30),
                            selected: selectedTtl == .days30
                        ) { selectedTtl = .days30 }
                    }
                    HStack {
                        Text("Làm mờ khuôn mặt & biển số").font(WordwayFonts.bodySmall)
                        Spacer()
                        WordwayToggle(
                            isOn: $applyPrivacyBlur,
                            accessibilityLabelText: "Làm mờ khuôn mặt và biển số"
                        )
                    }
                }
            } else {
                Text("Ảnh đăng lên Khám phá luôn tự động làm mờ khuôn mặt & biển số trước khi duyệt.")
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
            }
        } footerContent: {
            VStack(spacing: 0) {
                WordwayDivider()
                WordwayPrimaryButton(
                    text: store.isProcessingPrivacyBlur
                        ? "Đang xử lý làm mờ ảnh..."
                        : (publishToDiscover ? "Đăng lên Khám phá" : "Gửi ngay"),
                    icon: .share,
                    tone: .success,
                    enabled: canSend
                ) {
                    if let cid = activeCardId {
                        if publishToDiscover {
                            store.publishPublicMoment(cardId: cid)
                        } else {
                            store.sendDirectMoment(
                                cardId: cid,
                                recipientIds: Array(selectedFriendIds),
                                ttl: selectedTtl,
                                applyBlur: applyPrivacyBlur
                            )
                        }
                        activeSheet = .none
                    }
                }
                .padding(16)
            }
        }
    }

    @ViewBuilder
    private func circleFriendsSheet(account: MomentsAccountState) -> some View {
        WordwayBottomSheetOverlay(
            title: "Vòng bạn bè (\(account.circleCount)/\(account.circleLimit))",
            subtitle: "Kết nối bằng mã mời để chia sẻ ảnh từ vựng",
            badgeIcon: .plus,
            headerTint: WordwayColors.heroMintBg,
            onDismiss: { activeSheet = .none }
        ) {
            WordwayPrimaryButton(text: "Tạo mã mời mới", icon: .plus, tone: .tangerine, compact: true) {
                store.createFriendInvite()
            }
            if let code = store.momentsState.latestInvite?.inviteCode {
                WordwayNoticeBanner(text: "Mã mời của bạn: \(code)")
            }
            HStack(alignment: .bottom, spacing: 8) {
                WordwayTextField(label: "Nhập mã mời bạn", placeholder: "Nhập mã mời từ bạn bè", text: $inviteCodeInput)
                WordwayPrimaryButton(text: "Kết bạn", tone: .success, compact: true, enabled: !inviteCodeInput.trimmingCharacters(in: .whitespaces).isEmpty) {
                    store.acceptFriendInvite(code: inviteCodeInput)
                    inviteCodeInput = ""
                }
                .frame(width: 104)
            }
            if store.momentsState.circleFriends.isEmpty {
                Text("Chia sẻ mã mời của bạn hoặc nhập mã của bạn bè để kết nối vòng tròn.")
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
            } else {
                WordwayDivider()
                ForEach(store.momentsState.circleFriends, id: \.accountId) { friend in
                    HStack {
                        Text(friend.displayName).font(WordwayFonts.titleSmall)
                        Spacer()
                        WordwayGhostButton(text: "Hủy bạn", isDanger: true) {
                            store.removeCircleFriend(accountId: friend.accountId)
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(WordwayColors.canvasCream)
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
            }
        } footerContent: {
            EmptyView()
        }
    }

    @ViewBuilder
    private func momentsSettingsSheet(account: MomentsAccountState) -> some View {
        WordwayBottomSheetOverlay(
            title: "Cài đặt Moments",
            subtitle: "\(account.displayName ?? "Tài khoản Moments") · Vòng bạn \(account.circleCount)/\(account.circleLimit)",
            badgeIcon: .settings,
            headerTint: WordwayColors.surfaceTonal,
            onDismiss: { activeSheet = .none }
        ) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Khám phá cộng đồng").font(WordwayFonts.titleSmall)
                    Text("Tắt mặc định. Bộ thẻ cá nhân luôn ở trên máy.")
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.inkSecondary)
                }
                Spacer()
                WordwayToggle(
                    isOn: Binding(
                        get: { account.discoverEnabled },
                        set: { store.setDiscoverEnabled($0) }
                    ),
                    accessibilityLabelText: "Khám phá cộng đồng"
                )
            }
            .padding(14)
            .background(WordwayColors.canvasCream)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))

            WordwaySecondaryButton(text: "Đồng bộ hộp thư & widget", icon: .refresh, compact: true) {
                store.refreshMoments()
            }

            if !store.momentsState.sentMoments.isEmpty {
                WordwayDivider()
                Text("Thẻ đã gửi (\(store.momentsState.sentMoments.count))")
                    .font(WordwayFonts.titleSmall)
                    .monospacedDigit()
                ForEach(store.momentsState.sentMoments.prefix(6), id: \.moment.momentId) { sent in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(sent.moment.term).font(WordwayFonts.titleSmall)
                            Text("\(sent.saveCount) lượt lưu")
                                .font(WordwayFonts.labelNav)
                                .monospacedDigit()
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                        Spacer()
                        WordwayGhostButton(text: "Thu hồi", isDanger: true) {
                            store.withdrawMoment(momentId: sent.moment.momentId)
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(WordwayColors.canvasCream)
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
            }

            WordwayDivider()
            VStack(alignment: .leading, spacing: 8) {
                WordwaySecondaryButton(text: "Đăng xuất Moments", compact: true) {
                    activeSheet = .none
                    Task {
                        await store.signOutMomentsAccount()
                    }
                }
                Text("Đăng xuất chỉ ngắt phiên Moments trên thiết bị này. Toàn bộ bộ thẻ từ vựng và chuỗi ngày học ngoại tuyến của bạn vẫn được giữ nguyên.")
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.inkSecondary)
            }

            WordwayDivider()
            WordwayGhostButton(text: "Xóa tài khoản Moments", icon: .trash, isDanger: true) {
                activeSheet = .none
                showDeleteAccountConfirm = true
            }
        } footerContent: {
            EmptyView()
        }
    }

    @ViewBuilder
    private func safetySheet(for target: CachedMoment) -> some View {
        WordwayBottomSheetOverlay(
            title: "Tùy chọn an toàn",
            subtitle: "Thẻ '\(target.term)' từ \(target.senderDisplayName)",
            badgeIcon: .flag,
            headerTint: WordwayColors.surfaceTonal,
            onDismiss: { safetyActionMoment = nil }
        ) {
            WordwaySecondaryButton(text: "Báo cáo nội dung không phù hợp", icon: .flag, compact: true) {
                safetyActionMoment = nil
                store.reportMoment(momentId: target.momentId)
            }
            if let senderId = target.senderAccountId {
                WordwayGhostButton(text: "Chặn \(target.senderDisplayName)", isDanger: true) {
                    safetyActionMoment = nil
                    store.blockSender(accountId: senderId, displayName: target.senderDisplayName)
                }
            }
        } footerContent: {
            EmptyView()
        }
    }

    @ViewBuilder
    private func under16Card() -> some View {
        WordwayCard(
            cornerRadius: 26,
            padding: 22,
            background: WordwayColors.heroPeachBg,
            borderColor: WordwayColors.borderTonal,
            showBottomLip: true,
            lipColor: WordwayColors.blobPeach
        ) {
            VStack(spacing: 12) {
                WordwayMascotView(pose: .waveBye, height: 116, animated: false, showShadow: true, showSparkles: false)
                WordwayPillTag(
                    text: "Bảo vệ người học dưới 16 tuổi",
                    background: WordwayColors.dangerSoft,
                    foreground: WordwayColors.dangerInk,
                    borderColor: WordwayColors.dangerInk.opacity(0.25)
                )
                Text("Moments dành cho người học từ 16 tuổi trở lên")
                    .font(WordwayFonts.titleLarge)
                    .multilineTextAlignment(.center)
                Text("Bạn vẫn dùng đầy đủ Camera Hỏi đáp, Bộ sưu tập, Ôn tập và Trò chơi ngoại tuyến mà không cần tài khoản.")
                    .font(WordwayFonts.bodyMedium)
                    .foregroundColor(WordwayColors.inkSecondary)
                    .multilineTextAlignment(.center)
                HStack(spacing: 10) {
                    WordwayPrimaryButton(text: "Mở camera", icon: .camera, tone: .burntOrange, compact: true, action: onOpenCamera)
                    WordwayPrimaryButton(text: "Trò chơi", icon: .gamepad, tone: .tangerine, compact: true, action: onOpenPlay)
                }
            }
            .frame(maxWidth: .infinity)
        }
    }

    @ViewBuilder
    private func onboardingCard() -> some View {
        let trimmedEmail = emailInput.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanedCode = otpCodeInput.trimmingCharacters(in: .whitespacesAndNewlines)
        let isSixDigitCode = cleanedCode.count == 6 && cleanedCode.allSatisfy(\.isNumber)
        let hasCompleteDobInput = !dobDay.isEmpty && !dobMonth.isEmpty && dobYear.count == 4
        let dobAgeCheck = hasCompleteDobInput
            ? IosMomentsDateOfBirthFormatter.isAtLeastAge(day: dobDay, month: dobMonth, year: dobYear)
            : nil

        VStack(alignment: .leading, spacing: 16) {
            // 1. Clean full-canvas Hero (zero nested card frame)
            VStack(spacing: 8) {
                WordwayMascotView(pose: .friends, height: 92, animated: false, showShadow: false)
                Text(authTab == .signUp ? "Tạo tài khoản Moments (16+)" : "Chào mừng trở lại")
                    .font(WordwayFonts.headlineLarge)
                    .foregroundColor(WordwayColors.inkPrimary)
                    .multilineTextAlignment(.center)
                Text(
                    authTab == .signUp
                        ? "Chia sẻ ảnh từ vựng lên widget nhóm bạn thân (tối đa 20 bạn). Bộ thẻ cá nhân luôn ở trên máy."
                        : "Đăng nhập để khôi phục Vòng bạn bè và hộp thư Moments trên thiết bị này."
                )
                .font(WordwayFonts.bodySmall)
                .foregroundColor(WordwayColors.inkSecondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 8)
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 4)

            // 2. Compact single-line segmented toggle ("Đăng ký (16+)" | "Đăng nhập")
            WordwaySegmentedBar(
                options: MomentsAuthTab.allCases.map(\.titleVi),
                selectedIndex: authTab.rawValue,
                multiline: false
            ) { idx in
                guard let nextTab = MomentsAuthTab(rawValue: idx) else { return }
                authTab = nextTab
                authErrorMessage = nil
                suggestedSwitchTab = nil
            }

            if let authError = authErrorMessage {
                VStack(alignment: .leading, spacing: 8) {
                    WordwayNoticeBanner(text: authError, isError: true)
                    if let targetTab = suggestedSwitchTab {
                        let switchLabel = targetTab == .signUp
                            ? "Chuyển sang Đăng ký (16+)"
                            : "Chuyển sang Đăng nhập"
                        WordwaySecondaryButton(text: switchLabel, icon: .forward, compact: true) {
                            authTab = targetTab
                            authErrorMessage = nil
                            suggestedSwitchTab = nil
                        }
                    }
                }
            }

            // 3. Sign-Up profile & 3-field Ngày / Tháng / Năm numeric date input
            if authTab == .signUp {
                VStack(alignment: .leading, spacing: 12) {
                    WordwayTextField(label: "Tên hiển thị", placeholder: "Minh", text: $displayName)

                    VStack(alignment: .leading, spacing: 6) {
                        Text("Ngày sinh (từ đủ 16 tuổi)")
                            .font(WordwayFonts.labelChip)
                            .foregroundColor(WordwayColors.inkSecondary)

                        HStack(spacing: 10) {
                            WordwayTextField(
                                label: "",
                                placeholder: "Ngày",
                                text: $dobDay,
                                numericOnly: true,
                                monospacedDigits: true,
                                maxLength: 2,
                                centered: true
                            )
                            WordwayTextField(
                                label: "",
                                placeholder: "Tháng",
                                text: $dobMonth,
                                numericOnly: true,
                                monospacedDigits: true,
                                maxLength: 2,
                                centered: true
                            )
                            WordwayTextField(
                                label: "",
                                placeholder: "Năm",
                                text: $dobYear,
                                numericOnly: true,
                                monospacedDigits: true,
                                maxLength: 4,
                                centered: true
                            )
                            .frame(minWidth: 112)
                        }

                        if hasCompleteDobInput && formattedDateOfBirthIso.isEmpty {
                            Text("Ngày sinh chưa hợp lệ. Hãy kiểm tra lại Ngày / Tháng / Năm.")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.dangerInk)
                        } else if dobAgeCheck == false {
                            Text("Moments chỉ dành cho người học từ đủ 16 tuổi trở lên.")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.dangerInk)
                        }
                    }

                    WordwayCheckboxRow(label: "Tôi xác nhận mình từ đủ 16 tuổi trở lên.", checked: $attested16Plus)
                }
            }

            // 4. Email OTP immediately visible at top (zero hidden toggle)
            VStack(alignment: .leading, spacing: 10) {
                Text("Tiếp tục bằng Email OTP")
                    .font(WordwayFonts.labelChip)
                    .foregroundColor(WordwayColors.inkSecondary)

                HStack(alignment: .bottom, spacing: 8) {
                    WordwayTextField(
                        label: "Địa chỉ email",
                        placeholder: "ban@example.com",
                        text: $emailInput,
                        clearable: true,
                        emailInput: true
                    )
                    .onChange(of: emailInput) { _, newValue in
                        let normalized = newValue.trimmingCharacters(in: .whitespacesAndNewlines)
                        if let sentTo = otpEmailSentTo, sentTo != normalized {
                            activeOtpChallengeId = nil
                            otpEmailSentTo = nil
                            otpStatusNotice = nil
                        }
                    }

                    if otpCooldownSeconds > 0 {
                        WordwaySecondaryButton(
                            text: "\(otpCooldownSeconds)s",
                            compact: true,
                            enabled: false
                        ) {}
                        .monospacedDigit()
                        .frame(width: 104)
                    } else {
                        WordwaySecondaryButton(
                            text: activeOtpChallengeId == nil ? "Gửi mã" : "Gửi lại",
                            compact: true,
                            enabled: !isAuthBusy && !trimmedEmail.isEmpty
                        ) {
                            Task { await runRequestEmailOtp() }
                        }
                        .frame(width: 104)
                    }
                }

                if let otpStatusNotice {
                    Text(otpStatusNotice)
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.pamGoodInk)
                        .monospacedDigit()
                }

                #if DEBUG
                if store.endpointConfig.momentsBaseUrl == nil {
                    Text("Bản thử nghiệm cục bộ: mã OTP mặc định là 123456.")
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .monospacedDigit()
                }
                #endif

                WordwayTextField(
                    label: "Mã xác thực 6 số",
                    placeholder: "123456",
                    text: $otpCodeInput,
                    clearable: true,
                    numericOnly: true,
                    monospacedDigits: true,
                    maxLength: 6
                )

                WordwayPrimaryButton(
                    text: authTab == .signUp ? "Đăng ký" : "Đăng nhập",
                    icon: .check,
                    tone: .burntOrange,
                    enabled: !isAuthBusy && !trimmedEmail.isEmpty && isSixDigitCode
                ) {
                    Task { await runSubmitEmailOtp() }
                }
            }

            // 5. Clean divider
            Text("— hoặc —")
                .font(WordwayFonts.labelChip)
                .foregroundColor(WordwayColors.inkTertiary)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 2)

            // 6. Separated equal-prominence Social Sign-In buttons (Apple Guideline 4.8)
            VStack(spacing: 10) {
                MomentsAuthProviderButton(
                    title: "Tiếp tục với Google",
                    badge: .google,
                    faceColor: Color.white,
                    lipColor: WordwayColors.lipNeutral,
                    borderColor: WordwayColors.borderCrisp,
                    inkColor: WordwayColors.inkPrimary,
                    enabled: !isAuthBusy
                ) {
                    Task { await runGoogleAuth() }
                }

                MomentsAuthProviderButton(
                    title: "Tiếp tục với Apple",
                    badge: .apple,
                    faceColor: WordwayColors.cameraDark,
                    lipColor: WordwayColors.lipInk,
                    borderColor: WordwayColors.cameraDark,
                    inkColor: WordwayColors.inkOnDark,
                    enabled: !isAuthBusy
                ) {
                    Task { await runAppleAuth() }
                }
            }

            if isAuthBusy {
                Text("Đang xác thực tài khoản Moments...")
                    .font(WordwayFonts.labelChip)
                    .foregroundColor(WordwayColors.inkSecondary)
                    .frame(maxWidth: .infinity, alignment: .center)
            }
        }
        .padding(.horizontal, 4)
    }

    @MainActor
    private func verifySignUpEligibilityIfNeeded() async -> Bool {
        guard authTab == .signUp else { return true }
        let resolvedDob = formattedDateOfBirthIso
        guard !resolvedDob.isEmpty else {
            authErrorMessage = "Vui lòng nhập đầy đủ Ngày, Tháng, Năm sinh hợp lệ (VD: 15 / 08 / 2004)."
            suggestedSwitchTab = nil
            return false
        }
        do {
            let eligibility = try await store.validateMomentsSignUpEligibility(
                displayName: displayName,
                dateOfBirth: resolvedDob,
                ageAttested16Plus: attested16Plus
            )
            switch onEnum(of: eligibility) {
            case .eligible:
                return true
            case .lockedUnder16(let locked):
                authErrorMessage = locked.messageVi
                suggestedSwitchTab = nil
                return false
            case .invalidInput(let invalid):
                authErrorMessage = invalid.messageVi
                suggestedSwitchTab = nil
                return false
            }
        } catch {
            authErrorMessage = "Không thể kiểm tra điều kiện độ tuổi lúc này. Vui lòng thử lại."
            suggestedSwitchTab = nil
            return false
        }
    }

    @MainActor
    private func runAppleAuth() async {
        guard !isAuthBusy else { return }
        authErrorMessage = nil
        suggestedSwitchTab = nil
        guard await verifySignUpEligibilityIfNeeded() else { return }

        isAuthBusy = true
        defer { isAuthBusy = false }

        let nativeOutcome = await store.authenticateWithApple()
        await finishNativeOAuth(provider: .apple, nativeOutcome: nativeOutcome)
    }

    @MainActor
    private func runGoogleAuth() async {
        guard !isAuthBusy else { return }
        authErrorMessage = nil
        suggestedSwitchTab = nil
        guard await verifySignUpEligibilityIfNeeded() else { return }

        isAuthBusy = true
        defer { isAuthBusy = false }

        let nativeOutcome = await store.authenticateWithGoogle()
        await finishNativeOAuth(provider: .google, nativeOutcome: nativeOutcome)
    }

    @MainActor
    private func finishNativeOAuth(
        provider: MomentAuthProvider,
        nativeOutcome: IosNativeAuthResult
    ) async {
        switch nativeOutcome {
        case .success(let idToken, let rawNonce):
            do {
                let authOutcome: MomentsAccountOutcome
                if authTab == .signUp {
                    authOutcome = try await store.createMomentsAccount(
                        provider: provider,
                        providerToken: idToken,
                        displayName: displayName,
                        dateOfBirth: formattedDateOfBirthIso,
                        ageAttested16Plus: attested16Plus,
                        providerNonce: rawNonce
                    )
                } else {
                    authOutcome = try await store.signInMomentsAccount(
                        provider: provider,
                        providerToken: idToken,
                        providerNonce: rawNonce
                    )
                }
                handleMomentsAuthOutcome(authOutcome)
            } catch {
                authErrorMessage = authTab == .signUp
                    ? "Không thể tạo tài khoản Moments. Vui lòng kiểm tra thông tin và thử lại."
                    : "Không thể đăng nhập Moments lúc này. Vui lòng thử lại."
                suggestedSwitchTab = nil
            }
        case .cancelled:
            break
        case .unavailable(let messageVi), .failed(let messageVi):
            authErrorMessage = messageVi
            suggestedSwitchTab = nil
        }
    }

    @MainActor
    private func runRequestEmailOtp() async {
        guard !isAuthBusy else { return }
        authErrorMessage = nil
        suggestedSwitchTab = nil
        guard await verifySignUpEligibilityIfNeeded() else { return }

        isAuthBusy = true
        defer { isAuthBusy = false }

        let trimmedEmail = emailInput.trimmingCharacters(in: .whitespacesAndNewlines)
        do {
            let outcome = try await store.requestMomentsEmailOtp(email: trimmedEmail)
            switch onEnum(of: outcome) {
            case .sent(let sent):
                activeOtpChallengeId = sent.challengeId
                otpEmailSentTo = trimmedEmail
                otpStatusNotice = "Đã gửi mã 6 số tới \(trimmedEmail)."
                startOtpCooldown(seconds: 60)
            case .rateLimited(let limited):
                authErrorMessage = limited.messageVi
                startOtpCooldown(seconds: max(1, limited.retryAfterSeconds?.intValue ?? 60))
            case .failed(let failed):
                authErrorMessage = failed.messageVi
            }
        } catch {
            authErrorMessage = "Không thể gửi mã xác thực qua email lúc này. Vui lòng kiểm tra mạng và thử lại."
        }
    }

    @MainActor
    private func runSubmitEmailOtp() async {
        guard !isAuthBusy else { return }
        authErrorMessage = nil
        suggestedSwitchTab = nil
        guard await verifySignUpEligibilityIfNeeded() else { return }

        let targetEmail = (otpEmailSentTo ?? emailInput).trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanedCode = otpCodeInput.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !targetEmail.isEmpty, cleanedCode.count == 6, cleanedCode.allSatisfy(\.isNumber) else {
            authErrorMessage = "Vui lòng nhập đầy đủ mã xác thực gồm 6 chữ số."
            return
        }

        isAuthBusy = true
        defer { isAuthBusy = false }

        let encodedOtpToken = store.core.moments.encodeEmailOtpToken(
            email: targetEmail,
            code: cleanedCode,
            challengeId: activeOtpChallengeId
        )

        do {
            let authOutcome: MomentsAccountOutcome
            if authTab == .signUp {
                authOutcome = try await store.createMomentsAccount(
                    provider: .emailOtp,
                    providerToken: encodedOtpToken,
                    displayName: displayName,
                    dateOfBirth: formattedDateOfBirthIso,
                    ageAttested16Plus: attested16Plus,
                    providerNonce: nil
                )
            } else {
                authOutcome = try await store.signInMomentsAccount(
                    provider: .emailOtp,
                    providerToken: encodedOtpToken,
                    providerNonce: nil
                )
            }
            handleMomentsAuthOutcome(authOutcome)
        } catch {
            authErrorMessage = authTab == .signUp
                ? "Không thể tạo tài khoản Moments. Vui lòng kiểm tra thông tin và thử lại."
                : "Không thể đăng nhập Moments lúc này. Vui lòng thử lại."
            suggestedSwitchTab = nil
        }
    }

    @MainActor
    private func handleMomentsAuthOutcome(_ outcome: MomentsAccountOutcome) {
        switch onEnum(of: outcome) {
        case .connected:
            authErrorMessage = nil
            suggestedSwitchTab = nil
            otpStatusNotice = nil
            otpCodeInput = ""
            activeOtpChallengeId = nil
            otpEmailSentTo = nil
            otpCooldownTask?.cancel()
            otpCooldownTask = nil
            otpCooldownSeconds = 0
        case .accountNotFound(let notFound):
            authErrorMessage = notFound.messageVi
            suggestedSwitchTab = .signUp
        case .accountAlreadyExists(let exists):
            authErrorMessage = exists.messageVi
            suggestedSwitchTab = .signIn
        case .ageGateUnder16(let under16):
            authErrorMessage = under16.messageVi
            suggestedSwitchTab = nil
        case .rateLimited(let limited):
            authErrorMessage = limited.messageVi
            suggestedSwitchTab = nil
            if let seconds = limited.retryAfterSeconds?.intValue, seconds > 0 {
                startOtpCooldown(seconds: seconds)
            }
        case .unauthorized(let unauthorized):
            authErrorMessage = unauthorized.messageVi
            suggestedSwitchTab = nil
        case .failed(let failed):
            authErrorMessage = failed.messageVi
            suggestedSwitchTab = nil
        }
    }

    @MainActor
    private func startOtpCooldown(seconds: Int) {
        otpCooldownTask?.cancel()
        otpCooldownSeconds = max(0, seconds)
        guard otpCooldownSeconds > 0 else { return }
        otpCooldownTask = Task { @MainActor in
            while !Task.isCancelled && otpCooldownSeconds > 0 {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard !Task.isCancelled else { break }
                if otpCooldownSeconds > 0 {
                    otpCooldownSeconds -= 1
                }
            }
        }
    }
}

/// Equal-prominence stacked auth button matching Wordway Tactile Crisp 50pt + 4pt lip geometry
/// so Sign in with Apple, Google Sign-In, and Email OTP carry identical visual weight (Apple Guideline 4.8).
private struct MomentsAuthProviderButton: View {
    let title: String
    let badge: MomentsAuthProviderBadgeKind
    let faceColor: Color
    let lipColor: Color
    let borderColor: Color
    let inkColor: Color
    var enabled: Bool = true
    let action: () -> Void

    var body: some View {
        let resolvedFace = enabled ? faceColor : WordwayColors.surfaceMuted
        let resolvedLip = enabled ? lipColor : WordwayColors.lipNeutral
        let resolvedBorder = enabled ? borderColor : WordwayColors.borderCrisp
        let resolvedInk = enabled ? inkColor : WordwayColors.inkTertiary

        Button {
            WordwayHaptics.impact(.medium)
            action()
        } label: {
            HStack(spacing: 10) {
                MomentsAuthProviderBadge(kind: badge, tint: resolvedInk)
                Text(title)
                    .font(WordwayFonts.labelButton)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(
            WordwayTactileButtonStyle(
                faceColor: resolvedFace,
                lipColor: resolvedLip,
                inkColor: resolvedInk,
                borderColor: resolvedBorder,
                borderWidth: 1.5,
                height: 50,
                lipDepth: 4
            )
        )
        .disabled(!enabled)
    }
}

private struct MomentsAuthProviderBadge: View {
    let kind: MomentsAuthProviderBadgeKind
    let tint: Color

    var body: some View {
        Group {
            switch kind {
            case .apple:
                // Official Apple trademark SF Symbol for Sign in with Apple HIG compliance.
                Image(systemName: "apple.logo")
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundColor(tint)
            case .google:
                WordwayGoogleLogoIcon(size: 20)
            }
        }
        .frame(width: 20, height: 20)
    }
}

private struct DiscoverCardStackView: View {
    let item: DiscoverMoment
    let remainingCount: Int
    let onSpeak: () -> Void
    let onSave: () -> Void
    let onNext: () -> Void
    let onRefresh: () -> Void
    let onReport: () -> Void

    var body: some View {
        let sourceBadge = item.isOfficialSeed ? "Từ Wordway" : item.senderDisplayName
        VStack(spacing: 14) {
            ZStack(alignment: .top) {
                if remainingCount >= 3 {
                    RoundedRectangle(cornerRadius: 28, style: .continuous)
                        .fill(WordwayColors.stackPeekBack)
                        .overlay(RoundedRectangle(cornerRadius: 28, style: .continuous).stroke(WordwayColors.borderCrisp, lineWidth: 1.5))
                        .frame(height: 368)
                        .padding(.horizontal, 24)
                        .padding(.top, 22)
                }
                if remainingCount >= 2 {
                    RoundedRectangle(cornerRadius: 28, style: .continuous)
                        .fill(WordwayColors.stackPeekMid)
                        .overlay(RoundedRectangle(cornerRadius: 28, style: .continuous).stroke(WordwayColors.borderCrisp, lineWidth: 1.5))
                        .frame(height: 368)
                        .padding(.horizontal, 12)
                        .padding(.top, 11)
                }

                ZStack {
                    WordwayPhotoVisual(
                        photoUri: item.photoUrl,
                        label: item.topic,
                        height: 368,
                        cornerRadius: 28,
                        background: WordwayColors.surfaceTonal,
                        withBottomScrim: true
                    )

                    VStack {
                        HStack {
                            Text("\(sourceBadge) · \(item.difficulty.name)")
                                .font(WordwayFonts.labelChip)
                                .foregroundColor(WordwayColors.inkOnDark)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 7)
                                .background(WordwayColors.cameraGlass)
                                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                            Spacer()
                            HStack(spacing: 8) {
                                Button(action: onRefresh) {
                                    WordwayIcon(glyph: .refresh, tint: WordwayColors.inkOnDark, size: 17)
                                        .frame(width: 44, height: 44)
                                        .background(WordwayColors.cameraGlass)
                                        .clipShape(Circle())
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel("Tải thẻ mới")
                                Button(action: onReport) {
                                    WordwayIcon(glyph: .flag, tint: WordwayColors.inkOnDark, size: 17)
                                        .frame(width: 44, height: 44)
                                        .background(WordwayColors.cameraGlass)
                                        .clipShape(Circle())
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel("Báo cáo thẻ")
                            }
                        }
                        Spacer()
                        HStack(alignment: .bottom) {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(item.term)
                                    .font(WordwayFonts.headlineLarge)
                                    .foregroundColor(WordwayColors.inkOnDark)
                                Text(senseAndPhoneticLine(sense: item.sense, phonetic: item.phonetic))
                                    .font(WordwayFonts.bodyMedium)
                                    .foregroundColor(WordwayColors.inkOnDark.opacity(0.9))
                            }
                            Spacer()
                            Button(action: onSpeak) {
                                WordwayIcon(glyph: .speaker, tint: WordwayColors.inkPrimary, size: 20)
                                    .frame(width: 44, height: 44)
                                    .background(WordwayColors.brandTangerine)
                                    .clipShape(Circle())
                                    .overlay(Circle().stroke(WordwayColors.surfaceElevated, lineWidth: 2))
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Nghe phát âm")
                        }
                    }
                    .padding(16)
                }
                .frame(height: 368)
                .overlay(RoundedRectangle(cornerRadius: 28, style: .continuous).stroke(WordwayColors.borderCrisp, lineWidth: 2))
            }

            HStack(spacing: 10) {
                WordwayPrimaryButton(text: "Lưu vào Bộ thẻ", icon: .check, tone: .success, action: onSave)
                WordwaySecondaryButton(text: "Thẻ tiếp", icon: .forward, action: onNext)
                    .frame(width: 132)
            }
        }
    }
}
