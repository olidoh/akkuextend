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
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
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
import de.olidoh.akkuextend.plug.PlugConfig
import de.olidoh.akkuextend.plug.SmartPlug
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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
    val plugAlwaysOn by s.plugAlwaysOn.collectAsStateWithLifecycle()
    val pausedUntil by s.pausedUntil.collectAsStateWithLifecycle()
    val offReminder by s.offReminder.collectAsStateWithLifecycle()
    val offReminderLevel by s.offReminderLevel.collectAsStateWithLifecycle()
    val paused by s.pausedByApp.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val plugs by s.plugs.collectAsStateWithLifecycle()
    val offPlugs by s.offPlugs.collectAsStateWithLifecycle()
    val node = if (rootGranted) ChargeNodes.byId(nodeId) else null
    val plugActive = node == null && plugs.any { it.isComplete }
    val plugOff = plugs.any { it.id in offPlugs }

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
        s.setPausedUntil(0)
        s.setEnabled(on)
        if (on) de.olidoh.akkuextend.remind.OffReminder.cancel(ctx)
        if (on) ChargeService.start(ctx)
        else {
            ChargeService.stop(ctx)
            if (node != null) c.scope.launch { if (c.charge.restore(node)) s.setPausedByApp(false) }
            plugs.filter { it.id in offPlugs }.forEach { p ->
                c.scope.launch { if (SmartPlug.set(p, on = true) == SmartPlug.Result.Ok) s.setPlugOff(p.id, false) }
            }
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
        ModTopBar(
            title = { Text("AkkuExtend") },
            actions = {
                IconButton(onClick = {
                    runCatching {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(MANUAL_URL)))
                    }
                }) {
                    Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = "Anleitung")
                }
            },
        )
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
                if (enabled) PauseRow(pausedUntil, onPause = { hours ->
                    s.setPausedUntil(System.currentTimeMillis() + hours * 3_600_000L)
                }, onResume = { s.setPausedUntil(0) })
                var limitDraft by remember(limit) { mutableFloatStateOf(limit.toFloat()) }
                Text("Limit: ${limitDraft.roundToInt()} %", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = limitDraft,
                    onValueChange = { limitDraft = it },
                    onValueChangeFinished = { s.setLimit(limitDraft.roundToInt()) },
                    valueRange = 50f..100f,
                    steps = 9,
                )
                if (node != null || plugActive) {
                    var resumeDraft by remember(resume, limit) { mutableFloatStateOf(resume.toFloat()) }
                    Text("Wieder laden ab: ${resumeDraft.roundToInt()} %", style = MaterialTheme.typography.bodyMedium)
                    Slider(
                        value = resumeDraft.coerceIn(10f, (limit - 1).toFloat()),
                        onValueChange = { resumeDraft = it },
                        onValueChangeFinished = { s.setResume(resumeDraft.roundToInt()) },
                        valueRange = 10f..(limit - 1).toFloat(),
                    )
                }
                Text(
                    "Lithium-Akkus altern am schnellsten, wenn sie lange voll geladen sind. 80 % sind ein guter Kompromiss.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Hinweis, wenn AkkuExtend aus ist", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Beim Betreten eines WLANs, wenn der Akku unter $offReminderLevel % liegt.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = offReminder, onCheckedChange = s::setOffReminder)
                }
                if (offReminder) {
                    var levelDraft by remember(offReminderLevel) { mutableFloatStateOf(offReminderLevel.toFloat()) }
                    Text("Hinweis unter: ${levelDraft.roundToInt()} %", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = levelDraft,
                        onValueChange = { levelDraft = it },
                        onValueChangeFinished = { s.setOffReminderLevel(levelDraft.roundToInt()) },
                        valueRange = 10f..90f,
                        steps = 15,
                    )
                }
            }

            SettingsCard("Methode", Icons.Filled.Tune) {
                if (node != null) {
                    Text("Mit Root: Die App schaltet das Laden bei $limit % ab.", style = MaterialTheme.typography.bodyLarge)
                } else if (plugActive) {
                    Text("WLAN-Steckdose: Die App schaltet die Steckdose am aktuellen Ort bei $limit % aus und bei $resume % wieder ein.", style = MaterialTheme.typography.bodyLarge)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Unter $resume % Steckdose immer einschalten", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Auch wenn sie von Hand ausgeschaltet wurde, damit das Handy beim Einstecken sofort lädt.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = plugAlwaysOn, onCheckedChange = s::setPlugAlwaysOn)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Erinnern, wenn keine Steckdose schaltet", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Beim Limit, wenn im WLAN keine Steckdose gefunden wird oder das Handy im Mobilfunk ist.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = alarm, onCheckedChange = s::setAlarm)
                    }
                    if (alarm) AlarmStylePicker()
                    val otherCharger by s.otherCharger.collectAsStateWithLifecycle()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Anderes Ladegerät (dieses Mal)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (otherCharger) "Keine Steckdose wird geschaltet, beim Limit kommt nur die Erinnerung. Gilt bis zum nächsten Abstecken."
                                else "Lädt das Handy gleich oder gerade nicht an einer WLAN-Steckdose? Dann einschalten (auch schon vor dem Einstecken): keine Steckdose prüfen, nur erinnern. Gilt bis zum nächsten Abstecken.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = otherCharger, onCheckedChange = { s.otherCharger.value = it })
                    }
                } else {
                    Text("Ohne Root: Erinnerung beim Limit", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Android erlaubt normalen Apps nicht, das Laden abzuschalten. Ohne Root meldet sich die App, " +
                            "sobald das Limit erreicht ist (Alarm, Ton, Vibration oder nur Meldung). Dauerhaft geht es mit dem Akkuschutz des Herstellers (unten).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Erinnerung beim Limit", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = alarm, onCheckedChange = s::setAlarm)
                    }
                    if (alarm) AlarmStylePicker()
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

            PlugsCard(plugs, offPlugs, rootActive = node != null)

            SyncCard()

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
private fun PlugsCard(plugs: List<PlugConfig>, offPlugs: Set<String>, rootActive: Boolean) {
    val ctx = LocalContext.current
    val s = ctx.container.settings
    val manualPlugs by s.manualPlugs.collectAsStateWithLifecycle()
    var importMessage by remember { mutableStateOf<String?>(null) }
    val importScope = rememberCoroutineScope()
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) importScope.launch {
            importMessage = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                de.olidoh.akkuextend.sync.PlugTransfer.import(ctx, uri, s)
            }
        }
    }
    var editing by remember { mutableStateOf<PlugConfig?>(null) }

    SettingsCard("WLAN-Steckdosen", Icons.Filled.Power) {
        Text(
            "Steckt das Ladegerät in einer WLAN-Steckdose, schaltet AkkuExtend sie beim Limit aus und beim " +
                "Wiedereinschaltwert wieder ein. Ohne Root und ohne Cloud. Für jeden Ort (Zuhause, Büro …) eine Steckdose " +
                "anlegen: Die App nimmt automatisch die, die gerade im WLAN erreichbar ist und an der das Handy hängt.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (rootActive) {
            Text("Hinweis: Solange ein Root-Ladeschalter gewählt ist, werden die Steckdosen nicht benutzt.", style = MaterialTheme.typography.bodySmall)
        }
        val current = editing
        if (current != null) {
            PlugEditor(
                saved = current,
                isNew = plugs.none { it.id == current.id },
                onSave = { s.savePlug(it); editing = null },
                onDelete = { s.deletePlug(current.id); editing = null },
                onClose = { editing = null },
            )
        } else {
            plugs.forEach { p ->
                PlugRow(p, offByApp = p.id in offPlugs, manual = p.id in manualPlugs, onEdit = { editing = p })
                HorizontalDivider()
            }
            OutlinedButton(onClick = { editing = PlugConfig(name = if (plugs.isEmpty()) "Zuhause" else "") }) {
                Icon(Icons.Filled.Add, null)
                Spacer(Modifier.width(4.dp))
                Text("Steckdose hinzufügen")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = plugs.isNotEmpty(), onClick = {
                    ctx.startActivity(de.olidoh.akkuextend.sync.PlugTransfer.shareIntent(ctx, plugs))
                }) {
                    Icon(Icons.Filled.Share, null)
                    Spacer(Modifier.width(4.dp))
                    Text("Teilen")
                }
                OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) }) {
                    Icon(Icons.Filled.FileOpen, null)
                    Spacer(Modifier.width(4.dp))
                    Text("Importieren")
                }
            }
            Text(
                "Teilen exportiert alle Steckdosen als Datei, auch mit Passwörtern. Auf dem anderen Gerät die Datei mit " +
                    "AkkuExtend öffnen, an AkkuExtend teilen oder hier importieren.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            importMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** Eine Steckdose in der Liste, mit Testschalter und Ladetest. */
@Composable
private fun PlugRow(p: PlugConfig, offByApp: Boolean, manual: Boolean, onEdit: () -> Unit) {
    val ctx = LocalContext.current
    val s = ctx.container.settings
    val scope = rememberCoroutineScope()
    var state by remember(p) { mutableStateOf<Boolean?>(null) }
    var busy by remember(p) { mutableStateOf(true) }
    var message by remember(p) { mutableStateOf<String?>(null) }
    val resume by s.resume.collectAsStateWithLifecycle()
    var askOff by remember(p) { mutableStateOf(false) }
    var askOn by remember(p) { mutableStateOf(false) }

    LaunchedEffect(p) {
        state = SmartPlug.state(p)
        busy = false
    }

    /** [phoneOn]: beim Ausschalten merken, dass ein Handy daran hängt, dann schaltet die App sie beim Wiedereinschaltwert wieder ein. */
    fun switchTo(on: Boolean, phoneOn: Boolean = false) {
        busy = true
        message = null
        scope.launch {
            when (val r = SmartPlug.set(p, on)) {
                SmartPlug.Result.Ok -> {
                    s.setPlugOff(p.id, !on && phoneOn)
                    state = SmartPlug.state(p) ?: on
                    message = when {
                        on -> "Eingeschaltet."
                        phoneOn -> "Ausgeschaltet. AkkuExtend schaltet die Steckdose bei $resume % wieder ein."
                        else -> "Ausgeschaltet. Die App schaltet sie nicht von selbst wieder ein."
                    }
                }
                is SmartPlug.Result.Error -> message = r.message
            }
            busy = false
        }
    }

    /** Aus, kurz warten, prüfen ob das Handy noch lädt, wieder ein. */
    fun chargeTest() {
        busy = true
        message = "Test läuft …"
        // Im App-Bereich laufen lassen, damit der Test auch beim Verlassen der Ansicht zu Ende läuft
        ctx.container.scope.launch {
            val before = BatteryState.current(ctx)
            val r = SmartPlug.set(p, on = false)
            if (r is SmartPlug.Result.Error) {
                message = r.message
                busy = false
                return@launch
            }
            // Vormerken: Bricht der Test ab, schaltet der Dienst die Steckdose beim Wiedereinschaltwert wieder ein
            s.setPlugOff(p.id, true)
            state = false
            delay(8000)
            val after = BatteryState.current(ctx)
            val back = SmartPlug.set(p, on = true)
            state = SmartPlug.state(p) ?: (back == SmartPlug.Result.Ok)
            if (back == SmartPlug.Result.Ok) s.setPlugOff(p.id, false)
            message = when {
                back is SmartPlug.Result.Error -> "Ausschalten hat geklappt, Wiedereinschalten nicht: ${back.message}"
                before == null || !before.isPlugged ->
                    "Die Steckdose hat aus- und wieder eingeschaltet. Für den vollständigen Test das Handy daran laden."
                after != null && !after.isPlugged ->
                    "Funktioniert: Beim Ausschalten hat das Handy aufgehört zu laden, jetzt ist die Steckdose wieder an."
                else -> "Die Steckdose hat geschaltet, aber das Handy hat weiter geladen. Hängt das Ladegerät an dieser Steckdose?"
            }
            busy = false
        }
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(onClick = onEdit)) {
                Text(p.title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    listOfNotNull(
                        p.type?.label,
                        p.host.takeIf { it.isNotBlank() },
                        when (state) { true -> "an"; false -> "aus"; null -> if (busy) null else "Zustand unbekannt" },
                        "aus bis $resume %".takeIf { offByApp && !manual },
                        "Handbetrieb".takeIf { manual },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            // Im Handbetrieb schaltet der Handbetrieb-Schalter die Steckdose, dieser ist dann gesperrt
            // Beim Ausschalten fragen, ob ein Handy daran hängt (dann beim Wiedereinschaltwert wieder ein)
            Switch(checked = state == true, enabled = !busy && !manual, onCheckedChange = { on ->
                if (!on) askOff = true
                // Beim Einschalten fragen: sofort oder erst beim Wiedereinschaltwert (ist der schon erreicht, gleich ein)
                else if ((BatteryState.current(ctx)?.level ?: 0) > resume) askOn = true
                else switchTo(true)
            })
            IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, "Bearbeiten") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Handbetrieb (für andere Geräte)", style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (manual) "Steckdose ist an, AkkuExtend schaltet sie nicht. Ausschalten schaltet die Steckdose aus; beim Wiedereinschaltwert übernimmt die App wieder."
                    else "Zum Laden anderer Geräte: schaltet die Steckdose ein, die App schaltet sie dann nicht mehr selbst.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = manual, enabled = !busy, onCheckedChange = { on ->
                // Handbetrieb ein = Steckdose ein, Handbetrieb aus = Steckdose aus (dann wieder Automatik)
                busy = true
                message = null
                scope.launch {
                    if (on) s.setPlugManual(p.id, true)
                    when (val r = SmartPlug.set(p, on)) {
                        SmartPlug.Result.Ok -> {
                            if (!on) {
                                s.setPlugManual(p.id, false)
                                // Als „von der App ausgeschaltet“ merken: beim Wiedereinschaltwert schaltet die App sie wieder ein
                                s.setPlugOff(p.id, true)
                            }
                            state = SmartPlug.state(p) ?: on
                            message = if (on) "Handbetrieb: Steckdose eingeschaltet." else "Steckdose ausgeschaltet, Automatik wieder aktiv."
                        }
                        is SmartPlug.Result.Error -> {
                            if (!on) s.setPlugManual(p.id, false)
                            message = r.message
                        }
                    }
                    busy = false
                }
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy, onClick = { chargeTest() }) { Text("Ladetest") }
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch { state = SmartPlug.state(p); message = if (state == null) "Steckdose nicht erreichbar oder Zustand nicht abfragbar." else null; busy = false }
            }) { Text("Zustand abfragen") }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }

    if (askOn) {
        AlertDialog(
            onDismissRequest = { askOn = false },
            title = { Text("${p.title} einschalten") },
            text = {
                Text(
                    "Sofort einschalten oder erst, wenn der Akku dieses Handys auf $resume % gesunken ist?" +
                        "\n\n„Erst bei $resume %“: Die Steckdose bleibt aus, AkkuExtend schaltet sie dann selbst ein."
                )
            },
            confirmButton = { TextButton(onClick = { askOn = false; switchTo(true) }) { Text("Sofort ein") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { askOn = false }) { Text("Abbrechen") }
                    TextButton(onClick = {
                        askOn = false
                        s.setPlugOff(p.id, true)
                        message = "Bleibt aus. AkkuExtend schaltet die Steckdose bei $resume % ein."
                    }) { Text("Erst bei $resume %") }
                }
            },
        )
    }

    if (askOff) {
        val level = BatteryState.current(ctx)?.level
        AlertDialog(
            onDismissRequest = { askOff = false },
            title = { Text("${p.title} ausschalten") },
            text = {
                Text(
                    "Hängt dieses Handy an der Steckdose? Dann schaltet AkkuExtend sie wieder ein, sobald der Akku auf $resume % gesunken ist." +
                        (if (level != null && level <= resume) "\n\nDer Akku hat jetzt nur $level %, die Steckdose würde also gleich wieder eingeschaltet." else "") +
                        "\n\n„Nur ausschalten“: Die Steckdose bleibt aus, bis du sie selbst wieder einschaltest."
                )
            },
            confirmButton = { TextButton(onClick = { askOff = false; switchTo(false, phoneOn = true) }) { Text("Bei $resume % wieder an") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { askOff = false }) { Text("Abbrechen") }
                    TextButton(onClick = { askOff = false; switchTo(false) }) { Text("Nur ausschalten") }
                }
            },
        )
    }
}

