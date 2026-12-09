import Foundation

private func fail(_ message: String) -> Never {
    fputs("FAIL: \(message)\n", stderr)
    exit(1)
}

private func assertEqual<T: Equatable>(_ actual: T, _ expected: T, _ label: String) {
    if actual != expected {
        fail("\(label): expected \(expected), got \(actual)")
    }
}

private func assertAlmostEqual(_ actual: Double, _ expected: Double, _ label: String) {
    if abs(actual - expected) > 1e-9 {
        fail("\(label): expected \(expected), got \(actual)")
    }
}

private func assertTrue(_ condition: Bool, _ label: String) {
    if !condition {
        fail(label)
    }
}

private func assertFalse(_ condition: Bool, _ label: String) {
    if condition {
        fail(label)
    }
}

private func assertNil<T>(_ value: T?, _ label: String) {
    if let value {
        fail("\(label): expected nil, got \(value)")
    }
}

@main
struct VerifyIosGuidedUx {
    static func main() {
        verifyOnboardingStepsAndDraft()
        verifyV1LanguagesAndProficiencyScales()
        verifyPreOnboardingAuthFlow()
        verifyCameraCapturePlanner()
        verifySoundResourceCatalog()
        verifyFibonacciSphereProjector()
        print("iOS Guided UX onboarding, v1.0 languages & native proficiency scales, pre-onboarding auth flow, 3-style camera planner, sound catalog & 3D Fibonacci sphere checks passed.")
    }

