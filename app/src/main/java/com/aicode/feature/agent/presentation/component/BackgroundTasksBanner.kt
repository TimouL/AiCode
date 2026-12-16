package com.aicode.feature.agent.presentation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.ChevronRotationStyle
import com.aicode.core.ui.ExpandableChevronIcon
import com.aicode.feature.terminal.domain.TerminalTab
import com.aicode.feature.terminal.domain.recentOutputLines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 后台终端任务（构建、下载、长驻服务）运行状态提示条。
 *
 * AI 回合结束不代表后台进程也结束了；不展示这层状态时界面看起来完全空闲，
 * 用户无法判断后台是否仍在推进。折叠态展示任务数量、已运行时长与最新一行输出，
 * 展开后列出每个后台任务的命令与最近两行终端输出。
 */
@Composable
internal fun BackgroundTasksBanner(
    backgroundTasks: List<TerminalTab>,
    modifier: Modifier = Modifier
) {
    // 每秒推一次重组，让提示条上的已运行时长持续走动。
    var nowMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    // 后台任务最近输出的原始行：直接转发终端屏幕内容，让用户看到「还在跑」，不靠模型转述。
    var recentOutput by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(backgroundTasks.isNotEmpty()) {
        while (backgroundTasks.isNotEmpty()) {
            nowMillis = System.currentTimeMillis()
            recentOutput = withContext(Dispatchers.Default) {
                backgroundTasks.associate { it.id to it.recentOutputLines(2) }
            }
            delay(1000)
        }
    }
    // 退场动画期间 backgroundTasks 已清空，但 AnimatedVisibility 仍会渲染 content，
    // 此时取 first() 会抛 NoSuchElementException 直接打死 App，故用非空记忆值兜住。
    val shownTasks = rememberLastNonNull(backgroundTasks.takeIf { it.isNotEmpty() })
    // 折叠态只报数量与计时，展开才列具体命令：单行命令过长必然截断，列表更适合看细节。
    var tasksExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(backgroundTasks.isEmpty()) {
        if (backgroundTasks.isEmpty()) tasksExpanded = false
    }
    AnimatedVisibility(
        visible = backgroundTasks.isNotEmpty(),
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier
    ) {
        shownTasks?.let { tasks ->
            val elapsed = formatBackgroundElapsed((nowMillis - tasks.first().startedAt).coerceAtLeast(0L))
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(Radius.lg),
                modifier = Modifier
                    .fillMaxWidth()
                    // 与 ChatInputBar 根 Column 的 padding(horizontal = Spacing.lg) 对齐，
                    // 否则提示条会比输入框宽出一截。
                    .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
                    .clickable { tasksExpanded = !tasksExpanded }
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.chat_bg_tasks_running, tasks.size, elapsed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        ExpandableChevronIcon(
                            expanded = tasksExpanded,
                            style = ChevronRotationStyle.RIGHT_DOWN,
                            size = 14.dp,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    // 折叠态也留一行最新输出：只看一行就能确认任务仍在推进。
                    if (!tasksExpanded) {
                        val latest = tasks.firstNotNullOfOrNull { tab ->
                            recentOutput[tab.id]?.takeIf { it.isNotBlank() }
                                ?.substringAfterLast('\n')
                        }
                        if (latest != null) {
                            Text(
                                text = latest.take(200),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                    AnimatedVisibility(visible = tasksExpanded) {
                        Column {
                            tasks.forEach { tab ->
                                Text(
                                    text = "· " + (tab.command?.lineSequence()?.joinToString(" ")?.take(300)
                                        ?: tab.title),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                                recentOutput[tab.id]?.takeIf { it.isNotBlank() }?.let { tail ->
                                    Text(
                                        text = tail.lines().takeLast(2).joinToString("\n").take(240),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 运行时长：不足 1 分钟显示秒，1 小时内显示 分 秒，更长显示 时 分。 */
private fun formatBackgroundElapsed(ms: Long): String {
    val totalSeconds = ms / 1000
    return if (totalSeconds < 60) {
        "${totalSeconds}s"
    } else {
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        if (minutes >= 60) {
            val hours = minutes / 60
            "${hours}h ${minutes % 60}m"
        } else {
            "${minutes}m ${seconds}s"
        }
    }
}
