package com.aicode.feature.agent.domain.container

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CommandOutputSpoolTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun completeOutputIsDiscardedWhenNotTruncated() {
        val dir = tempFolder.newFolder("aicode-clean")
        val spool = CommandOutputSpool.create(dir, "bash")!!
        spool.writeLine("line one")
        spool.writeLine("line two")

        assertNull(spool.finish(truncated = false))
        assertFalse(File(dir, "tool-output").listFiles().orEmpty().any { it.name.endsWith(".log") })
    }

    @Test
    fun truncatedOutputKeepsFullLogAndReturnsContainerPath() {
        val dir = tempFolder.newFolder("aicode-trunc")
        val spool = CommandOutputSpool.create(dir, "bash")!!
        spool.writeLine("line one")
        spool.writeLine("line two")

        val path = spool.finish(truncated = true)

        assertTrue(path != null && path.startsWith("~/.aicode/tool-output/bash-"))
        val saved = File(dir, "tool-output").listFiles().orEmpty().filter { it.name.endsWith(".log") }
        assertEquals(1, saved.size)
        assertTrue(saved.single().readText().contains("line two"))
    }

    @Test
    fun concurrentSpoolsUseDistinctFilesAndRespectCapAndPruning() {
        val dir = tempFolder.newFolder("aicode-cap")
        val s1 = CommandOutputSpool.create(dir, "bash", maxChars = 20L, maxRetainedFiles = 2)!!
        s1.writeLine("1234567890")
        s1.writeLine("abcdefghijklmno")
        s1.writeLine("should-be-omitted")
        val p1 = s1.finish(truncated = true)!!

        val s2 = CommandOutputSpool.create(dir, "bash", maxChars = 100L, maxRetainedFiles = 2)!!
        s2.writeLine("second")
        val p2 = s2.finish(truncated = true)!!
        assertNotEquals(p1, p2)

        val firstFile = File(File(dir, "tool-output"), p1.substringAfterLast('/'))
        val content = firstFile.readText()
        assertTrue(content.contains("完整输出超过落盘上限"))
        assertFalse(content.contains("should-be-omitted"))

        // 第三个文件创建时应自动清理最旧文件，总数保持 <= 2
        val s3 = CommandOutputSpool.create(dir, "bash", maxChars = 100L, maxRetainedFiles = 2)!!
        s3.writeLine("third")
        s3.finish(truncated = true)
        val remaining = File(dir, "tool-output").listFiles().orEmpty().filter { it.name.endsWith(".log") }
        assertEquals(2, remaining.size)
    }
}
