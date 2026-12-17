package com.screentrace.app.data.sync

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.screentrace.app.MainActivity

/**
 * 批 8b-2（P1-1）：Google Drive OAuth 2.0 重定向承接跳板 Activity。
 *
 * 仅接收 `com.screentrace.app:/oauth2redirect` 回调，将 URI 投递给 [GoogleDriveOAuthCoordinator]
 * 后立即回到 [MainActivity] 并结束自身，不驻留任务栈。
 */
class GoogleDriveAuthActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleRedirect(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleRedirect(intent)
    }

    private fun handleRedirect(intent: Intent?) {
        intent?.dataString?.let { GoogleDriveOAuthCoordinator.onRedirect(it) }
        val returnIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(returnIntent)
        finish()
    }
}
