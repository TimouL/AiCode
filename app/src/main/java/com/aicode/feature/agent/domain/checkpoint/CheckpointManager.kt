package com.aicode.feature.agent.domain.checkpoint

import android.content.Context
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.core.util.LineDiff
import com.aicode.feature.agent.data.local.dao.CheckpointDao
import com.aicode.feature.agent.data.local.entity.CheckpointEntity
import com.aicode.feature.agent.data.local.entity.CheckpointFileSnapshotEntity
import com.aicode.feature.agent.data.local.entity.DETACHED_FILE_SNAPSHOT
import com.aicode.feature.agent.domain.tool.FileVersionRegistry
import com.aicode.feature.agent.domain.tool.WorkspaceFileLock
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.FileReadTooLargeException
import com.aicode.feature.workspace.domain.sha256Fingerprint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 一次代码回滚的结果。
 *
 * @param restored 实际恢复（覆盖写回或删除）的文件数
 * @param skipped  因「快照之后已被其他会话/用户修改」而**跳过**的文件（AI 视角的逻辑路径）。
 *                 调用方必须把这个清单展示给用户——静默跳过等于把数据丢失换成了无声的失败。
 */
data class CheckpointRestoreResult(
    val restored: Int,
    val skipped: List<String>
)

/**
 * 差异展示行，支持折叠未改动的大段上下文（[isSeparator] 为 true 时渲染为省略分隔行）。
 */
data class DiffDisplayLine(
    val type: LineDiff.LineType,
    val text: String,
    val isSeparator: Boolean = false
)

/**
 * 从某次检查点起至当前工作区磁盘状态的单文件改动汇总与行级差异。
 */
data class CheckpointFileDiff(
    val filePath: String,
    val displayPath: String,
    val changeType: String,
    val addedLines: Int,
    val removedLines: Int,
    val diffLines: List<DiffDisplayLine>,
    val isIdentical: Boolean = false,
    val isTooLargeForDiff: Boolean = false,
    val isTruncated: Boolean = false,
    val hasExternalConflict: Boolean = false
)

/** 单文件精准回滚的执行结果。 */
enum class SingleFileRestoreOutcome {
    /** 已成功写回快照内容或删除该轮新建的文件。 */
    RESTORED,
    /** 磁盘内容存在本会话未见过的外部改动，已保护跳过。 */
    SKIPPED_CONFLICT,
    /** 目标检查点或该文件的快照记录不存在。 */
    NOT_FOUND
}

