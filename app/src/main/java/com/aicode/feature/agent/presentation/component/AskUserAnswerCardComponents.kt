package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors

/**
 * 从 askUserQuestion 的工具结果里解析出的问答记录。
 *
 * 结果文本由工具生成，形如「问题」= 选项A、选项B；点「补充」跳过时只有一句提示文案。
 * 工具参数在落库时被截断，所以这里只还原问题与答案，不包含 header 与未选中的选项。
 */
internal data class ParsedAskUserAnswer(
    val entries: List<ParsedAskUserAnswerEntry>,
    val skipped: Boolean = false
)

internal data class ParsedAskUserAnswerEntry(
    val question: String,
    val answers: List<String>
)

private val ASK_USER_ANSWER_LINE = Regex("""「([^」]+)」=\s*([^\n]*)""")
private const val ASK_USER_SKIPPED_PREFIX = "用户未选择预设选项"
private const val ANSWER_SEPARATOR = "、"
private const val CUSTOM_ANSWER_PREFIX = "其他："
private const val NO_ANSWER_TEXT = "（未选择）"

/** 解析工具结果为空或格式不符时返回 null，调用方回退为普通工具行。 */
internal fun parseAskUserAnswer(content: String): ParsedAskUserAnswer? {
    val text = formatToolResult(content).trim()
    if (text.isEmpty()) return null
    if (text.startsWith(ASK_USER_SKIPPED_PREFIX)) {
        return ParsedAskUserAnswer(entries = emptyList(), skipped = true)
    }
    val entries = ASK_USER_ANSWER_LINE.findAll(text).mapNotNull { match ->
        val question = match.groupValues[1].trim()
        val raw = match.groupValues[2].trim()
        if (question.isEmpty() || raw.isEmpty()) return@mapNotNull null
        val answers = if (raw.startsWith(CUSTOM_ANSWER_PREFIX)) {
            // 自定义文本本身可能含「、」，不能再按分隔符拆。
            listOf(raw)
        } else {
            raw.split(ANSWER_SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }
        }
        if (answers.isEmpty()) return@mapNotNull null
        ParsedAskUserAnswerEntry(question = question, answers = answers)
    }.toList()
    if (entries.isEmpty()) return null
    return ParsedAskUserAnswer(entries = entries)
}

/** 作答后常显在会话里的只读问答卡：问题 + 用户当时的选择。 */
@Composable
internal fun AskUserAnswerCard(answer: ParsedAskUserAnswer) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.md),
        color = MaterialTheme.semanticColors.cardSurface
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            if (answer.skipped) {
                Text(
                    text = stringResource(R.string.chat_question_skipped),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                answer.entries.forEach { entry ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = entry.question,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        entry.answers.forEach { raw ->
                            Text(
                                text = displayAnswer(raw),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun displayAnswer(raw: String): String = when {
    raw == NO_ANSWER_TEXT -> stringResource(R.string.chat_question_no_answer)
    raw.startsWith(CUSTOM_ANSWER_PREFIX) ->
        stringResource(R.string.chat_question_other_answer, raw.removePrefix(CUSTOM_ANSWER_PREFIX))
    else -> raw
}
