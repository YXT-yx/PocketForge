package com.pocketforge.core.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ExtensionStoreCatalogTest {

    @Test
    fun officialRegistryPageExtractsRemoteServersAndCursor() {
        val sampleJson = """
            {
              "metadata": { "nextCursor": "cursor_page_2" },
              "servers": [
                {
                  "server": {
                    "name": "io.github.example/context-docs",
                    "title": "Context Docs",
                    "description": "Remote docs MCP",
                    "remotes": [
                      {"type": "streamable-http", "url": "https://example.com/mcp"}
                    ]
                  }
                },
                {
                  "server": {
                    "name": "io.github.example/local-stdio-only",
                    "description": "Requires Node.js stdio"
                  }
                },
                {
                  "server": {
                    "name": "io.github.example/templated",
                    "remotes": [
                      {"type": "streamable-http", "url": "https://{tenant}.example.com/mcp"}
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val page = ExtensionStoreCatalog.parseOfficialRegistryPage(sampleJson)
        assertEquals("cursor_page_2", page.nextCursor)
        assertEquals(1, page.items.size)
        assertEquals("Context Docs", page.items.first().name)
        assertEquals("https://example.com/mcp", page.items.first().endpointUrl)
        assertEquals("MCP Registry", page.items.first().sourceTag)
    }

    @Test
    fun githubSkillsDirectoryParserBuildsRawSkillUrls() {
        val sampleGitHubContents = """
            [
              {"name": "pdf", "type": "dir"},
              {"name": "frontend-design", "type": "dir"},
              {"name": ".github", "type": "dir"},
              {"name": "README.md", "type": "file"}
            ]
        """.trimIndent()

        val skills = ExtensionStoreCatalog.parseGitHubSkillsDirectoryJson(
            rawJson = sampleGitHubContents,
            repoSlug = "anthropics/skills",
            subPath = "skills"
        )
        assertEquals(2, skills.size)
        assertEquals("Pdf", skills[0].name)
        assertEquals(
            "https://raw.githubusercontent.com/anthropics/skills/main/skills/pdf/SKILL.md",
            skills[0].downloadUrl
        )
        assertEquals("Frontend Design", skills[1].name)
        assertEquals(
            "https://raw.githubusercontent.com/anthropics/skills/main/skills/frontend-design/SKILL.md",
            skills[1].downloadUrl
        )
    }

    @Test
    fun remoteMarketplaceFeedParsesMcpsSkillsAndPlugins() {
        val feedJson = """
            {
              "name": "Test Cloud Feed",
              "version": "1.0.0",
              "mcps": [
                {"id": "m1", "name": "Context7", "endpointUrl": "https://mcp.context7.com/mcp", "requiresToken": false}
              ],
              "skills": [
                {"id": "s1", "name": "Crash Triage", "description": "Diagnose crashes", "downloadUrl": "https://example.com/SKILL.md"}
              ],
              "plugins": [
                {
                  "id": "p1",
                  "name": "Dev Bundle",
                  "description": "All-in-one",
                  "mcpEndpoints": [{"name": "Context7", "endpointUrl": "https://mcp.context7.com/mcp"}],
                  "skillUrls": ["https://example.com/SKILL.md"]
                }
              ]
            }
        """.trimIndent()

        val feed = ExtensionStoreCatalog.parseRemoteMarketplaceFeedJson(feedJson)
        assertEquals("Test Cloud Feed", feed.name)
        assertEquals(1, feed.mcps.size)
        assertEquals(1, feed.skills.size)
        assertEquals(1, feed.plugins.size)
        assertEquals("https://mcp.context7.com/mcp", feed.plugins.first().mcpEndpoints.first().endpointUrl)
    }

    @Test
    fun diskCacheRoundTripsCleanly() {
        val tempDir = Files.createTempDirectory("pf_store_cache_test").toFile()
        try {
            val cacheFile = File(tempDir, "cache/store.json")
            val original = ExtensionStoreCache(
                updatedAtMs = 123456789L,
                mcps = listOf(McpStoreItem(id = "m1", name = "Demo", endpointUrl = "https://demo.test/mcp")),
                skills = listOf(SkillStoreItem(id = "s1", name = "Skill One", downloadUrl = "https://demo.test/SKILL.md")),
                plugins = listOf(PluginBundleItem(id = "p1", name = "Bundle One"))
            )
            ExtensionStoreCatalog.saveCache(cacheFile, original)
            val restored = ExtensionStoreCatalog.loadCache(cacheFile)
            assertNotNull(restored)
            assertEquals(original, restored)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun importedSkillMarkdownParsesFrontmatterAndFallback() {
        val withFm = """
            ---
            id: skill_custom_audit
            name: 安全审计助手
            description: 检查权限与密钥泄露
            triggers: 审计, 安全, 密钥
            ---
            # 安全审计步骤
            1. 检查 AndroidManifest 导出组件
        """.trimIndent()

        val parsed = ExtensionStoreCatalog.parseImportedSkillMarkdown(withFm)
        assertEquals("skill_custom_audit", parsed.id)
        assertEquals("安全审计助手", parsed.name)
        assertEquals("检查权限与密钥泄露", parsed.description)
        assertEquals(listOf("审计", "安全", "密钥"), parsed.triggers)
        assertTrue(parsed.markdownBody.contains("AndroidManifest"))
    }
}
