package com.aicode.feature.agent.domain.todo

import com.aicode.feature.agent.data.local.dao.TodoItemDao
import com.aicode.feature.agent.data.local.entity.TodoItemEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodoSyncGateTest {

    private val sessionId = "s1"
    private val dao = mockk<TodoItemDao>()
    private val gate = TodoSyncGate(dao)

    private fun item(subject: String, status: String) = TodoItemEntity(
        id = subject,
        sessionId = sessionId,
        subject = subject,
        description = "",
        status = status,
        priority = 0,
        order = 0,
        createdAt = 1000,
        updatedAt = 1000
    )

    @Test
    fun `first batches below threshold do not query or remind`() = runTest {
        assertNull(gate.afterBatch(sessionId, listOf("bash")))
        assertNull(gate.afterBatch(sessionId, listOf("readFile")))
        assertNull(gate.afterBatch(sessionId, listOf("readFile")))
        coVerify(exactly = 0) { dao.getBySessionOnce(any()) }
    }

    @Test
    fun `threshold reached with pending items returns reminder and resets the counter`() = runTest {
        coEvery { dao.getBySessionOnce(sessionId) } returns listOf(
            item("诊断日志", "IN_PROGRESS"),
            item("已完成项", "COMPLETED")
        )

        assertNull(gate.afterBatch(sessionId, listOf("bash", "readFile")))
        val reminder = gate.afterBatch(sessionId, listOf("editFile", "bash"))

        assertNotNull(reminder)
        assertTrue(reminder!!.contains("还有 1 项未完成"))
        assertTrue(reminder.contains("诊断日志"))
        // 计数已清零：再三次调用还不够阈值
        assertNull(gate.afterBatch(sessionId, listOf("bash")))
        assertNull(gate.afterBatch(sessionId, listOf("bash")))
        assertNull(gate.afterBatch(sessionId, listOf("readFile")))
    }

    @Test
    fun `todo call resets the counter without reminder`() = runTest {
        assertNull(gate.afterBatch(sessionId, listOf("bash")))
        assertNull(gate.afterBatch(sessionId, listOf("bash")))

        assertNull(gate.afterBatch(sessionId, listOf("todo")))
        // 重置后前三次仍不触发
        assertNull(gate.afterBatch(sessionId, listOf("bash")))
        assertNull(gate.afterBatch(sessionId, listOf("bash")))
        assertNull(gate.afterBatch(sessionId, listOf("bash")))
        coVerify(exactly = 0) { dao.getBySessionOnce(any()) }
    }

    @Test
    fun `threshold reached without pending items returns null`() = runTest {
        coEvery { dao.getBySessionOnce(sessionId) } returns listOf(item("已完成项", "COMPLETED"))

        gate.afterBatch(sessionId, listOf("bash", "bash"))
        assertNull(gate.afterBatch(sessionId, listOf("bash", "bash")))
    }

    @Test
    fun `attachReminder keeps JSON valid and withReminder appends to projection`() {
        val transport = """{"status":"success","data":{"ok":true}}"""
        val attached = TodoSyncGate.attachReminder(transport, "请更新 todo")

        assertEquals("请更新 todo", TodoSyncGate.reminderOf(attached))
        assertEquals(
            "Edited file successfully: a.kt\n\ndata\n\n请更新 todo",
            TodoSyncGate.withReminder("Edited file successfully: a.kt\n\ndata", attached)
        )
        assertEquals(
            "Edited file successfully: a.kt",
            TodoSyncGate.withReminder("Edited file successfully: a.kt", transport)
        )
        assertNull(TodoSyncGate.withReminder(null, attached))
    }
}
