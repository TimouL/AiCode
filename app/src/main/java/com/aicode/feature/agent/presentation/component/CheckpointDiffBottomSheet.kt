package com.aicode.feature.agent.presentation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.ChevronRotationStyle
import com.aicode.core.ui.ExpandableChevronIcon
import com.aicode.core.util.LineDiff
import com.aicode.feature.agent.domain.checkpoint.CheckpointFileDiff
import com.aicode.feature.agent.domain.checkpoint.DiffDisplayLine
import com.aicode.feature.agent.presentation.CheckpointDiffSheetState
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.Check
import compose.icons.feathericons.RotateCcw

/**
 * 检查点文件改动汇总与单文件精准回滚面板。
 *
 * 展示自指定轮次检查点起至今所有受影响文件的变更类型、行级增删统计、可展开的 Diff 预览，
 * 并支持在不回退整轮代码与对话的前提下逐个文件还原。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CheckpointDiffBottomSheet(
    state: CheckpointDiffSheetState,
    onRestoreFile: (String) -> Unit,
    onDismissRequest: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var expandedPaths by remember(state.checkpointId) { mutableStateOf(emptySet<String>()) }
    var pendingRestore by remember { mutableStateOf<CheckpointFileDiff?>(null) }
    val semantic = MaterialTheme.semanticColors

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm)
        ) {
            Text(
                text = stringResource(R.string.checkpoint_diff_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )

            if (state.promptSnippet.isNotBlank()) {
                Spacer(Modifier.height(Spacing.xs))
                Text(
                    text = stringResource(R.string.checkpoint_target_prompt, state.promptSnippet),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!state.loading && state.files.isNotEmpty()) {
                val totalAdded = state.files.sumOf { it.addedLines }
                val totalRemoved = state.files.sumOf { it.removedLines }
                Spacer(Modifier.height(Spacing.sm))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Text(
                        text = stringResource(R.string.checkpoint_diff_summary_files, state.files.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (totalAdded > 0) {
                        Text(
                            text = "+$totalAdded",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = semantic.diffAdd
                        )
                    }
                    if (totalRemoved > 0) {
                        Text(
                            text = "-$totalRemoved",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = semantic.diffRemove
                        )
                    }
                }
            }

            state.statusMessage?.let { msg ->
                Spacer(Modifier.height(Spacing.sm))
                Surface(
                    color = if (state.isError) MaterialTheme.colorScheme.errorContainer else semantic.successContainer,
                    shape = RoundedCornerShape(Radius.sm),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.isError) MaterialTheme.colorScheme.onErrorContainer else semantic.onSuccessContainer,
                        modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm)
                    )
                }
            }

            Spacer(Modifier.height(Spacing.md))

            when {
                state.loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = Spacing.xl),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                text = stringResource(R.string.checkpoint_diff_loading),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                state.files.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.checkpoint_diff_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = Spacing.xl)
                    )
                }

                else -> {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp)
                    ) {
                        items(state.files, key = { it.filePath }) { fileDiff ->
                            val isExpanded = fileDiff.filePath in expandedPaths
                            CheckpointFileDiffCard(
                                fileDiff = fileDiff,
                                expanded = isExpanded,
                                isRestoring = state.restoringFilePath == fileDiff.filePath,
                                canRestore = state.restoringFilePath == null && !fileDiff.isIdentical,
                                onToggleExpand = {
                                    expandedPaths = if (isExpanded) {
                                        expandedPaths - fileDiff.filePath
                                    } else {
                                        expandedPaths + fileDiff.filePath
                                    }
                                },
                                onRequestRestore = { pendingRestore = fileDiff }
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(Spacing.lg))
        }
    }

    pendingRestore?.let { target ->
        val messageRes = if (target.changeType == "CREATE") {
            R.string.checkpoint_diff_revert_confirm_create
        } else {
            R.string.checkpoint_diff_revert_confirm_modify
        }
        AlertDialog(
            onDismissRequest = { pendingRestore = null },
            title = { Text(stringResource(R.string.checkpoint_diff_revert_confirm_title)) },
            text = { Text(stringResource(messageRes, target.displayPath)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val path = target.filePath
                        pendingRestore = null
                        onRestoreFile(path)
                    }
                ) {
                    Text(
                        text = stringResource(R.string.checkpoint_diff_revert_action),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestore = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@Composable
private fun CheckpointFileDiffCard(
    fileDiff: CheckpointFileDiff,
    expanded: Boolean,
    isRestoring: Boolean,
    canRestore: Boolean,
    onToggleExpand: () -> Unit,
    onRequestRestore: () -> Unit
) {
    val semantic = MaterialTheme.semanticColors
    val badgeBg: Color
    val badgeFg: Color
    val badgeLabel: String
    when {
        fileDiff.isIdentical -> {
            badgeBg = MaterialTheme.colorScheme.surfaceVariant
            badgeFg = MaterialTheme.colorScheme.onSurfaceVariant
            badgeLabel = stringResource(R.string.checkpoint_diff_badge_restored)
        }
        fileDiff.changeType == "CREATE" -> {
            badgeBg = semantic.successContainer
            badgeFg = semantic.onSuccessContainer
            badgeLabel = stringResource(R.string.checkpoint_diff_badge_create)
        }
        else -> {
            badgeBg = semantic.warningContainer
            badgeFg = semantic.onWarningContainer
            badgeLabel = stringResource(R.string.checkpoint_diff_badge_modify)
        }
    }

    Surface(
        color = semantic.cardSurface,
        shape = RoundedCornerShape(Radius.mdLarge),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm)
            ) {
                ExpandableChevronIcon(
                    expanded = expanded,
                    style = ChevronRotationStyle.RIGHT_DOWN,
                    size = 14.dp,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(Spacing.xs))
                Surface(
                    color = badgeBg,
                    shape = RoundedCornerShape(Radius.xs)
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
                Spacer(Modifier.width(Spacing.xs))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = fileDiff.displayPath,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        if (!fileDiff.isIdentical && !fileDiff.isTooLargeForDiff) {
                            if (fileDiff.addedLines > 0) {
                                Text(
                                    text = "+${fileDiff.addedLines}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = semantic.diffAdd
                                )
                            }
                            if (fileDiff.removedLines > 0) {
                                Text(
                                    text = "-${fileDiff.removedLines}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = semantic.diffRemove
                                )
                            }
                        } else if (fileDiff.isTooLargeForDiff) {
                            Text(
                                text = stringResource(R.string.checkpoint_diff_too_large_short),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (fileDiff.hasExternalConflict) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Icon(
                                    imageVector = FeatherIcons.AlertCircle,
                                    contentDescription = null,
                                    tint = semantic.warning,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    text = stringResource(R.string.checkpoint_diff_external_conflict),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = semantic.warning
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.width(Spacing.xs))
                when {
                    isRestoring -> {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    }
                    fileDiff.isIdentical -> {
                        Icon(
                            imageVector = FeatherIcons.Check,
                            contentDescription = stringResource(R.string.checkpoint_diff_badge_restored),
                            tint = semantic.success,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    else -> {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(Radius.sm),
                            modifier = Modifier.clickable(enabled = canRestore, onClick = onRequestRestore)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs)
                            ) {
                                Icon(
                                    imageVector = FeatherIcons.RotateCcw,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = stringResource(R.string.checkpoint_diff_revert_action),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = semantic.subtleBorder)
                    when {
                        fileDiff.isIdentical -> {
                            Text(
                                text = stringResource(R.string.checkpoint_diff_identical_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(Spacing.md)
                            )
                        }
                        fileDiff.isTooLargeForDiff -> {
                            Text(
                                text = stringResource(R.string.checkpoint_diff_too_large_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(Spacing.md)
                            )
                        }
                        fileDiff.diffLines.isEmpty() -> {
                            Text(
                                text = stringResource(R.string.checkpoint_diff_identical_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(Spacing.md)
                            )
                        }
                        else -> {
                            DiffLinesBlock(
                                lines = fileDiff.diffLines,
                                truncated = fileDiff.isTruncated
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffLinesBlock(
    lines: List<DiffDisplayLine>,
    truncated: Boolean
) {
    val semantic = MaterialTheme.semanticColors
    val scrollState = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(semantic.mutedSurface)
            .horizontalScroll(scrollState)
            .padding(vertical = Spacing.xs)
    ) {
        lines.forEach { line ->
            val bgColor = when {
                line.isSeparator -> Color.Transparent
                line.type == LineDiff.LineType.ADD -> semantic.diffAddBg
                line.type == LineDiff.LineType.REMOVE -> semantic.diffRemoveBg
                else -> Color.Transparent
            }
            val textColor = when {
                line.isSeparator -> semantic.subtleText
                line.type == LineDiff.LineType.ADD -> semantic.diffAdd
                line.type == LineDiff.LineType.REMOVE -> semantic.diffRemove
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            val prefix = when {
                line.isSeparator -> "   "
                line.type == LineDiff.LineType.ADD -> " + "
                line.type == LineDiff.LineType.REMOVE -> " - "
                else -> "   "
            }
            Text(
                text = "$prefix${line.text}",
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                ),
                color = textColor,
                softWrap = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bgColor)
                    .padding(horizontal = Spacing.sm, vertical = 1.dp)
            )
        }
        if (truncated) {
            Text(
                text = stringResource(R.string.checkpoint_diff_truncated_hint),
                style = MaterialTheme.typography.labelSmall,
                color = semantic.subtleText,
                modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs)
            )
        }
    }
}
