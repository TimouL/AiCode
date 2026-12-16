package com.aicode.feature.agent.domain.checkpoint

import android.content.Context
import com.aicode.R
import com.aicode.core.util.LineDiff
import com.aicode.feature.agent.data.local.dao.CheckpointDao
import com.aicode.feature.agent.data.local.entity.CheckpointEntity
import com.aicode.feature.agent.data.local.entity.CheckpointFileSnapshotEntity
import com.aicode.feature.agent.domain.tool.FileVersionRegistry
import com.aicode.feature.agent.domain.tool.WorkspaceFileLock
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.FileEntry
import com.aicode.feature.workspace.domain.FileReadTooLargeException
import com.aicode.feature.workspace.domain.readBytesBounded
import com.aicode.feature.workspace.domain.sha256Fingerprint
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.file.NoSuchFileException

/**
 * 检查点文件改动 Diff 汇总与单文件精准回滚测试。
 */
class CheckpointManagerDiffTest {

    private val root: File = File(System.getProperty("java.io.tmpdir"), "cp-diff-test-${System.nanoTime()}").apply { mkdirs() }
    private val filesDir = File(root, "files").apply { mkdirs() }
    private val workspace = File(root, "workspace").apply { mkdirs() }

    private val dao = FakeCheckpointDao()
    private val fileAccess = LocalFileAccess()
    private val versions = FileVersionRegistry()
    private val context: Context = mockk()

    init {
        every { context.filesDir } returns filesDir
        every { context.getString(R.string.checkpoint_snapshot_too_large, *anyVararg()) } returns "too large"
    }

    private val manager = CheckpointManager(
        context,
        dao,
        fileAccess,
        WorkspaceFileLock(),
        versions
    )

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun getCheckpointFileDiffs_aggregatesAcrossTurnsUsingEarliestSnapshot() = runTest {
        val modified = File(workspace, "app.kt").apply { writeText("line1\nline2\nline3") }.absolutePath
        val created = File(workspace, "helper.kt").absolutePath

        val cp1 = manager.createCheckpoint("s1", "m1", "第一轮")
        manager.beforeFileModified("s1", modified)
        fileAccess.writeFile(modified, "line1\nline2-v1\nline3", overwrite = true)

        // 第二轮继续改同一个文件，并新建一个文件
        manager.createCheckpoint("s1", "m2", "第二轮")
        manager.beforeFileModified("s1", modified)
        fileAccess.writeFile(modified, "line1\nline2-v2\nline3\nline4", overwrite = true)
        manager.beforeFileModified("s1", created)
        fileAccess.writeFile(created, "fun hi() {}\nfun bye() {}", overwrite = true)

        val diffs = manager.getCheckpointFileDiffs("s1", cp1.id)
        assertEquals(2, diffs.size)

        val modDiff = diffs.first { it.filePath == modified }
        assertEquals("MODIFY", modDiff.changeType)
        assertEquals(2, modDiff.addedLines) // line2-v2, line4
        assertEquals(1, modDiff.removedLines) // line2
        assertFalse(modDiff.isIdentical)

        val createDiff = diffs.first { it.filePath == created }
        assertEquals("CREATE", createDiff.changeType)
        assertEquals(2, createDiff.addedLines)
        assertEquals(0, createDiff.removedLines)
        assertFalse(createDiff.isIdentical)
    }

    @Test
    fun restoreSingleFile_revertsOnlySelectedFileLeavingOthersIntact() = runTest {
        val fileA = File(workspace, "a.kt").apply { writeText("old A") }.absolutePath
        val fileB = File(workspace, "b.kt").apply { writeText("old B") }.absolutePath

        val cp = manager.createCheckpoint("s1", "m1", "同时修改两个文件")
        manager.beforeFileModified("s1", fileA)
        fileAccess.writeFile(fileA, "new A", overwrite = true)
        manager.beforeFileModified("s1", fileB)
        fileAccess.writeFile(fileB, "new B", overwrite = true)

        val outcome = manager.restoreSingleFile("s1", cp.id, fileA)

        assertEquals(SingleFileRestoreOutcome.RESTORED, outcome)
        assertEquals("old A", File(fileA).readText())
        assertEquals("其他文件必须保持原样", "new B", File(fileB).readText())

        val refreshed = manager.getCheckpointFileDiffs("s1", cp.id)
        val diffA = refreshed.first { it.filePath == fileA }
        val diffB = refreshed.first { it.filePath == fileB }
        assertTrue("已还原文件应标记为一致", diffA.isIdentical)
        assertFalse("未还原文件仍应展示差异", diffB.isIdentical)
    }

