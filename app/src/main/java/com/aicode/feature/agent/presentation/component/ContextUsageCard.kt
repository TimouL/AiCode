package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import java.util.Locale

/**
 * 上下文占用详情卡：点击输入区发送按钮周围的用量弧弹出。
 *
 * 百分比、进度条与分母保持同源：优先使用模型标称上下文窗口 [contextWindow]（与厂商规格直观对应），
 * 缺失时回退到实际输入预算 [contextBudget]。
 */
@Composable
internal fun ContextUsageCard(
    inputTokens: Int,
    /** 实际可用输入预算（= 窗口 − 输出预留），自动压缩按它触发。 */
    contextBudget: Int,
    /** 模型标称上下文窗口；为 0 时回退到 [contextBudget]。 */
    contextWindow: Int,
    /** 数值是否来自本地估算（尚未拿到上游实测用量）。 */
    estimated: Boolean,
    /** 自动压缩触发阈值百分比（与偏好设置同步）。 */
    thresholdPercent: Int = 85,
    compacting: Boolean = false,
    canCompact: Boolean = true,
    onCompact: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val displayWindow = contextWindow.takeIf { it > 0 } ?: contextBudget
    val percent = if (displayWindow > 0) inputTokens * 100.0 / displayWindow else 0.0
    val progress = (percent / 100.0).toFloat().coerceIn(0f, 1f)
    val overThreshold = percent >= thresholdPercent

    Surface(
        modifier = modifier.width(272.dp),
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp
    ) {
        Column(modifier = Modifier.padding(Spacing.lg)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = formatCompactTokens(inputTokens.toLong()),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (overThreshold) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary
                )
                Text(
                    text = " / ${formatCompactTokens(displayWindow.toLong())}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 3.dp, start = 2.dp)
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = String.format(Locale.US, "%.2f%%", percent),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (overThreshold) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(Modifier.height(Spacing.sm))

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(Radius.xs)),
                color = if (overThreshold) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            Spacer(Modifier.height(Spacing.sm))

            Text(
                text = if (estimated) {
                    stringResource(R.string.context_usage_card_estimated, thresholdPercent)
                } else {
                    stringResource(R.string.context_usage_card_threshold, thresholdPercent)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (overThreshold) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (canCompact) {
                Spacer(Modifier.height(Spacing.xs))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onCompact, enabled = !compacting) {
                        Text(
                            text = stringResource(
                                if (compacting) R.string.context_usage_card_compacting
                                else R.string.context_usage_card_compact
                            ),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}

/** 紧凑 token 数值：128.0k / 1.0M（与设置页 TokenStatsSection 口径一致）。 */
internal fun formatCompactTokens(tokens: Long): String = when {
    tokens >= 1_000_000L -> String.format(Locale.US, "%.1fM", tokens / 1_000_000.0)
    tokens >= 1_000L -> String.format(Locale.US, "%.1fk", tokens / 1_000.0)
    else -> tokens.toString()
}
