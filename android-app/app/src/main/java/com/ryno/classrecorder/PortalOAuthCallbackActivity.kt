package com.ryno.classrecorder

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import com.ryno.classrecorder.core.PortalBrowserOAuth

/** Only forwards a callback for an active, unexpired in-memory OAuth request. */
class PortalOAuthCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callback = intent.dataString
        if (intent.action == Intent.ACTION_VIEW && callback != null &&
            PortalBrowserOAuth.canForward(callback, SystemClock.elapsedRealtime())) {
            startActivity(Intent(this, PortalScheduleSyncActivity::class.java)
                .setAction(PortalScheduleSyncActivity.BROWSER_CALLBACK)
                .setData(intent.data)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }
}
