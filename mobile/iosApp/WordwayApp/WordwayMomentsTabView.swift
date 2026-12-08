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
        case .signUp: return "Tạo tài khoản Moments (16+)"
        case .signIn: return "Đăng nhập"
        }
    }
}

private enum MomentsAuthProviderBadgeKind {
    case apple
    case google
    case emailOtp
}

/// Photo-first, minimal-chrome Moments experience mirroring Android `MomentsScreen.kt`:
/// - Main screen focuses purely on visual vocabulary Moments & Discover card stack.
/// - All composer, friend-invite, sent-history, Discover-toggle, and delete-account controls
///   live inside 3 clean on-demand bottom sheets (`Gửi thẻ`, `Vòng bạn bè`, `Cài đặt Moments`).
struct MomentsTabView: View {
    var store: WordwayStore
    var onOpenCamera: () -> Void = {}
    var onOpenPlay: () -> Void = {}
    var onSheetPresentedChanged: (Bool) -> Void = { _ in }

    @State private var section: MomentsFeedSection = .circle
    @State private var activeSheet: MomentsActiveSheet = .none

    // Native OAuth & Email OTP Onboarding
    @State private var authTab: MomentsAuthTab = .signUp
    @State private var displayName: String = ""
    @State private var dateOfBirth: String = ""
    @State private var attested16Plus: Bool = false
    @State private var emailInput: String = ""
    @State private var otpCodeInput: String = ""
    @State private var activeOtpChallengeId: String? = nil
    @State private var otpEmailSentTo: String? = nil
    @State private var showEmailOtpSection: Bool = false
    @State private var otpCooldownSeconds: Int = 0
    @State private var otpCooldownTask: Task<Void, Never>? = nil
    @State private var otpStatusNotice: String? = nil
    @State private var isAuthBusy: Bool = false
    @State private var authErrorMessage: String? = nil
    @State private var suggestedSwitchTab: MomentsAuthTab? = nil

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
            WordwayColors.sunlitCream.ignoresSafeArea()

            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    // 1. Compact Header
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
                .padding(.bottom, account.isSignedIn && section == .circle ? 182 : 118)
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
                        .padding(.bottom, 112)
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
                    Text("Chưa có khoảnh khắc mới").font(WordwayFonts.titleLarge)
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
            title: "Gửi khoảnh khắc",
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
        WordwayCard(cornerRadius: 24, padding: 20, showBottomLip: true) {
            HStack(spacing: 12) {
                WordwayMascotView(pose: .friends, height: 72, animated: false, showShadow: false)
                VStack(alignment: .leading, spacing: 2) {
                    Text(authTab == .signUp ? "Tạo tài khoản Moments (16+)" : "Đăng nhập Moments")
                        .font(WordwayFonts.titleLarge)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text(
                        authTab == .signUp
                            ? "Gửi ảnh từ vựng lên widget nhóm bạn thân (tối đa 20 bạn). Bộ thẻ cá nhân luôn ở trên máy."
                            : "Khôi phục vòng bạn bè và hộp thư khoảnh khắc trên thiết bị này."
                    )
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
                }
            }

            MomentsAuthTabBar(selectedTab: $authTab) { nextTab in
                authTab = nextTab
                authErrorMessage = nil
                suggestedSwitchTab = nil
            }

            if let authError = authErrorMessage {
                VStack(alignment: .leading, spacing: 8) {
                    WordwayNoticeBanner(text: authError, isError: true)
                    if let targetTab = suggestedSwitchTab {
                        let switchLabel = targetTab == .signUp
                            ? "Chuyển sang Tạo tài khoản (16+)"
                            : "Chuyển sang Đăng nhập"
                        WordwaySecondaryButton(text: switchLabel, icon: .forward, compact: true) {
                            authTab = targetTab
                            authErrorMessage = nil
                            suggestedSwitchTab = nil
                        }
                    }
                }
            }

            if authTab == .signUp {
                VStack(alignment: .leading, spacing: 10) {
                    WordwayTextField(label: "Tên hiển thị", placeholder: "Minh", text: $displayName)
                    WordwayTextField(label: "Ngày sinh (YYYY-MM-DD)", placeholder: "VD: 2004-08-15", text: $dateOfBirth)
                    WordwayCheckboxRow(label: "Tôi xác nhận mình từ đủ 16 tuổi trở lên.", checked: $attested16Plus)
                }
                WordwayDivider()
            }

            VStack(spacing: 10) {
                MomentsAuthProviderButton(
                    title: "Tiếp tục với Apple",
                    badge: .apple,
                    faceColor: WordwayColors.cameraDark,
                    lipColor: Color(hex: 0x050404),
                    borderColor: WordwayColors.cameraDark,
                    inkColor: WordwayColors.inkOnDark,
                    enabled: !isAuthBusy
                ) {
                    Task { await runAppleAuth() }
                }

                MomentsAuthProviderButton(
                    title: "Tiếp tục với Google",
                    badge: .google,
                    faceColor: WordwayColors.surfaceElevated,
                    lipColor: WordwayColors.lipNeutral,
                    borderColor: WordwayColors.borderCrisp,
                    inkColor: WordwayColors.inkPrimary,
                    enabled: !isAuthBusy
                ) {
                    Task { await runGoogleAuth() }
                }

                MomentsAuthProviderButton(
                    title: "Tiếp tục bằng Email OTP",
                    badge: .emailOtp,
                    faceColor: showEmailOtpSection ? WordwayColors.surfaceTonal : WordwayColors.surfaceElevated,
                    lipColor: showEmailOtpSection ? WordwayColors.borderTonal : WordwayColors.lipNeutral,
                    borderColor: showEmailOtpSection ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp,
                    inkColor: WordwayColors.inkPrimary,
                    enabled: !isAuthBusy
                ) {
                    Task { await toggleEmailOtpSection() }
                }
            }

            if showEmailOtpSection {
                emailOtpInlineSection()
            }

            if isAuthBusy {
                Text("Đang xác thực tài khoản Moments...")
                    .font(WordwayFonts.labelChip)
                    .foregroundColor(WordwayColors.inkSecondary)
                    .frame(maxWidth: .infinity, alignment: .center)
            }
        }
    }

    @ViewBuilder
    private func emailOtpInlineSection() -> some View {
        let trimmedEmail = emailInput.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanedCode = otpCodeInput.trimmingCharacters(in: .whitespacesAndNewlines)
        let isSixDigitCode = cleanedCode.count == 6 && cleanedCode.allSatisfy(\.isNumber)

        VStack(alignment: .leading, spacing: 10) {
            WordwayTextField(
                label: "Địa chỉ email",
                placeholder: "ban@example.com",
                text: $emailInput,
                clearable: true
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
                    text: "Gửi lại mã sau \(otpCooldownSeconds)s",
                    compact: true,
                    enabled: false
                ) {}
                .monospacedDigit()
            } else {
                WordwaySecondaryButton(
                    text: activeOtpChallengeId == nil ? "Gửi mã 6 số" : "Gửi lại mã 6 số",
                    compact: true,
                    enabled: !isAuthBusy && !trimmedEmail.isEmpty
                ) {
                    Task { await runRequestEmailOtp() }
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
                Text("Chế độ thử nghiệm cục bộ: mã OTP mặc định là 123456.")
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.inkSecondary)
                    .monospacedDigit()
            }
            #endif

            if activeOtpChallengeId != nil {
                WordwayTextField(
                    label: "Mã xác thực 6 số",
                    placeholder: "123456",
                    text: $otpCodeInput,
                    clearable: true
                )

                if otpCooldownSeconds > 0 {
                    Text("Bạn có thể yêu cầu mã mới sau \(otpCooldownSeconds)s.")
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .monospacedDigit()
                }

                WordwayPrimaryButton(
                    text: authTab == .signUp ? "Xác nhận mã & tạo tài khoản" : "Xác nhận mã & đăng nhập",
                    icon: .check,
                    tone: .burntOrange,
                    enabled: !isAuthBusy && isSixDigitCode
                ) {
                    Task { await runSubmitEmailOtp() }
                }
            }
        }
        .padding(14)
        .background(WordwayColors.canvasCream)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
        )
    }

    @MainActor
    private func verifySignUpEligibilityIfNeeded() async -> Bool {
        guard authTab == .signUp else { return true }
        let eligibility = await store.validateMomentsSignUpEligibility(
            displayName: displayName,
            dateOfBirth: dateOfBirth,
            ageAttested16Plus: attested16Plus
        )
        switch eligibility {
        case .eligible:
            return true
        case .lockedUnder16(let messageVi):
            authErrorMessage = messageVi
            suggestedSwitchTab = nil
            return false
        case .invalidInput(let messageVi):
            authErrorMessage = messageVi
            suggestedSwitchTab = nil
            return false
        }
    }

    @MainActor
    private func toggleEmailOtpSection() async {
        guard !isAuthBusy else { return }
        authErrorMessage = nil
        suggestedSwitchTab = nil
        if showEmailOtpSection {
            showEmailOtpSection = false
            return
        }
        if authTab == .signUp {
            guard await verifySignUpEligibilityIfNeeded() else { return }
        }
        showEmailOtpSection = true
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
            let authOutcome: MomentsAuthOutcomeResult
            if authTab == .signUp {
                authOutcome = await store.createMomentsAccount(
                    provider: provider,
                    providerToken: idToken,
                    displayName: displayName,
                    dateOfBirth: dateOfBirth,
                    ageAttested16Plus: attested16Plus,
                    providerNonce: rawNonce
                )
            } else {
                authOutcome = await store.signInMomentsAccount(
                    provider: provider,
                    providerToken: idToken,
                    providerNonce: rawNonce
                )
            }
            handleMomentsAuthOutcome(authOutcome)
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
        let requestResult = await store.requestMomentsEmailOtp(email: trimmedEmail)
        switch requestResult {
        case .sent(let challengeId, _):
            activeOtpChallengeId = challengeId
            otpEmailSentTo = trimmedEmail
            otpStatusNotice = "Đã gửi mã 6 số tới \(trimmedEmail)."
            startOtpCooldown(seconds: 60)
        case .rateLimited(let retryAfterSeconds, let messageVi):
            authErrorMessage = messageVi
            startOtpCooldown(seconds: max(1, retryAfterSeconds ?? 60))
        case .failed(let messageVi):
            authErrorMessage = messageVi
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

        let encodedOtpToken = store.encodeMomentsEmailOtpToken(
            email: targetEmail,
            code: cleanedCode,
            challengeId: activeOtpChallengeId
        )

        let authOutcome: MomentsAuthOutcomeResult
        if authTab == .signUp {
            authOutcome = await store.createMomentsAccount(
                provider: .emailOtp,
                providerToken: encodedOtpToken,
                displayName: displayName,
                dateOfBirth: dateOfBirth,
                ageAttested16Plus: attested16Plus,
                providerNonce: nil
            )
        } else {
            authOutcome = await store.signInMomentsAccount(
                provider: .emailOtp,
                providerToken: encodedOtpToken,
                providerNonce: nil
            )
        }
        handleMomentsAuthOutcome(authOutcome)
    }

    @MainActor
    private func handleMomentsAuthOutcome(_ outcome: MomentsAuthOutcomeResult) {
        switch outcome {
        case .connected:
            authErrorMessage = nil
            suggestedSwitchTab = nil
            otpStatusNotice = nil
            otpCodeInput = ""
            activeOtpChallengeId = nil
            otpEmailSentTo = nil
            showEmailOtpSection = false
            otpCooldownTask?.cancel()
            otpCooldownTask = nil
            otpCooldownSeconds = 0
        case .accountNotFound(let messageVi):
            authErrorMessage = messageVi
            suggestedSwitchTab = .signUp
        case .accountAlreadyExists(let messageVi):
            authErrorMessage = messageVi
            suggestedSwitchTab = .signIn
        case .ageGateUnder16(let messageVi):
            authErrorMessage = messageVi
            suggestedSwitchTab = nil
        case .rateLimited(let retryAfterSeconds, let messageVi):
            authErrorMessage = messageVi
            suggestedSwitchTab = nil
            if let seconds = retryAfterSeconds, seconds > 0 {
                startOtpCooldown(seconds: seconds)
            }
        case .unauthorized(let messageVi), .failed(let messageVi):
            authErrorMessage = messageVi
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

private struct MomentsAuthTabBar: View {
    @Binding var selectedTab: MomentsAuthTab
    let onSelect: (MomentsAuthTab) -> Void

    var body: some View {
        HStack(spacing: 4) {
            ForEach(MomentsAuthTab.allCases, id: \.rawValue) { tab in
                let isSelected = tab == selectedTab
                Button {
                    WordwayHaptics.selection()
                    onSelect(tab)
                } label: {
                    ZStack(alignment: .top) {
                        if isSelected {
                            RoundedRectangle(cornerRadius: 14, style: .continuous)
                                .fill(WordwayColors.lipNeutral)
                                .frame(minHeight: 46)
                                .offset(y: 2)
                        }
                        Text(tab.titleVi)
                            .font(WordwayFonts.labelChip)
                            .foregroundColor(isSelected ? WordwayColors.actionOrangePrimary : WordwayColors.inkSecondary)
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                            .minimumScaleFactor(0.85)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 8)
                            .frame(maxWidth: .infinity, minHeight: 46)
                            .background(isSelected ? WordwayColors.surfaceElevated : Color.clear)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .stroke(isSelected ? WordwayColors.borderCrisp : .clear, lineWidth: 1.5)
                            )
                    }
                    .frame(minHeight: 48)
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            }
        }
        .padding(4)
        .background(WordwayColors.surfaceTrack)
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
        )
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
            MomentsAuthTactileButtonStyle(
                faceColor: resolvedFace,
                lipColor: resolvedLip,
                borderColor: resolvedBorder,
                inkColor: resolvedInk
            )
        )
        .disabled(!enabled)
    }
}

