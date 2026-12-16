package com.aicode.feature.agent.domain.tool.ui

import com.aicode.feature.agent.presentation.component.HtmlCardPoolState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HtmlCardSandboxAndParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseHtmlCardSpec_parsesTransportPayloadWithActionsAndClampHeight() {
        val raw = """
            {
              "status": "success",
              "data": {
                "content": "已在聊天中渲染交互 HTML 卡片",
                "card_id": "abc_123-XYZ!",
                "title": "登录页原型",
                "summary": "暗色卡片风格",
                "local_path": "/data/user/0/com.aicode/files/aicode/html-cards/abc.html",
                "source_type": "file",
                "source_path": "~/workspace/preview.html",
                "source_dir": "/tmp/ws",
                "height_dp": 999,
                "actions": [
                  {"label": "采用方案", "message": "确认采用方案 A", "mode": "send"},
                  {"label": "微调颜色", "message": "把主色改成蓝色：", "mode": "draft"},
                  {"label": "再给一版", "message": "再设计一版更简洁的"},
                  {"label": "超出上限会被忽略", "message": "ignore"}
                ]
              }
            }
        """.trimIndent()

        val spec = parseHtmlCardSpec(raw)
        assertNotNull(spec)
        spec!!
        assertEquals("abc_123-XYZ", spec.cardId)
        assertEquals("登录页原型", spec.title)
        assertEquals("暗色卡片风格", spec.summary)
        assertEquals(HtmlCardSourceType.FILE, spec.sourceType)
        assertEquals("~/workspace/preview.html", spec.sourcePath)
        assertEquals("/tmp/ws", spec.sourceDir)
        assertEquals(HtmlCardSpec.MAX_HEIGHT_DP, spec.preferredHeightDp)
        assertEquals(3, spec.actions.size)
        assertEquals(HtmlCardActionMode.SEND, spec.actions[0].mode)
        assertEquals(HtmlCardActionMode.DRAFT, spec.actions[1].mode)
        assertEquals(HtmlCardActionMode.SEND, spec.actions[2].mode)
    }

    @Test
    fun parseHtmlCardSpec_returnsNullOnErrorStatusOrMissingFields() {
        val errorJson = """{"status":"error","message":"failed","code":"ERR"}"""
        assertNull(parseHtmlCardSpec(errorJson))
        assertNull(parseHtmlCardSpec("plain text without json"))
        assertNull(parseHtmlCardSpec("""{"status":"success","data":{"title":"no id"}}"""))
    }

    @Test
    fun cspHeader_strictOfflineBlocksExternalAndRelaxedAllowsHttpsOnly() {
        val offline = HtmlCardSandboxPolicy.cspHeader(allowExternalResources = false)
        assertTrue(offline.contains("connect-src 'none'"))
        assertTrue(offline.contains("frame-src 'none'"))
        assertTrue(offline.contains("object-src 'none'"))
        assertFalse(offline.contains("https:"))

        val relaxed = HtmlCardSandboxPolicy.cspHeader(allowExternalResources = true)
        assertTrue(relaxed.contains("script-src 'self' 'unsafe-inline' https:"))
        assertTrue(relaxed.contains("frame-src 'none'"))
        assertTrue(relaxed.contains("object-src 'none'"))
        assertTrue(relaxed.contains("base-uri 'none'"))
    }

    @Test
    fun isAllowedNavigation_blocksExternalAndDangerousSchemes() {
        val indexUrl = HtmlCardSandboxPolicy.cardIndexUrl("card1")
        assertTrue(HtmlCardSandboxPolicy.isAllowedNavigation(indexUrl, indexUrl))
        assertTrue(HtmlCardSandboxPolicy.isAllowedNavigation("$indexUrl#section-2", indexUrl))

        assertFalse(HtmlCardSandboxPolicy.isAllowedNavigation("https://example.com", indexUrl))
        assertFalse(HtmlCardSandboxPolicy.isAllowedNavigation("http://127.0.0.1:8080", indexUrl))
        assertFalse(HtmlCardSandboxPolicy.isAllowedNavigation("file:///etc/passwd", indexUrl))
        assertFalse(HtmlCardSandboxPolicy.isAllowedNavigation("content://com.android.contacts", indexUrl))
        assertFalse(HtmlCardSandboxPolicy.isAllowedNavigation("intent://scan/#Intent;end", indexUrl))
        assertFalse(HtmlCardSandboxPolicy.isAllowedNavigation("javascript:alert(1)", indexUrl))
        assertFalse(HtmlCardSandboxPolicy.isAllowedNavigation(null, indexUrl))
    }

    @Test
    fun resolveSafeAssetFile_allowsSubFileAndBlocksPathTraversal() {
        val root = tempFolder.newFolder("workspace")
        val sub = File(root, "assets").apply { mkdirs() }
        val okFile = File(sub, "app.css").apply { writeText("body{}") }
        val outside = tempFolder.newFile("secret.txt").apply { writeText("secret") }

        val resolved = HtmlCardSandboxPolicy.resolveSafeAssetFile(root, "assets/app.css")
        assertEquals(okFile.canonicalFile, resolved)

        assertNull(HtmlCardSandboxPolicy.resolveSafeAssetFile(root, "../${outside.name}"))
        assertNull(HtmlCardSandboxPolicy.resolveSafeAssetFile(root, "assets/../../${outside.name}"))
        assertNull(HtmlCardSandboxPolicy.resolveSafeAssetFile(root, "assets"))
        assertNull(HtmlCardSandboxPolicy.resolveSafeAssetFile(root, ""))
    }

    @Test
    fun injectHtmlPreamble_handlesFullDocumentAndFragmentWithoutDuplicateViewport() {
        val themeCss = ":root{--aicode-primary:#3B82F6;}"

        val fullDoc = "<!DOCTYPE html><html><head><title>Demo</title></head><body><h1>Hi</h1></body></html>"
        val injectedFull = HtmlCardSandboxPolicy.injectHtmlPreamble(
            rawHtml = fullDoc,
            themeCss = themeCss,
            isDark = true,
            lockInlineVerticalScroll = true
        )
        assertTrue(injectedFull.contains("--aicode-primary:#3B82F6;"))
        assertTrue(injectedFull.contains("color-scheme:dark;"))
        assertTrue(injectedFull.contains("window.aicodeCard"))
        assertTrue(injectedFull.contains("overflow-y:hidden"))
        assertTrue(injectedFull.contains("name=\"viewport\""))

        val withViewport = "<html><head><meta name=\"viewport\" content=\"width=device-width\"></head><body></body></html>"
        val injectedViewport = HtmlCardSandboxPolicy.injectHtmlPreamble(
            rawHtml = withViewport,
            themeCss = themeCss,
            isDark = false,
            lockInlineVerticalScroll = false
        )
        assertEquals(1, Regex("(?i)name\\s*=\\s*[\"']viewport[\"']").findAll(injectedViewport).count())
        assertFalse(injectedViewport.contains("overflow-y:hidden"))

        val fragment = "<button onclick=\"aicodeCard.send('ok')\">OK</button>"
        val injectedFragment = HtmlCardSandboxPolicy.injectHtmlPreamble(
            rawHtml = fragment,
            themeCss = themeCss,
            isDark = false,
            lockInlineVerticalScroll = true
        )
        assertTrue(injectedFragment.startsWith("<!DOCTYPE html><html><head>"))
        assertTrue(injectedFragment.contains(fragment))
    }

    @Test
    fun htmlCardPoolState_enforcesLruAndDoesNotAutoStealOnRevisit() {
        val pool = HtmlCardPoolState(maxActiveCards = 2)
        pool.registerAutoActivate("c1")
        pool.registerAutoActivate("c2")
        assertTrue(pool.isActive("c1"))
        assertTrue(pool.isActive("c2"))

        // 第 3 张卡片首次出现，挤出最旧的 c1
        pool.registerAutoActivate("c3")
        assertFalse(pool.isActive("c1"))
        assertTrue(pool.isActive("c2"))
        assertTrue(pool.isActive("c3"))

        // 滚回历史看到 c1 时再次 registerAutoActivate，不应自动抢占
        pool.registerAutoActivate("c1")
        assertFalse(pool.isActive("c1"))
        assertTrue(pool.isActive("c2"))
        assertTrue(pool.isActive("c3"))

        // 用户手动点击激活 c1，挤出最旧的 c2
        pool.activate("c1")
        assertTrue(pool.isActive("c1"))
        assertFalse(pool.isActive("c2"))
        assertTrue(pool.isActive("c3"))

        // 外链状态按卡片独立切换
        assertFalse(pool.isExternalAllowed("c1"))
        assertTrue(pool.toggleExternalAllowed("c1"))
        assertTrue(pool.isExternalAllowed("c1"))
        assertFalse(pool.isExternalAllowed("c3"))
    }
}
