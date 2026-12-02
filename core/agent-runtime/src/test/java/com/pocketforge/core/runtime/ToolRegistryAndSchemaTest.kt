package com.pocketforge.core.runtime

import com.pocketforge.core.common.RiskLevel
import com.pocketforge.core.common.SubAgentRole
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRegistryAndSchemaTest {

    private fun stubTool(
        name: String,
        roles: Set<SubAgentRole> = SubAgentRole.entries.toSet()
    ): AgentTool = object : AgentTool {
        override val name = name
        override val category = "Test"
        override val description = "Stub $name"
        override val riskLevel = RiskLevel.SAFE
        override val allowedRoles = roles
        override val parametersSchema = buildToolSchema {
            stringParam("query", "search query", required = true)
            intParam("limit", "max items")
        }

        override suspend fun execute(args: JsonObject, context: ToolExecutionContext): ToolOutput {
            return ToolOutput(true, "ok:$name")
        }
    }

    @Test
    fun copyCreatesIndependentRegistryForSessionIsolation() {
        val base = ToolRegistry()
        base.register(stubTool("shared_tool"))
        base.register(stubTool("plan_update_checklist"))

        val sessionA = base.copy()
        val sessionB = base.copy()

        val overrideA = stubTool("plan_update_checklist")
        sessionA.register(overrideA)

        assertNotSame(sessionA.get("plan_update_checklist"), sessionB.get("plan_update_checklist"))
        assertNotSame(sessionA.get("plan_update_checklist"), base.get("plan_update_checklist"))
        assertEquals(base.get("shared_tool"), sessionA.get("shared_tool"))
        assertEquals(base.get("shared_tool"), sessionB.get("shared_tool"))
        assertNull(base.get("non_existent"))
    }

    @Test
    fun schemasForRoleFiltersAndSortsDeterministically() {
        val registry = ToolRegistry()
        registry.registerAll(
            listOf(
                stubTool("zeta_gui", setOf(SubAgentRole.GUI_NAVIGATOR)),
                stubTool("alpha_all", SubAgentRole.entries.toSet()),
                stubTool("beta_apk", setOf(SubAgentRole.APK_BUILDER, SubAgentRole.LEAD_ORCHESTRATOR))
            )
        )

        val guiNames = registry.schemasForRole(SubAgentRole.GUI_NAVIGATOR).map { it.name }
        assertEquals(listOf("alpha_all", "zeta_gui"), guiNames)

        val apkNames = registry.schemasForRole(SubAgentRole.APK_BUILDER).map { it.name }
        assertEquals(listOf("alpha_all", "beta_apk"), apkNames)
    }

    @Test
    fun schemaBuilderProducesRequiredAndPropertyFields() {
        val schema = buildToolSchema {
            stringParam("action", "Action type", required = true, enumValues = listOf("click", "back"))
            intParam("mark_id", "SoM node id")
            booleanParam("force", "Force flag")
        }
        assertEquals("object", schema["type"]?.toString()?.trim('"'))
        val props = schema["properties"] as JsonObject
        assertTrue("action" in props)
        assertTrue("mark_id" in props)
        assertTrue("force" in props)
        assertTrue(schema["required"].toString().contains("action"))
    }

    @Test
    fun jsonArgHelpersParseAndFallbackSafely() {
        val args = buildJsonObject {
            put("text", "hello")
            put("count", 12)
            put("flag", true)
        }
        assertEquals("hello", args.reqString("text"))
        assertEquals("fallback", args.optString("missing", "fallback"))
        assertEquals(12, args.optInt("count", 0))
        assertEquals(5, args.optInt("missing_int", 5))
        assertTrue(args.optBoolean("flag", false))
    }
}
