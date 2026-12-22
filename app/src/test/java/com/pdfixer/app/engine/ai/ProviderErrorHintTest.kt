package com.pdfixer.app.engine.ai

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderErrorHintTest {

    @Test
    fun openRouterRoutingErrorExplainsPrivacyAndModel() {
        val hint = providerErrorHint(
            503,
            "{\"error\":{\"message\":\"No available model provider that meets your routing requirements.\"}}",
        )
        assertNotNull(hint)
        assertTrue(hint!!.contains("vision model"))
        assertTrue(hint.contains("free-endpoint"))
    }

    @Test
    fun nvidiaSafetyScreeningErrorExplainsProviderProblem() {
        val hint = providerErrorHint(
            503,
            "{\"error\":{\"message\":\"Content safety screening is temporarily unavailable\"}}",
        )
        assertNotNull(hint)
        assertTrue(hint!!.contains("provider problem"))
    }

    @Test
    fun ordinaryOverloadHasNoSpecialHint() {
        assertNull(providerErrorHint(503, "{\"error\":{\"message\":\"Service Unavailable\"}}"))
        assertNull(providerErrorHint(503, ""))
    }

    @Test
    fun routingTextOnAnotherCodeHasNoFiveZeroThreeHint() {
        assertNull(providerErrorHint(429, "No available model provider that meets your routing requirements."))
        assertNull(providerErrorHint(400, "Content safety screening is temporarily unavailable"))
    }
}
