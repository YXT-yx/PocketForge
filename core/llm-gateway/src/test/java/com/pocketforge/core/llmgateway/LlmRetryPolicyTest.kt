package com.pocketforge.core.llmgateway

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LlmRetryPolicyTest {

    @Test
    fun permanentAuthAndOverflowErrorsDoNotRetry() {
        val nonRetryable = listOf(
            IllegalStateException("HTTP 400: maximum context length exceeded"),
            IllegalStateException("HTTP 401: invalid_api_key"),
            IllegalStateException("HTTP 403: forbidden"),
            IllegalStateException("Claude HTTP 404: model not found"),
            IllegalStateException("context_length_exceeded")
        )
        for (err in nonRetryable) {
            assertFalse("Should not retry: ${err.message}", MultiProviderLlmClient.isRetryableError(err))
        }
    }

    @Test
    fun transientRateLimitServerAndNetworkErrorsRetry() {
        val retryable = listOf(
            IllegalStateException("HTTP 429: rate limit"),
            IllegalStateException("HTTP 502: bad gateway"),
            IllegalStateException("HTTP 503: service unavailable"),
            IOException("Connection reset by peer"),
            RuntimeException("Socket timeout")
        )
        for (err in retryable) {
            assertTrue("Should retry: ${err.message}", MultiProviderLlmClient.isRetryableError(err))
        }
    }

    @Test
    fun userFacingErrorFormatsClearChineseGuidance() {
        val authMsg = MultiProviderLlmClient.formatUserFacingLlmError("GPT-5", IllegalStateException("HTTP 401: bad key"))
        assertTrue(authMsg.contains("API Key"))
        val overflowMsg = MultiProviderLlmClient.formatUserFacingLlmError("Claude", IllegalStateException("maximum context length"))
        assertTrue(overflowMsg.contains("上下文长度超限"))
    }
}