    private static func verifyOnboardingStepsAndDraft() {
        let offlineSteps: [IosOnboardingStep] = [
            .welcome,
            .language,
            .level,
            .persona,
            .dailyGoal,
            .permissions,
            .aiSetup,
        ]
        let momentsSteps: [IosOnboardingStep] = offlineSteps + [.accountChoice]

        assertEqual(
            IosOnboardingStep.steps(enableMoments: false),
            offlineSteps,
            "Onboarding steps with enableMoments == false must be 7 steps"
        )
        assertEqual(
            IosOnboardingStep.totalSteps(enableMoments: false),
            7,
            "Onboarding totalSteps(enableMoments: false) must be 7"
        )
        assertEqual(
            IosOnboardingStep.steps(enableMoments: true),
            momentsSteps,
            "Onboarding steps with enableMoments == true must be 8 steps ending with .accountChoice"
        )
        assertEqual(
            IosOnboardingStep.allCases,
            momentsSteps,
            "IosOnboardingStep.allCases must cover all 8 canonical steps"
        )
        assertEqual(
            IosOnboardingStep.totalSteps(enableMoments: true),
            8,
            "Onboarding totalSteps(enableMoments: true) must be 8"
        )
        assertEqual(
            IosOnboardingLanguage.allCases,
            [.en, .ja, .ko, .zh, .fr],
            "All 5 target languages present in typed enum"
        )
        assertEqual(
            IosOnboardingLevel.allCases,
            [.a1, .a2, .b1, .b2, .c1],
            "All 5 CEFR levels present in typed enum"
        )
        assertEqual(
            IosOnboardingPersona.allCases,
            [.buddy, .coach, .traveler],
            "All 3 tutor personas present in typed enum"
        )

        for (idx, step) in offlineSteps.enumerated() {
            assertEqual(step.stepNumber, idx + 1, "stepNumber for \(step)")
            assertAlmostEqual(
                step.progressFraction(enableMoments: false),
                Double(idx + 1) / 7.0,
                "progressFraction(enableMoments: false) for \(step)"
            )
        }
        for (idx, step) in momentsSteps.enumerated() {
            assertEqual(step.stepNumber, idx + 1, "stepNumber (Moments) for \(step)")
            assertAlmostEqual(
                step.progressFraction(enableMoments: true),
                Double(idx + 1) / 8.0,
                "progressFraction(enableMoments: true) for \(step)"
            )
        }

        assertNil(IosOnboardingStep.welcome.previous, "welcome has no previous step")
        assertNil(
            IosOnboardingStep.aiSetup.next(enableMoments: false),
            "aiSetup is terminal when enableMoments == false"
        )
        assertEqual(
            IosOnboardingStep.aiSetup.next(enableMoments: true),
            .accountChoice,
            "aiSetup advances to accountChoice when enableMoments == true"
        )
        assertNil(
            IosOnboardingStep.accountChoice.next(enableMoments: true),
            "accountChoice has no next step"
        )
        assertEqual(
            IosOnboardingStep.accountChoice.previous,
            .aiSetup,
            "accountChoice previous step is aiSetup"
        )

        var draft = IosOnboardingDraft()
        assertEqual(draft.step, .welcome, "Initial step is welcome")
        assertEqual(draft.targetLanguage, .en, "Default target language is EN")
        assertEqual(draft.level, .a1, "Default level is A1")
        assertEqual(draft.persona, .buddy, "Default persona is BUDDY")
        assertEqual(draft.dailyGoalMinutes, 10, "Default daily goal is 10 minutes")
        assertFalse(draft.enableMoments, "Default draft enableMoments is false")
        assertEqual(draft.totalSteps, 7, "Default draft totalSteps is 7")
        assertAlmostEqual(draft.progressFraction, 1.0 / 7.0, "Default welcome progressFraction is 1/7")
        assertFalse(draft.canGoBack, "Cannot go back from welcome")
        assertFalse(draft.isFinalStep, "Welcome is not final step")
        assertTrue(draft.canAdvance, "Welcome can advance")

        // Valid daily goal minutes (5/10/15/20) accepted; invalid values (7, 0, -5, 25) rejected.
        for validMinutes in [5, 10, 15, 20] {
            let updated = draft.selectingDailyGoal(validMinutes)
            assertEqual(updated.dailyGoalMinutes, validMinutes, "Accept valid daily goal \(validMinutes)")
            assertTrue(updated.isValidDailyGoal, "isValidDailyGoal true for \(validMinutes)")
        }
        for invalidMinutes in [7, 0, -5, 25] {
            let unchanged = draft.selectingDailyGoal(invalidMinutes)
            assertEqual(
                unchanged.dailyGoalMinutes,
                draft.dailyGoalMinutes,
                "selectingDailyGoal must reject \(invalidMinutes)"
            )
            let invalidDraft = IosOnboardingDraft(step: .dailyGoal, dailyGoalMinutes: invalidMinutes)
            assertFalse(invalidDraft.isValidDailyGoal, "isValidDailyGoal false for \(invalidMinutes)")
            assertFalse(invalidDraft.canAdvance, "canAdvance false on dailyGoal for \(invalidMinutes)")
            assertEqual(
                invalidDraft.advance().step,
                .dailyGoal,
                "advance() must block invalid dailyGoal \(invalidMinutes)"
            )
        }

        // Typed selections update draft cleanly.
        assertEqual(draft.selectingLanguage(.ja).targetLanguage, .ja, "Select typed language JA")
        assertEqual(draft.selectingLevel(.b2).level, .b2, "Select typed level B2")
        assertEqual(draft.selectingPersona(.traveler).persona, .traveler, "Select typed persona TRAVELER")

        let invalidFinal = IosOnboardingDraft(step: .aiSetup, dailyGoalMinutes: 7)
        assertFalse(invalidFinal.canAdvance, "Final step rejects invalid dailyGoalMinutes=7")
        let invalidAccountFinal = IosOnboardingDraft(
            step: .accountChoice,
            dailyGoalMinutes: 7,
            enableMoments: true
        )
        assertFalse(invalidAccountFinal.canAdvance, "accountChoice rejects invalid dailyGoalMinutes=7")

        // Walk forward via advance() across all 7 offline steps and clamp at aiSetup.
        draft = draft
            .selectingLanguage(.ja)
            .selectingLevel(.b1)
            .selectingPersona(.coach)
            .selectingDailyGoal(15)
        for (offset, expected) in offlineSteps.dropFirst().enumerated() {
            draft = draft.advance()
            assertEqual(draft.step, expected, "advance() reaches \(expected)")
            assertAlmostEqual(
                draft.progressFraction,
                Double(offset + 2) / 7.0,
                "draft.progressFraction on \(expected)"
            )
            assertTrue(draft.canGoBack, "canGoBack true on \(expected)")
        }
        assertTrue(draft.isFinalStep, "aiSetup is final step when enableMoments == false")
        assertEqual(draft.advance().step, .aiSetup, "advance() clamps at aiSetup when enableMoments == false")

        // Walk backward via back() to welcome and clamp at welcome.
        for expected in offlineSteps.dropLast().reversed() {
            draft = draft.back()
            assertEqual(draft.step, expected, "back() reaches \(expected)")
        }
        assertFalse(draft.canGoBack, "canGoBack false back at welcome")
        assertEqual(draft.back().step, .welcome, "back() clamps at welcome")

        // Walk forward via advance() across all 8 Moments-enabled steps and clamp at accountChoice.
        var momentsDraft = IosOnboardingDraft(enableMoments: true)
        assertEqual(momentsDraft.totalSteps, 8, "Moments-enabled draft totalSteps is 8")
        assertAlmostEqual(momentsDraft.progressFraction, 1.0 / 8.0, "Moments welcome progressFraction is 1/8")
        for (offset, expected) in momentsSteps.dropFirst().enumerated() {
            momentsDraft = momentsDraft.advance()
            assertEqual(momentsDraft.step, expected, "Moments advance() reaches \(expected)")
            assertAlmostEqual(
                momentsDraft.progressFraction,
                Double(offset + 2) / 8.0,
                "Moments draft.progressFraction on \(expected)"
            )
            if expected == .aiSetup {
                assertFalse(momentsDraft.isFinalStep, "aiSetup is not final when enableMoments == true")
            }
        }
        assertTrue(momentsDraft.isFinalStep, "accountChoice is final step when enableMoments == true")
        assertEqual(
            momentsDraft.advance().step,
            .accountChoice,
            "Moments advance() clamps at accountChoice"
        )
    }

