package com.aicode.feature.workspace.data.repository

import com.aicode.feature.workspace.domain.model.Workspace
import com.aicode.feature.workspace.domain.model.WorkspaceType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

class WorkspaceDeletionLogicTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun defaultInternalAndRemoteWorkspacesAreProtected() {
        val localDefault = Workspace(name = "default", path = "/projects/default", type = WorkspaceType.INTERNAL)
        val remoteDefault = Workspace(name = "default", path = "/home/u/ws/default", type = WorkspaceType.REMOTE)
        val externalNamedDefault = Workspace(name = "default", path = "/sdcard/default", type = WorkspaceType.EXTERNAL_LOCAL)
        val otherInternal = Workspace(name = "demo", path = "/projects/demo", type = WorkspaceType.INTERNAL)

        assertTrue(WorkspaceRepository.isProtectedWorkspace(localDefault))
        assertTrue(WorkspaceRepository.isProtectedWorkspace(remoteDefault))
        assertFalse(WorkspaceRepository.isProtectedWorkspace(externalNamedDefault))
        assertFalse(WorkspaceRepository.isProtectedWorkspace(otherInternal))
    }

    @Test
    fun canDeleteWorkspaceRespectsDefaultProtectionAndLastAvailableRule() {
        val defaultWs = Workspace(name = "default", path = "/projects/default", type = WorkspaceType.INTERNAL)
        val demoWs = Workspace(name = "demo", path = "/projects/demo", type = WorkspaceType.INTERNAL)
        val offlineExternal = Workspace(
            name = "usb",
            path = "/storage/usb",
            type = WorkspaceType.EXTERNAL_LOCAL,
            available = false
        )

        val list = listOf(defaultWs, demoWs, offlineExternal)
        assertFalse(WorkspaceRepository.canDeleteWorkspace(defaultWs, list))
        assertTrue(WorkspaceRepository.canDeleteWorkspace(demoWs, list))
        assertTrue(WorkspaceRepository.canDeleteWorkspace(offlineExternal, list))

        // 若场上只剩一个可用非 default 工作区和一个失联外部工作区：失联的可删，唯一可用的不可删
        val singleAvailableList = listOf(demoWs, offlineExternal)
        assertFalse(WorkspaceRepository.canDeleteWorkspace(demoWs, singleAvailableList))
        assertTrue(WorkspaceRepository.canDeleteWorkspace(offlineExternal, singleAvailableList))

        // 后端标记 canDelete = false 的工作区不可删除；同实例同名不同 id 的工作区按 ref 区分
        val lockedPluginWs = Workspace(name = "same", path = "/p/1", id = "id-1", canDelete = false)
        val normalPluginWs = Workspace(name = "same", path = "/p/2", id = "id-2", canDelete = true)
        val pluginList = listOf(lockedPluginWs, normalPluginWs)
        assertFalse(WorkspaceRepository.canDeleteWorkspace(lockedPluginWs, pluginList))
        assertTrue(WorkspaceRepository.canDeleteWorkspace(normalPluginWs, pluginList))
    }

    @Test
    fun deleteLocalDirectorySafelyDeletesReadOnlySubtree() = runBlocking {
        val root = tempFolder.newFolder("ws_readonly")
        val roDir = File(root, "pkg/mod").apply { mkdirs() }
        val roFile = File(roDir, "go.mod").apply { writeText("module demo") }
        roFile.setWritable(false)
        roDir.setWritable(false)
        File(root, "pkg").setWritable(false)

        val deleted = WorkspaceRepository.deleteLocalDirectorySafely(root, maxAttempts = 2, retryDelayMs = 10L)

        assertTrue(deleted)
        assertFalse(Files.exists(root.toPath(), LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun deleteLocalDirectorySafelyDoesNotFollowSymlinksOrLoops() = runBlocking {
        val externalTargetDir = tempFolder.newFolder("external_precious")
        val preciousFile = File(externalTargetDir, "keep.txt").apply { writeText("important") }

        val root = tempFolder.newFolder("ws_symlinks")
        val nested = File(root, "nested").apply { mkdirs() }
        Files.createSymbolicLink(File(root, "link_outside").toPath(), externalTargetDir.toPath())
        Files.createSymbolicLink(File(nested, "loop_self").toPath(), root.toPath())
        Files.createSymbolicLink(File(root, "broken_link").toPath(), File(root, "missing_target").toPath())

        val deleted = WorkspaceRepository.deleteLocalDirectorySafely(root, maxAttempts = 2, retryDelayMs = 10L)

        assertTrue(deleted)
        assertFalse(Files.exists(root.toPath(), LinkOption.NOFOLLOW_LINKS))
        assertTrue("绝不能通过符号链接误删外部目录内容", preciousFile.exists())
        assertEquals("important", preciousFile.readText())
    }

    @Test
    fun deleteLocalDirectorySafelySucceedsWhenDirectoryAlreadyMissing() = runBlocking {
        val missing = File(tempFolder.root, "not_exists")
        assertTrue(WorkspaceRepository.deleteLocalDirectorySafely(missing))
    }

    @Test
    fun resolveRemoteDeletePathAcceptsDirectChildAndRejectsTraversal() {
        assertEquals(
            "/home/dev/workspaces/app",
            WorkspaceRepository.resolveRemoteDeletePath(
                remoteWorkspacePath = "/home/dev/workspaces/",
                name = "app",
                targetPath = "/home/dev/workspaces/app"
            )
        )
        assertEquals(
            "/home/dev/workspaces/my app",
            WorkspaceRepository.resolveRemoteDeletePath(
                remoteWorkspacePath = "/home/dev/workspaces",
                name = "my app",
                targetPath = null
            )
        )
        assertNull(WorkspaceRepository.resolveRemoteDeletePath("/home/dev/workspaces", "", null))
        assertNull(WorkspaceRepository.resolveRemoteDeletePath("/home/dev/workspaces", "..", null))
        assertNull(WorkspaceRepository.resolveRemoteDeletePath("/home/dev/workspaces", "a/b", null))
        assertNull(WorkspaceRepository.resolveRemoteDeletePath("/", "app", null))
    }
}
