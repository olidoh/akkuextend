package de.olidoh.akkuextend.charge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import de.olidoh.akkuextend.container

/** Startet die Überwachung nach dem Neustart des Handys und nach einem App-Update wieder. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val settings = context.container.settings
        // Nach einem Neustart sind die Kernel-Schalter zurückgesetzt.
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) settings.setPausedByApp(false)
        if (settings.enabled.value) ChargeService.start(context)
    }
}