private struct MomentsAuthTactileButtonStyle: ButtonStyle {
    let faceColor: Color
    let lipColor: Color
    let borderColor: Color
    let inkColor: Color

    func makeBody(configuration: Configuration) -> some View {
        let pressY: CGFloat = configuration.isPressed ? 3 : 0
        ZStack(alignment: .top) {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(lipColor)
                .frame(height: 50)
                .offset(y: 4)
            configuration.label
                .foregroundColor(inkColor)
                .padding(.horizontal, 14)
                .frame(height: 50)
                .background(faceColor)
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .stroke(borderColor, lineWidth: 1.5)
                )
                .offset(y: pressY)
                .animation(.easeOut(duration: 0.08), value: configuration.isPressed)
        }
        .frame(height: 54)
    }
}

private struct MomentsAuthProviderBadge: View {
    let kind: MomentsAuthProviderBadgeKind
    let tint: Color

    var body: some View {
        Canvas { ctx, size in
            let w = size.width
            let h = size.height
            let stroke = StrokeStyle(lineWidth: 2.0, lineCap: .round, lineJoin: .round)

            switch kind {
            case .apple:
                var fruit = Path()
                fruit.move(to: CGPoint(x: w * 0.50, y: h * 0.34))
                fruit.addCurve(
                    to: CGPoint(x: w * 0.22, y: h * 0.58),
                    control1: CGPoint(x: w * 0.34, y: h * 0.28),
                    control2: CGPoint(x: w * 0.20, y: h * 0.42)
                )
                fruit.addCurve(
                    to: CGPoint(x: w * 0.42, y: h * 0.88),
                    control1: CGPoint(x: w * 0.22, y: h * 0.76),
                    control2: CGPoint(x: w * 0.34, y: h * 0.88)
                )
                fruit.addQuadCurve(
                    to: CGPoint(x: w * 0.58, y: h * 0.88),
                    control: CGPoint(x: w * 0.50, y: h * 0.83)
                )
                fruit.addCurve(
                    to: CGPoint(x: w * 0.78, y: h * 0.62),
                    control1: CGPoint(x: w * 0.68, y: h * 0.88),
                    control2: CGPoint(x: w * 0.76, y: h * 0.76)
                )
                fruit.addCurve(
                    to: CGPoint(x: w * 0.76, y: h * 0.40),
                    control1: CGPoint(x: w * 0.68, y: h * 0.56),
                    control2: CGPoint(x: w * 0.68, y: h * 0.44)
                )
                fruit.addCurve(
                    to: CGPoint(x: w * 0.50, y: h * 0.34),
                    control1: CGPoint(x: w * 0.68, y: h * 0.30),
                    control2: CGPoint(x: w * 0.58, y: h * 0.32)
                )
                fruit.closeSubpath()
                ctx.fill(fruit, with: .color(tint))

                var leaf = Path()
                leaf.move(to: CGPoint(x: w * 0.51, y: h * 0.28))
                leaf.addQuadCurve(
                    to: CGPoint(x: w * 0.64, y: h * 0.12),
                    control: CGPoint(x: w * 0.52, y: h * 0.14)
                )
                leaf.addQuadCurve(
                    to: CGPoint(x: w * 0.51, y: h * 0.28),
                    control: CGPoint(x: w * 0.64, y: h * 0.26)
                )
                ctx.fill(leaf, with: .color(tint))

            case .google:
                var arc = Path()
                arc.addArc(
                    center: CGPoint(x: w * 0.50, y: h * 0.50),
                    radius: w * 0.34,
                    startAngle: .degrees(320),
                    endAngle: .degrees(0),
                    clockwise: true
                )
                ctx.stroke(arc, with: .color(tint), style: stroke)
                var bar = Path()
                bar.move(to: CGPoint(x: w * 0.52, y: h * 0.50))
                bar.addLine(to: CGPoint(x: w * 0.84, y: h * 0.50))
                ctx.stroke(bar, with: .color(tint), style: stroke)

            case .emailOtp:
                let box = Path(
                    roundedRect: CGRect(x: w * 0.12, y: h * 0.22, width: w * 0.76, height: h * 0.56),
                    cornerRadius: w * 0.12
                )
                ctx.stroke(box, with: .color(tint), style: stroke)
                var flap = Path()
                flap.move(to: CGPoint(x: w * 0.16, y: h * 0.28))
                flap.addLine(to: CGPoint(x: w * 0.50, y: h * 0.54))
                flap.addLine(to: CGPoint(x: w * 0.84, y: h * 0.28))
                ctx.stroke(flap, with: .color(tint), style: stroke)
            }
        }
        .frame(width: 18, height: 18)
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
