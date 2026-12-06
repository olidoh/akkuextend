package de.olidoh.akkuextend.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.olidoh.akkuextend.BuildConfig
import de.olidoh.akkuextend.charge.BatteryState
import de.olidoh.akkuextend.charge.ChargeNode
import de.olidoh.akkuextend.charge.ChargeNodes
import de.olidoh.akkuextend.charge.ChargeService
import de.olidoh.akkuextend.container
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun MainScreen() {
    val ctx = LocalContext.current
    val c = ctx.container
    val s = c.settings
    val battery by c.battery.collectAsStateWithLifecycle()
    val enabled by s.enabled.collectAsStateWithLifecycle()
    val limit by s.limit.collectAsStateWithLifecycle()
    val resume by s.resume.collectAsStateWithLifecycle()
    val rootGranted by s.rootGranted.collectAsStateWithLifecycle()
    val nodeId by s.nodeId.collectAsStateWithLifecycle()
    val found by s.foundNodes.collectAsStateWithLifecycle()
    val alarm by s.alarm.collectAsStateWithLifecycle()
    val paused by s.pausedByApp.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val node = if (rootGranted) ChargeNodes.byId(nodeId) else null

    // Akkustand live mitlesen, solange die App offen ist
    DisposableEffect(Unit) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                BatteryState.from(intent)?.let { c.battery.value = it }
            }
        }
        val sticky = ContextCompat.registerReceiver(ctx, r, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        BatteryState.from(sticky)?.let { c.battery.value = it }
        onDispose { runCatching { ctx.unregisterReceiver(r) } }
    }

    var ignoringOptimization by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        ignoringOptimization = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    }

    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun setEnabled(on: Boolean) {
        s.setEnabled(on)
        if (on) ChargeService.start(ctx)
        else {
            ChargeService.stop(ctx)
            if (node != null) c.scope.launch { if (c.charge.restore(node)) s.setPausedByApp(false) }
        }
    }

    fun checkRoot() {
        busy = true
        message = null
        scope.launch {
            val root = c.charge.checkRoot()
            if (!root) {
                s.setRootGranted(false)
                message = "Kein Root-Zugriff. Die App erinnert dich stattdessen beim Limit."
            } else {
                val nodes = c.charge.findNodes().orEmpty()
                s.setFoundNodes(nodes.map { it.id }.toSet())
                if (nodes.none { it.id == nodeId }) s.setNodeId(nodes.firstOrNull()?.id)
                s.setRootGranted(true)
                message = if (nodes.isEmpty()) "Root ist da, aber kein bekannter Ladeschalter gefunden. Die App erinnert dich stattdessen beim Limit."
                else "Root ist da. ${nodes.size} Ladeschalter gefunden. Am besten einmal mit „Testen“ prüfen."
            }
            busy = false
        }
    }

    fun test(n: ChargeNode) {
        busy = true
        message = null
        scope.launch {
            message = if (n.kind == ChargeNode.Kind.LIMIT) {
                val v = c.charge.read(n.path)
                if (v == null) "Der Schalter ließ sich nicht lesen."
                else "Aktuelle Ladegrenze: $v %. Der Kernel stoppt das Laden dort selbst."
            } else {
                val before = BatteryState.current(ctx)
                if (before == null || !before.isCharging) {
                    "Zum Testen bitte ein Ladegerät anschließen, während der Akku lädt."
                } else if (!c.charge.setCharging(n, allowed = false)) {
                    "Der Schalter ließ sich nicht setzen."
                } else {
                    delay(6000)
                    val after = BatteryState.current(ctx)
                    c.charge.setCharging(n, allowed = !(enabled && s.pausedByApp.value))
                    if (after != null && !after.isCharging) "Funktioniert: Das Laden wurde für ein paar Sekunden gestoppt."
                    else "Keine Wirkung auf diesem Gerät. Bitte einen anderen Schalter wählen."
                }
            }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        ModTopBar(title = { Text("AkkuExtend") })
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BatteryCard(battery, limit, enabled, paused && node != null)

            SettingsCard("Ladelimit", Icons.Filled.BatteryChargingFull) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Nur bis $limit % laden", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = ::setEnabled)
                }
                var limitDraft by remember(limit) { mutableFloatStateOf(limit.toFloat()) }
                Text("Limit: ${limitDraft.roundToInt()} %", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = limitDraft,
                    onValueChange = { limitDraft = it },
                    onValueChangeFinished = { s.setLimit(limitDraft.roundToInt()) },
                    valueRange = 50f..100f,
                    steps = 9,
                )
                if (node?.kind == ChargeNode.Kind.SWITCH || node?.kind == ChargeNode.Kind.LIMIT) {
                    var resumeDraft by remember(resume, limit) { mutableFloatStateOf(resume.toFloat()) }
                    Text("Wieder laden ab: ${resumeDraft.roundToInt()} %", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = resumeDraft.coerceIn(40f, (limit - 1).toFloat()),
                        onValueChange = { resumeDraft = it },
                        onValueChangeFinished = { s.setResume(resumeDraft.roundToInt()) },
                        valueRange = 40f..(limit - 1).toFloat(),
                    )
                }
                Text(
                    "Lithium-Akkus altern am schnellsten, wenn sie lange voll geladen sind. 80 % sind ein guter Kompromiss.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsCard("Methode", Icons.Filled.Tune) {
                if (node != null) {
                    Text("Mit Root: Die App schaltet das Laden bei $limit % ab.", style = MaterialTheme.typography.bodyLarge)
                } else {
                    Text("Ohne Root: Erinnerung beim Limit", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Android erlaubt normalen Apps nicht, das Laden abzuschalten. Ohne Root meldet sich die App mit Ton und " +
                            "Vibration, sobald das Limit erreicht ist. Dauerhaft geht es mit dem Akkuschutz des Herstellers (unten).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Erinnerung mit Ton", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = alarm, onCheckedChange = s::setAlarm)
                    }
                }
                if (rootGranted && found.isNotEmpty()) {
                    Text("Ladeschalter", style = MaterialTheme.typography.titleSmall)
                    ChargeNodes.all.filter { it.id in found }.forEach { n ->
                        Row(
                            Modifier.fillMaxWidth().clickable { s.setNodeId(n.id) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = n.id == nodeId, onClick = { s.setNodeId(n.id) })
                            Text(n.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            if (n.id == nodeId) TextButton(enabled = !busy, onClick = { test(n) }) { Text("Testen") }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = !busy, onClick = ::checkRoot) {
                        Text(if (rootGranted) "Erneut suchen" else "Root prüfen")
                    }
                    if (busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }

            SettingsCard("Akkuschutz des Systems", Icons.Filled.Shield) {
                Text(systemChargeTip(), style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Wenn dein Handy das kann, ist das der sicherste Weg, auch ohne Root.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(onClick = { openBatterySettings(ctx) }) { Text("Akku-Einstellungen öffnen") }
            }

            if (enabled && !ignoringOptimization) {
                SettingsCard("Im Hintergrund laufen", Icons.Filled.Warning) {
                    Text(
                        "Damit Android die Überwachung nicht beendet, nimm AkkuExtend von der Akku-Optimierung aus.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(onClick = { openBatteryOptimization(ctx) }) { Text("Akku-Optimierung öffnen") }
                }
            }

            Text(
                "AkkuExtend ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

@Composable
private fun BatteryCard(state: BatteryState?, limit: Int, enabled: Boolean, pausedByApp: Boolean) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state == null) {
                Text("Akkustand unbekannt")
                return@Column
            }
            val color = when {
                enabled && state.level <= limit -> SafeGreen
                state.level > limit -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.primary
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text("${state.level}", fontSize = 64.sp, fontWeight = FontWeight.Bold, color = color)
                Text(" %", fontSize = 28.sp, color = color, modifier = Modifier.padding(bottom = 10.dp))
            }
            LinearProgressIndicator(
                progress = { state.level / 100f },
                color = color,
                modifier = Modifier.fillMaxWidth().height(10.dp),
            )
            val status = when {
                pausedByApp -> "Laden pausiert (Limit $limit %)"
                state.isCharging -> "Lädt"
                state.isPlugged -> "Ladegerät angeschlossen, lädt nicht"
                else -> "Nicht angeschlossen"
            }
            Text(
                status + (state.temperature?.let { " · %.1f °C".format(it) } ?: ""),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun SettingsCard(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null)
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}
