package com.wordway.android.ui

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.shared.core.Level
import com.wordway.shared.core.OnboardingCompletionOutcome
import com.wordway.shared.core.Persona
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.SoundEffectsPort
import com.wordway.shared.db.WordwayDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OnboardingFlowReducerTest {
    private class RecordingSoundEffectsPort : SoundEffectsPort {
        val playedCues = mutableListOf<SoundCue>()
        val bgmStates = mutableListOf<Boolean>()
        val duckStates = mutableListOf<Boolean>()
        var stoppedAll: Boolean = false

        override fun playEffect(cue: SoundCue) {
            playedCues += cue
        }

        override fun setBackgroundMusicPlaying(playing: Boolean): Boolean {
            bgmStates += playing
            return true
        }

        override fun duckBackgroundMusic(ducked: Boolean) {
            duckStates += ducked
        }

        override fun stopAll() {
            stoppedAll = true
        }
    }

    private fun withFreshCore(
        soundPort: SoundEffectsPort = RecordingSoundEffectsPort(),
        block: (WordwayCore) -> Unit,
    ) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        WordwayDatabase.Schema.create(driver)
        val core = WordwayCore(driver = driver, soundEffectsPort = soundPort)
        try {
            block(core)
        } finally {
            core.close()
            driver.close()
        }
    }

    @Test
    fun navigatesCleanlyAcrossSplitLevelPersonaAndConditionalAccountChoiceSteps() {
        // 1. With enableMoments = true -> 8 steps ending on ACCOUNT_CHOICE
        var state = OnboardingDraftState(enableMoments = true)
        assertEquals(OnboardingStep.WELCOME, state.currentStep)
        assertFalse(state.canGoBack)
        assertFalse(state.isFinalStep)
        assertEquals(1, state.stepNumber)
        assertEquals(8, state.totalSteps)

        // Going back from step 1 stays on step 1
        assertEquals(OnboardingStep.WELCOME, OnboardingFlowReducer.previousStep(state).currentStep)

        val expectedMomentsOrder =
            listOf(
                OnboardingStep.WELCOME,
                OnboardingStep.LANGUAGE,
                OnboardingStep.LEVEL,
                OnboardingStep.PERSONA,
                OnboardingStep.DAILY_GOAL,
                OnboardingStep.PERMISSIONS,
                OnboardingStep.AI_SETUP,
                OnboardingStep.ACCOUNT_CHOICE,
            )
        expectedMomentsOrder.forEachIndexed { idx, expected ->
            assertEquals(expected, state.currentStep)
            assertEquals(idx + 1, state.stepNumber)
            if (idx < expectedMomentsOrder.lastIndex) {
                assertFalse(state.isFinalStep)
                state = OnboardingFlowReducer.nextStep(state)
            }
        }
        assertTrue(state.isFinalStep)
        assertTrue(state.canGoBack)
        assertEquals(1f, state.progressFraction)

        // Advancing past final step stays on ACCOUNT_CHOICE
        assertEquals(OnboardingStep.ACCOUNT_CHOICE, OnboardingFlowReducer.nextStep(state).currentStep)

        // Stepping back twice returns to PERMISSIONS, and skipping permissions jumps directly to AI_SETUP
        state = OnboardingFlowReducer.previousStep(OnboardingFlowReducer.previousStep(state))
        assertEquals(OnboardingStep.PERMISSIONS, state.currentStep)
        state = OnboardingFlowReducer.skipPermissions(state)
        assertTrue(state.permissionsSkipped)
        assertEquals(OnboardingStep.AI_SETUP, state.currentStep)
        assertFalse(state.isFinalStep)

        // 2. With enableMoments = false -> 7 steps ending on AI_SETUP (skips ACCOUNT_CHOICE)
        var offlineOnlyState = OnboardingDraftState(enableMoments = false)
        val expectedOfflineOrder =
            listOf(
                OnboardingStep.WELCOME,
                OnboardingStep.LANGUAGE,
                OnboardingStep.LEVEL,
                OnboardingStep.PERSONA,
                OnboardingStep.DAILY_GOAL,
                OnboardingStep.PERMISSIONS,
                OnboardingStep.AI_SETUP,
            )
        assertEquals(7, offlineOnlyState.totalSteps)
        expectedOfflineOrder.forEachIndexed { idx, expected ->
            assertEquals(expected, offlineOnlyState.currentStep)
            assertEquals(idx + 1, offlineOnlyState.stepNumber)
            if (idx < expectedOfflineOrder.lastIndex) {
                assertFalse(offlineOnlyState.isFinalStep)
                offlineOnlyState = OnboardingFlowReducer.nextStep(offlineOnlyState)
            }
        }
        assertTrue(offlineOnlyState.isFinalStep)
        assertEquals(OnboardingStep.AI_SETUP, OnboardingFlowReducer.nextStep(offlineOnlyState).currentStep)
    }

    @Test
    fun updatesSelectionsAndRejectsInvalidDailyGoalMinutes() {
        var state = OnboardingDraftState()
        assertEquals(TargetLanguage.EN, state.selectedLanguage)
        assertEquals(Level.A1, state.selectedLevel)
        assertEquals(Persona.BUDDY, state.selectedPersona)
        assertEquals(10, state.dailyGoalMinutes)

        state = OnboardingFlowReducer.selectLanguage(state, TargetLanguage.JA)
        state = OnboardingFlowReducer.selectLevel(state, Level.B1)
        state = OnboardingFlowReducer.selectPersona(state, Persona.COACH)
        state = OnboardingFlowReducer.selectDailyGoal(state, 15)
        state = OnboardingFlowReducer.updatePermissions(state, cameraGranted = true, micGranted = false)

        assertEquals(TargetLanguage.JA, state.selectedLanguage)
        assertEquals(Level.B1, state.selectedLevel)
        assertEquals(Persona.COACH, state.selectedPersona)
        assertEquals(15, state.dailyGoalMinutes)
        assertTrue(state.cameraPermissionGranted)
        assertFalse(state.micPermissionGranted)

        // Invalid daily goal minutes are ignored safely
        val unchanged = OnboardingFlowReducer.selectDailyGoal(state, 7)
        assertEquals(15, unchanged.dailyGoalMinutes)
    }

    @Test
    fun completingOnboardingPersistsTrackPrefsStopsBgmAndPlaysFanfare() {
        val soundPort = RecordingSoundEffectsPort()
        withFreshCore(soundPort = soundPort) { core ->
            assertFalse(core.learner.state.value.learner.onboardingCompleted)
            assertNull(core.learner.activeTrack())

            // Simulate welcome step BGM activation
            core.setBackgroundMusicActive(true)
            assertEquals(listOf(true), soundPort.bgmStates)

            var draft = OnboardingDraftState()
            draft = OnboardingFlowReducer.selectLanguage(draft, TargetLanguage.KO)
            draft = OnboardingFlowReducer.selectLevel(draft, Level.B2)
            draft = OnboardingFlowReducer.selectPersona(draft, Persona.TRAVELER)
            draft = OnboardingFlowReducer.selectDailyGoal(draft, 20)

            val outcome = OnboardingFlowReducer.complete(core = core, draft = draft)
            val completed = assertIs<OnboardingCompletionOutcome.Completed>(outcome)

            assertTrue(completed.learner.onboardingCompleted)
            assertEquals(TargetLanguage.KO, completed.track.targetLanguage)
            assertEquals(Level.B2, completed.track.level)
            assertEquals(Persona.TRAVELER, completed.learner.persona)
            assertEquals(20, completed.learner.dailyGoalMinutes)

            // Verify persisted in LearnerSlice
            val slice = core.learner.state.value
            assertTrue(slice.learner.onboardingCompleted)
            assertEquals(completed.track.id, slice.activeTrack?.id)
            assertEquals(TargetLanguage.KO, slice.activeTrack?.targetLanguage)
            assertEquals(Level.B2, slice.activeTrack?.level)

            // Verify BGM stopped and completion fanfare played
            assertEquals(listOf(true, false), soundPort.bgmStates)
            assertTrue(SoundCue.LESSON_FANFARE in soundPort.playedCues)
        }
    }

    @Test
    fun preOnboardingAuthOverlayPreservesDraftOnBackAndCompletesOnlyAfterAuthSucceeds() {
        withFreshCore { core ->
            // 1. Step 1 (WELCOME): opening pre-onboarding auth does NOT complete onboarding
            var step1Draft = OnboardingDraftState(enableMoments = true)
            step1Draft = OnboardingFlowReducer.openPreOnboardingAuth(step1Draft)
            assertTrue(step1Draft.showPreOnboardingAuth)
            assertFalse(core.learner.state.value.learner.onboardingCompleted)
            assertNull(core.learner.activeTrack())

            // Pressing Back restores Step 1 untouched
            step1Draft = OnboardingFlowReducer.dismissPreOnboardingAuth(step1Draft)
            assertFalse(step1Draft.showPreOnboardingAuth)
            assertEquals(OnboardingStep.WELCOME, step1Draft.currentStep)
            assertFalse(core.learner.state.value.learner.onboardingCompleted)

            // 2. Step 8 (ACCOUNT_CHOICE): customize draft, open auth, press Back -> exact step & draft preserved!
            var draft = OnboardingDraftState(enableMoments = true)
            draft = OnboardingFlowReducer.selectLanguage(draft, TargetLanguage.JA)
            draft = OnboardingFlowReducer.selectLevel(draft, Level.B2)
            draft = OnboardingFlowReducer.selectPersona(draft, Persona.COACH)
            draft = OnboardingFlowReducer.selectDailyGoal(draft, 15)
            while (draft.currentStep != OnboardingStep.ACCOUNT_CHOICE) {
                draft = OnboardingFlowReducer.nextStep(draft)
            }
            assertEquals(OnboardingStep.ACCOUNT_CHOICE, draft.currentStep)

            draft = OnboardingFlowReducer.openPreOnboardingAuth(draft)
            assertTrue(draft.showPreOnboardingAuth)
            assertFalse(
                core.learner.state.value.learner.onboardingCompleted,
                "Opening Moments auth from Step 8 must NOT call completeOnboarding before auth succeeds",
            )

            draft = OnboardingFlowReducer.dismissPreOnboardingAuth(draft)
            assertFalse(draft.showPreOnboardingAuth)
            assertEquals(OnboardingStep.ACCOUNT_CHOICE, draft.currentStep)
            assertEquals(TargetLanguage.JA, draft.selectedLanguage)
            assertEquals(Level.B2, draft.selectedLevel)
            assertEquals(Persona.COACH, draft.selectedPersona)
            assertEquals(15, draft.dailyGoalMinutes)
            assertFalse(core.learner.state.value.learner.onboardingCompleted)

            // 3. When auth actually succeeds, completeAfterPreOnboardingAuth commits the preserved draft!
            draft = OnboardingFlowReducer.openPreOnboardingAuth(draft)
            val outcome = OnboardingFlowReducer.completeAfterPreOnboardingAuth(core = core, draft = draft)
            val completed = assertIs<OnboardingCompletionOutcome.Completed>(outcome)
            assertTrue(completed.learner.onboardingCompleted)
            assertEquals(TargetLanguage.JA, completed.track.targetLanguage)
            assertEquals(Level.B2, completed.track.level)
            assertEquals(Persona.COACH, completed.learner.persona)
            assertEquals(15, completed.learner.dailyGoalMinutes)

            // 4. With enableMoments = false, openPreOnboardingAuth is safely ignored
            val disabledDraft = OnboardingFlowReducer.openPreOnboardingAuth(OnboardingDraftState(enableMoments = false))
            assertFalse(disabledDraft.showPreOnboardingAuth)
        }
    }

    @Test
    fun onboardingAiSetupRecommendsStrictlyOneTtsAndOneAsrPackPerTargetLanguage() {
        withFreshCore { core ->
            assertEquals(
                listOf(
                    ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                ),
                core.modelPacks.onboardingSpeechPackIds(TargetLanguage.EN),
            )
            listOf(TargetLanguage.JA, TargetLanguage.KO, TargetLanguage.FR).forEach { target ->
                assertEquals(
                    listOf(
                        ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                        ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
                    ),
                    core.modelPacks.onboardingSpeechPackIds(target),
                )
            }
            assertEquals(
                listOf(ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID),
                core.modelPacks.onboardingSpeechPackIds(TargetLanguage.ZH),
            )
            assertEquals(
                ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
                core.modelPacks.optionalOnboardingAsrPackId(TargetLanguage.EN),
            )
            listOf(TargetLanguage.JA, TargetLanguage.KO, TargetLanguage.FR, TargetLanguage.ZH).forEach { target ->
                assertEquals(null, core.modelPacks.optionalOnboardingAsrPackId(target))
            }
        }
    }
}
