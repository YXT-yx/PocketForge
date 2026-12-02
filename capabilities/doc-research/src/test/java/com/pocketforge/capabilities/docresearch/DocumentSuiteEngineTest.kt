package com.pocketforge.capabilities.docresearch

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DocumentSuiteEngineTest {

    @Test
    fun `parses rich markdown AST including tables, charts, kpis, callouts and inline runs`() {
        val md = """
            # 一、核心指标总览
            > [!IMPORTANT] 关键结论
            > 端侧编译与 **离屏虚拟屏** 协同延迟已压降至 `5ms` 以内。

            ```kpi
            帧渲染中位耗时 | 5ms | -64%
            端侧检索耗时 | 1.4ms | -52%
            多模态视觉帧率 | 60fps | +100%
            ```

            | 模块名称 | 核心技术 | 状态 |
            | --- | --- | --- |
            | APK 造物引擎 | 16KB 对齐 + V3 签名 | 已投产 |
            | 离屏副屏引擎 | VirtualDisplay 隔离 | 已投产 |

            ```chart
            type: bar
            title: 各角色模型首字响应耗时
            unit: ms
            主控大脑 | 238
            工程编码 | 310
            视觉领航 | 190
            压缩专员 | 145
            ```
        """.trimIndent()

        val blocks = RichDocumentAst.parse(md)
        assertTrue(blocks.any { it is DocBlock.Heading && it.level == 1 })
        assertTrue(blocks.any { it is DocBlock.Callout && it.kind == CalloutKind.IMPORTANT })
        val kpi = blocks.filterIsInstance<DocBlock.KpiRow>().single()
        assertEquals(3, kpi.metrics.size)
        val table = blocks.filterIsInstance<DocBlock.Table>().single()
        assertEquals(3, table.headers.size)
        assertEquals(2, table.rows.size)
        val chart = blocks.filterIsInstance<DocBlock.Chart>().single()
        assertEquals(ChartKind.BAR, chart.chartType)
        assertEquals(4, chart.items.size)
    }

    @Test
    fun `generates and parses rich Word docx, PDF and Excel xlsx round-trip cleanly`() = runBlocking {
        val tmpDir = Files.createTempDirectory("pocketforge_doc_test").toFile()
        try {
            val engine = DocumentSuiteEngine(context = null)
            val richBody = """
                ## 第一章 端侧编译与富排版引擎
                支持 **16KB 页对齐** 与 `APKSig V3` 签名。

                | 引擎模块 | 吞吐指标 |
                | --- | --- |
                | AXML 二进制编码 | 3ms |
                | RRF 混合检索 | 1.5ms |

                ```chart
                type: bar
                title: 端侧管线耗时对比
                unit: ms
                AXML | 3
                DEX | 42
                ```
            """.trimIndent()

            val docxFile = File(tmpDir, "spec.docx")
            engine.generateDocxDocument(
                outputFile = docxFile,
                title = "PocketForge 商业架构白皮书",
                markdownBody = richBody,
                subtitle = "V5 端侧富排版验证"
            )
            assertTrue(docxFile.exists() && docxFile.length() > 500)
            val parsedDocx = engine.parseDocument(docxFile)
            assertTrue(
                "Parsed docx must contain title, body & table cells: $parsedDocx",
                parsedDocx.contains("PocketForge") && parsedDocx.contains("16KB") && parsedDocx.contains("AXML 二进制编码")
            )

            val pdfFile = File(tmpDir, "report.pdf")
            engine.generatePdfReport(
                outputFile = pdfFile,
                title = "PocketForge Architecture Report",
                bodyContent = richBody,
                subtitle = "Rich Typesetting Verification"
            )
            assertTrue(pdfFile.exists() && pdfFile.length() > 500)

            val xlsxFile = File(tmpDir, "metrics.xlsx")
            engine.generateXlsxSpreadsheet(
                outputFile = xlsxFile,
                sheetName = "Benchmarks",
                rows = listOf(
                    listOf("模块", "耗时ms"),
                    listOf("AXML编码", "3"),
                    listOf("RRF检索", "1.5")
                )
            )
            assertTrue(xlsxFile.exists() && xlsxFile.length() > 300)

            val pptxFile = File(tmpDir, "deck.pptx")
            engine.generatePptxPresentation(
                outputFile = pptxFile,
                title = "PocketForge 2026 产品战略汇报",
                subtitle = "16:9 端侧原生演示文稿引擎",
                theme = "obsidian",
                slidesMarkdown = """
                    # 核心性能看板
                    ```kpi
                    构建耗时 | 538ms | -60%
                    渲染帧率 | 60fps | 零掉帧
                    ```
                    - 全链路本地编译与签名
                    > note: 重点强调无需云端容器即可完成构建。
                    ---
                    # 架构方案对比
                    ## 传统无障碍方案
                    - 强行抢占用户前台屏幕
                    - 缺乏密码框断流保护
                    ## PocketForge 离屏副屏
                    - VirtualDisplay 后台静默运行
                    - 敏感口令硬件级截屏熔断
                """.trimIndent()
            )
            assertTrue(pptxFile.exists() && pptxFile.length() > 1_500)
            val parsedPptx = engine.parseDocument(pptxFile)
            assertTrue(
                "Parsed pptx must contain cover & slide content: $parsedPptx",
                parsedPptx.contains("PocketForge 2026") &&
                    parsedPptx.contains("核心性能看板") &&
                    parsedPptx.contains("VirtualDisplay")
            )
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