    private static func verifyV1LanguagesAndProficiencyScales() {
        let supported = IosOnboardingLanguage.supportedV1Languages
        assertEqual(
            supported,
            [.en, .ja, .ko, .fr],
            "IosOnboardingLanguage.supportedV1Languages must contain strictly [.en, .ja, .ko, .fr] (ADR-0014)"
        )
        assertEqual(supported.count, 4, "supportedV1Languages must expose strictly 4 v1.0 languages")
        assertFalse(
            supported.contains(.zh),
            "supportedV1Languages must exclude unsupported .zh in v1.0 learner pickers (ADR-0014)"
        )

        let expectedScales: [(IosOnboardingLanguage, String, [(IosOnboardingLevel, String)])] = [
            (
                .en,
                "CEFR",
                [(.a1, "A1"), (.a2, "A2"), (.b1, "B1"), (.b2, "B2"), (.c1, "C1")]
            ),
            (
                .fr,
                "CEFR",
                [(.a1, "A1"), (.a2, "A2"), (.b1, "B1"), (.b2, "B2"), (.c1, "C1")]
            ),
            (
                .ja,
                "JLPT",
                [(.a1, "N5"), (.a2, "N4"), (.b1, "N3"), (.b2, "N2"), (.c1, "N1")]
            ),
            (
                .ko,
                "TOPIK",
                [(.a1, "TOPIK 1"), (.a2, "TOPIK 2"), (.b1, "TOPIK 3"), (.b2, "TOPIK 4"), (.c1, "TOPIK 5–6")]
            ),
        ]

        for (lang, expectedScaleName, expectedLevels) in expectedScales {
            assertEqual(
                IosProficiencyScale.levelScaleName(for: lang),
                expectedScaleName,
                "IosProficiencyScale.levelScaleName(for: \(lang))"
            )
            for (level, expectedCode) in expectedLevels {
                assertEqual(
                    IosProficiencyScale.levelCode(for: lang, level: level),
                    expectedCode,
                    "IosProficiencyScale.levelCode(for: \(lang), level: \(level))"
                )
                assertEqual(
                    level.nativeCode(for: lang),
                    expectedCode,
                    "IosOnboardingLevel.\(level).nativeCode(for: \(lang))"
                )
                assertEqual(
                    IosProficiencyScale.trackBadge(for: lang, level: level),
                    "\(lang.badgeText) · \(expectedCode)",
                    "IosProficiencyScale.trackBadge(for: \(lang), level: \(level))"
                )
                assertTrue(
                    level.titleVi(for: lang).hasPrefix("\(expectedCode) · "),
                    "IosOnboardingLevel.\(level).titleVi(for: \(lang)) must begin with '\(expectedCode) · '"
                )
            }
        }
    }

