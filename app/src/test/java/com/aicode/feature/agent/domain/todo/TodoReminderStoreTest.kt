package com.aicode.feature.agent.domain.todo

import com.aicode.feature.agent.data.local.dao.TodoItemDao
import com.aicode.feature.agent.data.local.entity.TodoItemEntity
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodoReminderStoreTest {

    private val sessionId = "s1"
    private val dao = mockk<TodoItemDao>()
    private val store = TodoReminderStore(dao)

    private fun item(subject: String, status: String, updatedAt: Long) = TodoItemEntity(
        id = subject,
        sessionId = sessionId,
        subject = subject,
        description = "",
        status = status,
        priority = 0,
        order = 0,
        createdAt = updatedAt,
        updatedAt = updatedAt
    )

    @Test
    fun `no pending items clears any previous reminder`() = runTest {
        coEvery { dao.getBySessionOnce(sessionId) } returns listOf(
            item("done", "COMPLETED", 1000)
        )

        store.refresh(sessionId, turnStartedAt = 500)

        assertNull(store.render(sessionId))
    }

    @Test
    fun `synced this turn keeps the plain reminder`() = runTest {
        coEvery { dao.getBySessionOnce(sessionId) } returns listOf(
            item("in progress", "IN_PROGRESS", 2000)
        )

        store.refresh(sessionId, turnStartedAt = 1500)

        val reminder = store.render(sessionId)!!
        assertTrue(reminder.contains("仍有 1 项未完成"))
        assertFalse(reminder.contains("已连续"))
    }

    @Test
    fun `no todo call in the turn escalates to a violation`() = runTest {
        coEvery { dao.getBySessionOnce(sessionId) } returns listOf(
            item("stale", "IN_PROGRESS", 1000)
        )

        store.refresh(sessionId, turnStartedAt = 5000)

        val reminder = store.render(sessionId)!!
        assertTrue(reminder.contains("一次 `todo` 都没调"))
        assertTrue(reminder.contains("已连续 1 轮未同步"))
    }

    @Test
    fun `consecutive missed turns accumulate`() = runTest {
        coEvery { dao.getBySessionOnce(sessionId) } returns listOf(
            item("stale", "PENDING", 1000)
        )

        store.refresh(sessionId, turnStartedAt = 5000)
        store.refresh(sessionId, turnStartedAt = 9000)

        assertTrue(store.render(sessionId)!!.contains("已连续 2 轮未同步"))
    }

    @Test
    fun `syncing again resets the missed counter`() = runTest {
        coEvery { dao.getBySessionOnce(sessionId) } returns listOf(
            item("stale", "PENDING", 1000)
        )
        store.refresh(sessionId, turnStartedAt = 5000)

        coEvery { dao.getBySessionOnce(sessionId) } returns listOf(
            item("stale", "PENDING", 6000)
        )
        store.refresh(sessionId, turnStartedAt = 5500)

        assertFalse(store.render(sessionId)!!.contains("已连续"))
    }
}