    @Test
    fun restoreSingleFile_deletesCreatedFile() = runTest {
        val created = File(workspace, "new_feature.kt").absolutePath
        val cp = manager.createCheckpoint("s1", "m1", "新建文件")
        manager.beforeFileModified("s1", created)
        fileAccess.writeFile(created, "val x = 1", overwrite = true)

        val outcome = manager.restoreSingleFile("s1", cp.id, created)

        assertEquals(SingleFileRestoreOutcome.RESTORED, outcome)
        assertFalse(File(created).exists())

        val refreshed = manager.getCheckpointFileDiffs("s1", cp.id).single()
        assertTrue(refreshed.isIdentical)
    }

    @Test
    fun restoreSingleFile_skipsWhenExternalConflictDetected() = runTest {
        val shared = File(workspace, "shared.kt").apply { writeText("v0") }.absolutePath
        val cp = manager.createCheckpoint("s1", "m1", "修改共享文件")
        manager.beforeFileModified("s1", shared)
        fileAccess.writeFile(shared, "v1-agent", overwrite = true)
        versions.record("s1", shared, fileAccess.fingerprint(shared)!!)

        // 外部进程在会话不知情的情况下改写了文件
        File(shared).writeText("v2-external")

        val diff = manager.getCheckpointFileDiffs("s1", cp.id).single()
        assertTrue("Diff 摘要应提示外部冲突", diff.hasExternalConflict)

        val outcome = manager.restoreSingleFile("s1", cp.id, shared)
        assertEquals(SingleFileRestoreOutcome.SKIPPED_CONFLICT, outcome)
        assertEquals("外部改动必须被保留", "v2-external", File(shared).readText())
    }

    @Test
    fun collapseDiffContext_insertsSeparatorsAndRespectsMaxLines() {
        val lines = buildList {
            add(LineDiff.DiffLine(LineDiff.LineType.ADD, "first change"))
            repeat(15) { add(LineDiff.DiffLine(LineDiff.LineType.CONTEXT, "ctx-$it")) }
            add(LineDiff.DiffLine(LineDiff.LineType.REMOVE, "second change"))
        }

        val (collapsed, truncated) = CheckpointManager.collapseDiffContext(
            lines = lines,
            contextLines = 2,
            maxLines = 50
        )

        assertFalse(truncated)
        assertTrue("中间大段上下文应被折叠为分隔行", collapsed.any { it.isSeparator })
        assertTrue("折叠后行数应显著小于原文", collapsed.size < lines.size)

        val (clipped, isTruncated) = CheckpointManager.collapseDiffContext(
            lines = lines,
            contextLines = 2,
            maxLines = 4
        )
        assertTrue(isTruncated)
        assertEquals(4, clipped.size)
    }

    private class FakeCheckpointDao : CheckpointDao {
        private val checkpoints = mutableListOf<CheckpointEntity>()
        private val snapshots = mutableListOf<CheckpointFileSnapshotEntity>()

        override suspend fun insertCheckpoint(checkpoint: CheckpointEntity) {
            checkpoints.removeAll { it.id == checkpoint.id }
            checkpoints += checkpoint
        }

        override suspend fun insertFileSnapshot(snapshot: CheckpointFileSnapshotEntity) {
            snapshots.removeAll { it.id == snapshot.id }
            snapshots += snapshot
        }

        override suspend fun getCheckpointsForSession(sessionId: String): List<CheckpointEntity> =
            checkpoints.filter { it.sessionId == sessionId }.sortedBy { it.createdAt }