    private static func verifyCameraCapturePlanner() {
        // PHOTO gallery selection auto-infers immediately and exposes return-to-live-camera.
        let galleryPlan = IosCameraCapturePlanner.planGallerySelection()
        assertTrue(galleryPlan.shouldAutoInferImmediately, "Gallery selection auto-infers immediately")
        assertTrue(galleryPlan.shouldShowReturnToLiveCamera, "Gallery selection exposes return-to-live-camera")
        assertTrue(galleryPlan.shouldShowRecropAction, "Gallery selection exposes recrop action")
        assertTrue(galleryPlan.shouldSwitchToStaticBackdrop, "Gallery selection freezes static backdrop")

        // VOICE requires pre-speech live capture when no gallery photo is anchored.
        let voiceLivePlan = IosCameraCapturePlanner.planVoiceStart(
            hasAnchoredGalleryPhoto: false,
            isLiveCameraActive: true
        )
        assertTrue(
            voiceLivePlan.shouldCaptureLiveFrameBeforeAsr,
            "VOICE captures live frame before ASR when no gallery photo is anchored"
        )
        assertFalse(voiceLivePlan.shouldReuseAnchoredPhoto, "VOICE does not reuse absent photo")
        assertTrue(voiceLivePlan.shouldDuckBackgroundMusic, "VOICE ducks background music")

        let voiceGalleryPlan = IosCameraCapturePlanner.planVoiceStart(
            hasAnchoredGalleryPhoto: true,
            isLiveCameraActive: true
        )
        assertFalse(
            voiceGalleryPlan.shouldCaptureLiveFrameBeforeAsr,
            "VOICE skips live capture when gallery photo is already anchored"
        )
        assertTrue(voiceGalleryPlan.shouldReuseAnchoredPhoto, "VOICE reuses anchored gallery photo")
        assertTrue(voiceGalleryPlan.shouldDuckBackgroundMusic, "VOICE ducks background music with gallery photo")

        let voiceNoLivePlan = IosCameraCapturePlanner.planVoiceStart(
            hasAnchoredGalleryPhoto: false,
            isLiveCameraActive: false
        )
        assertFalse(voiceNoLivePlan.shouldCaptureLiveFrameBeforeAsr, "VOICE skips live capture when viewfinder inactive")

        // TEXT requires live capture when includePhoto == true and skips photo when detached.
        let textLiveWithPhoto = IosCameraCapturePlanner.planTextSubmission(
            question: "  Vật này tiếng Anh gọi là gì?  ",
            includePhoto: true,
            hasAnchoredPhoto: false,
            isLiveCameraActive: true
        )
        assertTrue(textLiveWithPhoto.canSubmit, "Non-blank TEXT question can submit")
        assertEqual(
            textLiveWithPhoto.normalizedQuestion,
            "Vật này tiếng Anh gọi là gì?",
            "TEXT trims question whitespace"
        )
        assertTrue(
            textLiveWithPhoto.shouldCaptureLiveFrameBeforeSubmit,
            "TEXT captures live frame before submit when includePhoto == true and no anchored photo"
        )
        assertTrue(textLiveWithPhoto.shouldAttachPhoto, "TEXT attaches photo when includePhoto == true")

        let textAnchoredWithPhoto = IosCameraCapturePlanner.planTextSubmission(
            question: "Đọc từ này thế nào?",
            includePhoto: true,
            hasAnchoredPhoto: true,
            isLiveCameraActive: true
        )
        assertTrue(textAnchoredWithPhoto.canSubmit, "TEXT with anchored photo submits")
        assertFalse(
            textAnchoredWithPhoto.shouldCaptureLiveFrameBeforeSubmit,
            "TEXT reuses anchored photo instead of recapping live frame"
        )
        assertTrue(textAnchoredWithPhoto.shouldAttachPhoto, "TEXT attaches anchored photo")

        let textDetached = IosCameraCapturePlanner.planTextSubmission(
            question: "Đặt 1 câu với từ coffee",
            includePhoto: false,
            hasAnchoredPhoto: false,
            isLiveCameraActive: true
        )
        assertTrue(textDetached.canSubmit, "Detached TEXT question submits")
        assertFalse(
            textDetached.shouldCaptureLiveFrameBeforeSubmit,
            "Detached TEXT skips live frame capture"
        )
        assertFalse(textDetached.shouldAttachPhoto, "Detached TEXT sends no photo")

        for blank in ["", "   ", "\n\t  "] {
            let blankPlan = IosCameraCapturePlanner.planTextSubmission(
                question: blank,
                includePhoto: true,
                hasAnchoredPhoto: false,
                isLiveCameraActive: true
            )
            assertFalse(blankPlan.canSubmit, "TEXT rejects blank question '\(blank)'")
            assertEqual(blankPlan.normalizedQuestion, "", "Blank TEXT produces empty normalizedQuestion")
            assertFalse(blankPlan.shouldCaptureLiveFrameBeforeSubmit, "Blank TEXT never captures frame")
            assertFalse(blankPlan.shouldAttachPhoto, "Blank TEXT never attaches photo")
        }

        // Bottom nav bar hiding rule (stays visible on idle viewfinder and unfocused Nhập composer).
        assertFalse(
            IosCameraCapturePlanner.shouldHideBottomNavBar(
                isResultVisible: false,
                isKeyboardVisible: false,
                isSheetOpen: false
            ),
            "Bottom nav stays visible when result, keyboard, and sheet are all inactive"
        )
        assertFalse(
            IosCameraCapturePlanner.shouldHideBottomNavBar(
                isResultVisible: false,
                isSheetOpen: false
            ),
            "Bottom nav stays visible when isKeyboardVisible defaults to false (unfocused AskInputStyle.text)"
        )
        assertTrue(
            IosCameraCapturePlanner.shouldHideBottomNavBar(
                isResultVisible: true,
                isKeyboardVisible: false,
                isSheetOpen: false
            ),
            "Bottom nav hides when result overlay is visible"
        )
        assertTrue(
            IosCameraCapturePlanner.shouldHideBottomNavBar(
                isResultVisible: false,
                isKeyboardVisible: true,
                isSheetOpen: false
            ),
            "Bottom nav hides when keyboard is visible"
        )
        assertTrue(
            IosCameraCapturePlanner.shouldHideBottomNavBar(
                isResultVisible: false,
                isKeyboardVisible: false,
                isSheetOpen: true
            ),
            "Bottom nav hides when modal sheet is open"
        )

        // Z-order camera permission occlusion guard.
        assertTrue(
            IosCameraCapturePlanner.shouldShowOfflineModelSetupCard(
                isOfflineCoreReady: false,
                isOfflineProcessing: true,
                isCameraPermissionBlocked: false
            ),
            "Offline setup card shows when offline core not ready and camera permission not blocked"
        )
        assertFalse(
            IosCameraCapturePlanner.shouldShowOfflineModelSetupCard(
                isOfflineCoreReady: false,
                isOfflineProcessing: true,
                isCameraPermissionBlocked: true
            ),
            "Offline setup card MUST NOT occlude camera permission CTA when permission is blocked"
        )
        assertFalse(
            IosCameraCapturePlanner.shouldShowOfflineModelSetupCard(
                isOfflineCoreReady: true,
                isOfflineProcessing: true,
                isCameraPermissionBlocked: false
            ),
            "Offline setup card hides when offline core is ready"
        )
        assertFalse(
            IosCameraCapturePlanner.shouldShowOfflineModelSetupCard(
                isOfflineCoreReady: false,
                isOfflineProcessing: false,
                isCameraPermissionBlocked: false
            ),
            "Offline setup card hides when Cloud processing is selected"
        )
        assertFalse(
            IosCameraCapturePlanner.shouldShowOfflineModelSetupCard(
                isOfflineCoreReady: false,
                isOfflineProcessing: true,
                isCameraPermissionBlocked: false,
                isTextInputStyle: true
            ),
            "Offline setup card hides in Nhập (AskInputStyle.text) so viewfinder reticle stays visible"
        )
    }

