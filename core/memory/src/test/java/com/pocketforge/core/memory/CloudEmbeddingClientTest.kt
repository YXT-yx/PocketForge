package com.pocketforge.core.memory

import com.pocketforge.core.common.SecureVault
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import kotlin.math.abs

class CloudEmbeddingClientTest {

    @Test
    fun buildsNvidiaNimPayloadWithPassageQueryAndModality() {
        val client = CloudEmbeddingClient(SecureVault(null))

        val passagePayload = client.buildRequestPayload(
            endpoint = CloudEmbeddingClient.DEFAULT_NVIDIA_ENDPOINT,
            model = CloudEmbeddingClient.DEFAULT_NVIDIA_MODEL,
            text = "PocketForge memory passage",
            isQuery = false,
            imageDataUrl = null
        )
        assertTrue(passagePayload.contains("\"input_type\":\"passage\""))
        assertTrue(passagePayload.contains("\"modality\":\"text\""))
        assertTrue(passagePayload.contains("\"truncate\":\"END\""))

        val queryPayload = client.buildRequestPayload(
            endpoint = CloudEmbeddingClient.DEFAULT_NVIDIA_ENDPOINT,
            model = CloudEmbeddingClient.DEFAULT_NVIDIA_MODEL,
            text = "search query",
            isQuery = true,
            imageDataUrl = null
        )
        assertTrue(queryPayload.contains("\"input_type\":\"query\""))

        val multimodalPayload = client.buildRequestPayload(
            endpoint = CloudEmbeddingClient.DEFAULT_NVIDIA_ENDPOINT,
            model = CloudEmbeddingClient.DEFAULT_NVIDIA_MODEL,
            text = "robot screenshot",
            isQuery = false,
            imageDataUrl = "data:image/jpeg;base64,AAAA"
        )
        assertTrue(multimodalPayload.contains("\"modality\":\"text_image\""))
        assertTrue(multimodalPayload.contains("data:image/jpeg;base64,AAAA"))

        val openAiPayload = client.buildRequestPayload(
            endpoint = "https://api.openai.com/v1/embeddings",
            model = "text-embedding-3-small",
            text = "hello",
            isQuery = true,
            imageDataUrl = null
        )
        assertFalse(openAiPayload.contains("input_type"))
    }

    @Test
    fun roundTripsEmbeddingOverHttpAndNormalizesVector() = runBlocking {
        var receivedAuth: String? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/embeddings") { exchange ->
            receivedAuth = exchange.requestHeaders.getFirst("Authorization")
            val resp = """{"data":[{"embedding":[3.0, 4.0, 0.0]}]}""".toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, resp.size.toLong())
            exchange.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val vault = SecureVault(null).apply {
                putSecret(SecureVault.KEY_EMBEDDING_BASE_URL, "http://127.0.0.1:${server.address.port}/v1/embeddings")
                putSecret(SecureVault.KEY_EMBEDDING_MODEL, CloudEmbeddingClient.DEFAULT_NVIDIA_MODEL)
                putSecret(SecureVault.KEY_EMBEDDING_API_KEY, "  - Bearer \"nvapi-test-key\"\n")
            }
            val client = CloudEmbeddingClient(vault)
            assertEquals("nvapi-test-key", CloudEmbeddingClient.sanitizeApiKey("- nvapi-test-key"))
            assertEquals("nvapi-test-key", CloudEmbeddingClient.sanitizeApiKey("Bearer nvapi-test-key"))
            val vec = client.embedQuery("测试语义检索")
            assertNotNull(vec)
            assertEquals(3, vec!!.size)
            assertEquals("Bearer nvapi-test-key", receivedAuth)
            // [3, 4, 0] L2-normalized -> [0.6, 0.8, 0.0]
            assertTrue(abs(vec[0] - 0.6f) < 1e-4f)
            assertTrue(abs(vec[1] - 0.8f) < 1e-4f)
        } finally {
            server.stop(0)
        }
    }
}