@Singleton
class CheckpointManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val checkpointDao: CheckpointDao,
    private val fileAccess: FileAccessProvider,
    private val fileLock: WorkspaceFileLock,
    private val versions: FileVersionRegistry
) {
    // 检查点备份根路径: <filesDir>/checkpoints/<sessionId>/<checkpointId>/
    private val baseCheckpointDir: File
        get() = File(context.filesDir, "checkpoints")

    // 活动 checkpoint 必须按会话隔离：多个会话（含父会话与其子代理）会并行跑 workflow，
    // 用单一字段会被后创建的会话覆盖，导致文件快照挂到别的会话名下，
    // 那个会话一撤销就会把本会话刚写好的文件还原/删除。
    private val activeCheckpointIds = ConcurrentHashMap<String, String>()

    /**
     * 在用户发送新消息时调用，创建一个新的 Checkpoint 节点
     */
    suspend fun createCheckpoint(
        sessionId: String,
        userMessageId: String,
        prompt: String
    ): CheckpointEntity = withContext(Dispatchers.IO) {
        val checkpointId = UUID.randomUUID().toString()
        val snippet = if (prompt.length > 60) prompt.take(60) + "..." else prompt
        val entity = CheckpointEntity(
            id = checkpointId,
            sessionId = sessionId,
            userMessageId = userMessageId,
            promptSnippet = snippet,
            createdAt = System.currentTimeMillis()
        )
        checkpointDao.insertCheckpoint(entity)
        activeCheckpointIds[sessionId] = checkpointId
        entity
    }

    fun setActiveCheckpointId(sessionId: String, checkpointId: String?) {
        if (checkpointId == null) {
            activeCheckpointIds.remove(sessionId)
        } else {
            activeCheckpointIds[sessionId] = checkpointId
        }
    }

    /**
     * 在工具（editFile/writeFile）将要修改或新建文件前调用。
     * 若该文件在当前 Checkpoint 周期内未快照过，则保存其原始状态。
     */
    suspend fun beforeFileModified(
        sessionId: String,
        filePath: String
    ) = withContext(Dispatchers.IO) {
        val checkpointId = activeCheckpointIds[sessionId] ?: return@withContext

        // 查重：同一个 checkpointId 内对同一文件只保留最原始的一次快照
        if (checkpointDao.countSnapshot(checkpointId, filePath) > 0) {
            return@withContext
        }

        val exists = fileAccess.exists(filePath)
        val changeType = if (exists) "MODIFY" else "CREATE"

        // 快照必须按有界字节读取：指纹与快照内容都来自同一批原始字节，
        // 避免先 fingerprint/readFile 各整读一次导致大文件 OOM。
        // 超限在创建快照文件、写 DB 之前直接失败，原文件保持原样。
        val fingerprint: String?
        val snapshotContent: String
        if (exists) {
            val bytes = try {
                fileAccess.readBytes(filePath, MAX_SNAPSHOT_BYTES)
            } catch (e: FileReadTooLargeException) {
                throw IOException(
                    context.getString(
                        R.string.checkpoint_snapshot_too_large,
                        MAX_SNAPSHOT_BYTES / 1024 / 1024,
                        filePath
                    ),
                    e
                )
            }
            fingerprint = sha256Fingerprint(bytes)
            snapshotContent = String(bytes, Charsets.UTF_8)
        } else {
            fingerprint = null
            snapshotContent = "" // 标示创建空记录
        }

        val snapshotDir = File(baseCheckpointDir, "$sessionId/$checkpointId")
        if (!snapshotDir.exists()) {
            snapshotDir.mkdirs()
        }

        val snapshotFileName = "${UUID.randomUUID()}_${File(filePath).name}"
        val snapshotFile = File(snapshotDir, snapshotFileName)
        snapshotFile.writeText(snapshotContent, Charsets.UTF_8)

        val snapshotEntity = CheckpointFileSnapshotEntity(
            id = UUID.randomUUID().toString(),
            checkpointId = checkpointId,
            filePath = filePath,
            snapshotRelativePath = "$sessionId/$checkpointId/$snapshotFileName",
            changeType = changeType,
            fingerprint = fingerprint
        )
        checkpointDao.insertFileSnapshot(snapshotEntity)
        FileLogger.i(TAG, "快照: session=$sessionId cp=$checkpointId type=$changeType path=$filePath")
    }

    /**
     * 将代码回滚到指定 Checkpoint 节点的初始状态。
     *
     * ### 并发保护
     *
     * checkpoint 是**跨时刻**的操作：快照拍摄在几分钟甚至几小时前，期间文件可能被改过。
     * 关键在于区分两种"被改过"：
     *
     * - **本会话自己的改动**——这正是用户要撤销的东西。绝大多数回滚都属于这一类，
     *   若把它一并拒绝，回滚功能本身就废了。
     * - **外部（其他会话/用户）叠加的改动**——必须保留，不能无声抹掉。
     *
     * 判定方式见下。核心依据是 [FileVersionRegistry] 记的「**本会话最后看到的版本**」，
     * 而不是「快照时记的指纹」——后者只在拍快照那一刻算过一次，本会话其后的写入不会刷新它，
     * 拿它比对会把本会话自己的正常改动误判成外部改动，等于让回滚永远拒绝执行。
     *
     * | 快照类型 | 判定 | 行为 |
     * | --- | --- | --- |
     * | MODIFY | 当前指纹 == 本会话记录的指纹（或本会话无记录） | 照常写回快照内容 |
     * | MODIFY | 当前指纹 ≠ 本会话记录的指纹 | 存在本会话未见过的改动，**跳过并记入 [CheckpointRestoreResult.skipped]** |
     * | MODIFY | 文件已被删除 | 恢复到快照内容 |
     * | CREATE | 恒成立 | 删除该文件（已知局限：CREATE 快照没有内容指纹，无法判断它是否被后续写入改过） |
     *
     * 真正写回/删除时都走 [WorkspaceFileLock]，与其他写路径共用同一把锁。
     */
    suspend fun restoreCodeToCheckpoint(
        sessionId: String,
        targetCheckpointId: String
    ): CheckpointRestoreResult = withContext(Dispatchers.IO) {
        val allCheckpoints = checkpointDao.getCheckpointsForSession(sessionId)
        val targetIndex = allCheckpoints.indexOfFirst { it.id == targetCheckpointId }
        if (targetIndex == -1) return@withContext CheckpointRestoreResult(0, emptyList())

        // 收集 targetCheckpointId 及其之后所有 Checkpoint 的快照，倒序还原
        val checkpointsToRollback = allCheckpoints.subList(targetIndex, allCheckpoints.size).reversed()
        var restoredFileCount = 0
        val skipped = ArrayList<String>()
        FileLogger.i(
            TAG,
            "还原开始: session=$sessionId target=$targetCheckpointId 涉及 ${checkpointsToRollback.size} 个检查点"
        )

        for (cp in checkpointsToRollback) {
            val snapshots = checkpointDao.getFileSnapshotsForCheckpoint(cp.id)
            for (snapshot in snapshots) {
                if (snapshot.changeType == DETACHED_FILE_SNAPSHOT) continue
                val snapshotFile = File(baseCheckpointDir, snapshot.snapshotRelativePath)
                val displayPath = fileAccess.toDisplayPath(snapshot.filePath)

                if (snapshot.changeType == "MODIFY") {
                    if (!snapshotFile.exists()) continue

                    // 「隔离他人的改动」与「撤销自己的改动」必须区分开，否则回滚这个功能本身就废了：
                    // 绝大多数情况下是**本会话**在快照之后改了文件，用户正是想把它们撤销回快照状态。
                    //
                    // 判据不能是「当前内容 != 快照内容」——本会话自己的正常改动恰好满足它，
                    // 那样每次回滚都会拒绝，等于把功能废掉。判据也不能是「快照时记的指纹」——
                    // 那个指纹只在拍快照那一刻算过一次，本会话其后的写入不会更新它，同样是误判。
                    //
                    // 可靠判据是**本会话最后看到的版本**（[FileVersionRegistry]）：本会话每次写入、
                    // 以及每次 readFile，都会刷新它。因此「磁盘当前指纹 != 本会话记录指纹」恰好
                    // 等价于「存在本会话没见过的新改动」，那才是必须保留、只跳过的情况。
                    val currentFp = runCatching { fileAccess.fingerprint(snapshot.filePath) }
                        .onFailure { FileLogger.w(TAG, "无法计算当前指纹，按未知版本放行: $displayPath", it) }
                        .getOrNull()
                    val knownFp = versions.get(sessionId, displayPath)
                    if (currentFp != null && knownFp != null && currentFp != knownFp) {
                        FileLogger.w(TAG, "还原跳过（存在本会话未见过的改动）: $displayPath")
                        skipped += displayPath
                        continue
                    }

                    val snapshotContent = snapshotFile.readText()
                    // 文件在快照后被删除时 currentFp == null，同样按快照恢复。
                    fileLock.withLock(displayPath) {
                        fileAccess.writeFile(snapshot.filePath, snapshotContent, overwrite = true)
                    }
                    // 回滚是一次「外部写入」：所有会话手上的版本都过期了
                    fileAccess.fingerprint(snapshot.filePath)
                        ?.let { versions.recordExternal(displayPath, it) }
                    restoredFileCount++
                    FileLogger.i(TAG, "还原覆盖: cp=${cp.id} path=$displayPath")
                } else if (snapshot.changeType == "CREATE") {
                    // 创建快照意味着「这个文件是本会话新建的」，因此常规回滚就是把它删掉。
                    //
                    // 已知局限：CREATE 快照的 [CheckpointFileSnapshotEntity.fingerprint] 必然是 null
                    // （拍摄时文件还不存在），所以**无法**判断快照之后是否有人往这个文件里写过东西，
                    // 这里一律删除。要覆盖该场景需要在文件首次写入后补记一次指纹，属后续工作。
                    if (fileAccess.exists(snapshot.filePath)) {
                        fileLock.withLock(displayPath) {
                            fileAccess.delete(snapshot.filePath)
                        }
                        versions.forget(sessionId, displayPath)
                        restoredFileCount++
                        FileLogger.i(TAG, "还原删除: cp=${cp.id} path=$displayPath")
                    }
                }
            }
        }
        FileLogger.i(
            TAG,
            "还原结束: session=$sessionId 共处理 $restoredFileCount 个文件，跳过 ${skipped.size} 个"
        )
        CheckpointRestoreResult(restoredFileCount, skipped)
    }

    /**
     * 收集 [targetCheckpointId] 及其之后所有检查点中每个受影响文件的**最早**快照。
     *
     * 同一个文件在后续轮次可能被多次修改并拍下多份快照；以时间正序取最早一份，
     * 即代表该文件在 [targetCheckpointId] 之前的原始状态。
     */
    private suspend fun collectEarliestSnapshots(
        sessionId: String,
        targetCheckpointId: String
    ): List<CheckpointFileSnapshotEntity> {
        val allCheckpoints = checkpointDao.getCheckpointsForSession(sessionId)
        val targetIndex = allCheckpoints.indexOfFirst { it.id == targetCheckpointId }
        if (targetIndex == -1) return emptyList()

        val earliestByPath = LinkedHashMap<String, CheckpointFileSnapshotEntity>()
        for (cp in allCheckpoints.subList(targetIndex, allCheckpoints.size)) {
            val snapshots = checkpointDao.getFileSnapshotsForCheckpoint(cp.id)
            for (snapshot in snapshots) {
                if (snapshot.changeType == DETACHED_FILE_SNAPSHOT) continue
                earliestByPath.putIfAbsent(snapshot.filePath, snapshot)
            }
        }
        return earliestByPath.values.toList()
    }

    /**
     * 计算从 [targetCheckpointId] 起至当前磁盘状态的逐文件变更摘要与行级 Diff。
     *
     * 仅做只读扫描，不修改工作区文件；对大文件或二进制文件自动跳过 LCS 避免卡顿或 OOM，
     * 但仍将其列入结果供用户按文件还原。
     */
    suspend fun getCheckpointFileDiffs(
        sessionId: String,
        targetCheckpointId: String
    ): List<CheckpointFileDiff> = withContext(Dispatchers.IO) {
        val snapshots = collectEarliestSnapshots(sessionId, targetCheckpointId)
        if (snapshots.isEmpty()) return@withContext emptyList()

        snapshots.map { snapshot -> buildFileDiff(sessionId, snapshot) }
    }

    /**
     * 将 [targetCheckpointId] 及之后受影响的单个文件精准还原到检查点前状态，
     * 不影响同一轮次中的其他文件，也不截断对话历史。
     *
     * 并发保护语义与 [restoreCodeToCheckpoint] 完全一致：MODIFY 文件若检测到
     * 本会话未见过的外部改动，返回 [SingleFileRestoreOutcome.SKIPPED_CONFLICT]。
     */
    suspend fun restoreSingleFile(
        sessionId: String,
        targetCheckpointId: String,
        filePath: String
    ): SingleFileRestoreOutcome = withContext(Dispatchers.IO) {
        val snapshot = collectEarliestSnapshots(sessionId, targetCheckpointId)
            .firstOrNull { it.filePath == filePath }
            ?: return@withContext SingleFileRestoreOutcome.NOT_FOUND

        val displayPath = fileAccess.toDisplayPath(snapshot.filePath)
        when (snapshot.changeType) {
            "MODIFY" -> {
                val snapshotFile = File(baseCheckpointDir, snapshot.snapshotRelativePath)
                if (!snapshotFile.exists()) return@withContext SingleFileRestoreOutcome.NOT_FOUND

                val currentFp = runCatching { fileAccess.fingerprint(snapshot.filePath) }
                    .onFailure { FileLogger.w(TAG, "无法计算当前指纹，按未知版本放行: $displayPath", it) }
                    .getOrNull()
                val knownFp = versions.get(sessionId, displayPath)
                if (currentFp != null && knownFp != null && currentFp != knownFp) {
                    FileLogger.w(TAG, "单文件还原跳过（存在外部改动）: $displayPath")
                    return@withContext SingleFileRestoreOutcome.SKIPPED_CONFLICT
                }

                val snapshotContent = snapshotFile.readText(Charsets.UTF_8)
                fileLock.withLock(displayPath) {
                    fileAccess.writeFile(snapshot.filePath, snapshotContent, overwrite = true)
                }
                fileAccess.fingerprint(snapshot.filePath)
                    ?.let { versions.recordExternal(displayPath, it) }
                FileLogger.i(TAG, "单文件还原覆盖: cp=$targetCheckpointId path=$displayPath")
                SingleFileRestoreOutcome.RESTORED
            }
            "CREATE" -> {
                if (fileAccess.exists(snapshot.filePath)) {
                    fileLock.withLock(displayPath) {
                        fileAccess.delete(snapshot.filePath)
                    }
                    versions.forget(sessionId, displayPath)
                    FileLogger.i(TAG, "单文件还原删除: cp=$targetCheckpointId path=$displayPath")
                }
                SingleFileRestoreOutcome.RESTORED
            }
            else -> SingleFileRestoreOutcome.NOT_FOUND
        }
    }

    private suspend fun buildFileDiff(
        sessionId: String,
        snapshot: CheckpointFileSnapshotEntity
    ): CheckpointFileDiff {
        val displayPath = fileAccess.toDisplayPath(snapshot.filePath)
        val existsNow = runCatching { fileAccess.exists(snapshot.filePath) }.getOrDefault(false)

        if (snapshot.changeType == "CREATE") {
            if (!existsNow) {
                return CheckpointFileDiff(
                    filePath = snapshot.filePath,
                    displayPath = displayPath,
                    changeType = "CREATE",
                    addedLines = 0,
                    removedLines = 0,
                    diffLines = emptyList(),
                    isIdentical = true
                )
            }
            val currentBytes = try {
                fileAccess.readBytes(snapshot.filePath, MAX_DIFF_BYTES)
            } catch (_: FileReadTooLargeException) {
                return CheckpointFileDiff(
                    filePath = snapshot.filePath,
                    displayPath = displayPath,
                    changeType = "CREATE",
                    addedLines = 0,
                    removedLines = 0,
                    diffLines = emptyList(),
                    isTooLargeForDiff = true
                )
            } catch (_: Exception) {
                return CheckpointFileDiff(
                    filePath = snapshot.filePath,
                    displayPath = displayPath,
                    changeType = "CREATE",
                    addedLines = 0,
                    removedLines = 0,
                    diffLines = emptyList(),
                    isTooLargeForDiff = true
                )
            }
            if (isLikelyBinary(currentBytes)) {
                return CheckpointFileDiff(
                    filePath = snapshot.filePath,
                    displayPath = displayPath,
                    changeType = "CREATE",
                    addedLines = 0,
                    removedLines = 0,
                    diffLines = emptyList(),
                    isTooLargeForDiff = true
                )
            }
            val newText = String(currentBytes, Charsets.UTF_8)
            val lines = if (newText.isEmpty()) emptyList() else newText.split("\n")
            val truncated = lines.size > MAX_DIFF_LINES
            val displayLines = lines.take(MAX_DIFF_LINES).map {
                DiffDisplayLine(LineDiff.LineType.ADD, it)
            }
            return CheckpointFileDiff(
                filePath = snapshot.filePath,
                displayPath = displayPath,
                changeType = "CREATE",
                addedLines = lines.size,
                removedLines = 0,
                diffLines = displayLines,
                isTruncated = truncated
            )
        }

        // MODIFY
        val currentFp = if (existsNow) {
            runCatching { fileAccess.fingerprint(snapshot.filePath) }.getOrNull()
        } else null
        val knownFp = versions.get(sessionId, displayPath)
        val hasConflict = currentFp != null && knownFp != null && currentFp != knownFp

        val snapshotFile = File(baseCheckpointDir, snapshot.snapshotRelativePath)
        if (!snapshotFile.exists() || snapshotFile.length() > MAX_DIFF_BYTES) {
            return CheckpointFileDiff(
                filePath = snapshot.filePath,
                displayPath = displayPath,
                changeType = "MODIFY",
                addedLines = 0,
                removedLines = 0,
                diffLines = emptyList(),
                isTooLargeForDiff = true,
                hasExternalConflict = hasConflict
            )
        }
        val oldBytes = snapshotFile.readBytes()
        if (isLikelyBinary(oldBytes)) {
            return CheckpointFileDiff(
                filePath = snapshot.filePath,
                displayPath = displayPath,
                changeType = "MODIFY",
                addedLines = 0,
                removedLines = 0,
                diffLines = emptyList(),
                isTooLargeForDiff = true,
                hasExternalConflict = hasConflict
            )
        }
        val oldText = String(oldBytes, Charsets.UTF_8)

        if (!existsNow) {
            val oldLines = if (oldText.isEmpty()) emptyList() else oldText.split("\n")
            val truncated = oldLines.size > MAX_DIFF_LINES
            return CheckpointFileDiff(
                filePath = snapshot.filePath,
                displayPath = displayPath,
                changeType = "MODIFY",
                addedLines = 0,
                removedLines = oldLines.size,
                diffLines = oldLines.take(MAX_DIFF_LINES).map {
                    DiffDisplayLine(LineDiff.LineType.REMOVE, it)
                },
                isTruncated = truncated,
                hasExternalConflict = hasConflict
            )
        }

        val currentBytes = try {
            fileAccess.readBytes(snapshot.filePath, MAX_DIFF_BYTES)
        } catch (_: Exception) {
            return CheckpointFileDiff(
                filePath = snapshot.filePath,
                displayPath = displayPath,
                changeType = "MODIFY",
                addedLines = 0,
                removedLines = 0,
                diffLines = emptyList(),
                isTooLargeForDiff = true,
                hasExternalConflict = hasConflict
            )
        }
        if (isLikelyBinary(currentBytes)) {
            return CheckpointFileDiff(
                filePath = snapshot.filePath,
                displayPath = displayPath,
                changeType = "MODIFY",
                addedLines = 0,
                removedLines = 0,
                diffLines = emptyList(),
                isTooLargeForDiff = true,
                hasExternalConflict = hasConflict
            )
        }

        val newText = String(currentBytes, Charsets.UTF_8)
        if (oldText == newText) {
            return CheckpointFileDiff(
                filePath = snapshot.filePath,
                displayPath = displayPath,
                changeType = "MODIFY",
                addedLines = 0,
                removedLines = 0,
                diffLines = emptyList(),
                isIdentical = true,
                hasExternalConflict = hasConflict
            )
        }

        val oldLineCount = oldText.count { it == '\n' } + 1
        val newLineCount = newText.count { it == '\n' } + 1
        if (oldLineCount.toLong() * newLineCount.toLong() > MAX_LCS_CELLS) {
            return CheckpointFileDiff(
                filePath = snapshot.filePath,
                displayPath = displayPath,
                changeType = "MODIFY",
                addedLines = (newLineCount - oldLineCount).coerceAtLeast(0),
                removedLines = (oldLineCount - newLineCount).coerceAtLeast(0),
                diffLines = emptyList(),
                isTooLargeForDiff = true,
                hasExternalConflict = hasConflict
            )
        }

        val rawDiff = LineDiff.diff(oldText, newText)
        val added = rawDiff.count { it.type == LineDiff.LineType.ADD }
        val removed = rawDiff.count { it.type == LineDiff.LineType.REMOVE }
        val (collapsed, truncated) = collapseDiffContext(rawDiff)
        return CheckpointFileDiff(
            filePath = snapshot.filePath,
            displayPath = displayPath,
            changeType = "MODIFY",
            addedLines = added,
            removedLines = removed,
            diffLines = collapsed,
            isTruncated = truncated,
            hasExternalConflict = hasConflict
        )
    }

    /**
     * 删除 Session 关联的所有 Checkpoint 快照与记录
     */
    suspend fun clearSessionCheckpoints(sessionId: String) = withContext(Dispatchers.IO) {
        activeCheckpointIds.remove(sessionId)
        checkpointDao.deleteFileSnapshotsForSession(sessionId)
        checkpointDao.deleteCheckpointsForSession(sessionId)
        val sessionDir = File(baseCheckpointDir, sessionId)
        if (sessionDir.exists()) {
            sessionDir.deleteRecursively()
        }
    }

    companion object {
        private const val TAG = "CheckpointManager"

        // 与 RemoteSftpFileAccess 的远程整文件上限一致：8 MiB。
        private const val MAX_SNAPSHOT_BYTES = 8L * 1024 * 1024

        // 单文件逐行 Diff 读取上限：512 KiB。
        private const val MAX_DIFF_BYTES = 512L * 1024

        // LCS DP 矩阵上限（约 400,000 格 ≈ 1.6 MB），防止大文件触发 OOM 或主线程外长时间计算。
        private const val MAX_LCS_CELLS = 400_000L

        private const val DIFF_CONTEXT_LINES = 3
        private const val MAX_DIFF_LINES = 200

        internal fun isLikelyBinary(bytes: ByteArray): Boolean {
            val checkLen = minOf(bytes.size, 8192)
            for (i in 0 until checkLen) {
                if (bytes[i] == 0.toByte()) return true
            }
            return false
        }

        /**
         * 将完整行级 Diff 折叠为仅保留改动行及其前后 [contextLines] 行上下文的紧凑视图，
         * 被折叠的间隔以 `isSeparator = true` 的省略行标记，最多输出 [maxLines] 行。
         */
        internal fun collapseDiffContext(
            lines: List<LineDiff.DiffLine>,
            contextLines: Int = DIFF_CONTEXT_LINES,
            maxLines: Int = MAX_DIFF_LINES
        ): Pair<List<DiffDisplayLine>, Boolean> {
            if (lines.isEmpty()) return emptyList<DiffDisplayLine>() to false
            val keep = BooleanArray(lines.size)
            for (i in lines.indices) {
                if (lines[i].type != LineDiff.LineType.CONTEXT) {
                    val start = (i - contextLines).coerceAtLeast(0)
                    val end = (i + contextLines).coerceAtMost(lines.lastIndex)
                    for (k in start..end) keep[k] = true
                }
            }

            val out = ArrayList<DiffDisplayLine>(minOf(lines.size, maxLines))
            var skipping = false
            for (i in lines.indices) {
                if (keep[i]) {
                    if (skipping && out.isNotEmpty()) {
                        if (out.size >= maxLines) return out to true
                        out.add(DiffDisplayLine(LineDiff.LineType.CONTEXT, "...", isSeparator = true))
                    }
                    skipping = false
                    if (out.size >= maxLines) return out to true
                    out.add(DiffDisplayLine(lines[i].type, lines[i].text))
                } else {
                    skipping = true
                }
            }
            return out to false
        }
    }
}