    private static func verifyPreOnboardingAuthFlow() {
        let defaultFlow = IosPreOnboardingAuthFlow()
        assertFalse(defaultFlow.isAuthOverlayPresented, "Default pre-onboarding auth flow hides overlay")
        assertEqual(defaultFlow.draft, IosOnboardingDraft(), "Default pre-onboarding auth flow starts with default draft")

        let welcomeDraft = IosOnboardingDraft(
            step: .welcome,
            targetLanguage: .ko,
            level: .b1,
            persona: .coach,
            dailyGoalMinutes: 15,
            enableMoments: true
        )
        let openedFromWelcome = IosPreOnboardingAuthFlow(draft: welcomeDraft).openAuthOverlay()
        assertTrue(openedFromWelcome.isAuthOverlayPresented, "openAuthOverlay sets isAuthOverlayPresented true from welcome")
        assertEqual(openedFromWelcome.draft, welcomeDraft, "openAuthOverlay preserves welcome step and all draft selections")

        let dismissedToWelcome = openedFromWelcome.dismissAuthOverlay()
        assertFalse(dismissedToWelcome.isAuthOverlayPresented, "dismissAuthOverlay sets isAuthOverlayPresented false")
        assertEqual(dismissedToWelcome.draft, welcomeDraft, "dismissAuthOverlay restores exact welcome step and draft")

        let accountChoiceDraft = IosOnboardingDraft(
            step: .accountChoice,
            targetLanguage: .ja,
            level: .b2,
            persona: .traveler,
            dailyGoalMinutes: 20,
            enableMoments: true
        )
        let openedFromChoice = IosPreOnboardingAuthFlow(draft: accountChoiceDraft)
            .openAuthOverlay()
            .openAuthOverlay()
        assertTrue(openedFromChoice.isAuthOverlayPresented, "openAuthOverlay is idempotent and stays presented")
        assertEqual(openedFromChoice.draft.step, .accountChoice, "openAuthOverlay preserves .accountChoice step")
        assertEqual(openedFromChoice.draft.targetLanguage, .ja, "openAuthOverlay preserves targetLanguage")
        assertEqual(openedFromChoice.draft.level, .b2, "openAuthOverlay preserves level")
        assertEqual(openedFromChoice.draft.persona, .traveler, "openAuthOverlay preserves persona")
        assertEqual(openedFromChoice.draft.dailyGoalMinutes, 20, "openAuthOverlay preserves dailyGoalMinutes")

        let dismissedToChoice = openedFromChoice.dismissAuthOverlay().dismissAuthOverlay()
        assertFalse(dismissedToChoice.isAuthOverlayPresented, "dismissAuthOverlay is idempotent and clears overlay")
        assertEqual(dismissedToChoice.draft, accountChoiceDraft, "dismissAuthOverlay keeps exact accountChoice draft intact")
    }

