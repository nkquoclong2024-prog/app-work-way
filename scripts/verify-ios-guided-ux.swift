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
        verifyCameraCapturePlanner()
        verifySoundResourceCatalog()
        print("iOS Guided UX onboarding, 3-style camera planner & sound catalog checks passed.")
    }

    private static func verifyOnboardingStepsAndDraft() {
        let expectedSteps: [IosOnboardingStep] = [
            .welcome,
            .language,
            .levelAndPersona,
            .dailyGoal,
            .permissions,
            .aiSetup,
        ]
        assertEqual(IosOnboardingStep.totalSteps, 6, "Onboarding totalSteps must be 6")
        assertEqual(IosOnboardingStep.allCases, expectedSteps, "Onboarding steps exact sequence")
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

        for (idx, step) in expectedSteps.enumerated() {
            assertEqual(step.stepNumber, idx + 1, "stepNumber for \(step)")
            assertAlmostEqual(
                step.progressFraction,
                Double(idx + 1) / 6.0,
                "progressFraction for \(step)"
            )
        }
        assertNil(IosOnboardingStep.welcome.previous, "welcome has no previous step")
        assertNil(IosOnboardingStep.aiSetup.next, "aiSetup has no next step")

        var draft = IosOnboardingDraft()
        assertEqual(draft.step, .welcome, "Initial step is welcome")
        assertEqual(draft.targetLanguage, .en, "Default target language is EN")
        assertEqual(draft.level, .a1, "Default level is A1")
        assertEqual(draft.persona, .buddy, "Default persona is BUDDY")
        assertEqual(draft.dailyGoalMinutes, 10, "Default daily goal is 10 minutes")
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

        // Walk forward via advance() across all 6 steps and clamp at aiSetup.
        draft = draft
            .selectingLanguage(.ja)
            .selectingLevel(.b1)
            .selectingPersona(.coach)
            .selectingDailyGoal(15)
        for expected in expectedSteps.dropFirst() {
            draft = draft.advance()
            assertEqual(draft.step, expected, "advance() reaches \(expected)")
            assertTrue(draft.canGoBack, "canGoBack true on \(expected)")
        }
        assertTrue(draft.isFinalStep, "aiSetup is final step")
        assertEqual(draft.advance().step, .aiSetup, "advance() clamps at aiSetup")

        // Walk backward via back() to welcome and clamp at welcome.
        for expected in expectedSteps.dropLast().reversed() {
            draft = draft.back()
            assertEqual(draft.step, expected, "back() reaches \(expected)")
        }
        assertFalse(draft.canGoBack, "canGoBack false back at welcome")
        assertEqual(draft.back().step, .welcome, "back() clamps at welcome")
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

        // Bottom nav bar hiding rule.
        assertFalse(
            IosCameraCapturePlanner.shouldHideBottomNavBar(
                isResultVisible: false,
                isTextComposerActive: false,
                isSheetOpen: false
            ),
            "Bottom nav stays visible on idle camera viewfinder"
        )
        assertTrue(
            IosCameraCapturePlanner.shouldHideBottomNavBar(
                isResultVisible: true,
                isTextComposerActive: false,
                isSheetOpen: false
            ),
            "Bottom nav hides when result overlay is visible"
        )
        assertTrue(
            IosCameraCapturePlanner.shouldHideBottomNavBar(
                isResultVisible: false,
                isTextComposerActive: true,
                isSheetOpen: false
            ),
            "Bottom nav hides when text composer is active"
        )
        assertTrue(
            IosCameraCapturePlanner.shouldHideBottomNavBar(
                isResultVisible: false,
                isTextComposerActive: false,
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
        assertTrue(IosSoundResourceCatalog.activeBgmVolume > 0.0, "Active BGM volume is positive")
        assertEqual(IosSoundResourceCatalog.silencedBgmVolume, 0.0, "Silenced BGM volume is 0.0")
    }
}
