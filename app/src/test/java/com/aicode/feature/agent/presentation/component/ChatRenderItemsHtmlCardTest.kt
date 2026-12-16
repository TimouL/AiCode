package com.aicode.feature.agent.presentation.component

import com.aicode.feature.agent.domain.tool.ui.RenderHtmlTool
import com.aicode.feature.agent.presentation.AgentUIMessage
import com.aicode.feature.agent.presentation.MessageRole
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatRenderItemsHtmlCardTest {

    private fun user(id: String) =
        AgentUIMessage(id = id, role = MessageRole.USER, content = "设计一个登录卡片")

    private fun tool(id: String, name: String = "readFile", isError: Boolean = false) =
        AgentUIMessage(
            id = id,
            role = MessageRole.TOOL,
            content = "done",
            toolName = name,
            isError = isError
        )

    private fun assistant(id: String) =
        AgentUIMessage(id = id, role = MessageRole.ASSISTANT, content = "已为你生成交互原型，可以直接点选体验。")

    @Test
    fun renderHtmlSuccess_staysPersistentOutsideTurnFoldAndToolGroup() {
        val messages = listOf(
            user("u1"),
            tool("t1", "readFile"),
            tool("t2", "search"),
            tool("html1", RenderHtmlTool.TOOL_NAME, isError = false),
            assistant("a1")
        )
        // 整轮默认收起（activeTurnKey = null）
        val rendered = buildChatItems(
            messages = messages,
            groupOverrides = emptyMap(),
            turnOverrides = emptyMap(),
            activeTurnKey = null
        )

        assertTrue("成功渲染的 HTML 卡片应常显在顶层", rendered.any { it.key == "html1" })
        val header = rendered.first { it.turnHeader != null }
        assertFalse("HTML 卡片不应被折进轮过程", header.turnProcess.any { it.key == "html1" })
        assertFalse(
            "HTML 卡片不应进入连续工具分组",
            header.turnProcess.any { item -> item.toolGroup?.any { it.id == "html1" } == true }
        )
        assertTrue("最终助手回复依然常显", rendered.any { it.key == "a1" })
    }

    @Test
    fun renderHtmlError_foldsIntoTurnProcessAsNormalTool() {
        val messages = listOf(
            user("u1"),
            tool("t1", "readFile"),
            tool("html_err", RenderHtmlTool.TOOL_NAME, isError = true),
            assistant("a1")
        )
        val rendered = buildChatItems(
            messages = messages,
            groupOverrides = emptyMap(),
            turnOverrides = emptyMap(),
            activeTurnKey = null
        )

        assertFalse("失败的 renderHtml 不应占顶层常显位", rendered.any { it.key == "html_err" })
        val header = rendered.first { it.turnHeader != null }
        assertTrue(
            "失败的 renderHtml 应留在轮过程里",
            header.turnProcess.any { item ->
                item.key == "html_err" || item.toolGroup?.any { it.id == "html_err" } == true
            }
        )
    }
}
