package com.mia.ai

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.mia.ai.data.settings.AppSettings
import com.mia.ai.data.settings.ThemeChoice
import com.mia.ai.ui.navigation.MiaNavHost
import com.mia.ai.ui.theme.MiaTheme
import com.mia.ai.work.NotificationHelper
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private var openChatRequest by mutableIntStateOf(0)
    private var openVoiceRequest by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as MiaApp).container

        // First launch: use the language stored in settings (Ukrainian by default) for the UI.
        if (AppCompatDelegate.getApplicationLocales().isEmpty) {
            lifecycleScope.launch {
                val lang = container.settings.current().language
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(lang))
            }
        }
        if (savedInstanceState == null) handleIntent(intent)

        setContent {
            val settings: AppSettings? by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
            MiaTheme(settings?.theme ?: ThemeChoice.PURPLE_NIGHT) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    MiaNavHost(openChatRequest, openVoiceRequest)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Wake word "Софіє": (re)start the listener while the app is in the foreground, as Android requires.
        val container = (application as MiaApp).container
        lifecycleScope.launch {
            val s = container.settings.current()
            if (s.wakeWord && !com.mia.ai.assistant.WakeWordService.running && hasMic() &&
                com.mia.ai.assistant.WakeModel.isReady(this@MainActivity)
            ) com.mia.ai.assistant.WakeWordService.start(this@MainActivity)
        }
    }

    private fun hasMic() = androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun handleIntent(intent: Intent?) {
        val assist = intent?.action == Intent.ACTION_ASSIST || intent?.action == Intent.ACTION_VOICE_COMMAND ||
            intent?.getBooleanExtra(EXTRA_START_LIVE, false) == true
        if (assist) {
            intent?.removeExtra(EXTRA_START_LIVE)
            intent?.action = Intent.ACTION_MAIN
            openVoiceRequest++
            if (hasMic()) (application as MiaApp).container.live.start(autoEnd = true)
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_VOICE, false) == true) {
            intent.removeExtra(EXTRA_OPEN_VOICE)
            openVoiceRequest++
        }
        if (intent?.getBooleanExtra(NotificationHelper.EXTRA_OPEN_CHAT, false) == true) {
            intent.removeExtra(NotificationHelper.EXTRA_OPEN_CHAT)
            openChatRequest++
        }
    }

    companion object {
        /** Open the voice screen and start a live conversation (assistant button). */
        const val EXTRA_START_LIVE = "com.mia.ai.START_LIVE"
        /** Open the voice screen without starting a new call (camera during a call). */
        const val EXTRA_OPEN_VOICE = "com.mia.ai.OPEN_VOICE"
    }
}
