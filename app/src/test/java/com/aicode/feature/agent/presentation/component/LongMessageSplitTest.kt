package com.aicode.feature.agent.presentation.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LongMessageSplitTest {

    @Test
    fun `code fence longer than budget remains intact and is not sliced`() {
        val longCode = buildString {
            appendLine("```html")
            repeat(100) { i ->
                appendLine("  <div class=\"item-$i\">content line $i</div>")
            }
            appendLine("```")
        }
        assertTrue(longCode.length > 2000)

        val fullText = "下面是代码：\n\n$longCode\n\n请查收。"
        val slices = splitLongContent(fullText)

        // 验证代码块被作为一个完整单元，绝不会被切碎成不带围栏的碎片
        val codeSlice = slices.firstOrNull { it.trim().startsWith("```html") }
        assertTrue("必须包含以 ```html 开头的 chunk", codeSlice != null)
        assertTrue("该 chunk 必须以 ``` 闭合", codeSlice!!.trimEnd().endsWith("```"))
        assertTrue("该 chunk 必须包含完整的全部 100 行", codeSlice.contains("item-0") && codeSlice.contains("item-99"))
    }

    @Test
    fun `tilde code fence is also preserved intact`() {
        val longCode = buildString {
            appendLine("~~~python")
            repeat(80) { i ->
                appendLine("def func_$i(): pass")
            }
            appendLine("~~~")
        }
        val slices = splitLongContent(longCode)
        assertEquals(1, slices.size)
        assertTrue(slices[0].trim().startsWith("~~~python"))
        assertTrue(slices[0].trimEnd().endsWith("~~~"))
    }

    @Test
    fun `huge normal text block is sliced by lines to stay bounded`() {
        val hugeParagraph = buildString {
            repeat(50) { i ->
                appendLine("这是普通段落的第 $i 行，内容较长用于测试预算切分。")
            }
        }
        val slices = splitLongContent(hugeParagraph)
        assertTrue("超长段落应被切分为多个 chunks", slices.size > 1)
    }

    @Test
    fun `markdown table separator detection distinguishes tables from horizontal rules`() {
        assertTrue(isMarkdownTableSeparatorLine("| --- | --- |"))
        assertTrue(isMarkdownTableSeparatorLine("| :--- | :---: | ---: |"))
        assertTrue(isMarkdownTableSeparatorLine("---|---"))
        assertFalse(isMarkdownTableSeparatorLine("---"))
        assertFalse(isMarkdownTableSeparatorLine("| col-1 | col-2 |"))
        assertFalse(isMarkdownTableSeparatorLine("| |"))
    }

    @Test
    fun `medium markdown table longer than default budget remains intact`() {
        val table = buildString {
            appendLine("| 编号 | 字段名称 | 说明信息 |")
            appendLine("| --- | :--- | :--- |")
            repeat(40) { i ->
                appendLine("| $i | field_name_$i | 这是第 $i 行较长的中文说明，用来超过 1200 字符的默认预算 |")
            }
        }.trimEnd()
        assertTrue("测试表格应超过默认 1200 预算且小于 5000", table.length in 1500..4900)

        val fullText = "下面是完整对照表：\n\n$table\n\n以上是全部内容。"
        val slices = splitLongContent(fullText)

        val tableSlices = slices.filter { it.contains("| field_name_") }
        assertEquals("中等长度表格应保持在单个 chunk 中完整渲染", 1, tableSlices.size)
        val tableSlice = tableSlices.single().trim()
        assertTrue(tableSlice.startsWith("| 编号 | 字段名称 | 说明信息 |"))
        assertTrue(tableSlice.contains("| field_name_0 |") && tableSlice.contains("| field_name_39 |"))
    }

    @Test
    fun `huge markdown table repeats header and separator on every continuation slice`() {
        val header = "| 编号 | 模块 | 详细说明 |"
        val separator = "| ---: | :--- | :--- |"
        val table = buildString {
            appendLine(header)
            appendLine(separator)
            repeat(120) { i ->
                appendLine("| $i | module_$i | 第 $i 行用于测试超大表格切分并自动补齐表头和分隔行的详细说明文字 |")
            }
        }.trimEnd()
        assertTrue("测试表格应超过 5000 字符触发拆分", table.length > 5000)

        val slices = splitLongContent("前文说明。\n\n$table\n\n结尾总结。")
        val tableSlices = slices.filter { it.contains("| module_") }
        assertTrue("超大表格应被拆分为多个表格分片", tableSlices.size > 1)

        tableSlices.forEachIndexed { idx, slice ->
            val lines = slice.trim().lines()
            assertTrue("分片 $idx 应至少含表头、分隔行与 1 行数据", lines.size >= 3)
            assertEquals("分片 $idx 第 1 行必须是原始表头", header, lines[0])
            assertEquals("分片 $idx 第 2 行必须是原始分隔行", separator, lines[1])
        }
        val combined = tableSlices.joinToString("\n")
        assertTrue("首行数据不应丢失", combined.contains("| module_0 |"))
        assertTrue("末行数据不应丢失", combined.contains("| module_119 |"))
    }

    @Test
    fun `borderless gfm table longer than budget is also kept valid`() {
        val header = "Key | Value | Description"
        val separator = "---|---|---"
        val table = buildString {
            appendLine(header)
            appendLine(separator)
            repeat(110) { i ->
                appendLine("key_$i | val_$i | description text number $i for testing borderless gfm table splitting")
            }
        }.trimEnd()
        assertTrue(table.length > 5000)

        val slices = splitLongContent(table)
        assertTrue(slices.size > 1)
        slices.forEach { slice ->
            val lines = slice.trim().lines()
            assertEquals(header, lines[0])
            assertEquals(separator, lines[1])
        }
    }
}