@Composable
private fun PlugEditor(saved: PlugConfig, isNew: Boolean, onSave: (PlugConfig) -> Unit, onDelete: () -> Unit, onClose: () -> Unit) {
    val s = LocalContext.current.container.settings
    val scope = rememberCoroutineScope()
    var draft by remember(saved) { mutableStateOf(saved) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val type = draft.type

    fun switch(on: Boolean) {
        busy = true
        message = null
        scope.launch {
            val id = SmartPlug.identify(draft)
            if (id is SmartPlug.Identity.Mac) draft = draft.copy(mac = id.mac)
            val r = SmartPlug.set(draft, on)
            message = when (r) {
                SmartPlug.Result.Ok -> if (on) "Steckdose ist an." else "Steckdose ist aus. Zum Weiterladen wieder einschalten."
                is SmartPlug.Result.Error -> r.message
            }
            if (on && r == SmartPlug.Result.Ok) s.setPlugOff(draft.id, false)
            busy = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Name, z. B. Zuhause oder Büro", draft.name) { draft = draft.copy(name = it) }
        Text("Typ", style = MaterialTheme.typography.titleSmall)
        SmartPlug.Type.entries.filter { it != SmartPlug.Type.SHELLY_GEN2 || type == it }.forEach { t ->
            Row(Modifier.fillMaxWidth().clickable { draft = draft.copy(type = t) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = type == t, onClick = { draft = draft.copy(type = t) })
                Text(t.label, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (type != null) {
            if (type.hint.isNotEmpty()) {
                Text(type.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (type == SmartPlug.Type.CUSTOM) {
                Field("Adresse zum Einschalten", draft.onUrl) { draft = draft.copy(onUrl = it) }
                Field("Adresse zum Ausschalten", draft.offUrl) { draft = draft.copy(offUrl = it) }
            } else {
                Field(
                    when (type) {
                        SmartPlug.Type.FRITZ -> "Adresse der FRITZ!Box (fritz.box)"
                        SmartPlug.Type.HOME_ASSISTANT -> "Adresse mit Port, z. B. 192.168.178.10:8123"
                        else -> "IP-Adresse, z. B. 192.168.178.50"
                    },
                    draft.host,
                ) { draft = draft.copy(host = it) }
            }
            when (type) {
                SmartPlug.Type.SHELLY_GEN1, SmartPlug.Type.SHELLY_GEN2 ->
                    Field("Kanal (leer = 0)", draft.device) { draft = draft.copy(device = it) }
                SmartPlug.Type.FRITZ -> Field("AIN der Steckdose", draft.device) { draft = draft.copy(device = it) }
                SmartPlug.Type.HOME_ASSISTANT -> Field("Entität, z. B. switch.ladegeraet", draft.device) { draft = draft.copy(device = it) }
                SmartPlug.Type.ESPHOME -> Field("Schalter-ID, z. B. relay", draft.device) { draft = draft.copy(device = it) }
                else -> {}
            }
            when (type) {
                SmartPlug.Type.SHELLY_GEN1, SmartPlug.Type.SHELLY_GEN2, SmartPlug.Type.TASMOTA, SmartPlug.Type.FRITZ, SmartPlug.Type.CUSTOM -> {
                    Field(if (type == SmartPlug.Type.FRITZ) "Benutzer (leer = Standard)" else "Benutzer (optional)", draft.user) { draft = draft.copy(user = it) }
                    Field(if (type == SmartPlug.Type.FRITZ) "Passwort" else "Passwort (optional)", draft.password, secret = true) { draft = draft.copy(password = it) }
                }
                SmartPlug.Type.HOME_ASSISTANT -> Field("Zugriffstoken", draft.password, secret = true) { draft = draft.copy(password = it) }
                else -> {}
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = !busy && draft.isComplete, onClick = { switch(false) }) { Text("Aus testen") }
                OutlinedButton(enabled = !busy && draft.isComplete, onClick = { switch(true) }) { Text("Ein") }
                if (busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            Text(
                "Tipp: Im Router der Steckdose eine feste IP-Adresse geben.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = draft.isComplete, onClick = {
                // Neue Adresse oder neuer Typ: Geräte-ID neu lernen
                val changed = draft.type != saved.type || draft.host.trim() != saved.host.trim()
                onSave(if (changed && draft.mac == saved.mac) draft.copy(mac = "") else draft)
            }) { Text("Speichern") }
            OutlinedButton(onClick = onClose) { Text("Abbrechen") }
            if (!isNew) TextButton(onClick = onDelete) { Text("Löschen") }
        }
    }
}

@Composable
internal fun Field(label: String, value: String, secret: Boolean = false, onChange: (String) -> Unit) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (secret) {
            {
                IconButton(onClick = { visible = !visible }) {
                    Icon(
                        if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = if (visible) "Passwort verbergen" else "Passwort anzeigen",
                    )
                }
            }
        } else null,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Art der Erinnerung beim Limit: Alarm, Ton, Vibration oder nur Meldung */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmStylePicker() {
    val s = LocalContext.current.container.settings
    val style by s.alarmStyle.collectAsStateWithLifecycle()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        de.olidoh.akkuextend.Settings.AlarmStyle.entries.forEach { st ->
            FilterChip(selected = style == st, onClick = { s.setAlarmStyle(st) }, label = { Text(st.label) })
        }
    }
    Text(
        when (style) {
            de.olidoh.akkuextend.Settings.AlarmStyle.ALARM -> "Schaltet das Display ein und zeigt den Alarm im Vollbild, mit Wecker-Ton, bis Sie „OK“ tippen oder abstecken."
            de.olidoh.akkuextend.Settings.AlarmStyle.SOUND -> "Einmal der Benachrichtigungston."
            de.olidoh.akkuextend.Settings.AlarmStyle.VIBRATE -> "Nur Vibration, kein Ton."
            de.olidoh.akkuextend.Settings.AlarmStyle.SILENT -> "Nur eine Meldung auf dem Display, ohne Ton und Vibration."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    // Ab Android 14 muss der Vollbild-Alarm erlaubt sein
    if (style == de.olidoh.akkuextend.Settings.AlarmStyle.ALARM && android.os.Build.VERSION.SDK_INT >= 34) {
        val ctx = LocalContext.current
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        var allowed by remember { mutableStateOf(nm.canUseFullScreenIntent()) }
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle) {
            lifecycle.currentStateFlow.collect { if (it == androidx.lifecycle.Lifecycle.State.RESUMED) allowed = nm.canUseFullScreenIntent() }
        }
        if (!allowed) {
            Text(
                "Damit sich das Display einschaltet, muss der Vollbild-Alarm in Android erlaubt sein.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            OutlinedButton(onClick = {
                runCatching {
                    ctx.startActivity(
                        Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, android.net.Uri.parse("package:${ctx.packageName}")),
                    )
                }
            }) { Text("Vollbild-Alarm erlauben") }
        }
    }
}

@Composable
private fun PauseRow(pausedUntil: Long, onPause: (Int) -> Unit, onResume: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(pausedUntil) {
        while (true) {
            now = System.currentTimeMillis()
            if (pausedUntil <= now) break
            delay(30_000)
        }
    }
    if (pausedUntil > now) {
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(pausedUntil))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Pausiert bis $time", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            Button(onClick = onResume) { Text("Fortsetzen") }
        }
    } else {
        var menu by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick = { menu = true }) {
                Icon(Icons.Filled.Pause, null)
                Spacer(Modifier.width(4.dp))
                Text("Pausieren")
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                listOf(1, 3, 8, 24).forEach { h ->
                    DropdownMenuItem(
                        text = { Text(if (h == 1) "1 Stunde" else "$h Stunden") },
                        onClick = { menu = false; onPause(h) },
                    )
                }
            }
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
            RuntimeInfo(state)
        }
    }
}

/** Laufzeit ohne Netzteil: seit wann, wie viel verbraucht, grobe Restlaufzeit; beim Laden die letzte Laufzeit */
@Composable
private fun RuntimeInfo(state: BatteryState) {
    val s = LocalContext.current.container.settings
    val unplugged by s.unplugged.collectAsStateWithLifecycle()
    val lastRun by s.lastRun.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(unplugged) {
        while (unplugged != null) {
            now = System.currentTimeMillis()
            delay(30_000)
        }
    }
    val u = unplugged
    val lines = mutableListOf<String>()
    de.olidoh.akkuextend.charge.Runtime.since(u, state, now)?.let { lines += it }
    de.olidoh.akkuextend.charge.Runtime.remaining(u, state, now)?.let { lines += "Bei gleicher Nutzung $it" }
    lastRun?.let { r ->
        val day = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(r.endedAt))
        lines += "Letzte Laufzeit ohne Netzteil: ${duration(r.durationMs)} (−${r.drop} %, bis $day)"
    }
    if (u == null && lastRun == null && !state.isPlugged) {
        lines += "Die Laufzeit ohne Netzteil wird ab dem nächsten Abstecken gezählt."
    }
    lines.forEach {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun duration(ms: Long) = de.olidoh.akkuextend.charge.Runtime.duration(ms)

@Composable
internal fun SettingsCard(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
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

/** Anleitung auf der Projektseite */
private const val MANUAL_URL = "https://olidoh.github.io/akkuextend/"
