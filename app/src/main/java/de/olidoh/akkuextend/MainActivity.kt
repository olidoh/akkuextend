package de.olidoh.akkuextend

import android.Manifest
import android.os.Build
import android.content.Intent
import android.os.Bundle
import de.olidoh.akkuextend.remind.OffReminder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import de.olidoh.akkuextend.charge.ChargeService
import de.olidoh.akkuextend.ui.AkkuTheme
import de.olidoh.akkuextend.ui.MainScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        handleIntent(intent)
        if (container.settings.enabled.value) ChargeService.start(this)
        setContent {
            AkkuTheme { MainScreen() }
        }
    }

    override fun onResume() {
        super.onResume()
        container.sync.syncIfDue(60_000)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** „Einschalten“ aus dem Hinweis, oder eine geteilte bzw. geöffnete Steckdosen-Datei */
    private fun handleIntent(intent: Intent?) {
        importFrom(intent)
        if (intent?.getBooleanExtra(EXTRA_ENABLE, false) != true) return
        intent.removeExtra(EXTRA_ENABLE)
        container.settings.setPausedUntil(0)
        container.settings.setEnabled(true)
        OffReminder.cancel(this)
        ChargeService.start(this)
    }

    private fun importFrom(intent: Intent?) {
        if (intent == null) return
        val uri = when (intent.action) {
            Intent.ACTION_SEND -> androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, android.net.Uri::class.java)
            Intent.ACTION_VIEW -> intent.data
            else -> null
        } ?: return
        intent.action = null
        val c = container
        c.scope.launch {
            val text = de.olidoh.akkuextend.sync.PlugTransfer.import(this@MainActivity, uri, c.settings)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                android.widget.Toast.makeText(this@MainActivity, text, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object {
        const val EXTRA_ENABLE = "enable"
    }
}
