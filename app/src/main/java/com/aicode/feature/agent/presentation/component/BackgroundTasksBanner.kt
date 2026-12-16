package com.aicode.feature.agent.presentation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.ChevronRotationStyle
import com.aicode.core.ui.ExpandableChevronIcon
import com.aicode.feature.agent.presentation.RunningSubAgentSummary
import com.aicode.feature.terminal.domain.TerminalTab
import com.aicode.feature.terminal.domain.recentOutputLines
import compose.icons.FeatherIcons
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.Square
import compose.icons.feathericons.Terminal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 统一后台活动提示条：聚合展示当前会话的「运行中子代理」与「后台终端任务」。
 *
 * - 折叠态展示数量、已运行时长与最新一行摘要（子代理优先，其次后台终端输出）；
 * - 展开后支持点击单条子代理直接进入子会话、点击单条后台终端直接跳转至对应终端 Tab，
 *   并在每条右侧提供一键停止按钮。
 */
@Composable
internal fun BackgroundTasksBanner(
    backgroundTasks: List<TerminalTab>,
    runningSubAgents: List<RunningSubAgentSummary> = emptyList(),
    onOpenBackgroundTask: (String) -> Unit = {},
    onStopBackgroundTask: (String) -> Unit = {},
    onOpenSubAgent: (String) -> Unit = {},
    onStopSubAgent: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val hasActive = backgroundTasks.isNotEmpty() || runningSubAgents.isNotEmpty()

    // 每秒推一次重组，让提示条上的已运行时长持续走动。
    var nowMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    // 后台任务最近输出的原始行：直接转发终端屏幕内容，让用户看到「还在跑」，不靠模型转述。
    var recentOutput by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(hasActive, backgroundTasks.size) {
        while (hasActive) {
            nowMillis = System.currentTimeMillis()
            recentOutput = if (backgroundTasks.isEmpty()) {
                emptyMap()
            } else {
                withContext(Dispatchers.Default) {
                    backgroundTasks.associate { it.id to it.recentOutputLines(2) }
                }
            }
            delay(1000)
        }
    }

    // 退场动画期间数据已清空，但 AnimatedVisibility 仍会渲染 content，用非空快照兜底防崩溃。
    val snapshot = rememberLastNonNull(
        if (hasActive) Pair(runningSubAgents, backgroundTasks) else null
    )
    var tasksExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(hasActive) {
        if (!hasActive) tasksExpanded = false
    }

    AnimatedVisibility(
        visible = hasActive,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier
    ) {
        snapshot?.let { (subAgents, tasks) ->
            val earliestStartedAt = buildList {
                subAgents.forEach { add(it.startedAt) }
                tasks.forEach { add(it.startedAt) }
            }.minOrNull() ?: nowMillis
            val elapsed = formatBackgroundElapsed((nowMillis - earliestStartedAt).coerceAtLeast(0L))
            val headerText = when {
                subAgents.isNotEmpty() && tasks.isNotEmpty() -> stringResource(
                    R.string.chat_bg_combined_running,
                    subAgents.size,
                    tasks.size,
                    elapsed
                )
                subAgents.isNotEmpty() -> stringResource(
                    R.string.chat_subagents_running,
                    subAgents.size,
                    elapsed
                )
                else -> stringResource(
                    R.string.chat_bg_tasks_running,
                    tasks.size,
                    elapsed
                )
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(Radius.lg),
                modifier = Modifier
                    .fillMaxWidth()
                    // 与 ChatInputBar 根 Column 的 padding(horizontal = Spacing.lg) 对齐
                    .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { tasksExpanded = !tasksExpanded }
                    ) {
                        Text(
                            text = headerText,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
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

                    // 折叠态保留一行最新摘要，一眼确认正在推进的内容。
                    if (!tasksExpanded) {
                        val preview = subAgents.firstOrNull()?.let { sub ->
                            val rolePrefix = sub.subagentType?.takeIf { it.isNotBlank() }?.let { "[$it] " }.orEmpty()
                            val toolSuffix = sub.activeToolName?.let {
                                " · " + stringResource(R.string.chat_subagent_calling_tool, it)
                            }.orEmpty()
                            "$rolePrefix${sub.title}$toolSuffix"
                        } ?: tasks.firstNotNullOfOrNull { tab ->
                            recentOutput[tab.id]?.takeIf { it.isNotBlank() }
                                ?.substringAfterLast('\n')
                        }
                        if (preview != null) {
                            Text(
                                text = preview.take(200),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { tasksExpanded = true }
                                    .padding(top = 2.dp)
                            )
                        }
                    }

                    AnimatedVisibility(visible = tasksExpanded) {
                        Column(modifier = Modifier.padding(top = 6.dp)) {
                            subAgents.forEachIndexed { index, sub ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                        modifier = Modifier.padding(vertical = 4.dp)
                                    )
                                }
                                SubAgentBannerRow(
                                    sub = sub,
                                    elapsed = formatBackgroundElapsed((nowMillis - sub.startedAt).coerceAtLeast(0L)),
                                    onOpen = { onOpenSubAgent(sub.sessionId) },
                                    onStop = { onStopSubAgent(sub.sessionId) }
                                )
                            }

                            if (subAgents.isNotEmpty() && tasks.isNotEmpty()) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.padding(vertical = 6.dp)
                                )
                            }

                            tasks.forEachIndexed { index, tab ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                        modifier = Modifier.padding(vertical = 4.dp)
                                    )
                                }
                                BackgroundTerminalBannerRow(
                                    tab = tab,
                                    elapsed = formatBackgroundElapsed((nowMillis - tab.startedAt).coerceAtLeast(0L)),
                                    tailOutput = recentOutput[tab.id],
                                    onOpen = { onOpenBackgroundTask(tab.id) },
                                    onStop = { onStopBackgroundTask(tab.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubAgentBannerRow(
    sub: RunningSubAgentSummary,
    elapsed: String,
    onOpen: () -> Unit,
    onStop: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(vertical = 2.dp)
    ) {
        Icon(
            imageVector = FeatherIcons.Cpu,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(14.dp)
        )
        Spacer(Modifier.width(Spacing.xs))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                sub.subagentType?.takeIf { it.isNotBlank() }?.let { role ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(Radius.xs)
                    ) {
                        Text(
                            text = role,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }
                Text(
                    text = sub.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            Spacer(Modifier.height(1.dp))
            val detail = sub.activeToolName?.let {
                "${stringResource(R.string.chat_subagent_calling_tool, it)} · $elapsed"
            } ?: elapsed
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(
            onClick = onStop,
            modifier = Modifier.size(28.dp)
        ) {
            Icon(
                imageVector = FeatherIcons.Square,
                contentDescription = stringResource(R.string.chat_bg_stop_subagent),
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(13.dp)
            )
        }
    }
}

@Composable
private fun BackgroundTerminalBannerRow(
    tab: TerminalTab,
    elapsed: String,
    tailOutput: String?,
    onOpen: () -> Unit,
    onStop: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(vertical = 2.dp)
    ) {
        Icon(
            imageVector = FeatherIcons.Terminal,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(14.dp)
        )
        Spacer(Modifier.width(Spacing.xs))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = (tab.command?.lineSequence()?.joinToString(" ")?.take(300) ?: tab.title) + " · $elapsed",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            tailOutput?.takeIf { it.isNotBlank() }?.let { tail ->
                Text(
                    text = tail.lines().takeLast(2).joinToString("\n").take(240),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
        }
        IconButton(
            onClick = onStop,
            modifier = Modifier.size(28.dp)
        ) {
            Icon(
                imageVector = FeatherIcons.Square,
                contentDescription = stringResource(R.string.chat_bg_stop_task),
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(13.dp)
            )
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
