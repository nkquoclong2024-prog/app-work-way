package com.wordway.android.ui

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.db.WordwayDatabase
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CloudConsentGateTest {
    private fun withCore(block: (WordwayCore) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        WordwayDatabase.Schema.create(driver)
        val core = WordwayCore(driver = driver)
        try {
            block(core)
        } finally {
            core.close()
            driver.close()
        }
    }

    @Test
    fun `requestCloudProcessing opens disclosure dialog without granting consent on first tap`() =
        withCore { core ->
            assertFalse(core.learner.state.value.isCloudConsentActive)
            assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)

            val errors = mutableListOf<String>()
            val outcome = CloudConsentGate.requestCloudProcessing(core = core, onError = { errors.add(it) })

            assertEquals(CloudFallbackRequestOutcome.SHOW_DISCLOSURE_DIALOG, outcome)
            assertFalse(
                core.learner.state.value.isCloudConsentActive,
                "First tap must never silently grant ConsentType.CLOUD_PROCESSING",
            )
            assertEquals(
                ProcessingMode.OFFLINE,
                core.learner.state.value.processingMode,
                "ProcessingMode must stay OFFLINE until learner confirms disclosure",
            )
            assertTrue(errors.isEmpty())
        }

    @Test
    fun `confirmDisclosureAndEnableCloud records consent and switches to Cloud mode`() =
        withCore { core ->
            val errors = mutableListOf<String>()
            val enabled = CloudConsentGate.confirmDisclosureAndEnableCloud(core = core, onError = { errors.add(it) })

            assertTrue(enabled)
            assertTrue(core.learner.state.value.isCloudConsentActive)
            assertEquals(ProcessingMode.CLOUD, core.learner.state.value.processingMode)
            assertTrue(errors.isEmpty())

            // Returning to OFFLINE keeps consent active, so a subsequent Cloud tap switches directly
            core.learner.setProcessingMode(ProcessingMode.OFFLINE)
            assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)

            val repeatOutcome = CloudConsentGate.requestCloudProcessing(core = core, onError = { errors.add(it) })
            assertEquals(CloudFallbackRequestOutcome.SWITCHED_TO_CLOUD, repeatOutcome)
            assertEquals(ProcessingMode.CLOUD, core.learner.state.value.processingMode)
        }

    @Test
    fun `withdrawing Cloud consent requires disclosure dialog again on next Cloud tap`() =
        withCore { core ->
            assertTrue(CloudConsentGate.confirmDisclosureAndEnableCloud(core = core))
            assertEquals(ProcessingMode.CLOUD, core.learner.state.value.processingMode)

            runBlocking {
                core.learner.withdrawCloudConsent()
            }
            assertFalse(core.learner.state.value.isCloudConsentActive)
            assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)

            val outcomeAfterWithdraw = CloudConsentGate.requestCloudProcessing(core = core)
            assertEquals(CloudFallbackRequestOutcome.SHOW_DISCLOSURE_DIALOG, outcomeAfterWithdraw)
            assertFalse(core.learner.state.value.isCloudConsentActive)
            assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)
        }
}