    private static func verifySoundResourceCatalog() {
        let expectedFilenames = [
            "ww_tap.wav",
            "ww_correct_1.wav",
            "ww_correct_2.wav",
            "ww_correct_3.wav",
            "ww_wrong_soft.wav",
            "ww_card_saved.wav",
            "ww_onboarding_welcome.wav",
            "ww_lesson_fanfare.wav",
            "ww_upbeat_bgm_loop.wav",
        ]
        assertEqual(
            IosSoundResourceCatalog.expectedFilenames,
            expectedFilenames,
            "All 9 expected WAV filenames match catalog"
        )
        assertEqual(IosSoundCueResource.allCases.count, 8, "8 discrete SFX/fanfare cues")
        let derivedFilenames = Set(
            IosSoundCueResource.allCases.map { "\($0.rawValue).\(IosSoundResourceCatalog.audioFileExtension)" }
                + ["\(IosSoundResourceCatalog.bgmResourceName).\(IosSoundResourceCatalog.audioFileExtension)"]
        )
        assertEqual(
            derivedFilenames,
            Set(expectedFilenames),
            "Sound cue enum + BGM resource cover all 9 expected WAV files"
        )
        let normalVolume = IosSoundResourceCatalog.activeBgmVolume
        let duckedVolume = IosSoundResourceCatalog.duckedBgmVolume
        assertTrue(
            normalVolume > 0.0 && normalVolume <= 1.0,
            "Active BGM volume must be audible within (0, 1]"
        )
        assertTrue(
            duckedVolume > 0.0 && duckedVolume < normalVolume,
            "Ducked BGM volume must stay audible below active BGM volume"
        )
        let duckRatio = duckedVolume / normalVolume
        assertTrue(
            (Float(0.15)...Float(0.25)).contains(duckRatio),
            "Soft TTS ducking ratio must stay near 20% of active BGM volume (got \(duckRatio))"
        )
        assertTrue(
            IosSoundResourceCatalog.bgmDuckFadeDurationSeconds > 0.0,
            "BGM duck fade duration is positive"
        )
    }