        override suspend fun getCheckpointBySessionAndMessage(sessionId: String, messageId: String): CheckpointEntity? =
            checkpoints.firstOrNull { it.sessionId == sessionId && it.userMessageId == messageId }

        override suspend fun getCheckpointById(checkpointId: String): CheckpointEntity? =
            checkpoints.firstOrNull { it.id == checkpointId }

        override suspend fun getFileSnapshotsForCheckpoint(checkpointId: String): List<CheckpointFileSnapshotEntity> =
            snapshots.filter { it.checkpointId == checkpointId }

        override suspend fun countSnapshot(checkpointId: String, filePath: String): Int =
            snapshots.count { it.checkpointId == checkpointId && it.filePath == filePath }

        override suspend fun deleteCheckpointsForSession(sessionId: String) {
            checkpoints.removeAll { it.sessionId == sessionId }
        }

        override suspend fun deleteFileSnapshotsForSession(sessionId: String) {
            val ids = checkpoints.filter { it.sessionId == sessionId }.map { it.id }.toSet()
            snapshots.removeAll { it.checkpointId in ids }
        }

        override suspend fun deleteCheckpointsBefore(cutoffTimestamp: Long) {
            checkpoints.removeAll { it.createdAt < cutoffTimestamp }
        }
    }

    private class LocalFileAccess : FileAccessProvider {
        override fun readFile(path: String): String = File(path).readText()
        override fun writeFile(path: String, content: String, overwrite: Boolean, encoding: Charset) {
            File(path).parentFile?.mkdirs()
            File(path).writeText(content, encoding)
        }
        override fun exists(path: String): Boolean = File(path).exists()
        override fun delete(path: String) { File(path).delete() }
        override fun readLines(path: String): Sequence<String> = throw UnsupportedOperationException()
        override fun isDirectory(path: String): Boolean = throw UnsupportedOperationException()
        override fun isFile(path: String): Boolean = throw UnsupportedOperationException()
        override fun fileSize(path: String): Long = throw UnsupportedOperationException()
        override fun lastModified(path: String): Long = throw UnsupportedOperationException()
        override fun fingerprint(path: String): String? {
            val file = File(path)
            if (!file.isFile) return null
            return sha256Fingerprint(file.readBytes())
        }
        override fun permissions(path: String): String = throw UnsupportedOperationException()
        override fun listFiles(path: String): List<FileEntry> = throw UnsupportedOperationException()
        override fun readBytes(path: String): ByteArray = File(path).readBytes()
        override fun readBytes(path: String, maxBytes: Long): ByteArray {
            val file = File(path)
            if (!file.isFile) throw NoSuchFileException(file.path)
            if (file.length() > maxBytes) throw FileReadTooLargeException(maxBytes)
            return file.inputStream().use { it.readBytesBounded(maxBytes) }
        }
        override fun resolvePath(path: String, followFinalLink: Boolean): String = throw UnsupportedOperationException()
        override fun writeBytes(path: String, bytes: ByteArray, overwrite: Boolean) {
            File(path).parentFile?.mkdirs()
            File(path).writeBytes(bytes)
        }
        override fun writeStream(path: String, input: InputStream, overwrite: Boolean): Long = throw UnsupportedOperationException()
        override fun listFilesRecursive(path: String, maxDepth: Int): List<String> = emptyList()
        override fun copyToLocal(path: String): File = throw UnsupportedOperationException()
        override fun deleteRecursively(path: String) = throw UnsupportedOperationException()
        override fun rename(path: String, newPath: String) = throw UnsupportedOperationException()
        override fun copy(path: String, newPath: String, overwrite: Boolean) = throw UnsupportedOperationException()
        override fun move(path: String, newPath: String, overwrite: Boolean) = throw UnsupportedOperationException()
        override fun mkdirs(path: String) = throw UnsupportedOperationException()
        override fun parentPath(path: String): String? = throw UnsupportedOperationException()
        override fun toDisplayPath(path: String): String = path
    }
}
