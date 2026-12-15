package com.aicode.feature.agent.domain.todo

import com.aicode.feature.agent.data.local.dao.TodoItemDao
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 轮末待办提醒：把「还有未完成项」的事实带到下一轮系统提示里。
 *
 * 不修改待办、也不阻止请求，只主动提示模型同步进度或清空，让每轮开头都能看到当前清单状态。
 * 用内存缓存而不是在提示词构建时查库：构建是同步的，DAO 是挂起接口。
 */
@Singleton
class TodoReminderStore @Inject constructor(
    private val todoItemDao: TodoItemDao
) {
    private val reminders = ConcurrentHashMap<String, String>()
    private val missedTurns = ConcurrentHashMap<String, Int>()

    /**
     * [turnStartedAt] 是本轮开始时刻；清单里最近一次写入早于它，就说明本轮一次 todo 都没调过。
     * 用持久化的 updatedAt 判断而不另设标记：进程被杀、会话重启后仍能识别上一轮未同步。
     */
    suspend fun refresh(sessionId: String, turnStartedAt: Long = System.currentTimeMillis()) {
        val items = runCatching { todoItemDao.getBySessionOnce(sessionId) }.getOrNull().orEmpty()
        val pending = items.filter { it.status == "PENDING" || it.status == "IN_PROGRESS" }
        if (pending.isEmpty()) {
            reminders.remove(sessionId)
            missedTurns.remove(sessionId)
            return
        }
        val lastSync = items.maxOfOrNull { it.updatedAt } ?: 0L
        val missedThisTurn = lastSync < turnStartedAt
        val streak = if (missedThisTurn) (missedTurns[sessionId] ?: 0) + 1 else 0
        if (streak == 0) missedTurns.remove(sessionId) else missedTurns[sessionId] = streak
        val listed = pending.take(5).joinToString("\n") { "- ${it.subject}" }
        reminders[sessionId] = buildString {
            appendLine("## 待办未闭环提醒")
            if (missedThisTurn) {
                appendLine(
                    "上一轮结束时待办仍有 ${pending.size} 项未完成，而上一轮一次 `todo` 都没调（已连续 $streak 轮未同步）。" +
                        "这不是可选项：本轮第一件事必须是 `todo` 同步真实进度。"
                )
            } else {
                appendLine("上一轮结束时待办清单仍有 ${pending.size} 项未完成：")
            }
            appendLine(listed)
            append("本轮请先同步进度；工作全部完成时提交 `todo(items=[])` 清空。")
        }
    }

    fun render(sessionId: String?): String? = sessionId?.let { reminders[it] }
}
