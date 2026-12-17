package com.screentrace.app.data.sync

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 批 8b-2（A1 / P1-1 #1）：Google Drive OAuth 2.0 PKCE、state 防 CSRF、
 * 重定向 URI 解析与零依赖 Custom Tabs Intent 构造单测。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GoogleDriveOAuthTest {

    @Test
    fun `RFC7636_S256向量精确匹配且verifier长度合规`() {
        // RFC 7636 Appendix B 标准测试向量
        val rfcVerifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expectedChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(expectedChallenge, GoogleDriveOAuth.codeChallengeS256(rfcVerifier))

        val generated = GoogleDriveOAuth.generateCodeVerifier()
        assertEquals(43, generated.length)
        assertFalse("URL-safe Base64 不得含填充 =", generated.contains('='))
    }

    @Test
    fun `M_GD_1_state校验拦截伪造或空值`() {
        val state = GoogleDriveOAuth.generateState()
        assertTrue(GoogleDriveOAuth.verifyState(state, state))
        assertFalse(GoogleDriveOAuth.verifyState(state, state + "x"))
        assertFalse(GoogleDriveOAuth.verifyState(state, ""))
        assertFalse(GoogleDriveOAuth.verifyState(state, null))
        assertFalse(GoogleDriveOAuth.verifyState("", state))
    }

    @Test
    fun `授权URL携带锁定RedirectUri与最小drive_appdata权限`() {
        val url = GoogleDriveOAuth.buildAuthorizationUrl(
            clientId = "12345.apps.googleusercontent.com",
            codeChallenge = "challenge-abc",
            state = "state-xyz"
        )
        assertTrue(url.startsWith(GoogleDriveOAuth.AUTH_ENDPOINT))
        assertTrue(url.contains("client_id=12345.apps.googleusercontent.com"))
        assertTrue(url.contains("code_challenge=challenge-abc"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("state=state-xyz"))
        assertTrue(url.contains("drive.appdata"))
        assertTrue(url.contains("oauth2redirect"))
    }

    @Test
    fun `重定向URI解析覆盖成功拒绝与非法scheme`() {
        val ok = GoogleDriveOAuth.parseRedirectUri(
            "com.screentrace.app:/oauth2redirect?code=auth-code-1&state=st-1"
        )
        assertTrue(ok is GoogleDriveOAuth.RedirectCallback.Authorized)
        ok as GoogleDriveOAuth.RedirectCallback.Authorized
        assertEquals("auth-code-1", ok.code)
        assertEquals("st-1", ok.state)

        val denied = GoogleDriveOAuth.parseRedirectUri(
            "com.screentrace.app:/oauth2redirect?error=access_denied&error_description=user+canceled"
        )
        assertTrue(denied is GoogleDriveOAuth.RedirectCallback.Denied)
        denied as GoogleDriveOAuth.RedirectCallback.Denied
        assertEquals("access_denied", denied.error)

        val wrongScheme = GoogleDriveOAuth.parseRedirectUri(
            "https://evil.example/oauth2redirect?code=1&state=2"
        )
        assertTrue(wrongScheme is GoogleDriveOAuth.RedirectCallback.Invalid)

        val missingState = GoogleDriveOAuth.parseRedirectUri(
            "com.screentrace.app:/oauth2redirect?code=only-code"
        )
        assertTrue(missingState is GoogleDriveOAuth.RedirectCallback.Invalid)
    }

    @Test
    fun `ClientId格式校验与CustomTabsIntent构造`() {
        assertNull(GoogleDriveOAuth.validateClientId("987654-abc.apps.googleusercontent.com"))
        assertNotNull(GoogleDriveOAuth.validateClientId(""))
        assertNotNull(GoogleDriveOAuth.validateClientId("bad id.apps.googleusercontent.com"))
        assertNotNull(GoogleDriveOAuth.validateClientId("not-a-google-client-id"))

        val intent = GoogleDriveOAuth.buildCustomTabsIntent("https://accounts.google.com/o/oauth2/v2/auth")
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertTrue(intent.hasExtra(GoogleDriveOAuth.EXTRA_CUSTOM_TABS_SESSION))
        assertTrue(intent.getBooleanExtra(GoogleDriveOAuth.EXTRA_CUSTOM_TABS_URLBAR_HIDING, false))
    }
}
