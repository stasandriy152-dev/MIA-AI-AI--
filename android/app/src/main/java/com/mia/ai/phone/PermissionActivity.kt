package com.mia.ai.phone

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * An invisible screen that shows Android's "Allow" dialog for the permissions a voice action needs
 * (contacts, calls, SMS), so the user doesn't have to dig through settings mid-conversation.
 */
class PermissionActivity : ComponentActivity() {
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val perms: Array<String> = intent.getStringArrayExtra(EXTRA_PERMS)?.filterNotNull()?.toTypedArray() ?: emptyArray()
        if (savedInstanceState != null) return
        if (perms.isEmpty()) finish() else ask.launch(perms)
    }

    companion object {
        private const val EXTRA_PERMS = "perms"

        /** Shows the dialog (from the background too, through phone control). False if it can't be shown. */
        fun request(context: Context, perms: Array<String>): Boolean {
            if (perms.isEmpty()) return false
            val i = Intent(context, PermissionActivity::class.java).putExtra(EXTRA_PERMS, perms)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val service = SofiaAccessibilityService.instance
            val foreground = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState
                .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            if (service == null && !foreground) return false // Android would silently block it
            return runCatching { (service ?: context).startActivity(i) }.isSuccess
        }
    }
}
