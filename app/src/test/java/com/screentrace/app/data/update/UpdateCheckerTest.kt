package com.screentrace.app.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UpdateCheckerTest {

    @Test
    fun `isNewerVersion compares semver segments accurately`() {
        assertTrue(UpdateChecker.isNewerVersion("v1.2.1", "1.2.0"))
        assertTrue(UpdateChecker.isNewerVersion("v1.10.0", "1.2.0"))
        assertTrue(UpdateChecker.isNewerVersion("2.0", "1.9.9"))
        assertFalse(UpdateChecker.isNewerVersion("v1.2.0", "1.2.0"))
        assertFalse(UpdateChecker.isNewerVersion("v1.1.9", "1.2.0"))
        assertFalse(UpdateChecker.isNewerVersion("1.2.0-beta1", "1.2.0"))
    }

    @Test
    fun `shouldAutoCheck respects default-off toggle and 24h cooldown`() {
        val now = 1_000_000_000L
        assertFalse(UpdateChecker.shouldAutoCheck(enabled = false, lastCheckedMs = 0L, nowMs = now))
        assertTrue(UpdateChecker.shouldAutoCheck(enabled = true, lastCheckedMs = 0L, nowMs = now))
        assertFalse(
            UpdateChecker.shouldAutoCheck(
                enabled = true,
                lastCheckedMs = now - UpdateChecker.COOLDOWN_MS + 1_000L,
                nowMs = now
            )
        )
        assertTrue(
            UpdateChecker.shouldAutoCheck(
                enabled = true,
                lastCheckedMs = now - UpdateChecker.COOLDOWN_MS,
                nowMs = now
            )
        )
    }

    @Test
    fun `parseLatestReleaseJson prefers apk asset url and falls back to html url`() {
        val withApk = """
            {
              "tag_name": "v1.3.0",
              "name": "ScreenTrace 1.3.0",
              "body": "- Google Drive sign-in\n- Bug fixes",
              "html_url": "https://github.com/Sunbeam-5/ScreenTrace/releases/tag/v1.3.0",
              "assets": [
                {
                  "name": "ScreenTrace-v1.3.0.apk",
                  "browser_download_url": "https://github.com/Sunbeam-5/ScreenTrace/releases/download/v1.3.0/ScreenTrace-v1.3.0.apk"
                }
              ]
            }
        """.trimIndent()
        val parsedApk = UpdateChecker.parseLatestReleaseJson(withApk)
        assertNotNull(parsedApk)
        assertEquals("v1.3.0", parsedApk!!.tagName)
        assertEquals("1.3.0", parsedApk.versionName)
        assertEquals(
            "https://github.com/Sunbeam-5/ScreenTrace/releases/download/v1.3.0/ScreenTrace-v1.3.0.apk",
            parsedApk.downloadUrl
        )

        val noApk = """
            {
              "tag_name": "v1.2.1",
              "html_url": "https://github.com/Sunbeam-5/ScreenTrace/releases/tag/v1.2.1",
              "assets": []
            }
        """.trimIndent()
        val parsedFallback = UpdateChecker.parseLatestReleaseJson(noApk)
        assertNotNull(parsedFallback)
        assertEquals(parsedFallback!!.htmlUrl, parsedFallback.downloadUrl)
        assertNull(UpdateChecker.parseLatestReleaseJson("{}"))
    }

    @Test
    fun `parseLatestReleaseJson rejects non-https html_url and ignores non-https apk asset`() {
        val httpHtml = """
            {
              "tag_name": "v1.2.1",
              "html_url": "http://example.com/release",
              "assets": []
            }
        """.trimIndent()
        assertNull(UpdateChecker.parseLatestReleaseJson(httpHtml))

        val jsHtml = """
            {
              "tag_name": "v1.2.1",
              "html_url": "javascript:alert(1)",
              "assets": []
            }
        """.trimIndent()
        assertNull(UpdateChecker.parseLatestReleaseJson(jsHtml))

        val httpApk = """
            {
              "tag_name": "v1.2.2",
              "html_url": "https://github.com/Sunbeam-5/ScreenTrace/releases/tag/v1.2.2",
              "assets": [
                {
                  "name": "ScreenTrace-v1.2.2.apk",
                  "browser_download_url": "http://example.com/ScreenTrace-v1.2.2.apk"
                }
              ]
            }
        """.trimIndent()
        val parsed = UpdateChecker.parseLatestReleaseJson(httpApk)
        assertNotNull(parsed)
        assertEquals(parsed!!.htmlUrl, parsed.downloadUrl)
    }
}
