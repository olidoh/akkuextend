package de.olidoh.akkuextend.charge

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import de.olidoh.akkuextend.ui.AkkuTheme

/**
 * Vollbild-Alarm beim Limit (Art „Alarm“): schaltet das Display ein, auch über dem Sperrbildschirm.
 * Schließt sich beim Antippen von „OK“ oder sobald das Handy abgesteckt wird; der Ton kommt von der Benachrichtigung.
 */
class AlarmActivity : ComponentActivity() {

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (BatteryState.from(intent)?.isPlugged == false) dismiss()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ContextCompat.registerReceiver(this, unplugged, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        // Nach 30 Sekunden schließen, dann darf das Display wieder ausgehen (die Meldung bleibt leise stehen)
        window.decorView.postDelayed({ if (!isFinishing) finish() }, ChargeService.ALARM_RING_MS)
        val level = intent.getIntExtra(EXTRA_LEVEL, 0)
        setContent {
            AkkuTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        Modifier.fillMaxSize().padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Icons.Filled.BatteryChargingFull, null, Modifier.size(96.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("$level %", fontSize = 64.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Ladelimit erreicht.\nBitte jetzt das Ladegerät abstecken.",
                            style = MaterialTheme.typography.titleLarge,
                            textAlign = TextAlign.Center,
                        )
                        Column(Modifier.height(32.dp)) {}
                        Button(onClick = { dismiss() }, Modifier.fillMaxWidth().height(56.dp)) { Text("OK", fontSize = 20.sp) }
                    }
                }
            }
        }
    }

    private fun dismiss() {
        getSystemService(NotificationManager::class.java).cancel(ChargeService.ALARM_ID)
        finish()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(unplugged) }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_LEVEL = "level"
    }
}
