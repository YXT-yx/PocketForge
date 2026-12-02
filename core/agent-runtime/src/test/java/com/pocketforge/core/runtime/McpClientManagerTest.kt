package com.pocketforge.core.runtime

import com.pocketforge.core.common.ArtifactBlobStore
import com.pocketforge.core.common.SecureVault
import com.pocketforge.core.common.SubAgentRole
import com.pocketforge.core.common.WorkspaceManager
import com.pocketforge.core.memory.HybridMemoryEngine
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files

class McpClientManagerTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun endToEndInitializeDiscoverCallAndToggle() = runBlocking {
        var receivedAuthHeader: String? = null
        var receivedSessionHeaderOnCall: String? = null

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/mcp") { exchange ->
            receivedAuthHeader = exchange.requestHeaders.getFirst("Authorization")
            val body = exchange.requestBody.bufferedReader().readText()
            val req = json.parseToJsonElement(body).jsonObject
            val method = req["method"]?.jsonPrimitive?.content.orEmpty()
            val id = req["id"]?.jsonPrimitive?.content ?: "1"

            val (status, respJson) = when (method) {
                "initialize" -> {
                    exchange.responseHeaders.add("Mcp-Session-Id", "sess-mcp-42")
                    200 to """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2024-11-05","capabilities":{"tools":{}}}}"""
                }
                "notifications/initialized" -> {
                    202 to ""
                }
                "tools/list" -> {
                    200 to """
                        {"jsonrpc":"2.0","id":$id,"result":{"tools":[
                          {
                            "name":"echo_note",
                            "description":"Echoes a note back",
                            "inputSchema":{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}
                          }
                        ]}}
                    """.trimIndent()
                }
                "tools/call" -> {
                    receivedSessionHeaderOnCall = exchange.requestHeaders.getFirst("Mcp-Session-Id")
                    val argText = req["params"]?.jsonObject?.get("arguments")?.jsonObject?.get("text")?.jsonPrimitive?.content.orEmpty()
                    200 to """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"ECHO:$argText"}],"isError":false}}"""
                }
                else -> 404 to """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"Method not found"}}"""
            }

            val bytes = respJson.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) {
                exchange.responseBody.use { it.write(bytes) }
            } else {
                exchange.responseBody.close()
            }
        }
        server.start()

        val tempDir = Files.createTempDirectory("pf_mcp_test").toFile()
        try {
            val port = server.address.port
            val vault = SecureVault(null)
            val manager = McpClientManager(vault)
            val registry = ToolRegistry()

            val cfg = manager.upsertServer(
                name = "Demo Srv",
                endpointUrl = "http://127.0.0.1:$port/mcp",
                bearerToken = "secret-tok-99"
            )
            val statuses = manager.syncAllServers(registry)
            assertEquals(1, statuses.size)
            assertTrue("Expected connected, got error: ${statuses.first().lastError}", statuses.first().connected)
            assertEquals(1, statuses.first().toolCount)
            assertEquals("Bearer secret-tok-99", receivedAuthHeader)

            val mountedTool = registry.get("mcp_demo_srv_echo_note")
            assertNotNull("Expected mounted MCP tool in registry", mountedTool)
            assertEquals("MCP · Demo Srv", mountedTool!!.category)

            val output = manager.callRemoteTool(cfg, "echo_note", buildJsonObject { put("text", "PocketForge") })
            assertTrue(output.success)
            assertEquals("ECHO:PocketForge", output.text)
            assertEquals("sess-mcp-42", receivedSessionHeaderOnCall)

            // Disabling server removes its MCP tools cleanly
            manager.setServerEnabled(cfg.id, false)
            val afterDisable = manager.syncAllServers(registry)
            assertFalse(afterDisable.first().connected)
            assertNull(registry.get("mcp_demo_srv_echo_note"))
        } finally {
            server.stop(0)
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun parsesStreamableHttpSseResponsePayload() {
        val manager = McpClientManager(null)
        val sseBody = """
            event: message
            data: {"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"ping"}]}}
        """.trimIndent()
        val parsed = manager.parseRpcPayload(sseBody, "text/event-stream; charset=utf-8")
        assertTrue("result" in parsed)
        assertTrue(parsed["result"].toString().contains("ping"))
    }
}