    private static func verifyFibonacciSphereProjector() {
        assertEqual(
            IosFibonacciSphereProjector.defaultPointCount,
            144,
            "IosFibonacciSphereProjector.defaultPointCount must be 144 (ADR-0014)"
        )
        let unitPoints = IosFibonacciSphereProjector.unitPoints()
        assertEqual(
            unitPoints.count,
            144,
            "IosFibonacciSphereProjector.unitPoints() default count must match 144 (got \(unitPoints.count))"
        )
        assertTrue(
            IosFibonacciSphereProjector.unitPoints(count: 0).isEmpty,
            "unitPoints(count: 0) returns empty array"
        )
        for (expectedIdx, pt) in unitPoints.enumerated() {
            assertEqual(pt.index, expectedIdx, "Sphere unit point index \(expectedIdx)")
            let norm = sqrt(pt.x * pt.x + pt.y * pt.y + pt.z * pt.z)
            assertTrue(
                abs(norm - 1.0) < 1e-6,
                "Sphere unit point \(expectedIdx) must have unit norm ~1.0 (got \(norm))"
            )
            assertTrue(
                (0.0...1.0).contains(pt.colorPhase),
                "Sphere unit point \(expectedIdx) colorPhase within [0, 1]"
            )
        }

        assertTrue(
            IosFibonacciSphereProjector.project(
                unitPoints: unitPoints,
                centerX: 120.0,
                centerY: 120.0,
                sphereRadius: 0.0,
                elapsedSeconds: 0.0
            ).isEmpty,
            "project(...) returns empty array when sphereRadius <= 0"
        )

        let projectedT0 = IosFibonacciSphereProjector.project(
            unitPoints: unitPoints,
            centerX: 120.0,
            centerY: 120.0,
            sphereRadius: 92.0,
            elapsedSeconds: 0.0,
            animateMotion: true
        )
        let projectedT1 = IosFibonacciSphereProjector.project(
            unitPoints: unitPoints,
            centerX: 120.0,
            centerY: 120.0,
            sphereRadius: 92.0,
            elapsedSeconds: 1.35,
            animateMotion: true
        )
        assertEqual(projectedT0.count, unitPoints.count, "Animated projection preserves point count")
        assertEqual(projectedT1.count, unitPoints.count, "Animated projection at t=1.35s preserves point count")

        for idx in 1..<projectedT0.count {
            assertTrue(
                projectedT0[idx - 1].depth <= projectedT0[idx].depth,
                "Projected dots must be sorted strictly back-to-front by depth"
            )
        }
        guard let backDot = projectedT0.first, let frontDot = projectedT0.last else {
            fail("Projected sphere dots must not be empty")
        }
        assertTrue(
            (0.0...1.0).contains(backDot.depth) && (0.0...1.0).contains(frontDot.depth),
            "Projected dot depths stay normalized in [0, 1]"
        )
        assertTrue(
            frontDot.depth > backDot.depth,
            "Front dot depth exceeds back dot depth"
        )
        assertTrue(
            frontDot.radius > backDot.radius,
            "Front sphere dot must render larger than back dot"
        )
        assertTrue(
            frontDot.alpha > backDot.alpha,
            "Front sphere dot must render brighter than back dot"
        )

        // Animated rotation & breathing wave must visibly move projected coordinates over time.
        var maxDelta = 0.0
        for idx in 0..<projectedT0.count {
            let dx = projectedT1[idx].x - projectedT0[idx].x
            let dy = projectedT1[idx].y - projectedT0[idx].y
            maxDelta = max(maxDelta, hypot(dx, dy))
        }
        assertTrue(
            maxDelta > 1.0,
            "Animated rotation must change projected coordinates over time (maxDelta=\(maxDelta))"
        )

        // Reduce Motion must produce strictly time-invariant projections while keeping 3D depth shading.
        let reducedT0 = IosFibonacciSphereProjector.project(
            unitPoints: unitPoints,
            centerX: 120.0,
            centerY: 120.0,
            sphereRadius: 92.0,
            elapsedSeconds: 0.0,
            animateMotion: false
        )
        let reducedT1 = IosFibonacciSphereProjector.project(
            unitPoints: unitPoints,
            centerX: 120.0,
            centerY: 120.0,
            sphereRadius: 92.0,
            elapsedSeconds: 4.25,
            animateMotion: false
        )
        assertEqual(
            reducedT0,
            reducedT1,
            "Reduce Motion (animateMotion: false) projection must be strictly time-invariant"
        )
        guard let reducedBack = reducedT0.first, let reducedFront = reducedT0.last else {
            fail("Reduce Motion projected dots must not be empty")
        }
        assertTrue(
            reducedFront.radius > reducedBack.radius && reducedFront.alpha > reducedBack.alpha,
            "Reduce Motion projection preserves front-larger/front-brighter depth shading"
        )
    }
}
