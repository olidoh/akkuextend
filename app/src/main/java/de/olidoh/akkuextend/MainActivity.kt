package de.olidoh.akkuextend

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import de.olidoh.akkuextend.charge.ChargeService
import de.olidoh.akkuextend.ui.AkkuTheme
import de.olidoh.akkuextend.ui.MainScreen

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (container.settings.enabled.value) ChargeService.start(this)
        setContent {
            AkkuTheme { MainScreen() }
        }
    }
}
