package com.laurio.charting.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.laurio.charting.ai.DictationEngine
import com.laurio.charting.data.ChartData
import com.laurio.charting.data.ChartField
import com.laurio.charting.data.IdentityResult
import com.laurio.charting.data.MedView
import com.laurio.charting.data.Repository
import com.laurio.charting.data.SampleScripts
import com.laurio.charting.data.SegmentView
import com.laurio.charting.data.SourceInfo
import com.laurio.charting.data.VisitBundle
import com.laurio.charting.speech.ClipPlayer
import com.laurio.charting.speech.VisitRecorder
import com.laurio.charting.data.AudioClip
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VisitScreen(
    repo: Repository,
    engine: DictationEngine,
    samples: SampleScripts,
    recorder: VisitRecorder,
    player: ClipPlayer,
    visitId: Long,
    onBack: () -> Unit,
) {
    // Leaving the visit stops any clip that's playing.
    DisposableEffect(visitId) { onDispose { player.stop() } }
    // Reload whenever the dictation engine reports a change (new line, chart updated, error).
    val tick by engine.changes.collectAsState()
    val bundle by produceState<VisitBundle?>(initialValue = null, visitId, tick) {
        value = withContext(Dispatchers.IO) { repo.loadVisit(visitId) }
    }
    // Signed visits open on the Chart tab; others on Dictate.
    var tab by rememberSaveable(visitId) { mutableIntStateOf(-1) }
    val recState by recorder.state.collectAsState()
    var signMessage by remember { mutableStateOf<String?>(null) }
    // The chart value whose popup is open (its path, e.g. "vitals.temp_f").
    var openKey by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    /** Runs a chart edit off the main thread, then reloads the screen. */
    fun editChart(block: () -> Unit) {
        scope.launch {
            withContext(Dispatchers.IO) { block() }
            engine.refresh()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    val c = bundle?.chart
                    Column {
                        Text(c?.header?.name ?: "Visit", fontWeight = FontWeight.SemiBold)
                        if (c != null) {
                            Text(
                                "${Repository.fmtDate(c.visit.visitDate)} · ${c.visit.visitType}" +
                                    (c.visit.visitNumber?.let { " #$it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                },
                actions = {
                    bundle?.chart?.identity?.let { IdentityChip(it, Modifier.padding(end = 12.dp)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Navy,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                ),
            )
        },
    ) { padding ->
        val b = bundle
        if (b == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        val c = b.chart
        val selected = if (tab >= 0) tab else if (c.isDraft) 0 else 1
        val processing = engine.isProcessing(visitId)
        val busy = processing || b.segments.any { it.status != "done" }

        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding(),
        ) {
            TabRow(selectedTabIndex = selected) {
                val labels = listOf(
                    "Dictate" + if (b.segments.isNotEmpty()) " (${b.segments.size})" else "",
                    "Chart",
                    "Physician" + if (c.recommendations.isNotEmpty()) " (${c.recommendations.size})" else "",
                )
                labels.forEachIndexed { i, label ->
                    Tab(selected = selected == i, onClick = { tab = i }, text = { Text(label) })
                }
            }
            when (selected) {
                0 -> DictateTab(b, repo, engine, samples, recorder, player, visitId, processing)
                1 -> ChartTab(
                    c, busy,
                    hasLines = b.segments.isNotEmpty(),
                    failed = b.segments.any { it.status == "failed" },
                    recording = recState.active && recState.visitId == visitId,
                    onSign = {
                        scope.launch {
                            val problem = withContext(Dispatchers.IO) { repo.signVisit(visitId) }
                            signMessage = problem
                            engine.refresh()
                        }
                    },
                ) { key -> openKey = key }
                else -> PhysicianTab(c, b.message, repo, engine, visitId) { item ->
                    editChart { repo.saveEdit(visitId, "recommendations.$item", null, null, confirmed = true) }
                }
            }
        }
    }

    signMessage?.let { m ->
        AlertDialog(
            onDismissRequest = { signMessage = null },
            title = { Text("Not signed") },
            text = { Text(m) },
            confirmButton = { TextButton(onClick = { signMessage = null }) { Text("OK") } },
        )
    }
    val chartNow = bundle?.chart
    val key = openKey
    if (key != null && chartNow != null) {
        val field = (chartNow.vitals + chartNow.assessment + chartNow.wounds.flatMap { it.fields } +
            chartNow.teaching + chartNow.other).firstOrNull { it.sourceKey == key }
        val src = chartNow.sources[key]
        val med = chartNow.meds.firstOrNull { key.equals("medications.${it.name}", ignoreCase = true) || key == it.sourceKey }
        if (field == null && src == null && med == null) {
            openKey = null
        } else {
            SourceDialog(
                key = key,
                src = src,
                field = field,
                isDraft = chartNow.isDraft,
                repo = repo,
                player = player,
                visitId = visitId,
                onSave = { value -> editChart { repo.saveEdit(visitId, key, value, field?.raw) } },
                medCheck = chartNow.isDraft && med?.uncertain == true,
                onConfirm = {
                    if (field != null) {
                        editChart { repo.saveEdit(visitId, key, field.raw, field.raw, confirmed = true) }
                    } else if (med != null) {
                        editChart { repo.saveEdit(visitId, "medications.${med.name}", null, null, confirmed = true) }
                    }
                },
                onUndo = { editChart { repo.undoEdit(visitId, key) } },
            ) {
                player.stop()
                openKey = null
            }
        }
    }
}

/** What the nurse said for one chart value, with Play buttons for the recording when there is one. */
@Composable
private fun SourceDialog(
    key: String,
    src: SourceInfo?,
    field: ChartField?,
    isDraft: Boolean,
    repo: Repository,
    player: ClipPlayer,
    visitId: Long,
    medCheck: Boolean = false,
    onSave: (String) -> Unit,
    onConfirm: () -> Unit,
    onUndo: () -> Unit,
    onClose: () -> Unit,
) {
    // Only values on a visit not signed yet can be changed, and only chart fields (not medications).
    val editable = isDraft && field != null
    var editing by remember(key) { mutableStateOf(src == null && editable && field?.value == null) }
    var typed by remember(key) { mutableStateOf(field?.raw ?: "") }
    // null while looking; Pair(true, clip) once looked (clip null when there's no recording).
    val found by produceState<Pair<Boolean, AudioClip?>?>(initialValue = null, key, src?.said) {
        value = true to withContext(Dispatchers.IO) {
            if (isDraft && src != null) repo.audioClip(visitId, src.said) else null
        }
    }
    val playing by player.playingKey.collectAsState()
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = {
            if (editing) {
                // An empty blood pressure ("/") means the nurse cleared it.
                val cleaned = if (typed.trim() == "/") "" else typed.trim()
                TextButton(
                    onClick = { onSave(cleaned); editing = false; onClose() },
                    enabled = FieldInput.problem(key, cleaned) == null,
                ) { Text("Save") }
            } else {
                TextButton(onClick = onClose) { Text("Close") }
            }
        },
        dismissButton = {
            when {
                editing -> TextButton(onClick = { if (src == null && field?.value == null) onClose() else editing = false }) {
                    Text("Cancel")
                }
                editable -> Row {
                    if (field?.edited == true) TextButton(onClick = { onUndo(); onClose() }) { Text("Undo edit") }
                    if (field?.uncertain == true) TextButton(onClick = { onConfirm(); onClose() }) { Text("Looks right") }
                    TextButton(onClick = { editing = true }) { Text("Edit") }
                }
                medCheck -> TextButton(onClick = { onConfirm(); onClose() }) { Text("Looks right") }
            }
        },
        title = { Text(field?.label ?: com.laurio.charting.data.DraftChart.pretty(key)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                if (editing) {
                    ValueEditor(key, typed) { typed = it }
                    Text(
                        "Your edit is marked \"Edited by nurse\" and keeps what the AI charted. " +
                            "New dictation and Re-chart won't change it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
                field?.let { f ->
                    if (!editing && f.edited) {
                        Text(f.note ?: "Edited by nurse", style = MaterialTheme.typography.bodySmall, color = Blue)
                    }
                }
                if (src == null) {
                    if (!editing) Text("Not from this visit's dictation.", style = MaterialTheme.typography.bodySmall, color = Muted)
                    return@Column
                }
                Text("What was said", style = MaterialTheme.typography.labelMedium, color = Muted)
                Text(
                    "“${src.said}”",
                    fontStyle = FontStyle.Italic,
                    modifier = Modifier.background(SourceBg, RoundedCornerShape(6.dp)).padding(10.dp),
                )
                val conf = src.confidence?.let { String.format(Locale.US, "%.0f%% confidence", it * 100) }
                Text(
                    listOfNotNull(conf, src.review).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
                val f = found
                val clip = f?.second
                when {
                    f == null -> Text("Finding the recording…", style = MaterialTheme.typography.bodySmall, color = Muted)
                    clip == null -> Text(
                        if (isDraft) "No recording for this value: it came from a typed line, or the audio was deleted."
                        else "No recording is kept for a signed visit.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                    else -> {
                        val partKey = "src:$key"
                        val lineKey = "line:${clip.lineSeq}"
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = {
                                if (playing == partKey) player.stop()
                                else player.play(partKey, clip.path, clip.fromMs, clip.toMs)
                            }) { Text(if (playing == partKey) "■  Stop" else "▶  Hear it") }
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = {
                                if (playing == lineKey) player.stop()
                                else player.play(lineKey, clip.path, clip.lineFromMs, clip.lineToMs)
                            }) { Text(if (playing == lineKey) "Stop" else "Whole line #${clip.lineSeq}") }
                        }
                    }
                }
            }
        },
    )
}

// ---------------- Dictate tab ----------------

@Composable
private fun DictateTab(
    b: VisitBundle,
    repo: Repository,
    engine: DictationEngine,
    samples: SampleScripts,
    recorder: VisitRecorder,
    player: ClipPlayer,
    visitId: Long,
    processing: Boolean,
) {
    val playing by player.playingKey.collectAsState()
    val c = b.chart
    val rec by recorder.state.collectAsState()
    val recordingHere = rec.active && rec.visitId == visitId
    val recordingElsewhere = rec.active && rec.visitId != visitId
    val context = LocalContext.current
    // Words the recognizer should expect: this patient's name, physicians and medications, plus charting terms.
    val expectWords by produceState(initialValue = emptyList<String>(), visitId) {
        value = withContext(Dispatchers.IO) { repo.biasingWords(visitId) }
    }
    var permissionNote by remember { mutableStateOf<String?>(null) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            permissionNote = null
            recorder.start(visitId, expectWords)
        } else {
            permissionNote = "Recording needs the microphone. Allow it in Settings > Apps > Home Visit Charting > " +
                "Permissions > Microphone. Typing still works."
        }
    }
    val startRecording = {
        // The notification permission (Android 13+) lets the "Recording a visit" notice show; recording works without it.
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = wanted.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) recorder.start(visitId, expectWords) else askPermission.launch(missing.toTypedArray())
    }
    val error = engine.error(visitId)
    val stuck = !processing && error == null && b.segments.any { it.status != "done" }
    var text by rememberSaveable(visitId) { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf<String?>(null) }

    // Spoken member numbers often lose a repeated digit ("1 1" heard as "one"). After three tries that still
    // don't match (name and birth date fine), ask once for the number to be typed from the card.
    var typeMember by rememberSaveable(visitId) { mutableStateOf(false) }
    var askedToType by rememberSaveable(visitId) { mutableStateOf(false) }
    val memberTries = b.segments.count { MEMBER_WORDS.containsMatchIn(it.text) }
    val memberOnly = c.identity?.let { it.state == IdentityResult.State.MISMATCH && it.memberOnly } == true
    LaunchedEffect(memberTries, memberOnly) {
        // Once a number has been typed from the card, don't ask again (the banner button still offers it).
        val alreadyTyped = b.segments.any { it.text.startsWith(Repository.TYPED_MEMBER_PREFIX) }
        if (memberOnly && memberTries >= 3 && !askedToType && !alreadyTyped) {
            askedToType = true
            typeMember = true
        }
    }
    if (typeMember) {
        var typed by rememberSaveable(visitId) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { typeMember = false },
            title = { Text("Type the member number") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (memberTries >= 3) {
                            "Speech recognition may be having trouble with the member number. " +
                                "Please type it from the patient's card."
                        } else {
                            "Type it from the patient's card. It's added to the visit as a typed line."
                        },
                    )
                    OutlinedTextField(
                        value = typed,
                        // Member numbers are capitals: open the keyboard in caps, and convert anything typed lowercase.
                        onValueChange = { typed = it.uppercase() },
                        singleLine = true,
                        placeholder = { Text("e.g. MBR-5520-1187") },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        engine.addLine(visitId, "${Repository.TYPED_MEMBER_PREFIX} ${typed.trim()}")
                        typed = ""
                        typeMember = false
                    },
                    enabled = typed.any { it.isDigit() },
                ) { Text("Use this number") }
            },
            dismissButton = { TextButton(onClick = { typeMember = false }) { Text("Cancel") } },
        )
    }

    showDetails?.let { d ->
        AlertDialog(
            onDismissRequest = { showDetails = null },
            title = { Text("What went wrong") },
            text = {
                Text(
                    d,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = { TextButton(onClick = { showDetails = null }) { Text("Close") } },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear this visit?") },
            text = {
                Text(
                    "Removes all ${b.segments.size} dictated lines and the chart built from them, so you can run a " +
                        "script again from the start. This can't be undone. For testing; signed visits can't be cleared."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    text = ""
                    engine.clearVisit(visitId)
                }) { Text("Clear visit", color = AlertRed) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            c.identity?.let { id -> item { IdentityBanner(id, c.header.name) { typeMember = true } } }
            if (b.segments.isNotEmpty()) {
                item { ChartStatus(processing, b.segments.size, b.chartUpdatedAt) }
            }
            if (error != null) {
                item {
                    Column {
                        Notice(error, AlertRed, AlertRedBg, "Retry") { engine.retry(visitId) }
                        engine.errorDetails(visitId)?.let { d ->
                            TextButton(onClick = { showDetails = d }) { Text("Details") }
                        }
                    }
                }
            } else if (stuck) {
                item {
                    Notice("Some lines aren't charted yet.", WarnAmber, WarnAmberBg, "Retry") { engine.retry(visitId) }
                }
            }
            if (b.segments.isEmpty() && c.isDraft) {
                item { EmptyDictation() }
            }
            items(b.segments.reversed(), key = { it.seq }) { s ->
                val k = "line:${s.seq}"
                SegmentCard(s, playing == k) {
                    if (playing == k) player.stop()
                    else if (s.audioPath != null && s.startMs != null && s.endMs != null) {
                        player.play(k, s.audioPath, s.startMs, s.endMs)
                    }
                }
            }
        }

        if (!c.isDraft) {
            Surface(color = OkGreenBg, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Signed. This visit note is locked.",
                    color = OkGreen,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(16.dp),
                )
            }
            return@Column
        }

        // The dock: type or use the keyboard's mic, then Add to chart.
        Surface(tonalElevation = 3.dp, shadowElevation = 6.dp, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (b.segments.isNotEmpty()) {
                    // Testing aids: re-run the AI on the same lines (after a prompt change), or start over.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Testing:", style = MaterialTheme.typography.labelMedium, color = Muted)
                        TextButton(onClick = { engine.retry(visitId) }, enabled = !processing) { Text("Re-chart") }
                        TextButton(onClick = { confirmClear = true }, enabled = !processing && !recordingHere) {
                            Text("Clear visit")
                        }
                    }
                }
                MicPanel(
                    rec = rec,
                    here = recordingHere,
                    elsewhere = recordingElsewhere,
                    note = permissionNote ?: rec.message?.takeIf { rec.visitId == visitId },
                    onStart = {
                        player.stop()
                        startRecording()
                    },
                    onStop = { recorder.stop() },
                )
                // Typing (and the sample lines for testing) are hidden while recording, to keep the screen clear.
                if (recordingHere) return@Column
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Or type a line here.") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    minLines = 2,
                    maxLines = 5,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val script = samples.forPatient(c.visit.patientId)
                    if (script.isNotEmpty()) {
                        val nextIndex = script.indexOfFirst { line -> b.segments.none { it.text == line } }
                        OutlinedButton(
                            onClick = { if (nextIndex >= 0) text = script[nextIndex] },
                            enabled = nextIndex >= 0,
                        ) {
                            Text(if (nextIndex >= 0) "Sample line ${nextIndex + 1}/${script.size}" else "Sample done")
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = {
                            engine.addLine(visitId, text)
                            text = ""
                        },
                        enabled = text.isNotBlank(),
                    ) { Text("Add to chart") }
                }
            }
        }
    }
}

@Composable
private fun EmptyDictation() {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
        Text("Start the visit by talking.", style = MaterialTheme.typography.titleMedium, color = Navy)
        Text(
            "Tap Record and say what you find as you go. Each time you pause, what you said becomes a line and " +
                "fills the chart in a few seconds. The phone can be closed or the screen off. Tap Stop when done.",
            color = Muted,
        )
        Text("Begin by verifying the patient's name, birth date and member number out loud.", color = Muted)
    }
}

@Composable
private fun SegmentCard(s: SegmentView, isPlaying: Boolean, onPlay: () -> Unit) {
    val (label, fg, bg) = when (s.status) {
        "done" -> Triple("Charted", OkGreen, OkGreenBg)
        "failed" -> Triple("Not charted", AlertRed, AlertRedBg)
        else -> Triple("Processing", Muted, Color(0xFFF1F2F4))
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "#${s.seq}" + (s.addedAt?.let { " · " + Repository.fmtTime(it) } ?: "") +
                        (if (s.engine == "on_device" || s.engine == "cloud") " · spoken" else ""),
                    style = MaterialTheme.typography.labelMedium,
                    color = Muted,
                    modifier = Modifier.weight(1f),
                )
                Pill(label, fg, bg)
            }
            Text(s.text, style = MaterialTheme.typography.bodyMedium)
            if (s.audioPath != null && s.startMs != null && s.endMs != null) {
                TextButton(onClick = onPlay, contentPadding = PaddingValues(0.dp)) {
                    Text(if (isPlaying) "■  Stop" else "▶  Play", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/** Lines that try to say the member number. */
private val MEMBER_WORDS = Regex("""\b(mbr|member)\b""", RegexOption.IGNORE_CASE)

/** Tells the nurse when the chart is being rebuilt and when it last finished. */
@Composable
private fun ChartStatus(processing: Boolean, lines: Int, updatedAt: String?) {
    if (processing) {
        Row(
            Modifier.fillMaxWidth().background(SourceBg, RoundedCornerShape(8.dp)).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Blue)
            Spacer(Modifier.width(10.dp))
            Text(
                "Charting all $lines line" + (if (lines == 1) "" else "s") + "…",
                color = Navy,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    } else if (updatedAt != null) {
        Text(
            "✓ Chart updated ${Repository.fmtTime(updatedAt)}",
            color = OkGreen,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Record / Stop, what's being heard right now, and how loud the microphone is. */
@Composable
private fun MicPanel(
    rec: VisitRecorder.State,
    here: Boolean,
    elsewhere: Boolean,
    note: String?,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(here) {
        while (here) {
            now = SystemClock.elapsedRealtime()
            delay(1000)
        }
    }
    val finishing = here && rec.phase == VisitRecorder.Phase.FINISHING
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = if (here) onStop else onStart,
                enabled = !elsewhere && !finishing,
                colors = ButtonDefaults.buttonColors(containerColor = if (here) AlertRed else Navy),
            ) {
                Text(
                    when {
                        finishing -> "Finishing…"
                        here -> "■  Stop"
                        else -> "●  Record"
                    },
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when {
                    here -> {
                        val secs = ((now - rec.startedAtMs) / 1000).coerceAtLeast(0)
                        val status = when (rec.phase) {
                            VisitRecorder.Phase.STARTING -> "Starting…"
                            VisitRecorder.Phase.FINISHING -> "Adding the last words…"
                            else -> "Listening"
                        }
                        Text(
                            String.format(Locale.US, "%s · %d:%02d", status, secs / 60, secs % 60),
                            color = AlertRed,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        rec.mode?.let { Text(it.label, color = Muted, style = MaterialTheme.typography.labelSmall) }
                        rec.mic?.let { Text("Mic: $it", color = Muted, style = MaterialTheme.typography.labelSmall) }
                        Box(Modifier.fillMaxWidth().height(4.dp).background(Color(0xFFE5E7EB), RoundedCornerShape(2.dp))) {
                            Box(
                                Modifier.fillMaxWidth(rec.level.coerceIn(0f, 1f)).height(4.dp)
                                    .background(OkGreen, RoundedCornerShape(2.dp)),
                            )
                        }
                    }
                    elsewhere -> Text(
                        "Another visit is being recorded. Stop it there first.",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    else -> Text(
                        "Tap Record and talk. Each pause adds a line.",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        if (here && rec.partial.isNotBlank()) {
            Text(
                "“${rec.partial}”",
                fontStyle = FontStyle.Italic,
                color = Navy,
                modifier = Modifier.fillMaxWidth().background(SourceBg, RoundedCornerShape(6.dp)).padding(8.dp),
            )
        }
        note?.let { Text(it, color = WarnAmber, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun Notice(message: String, fg: Color, bg: Color, action: String, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(bg, RoundedCornerShape(8.dp)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(message, color = fg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = onAction) { Text(action) }
    }
}

// ---------------- Identity ----------------

@Composable
private fun IdentityChip(id: IdentityResult, modifier: Modifier = Modifier) {
    val (label, fg, bg) = when (id.state) {
        IdentityResult.State.OK -> Triple("ID verified", OkGreen, OkGreenBg)
        IdentityResult.State.MISMATCH -> Triple("ID mismatch", AlertRed, AlertRedBg)
        IdentityResult.State.PENDING -> Triple("Verify ID", WarnAmber, WarnAmberBg)
    }
    Pill(label, fg, bg, modifier)
}

@Composable
private fun IdentityBanner(id: IdentityResult, patientName: String, onTypeMember: (() -> Unit)? = null) {
    val (fg, bg) = when (id.state) {
        IdentityResult.State.OK -> OkGreen to OkGreenBg
        IdentityResult.State.MISMATCH -> AlertRed to AlertRedBg
        IdentityResult.State.PENDING -> WarnAmber to WarnAmberBg
    }
    Column(
        Modifier.fillMaxWidth().background(bg, RoundedCornerShape(8.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when (id.state) {
            IdentityResult.State.OK -> {
                Text("Identity verified", color = fg, fontWeight = FontWeight.SemiBold)
                Text(
                    "Name and birth date" + (if (id.memberMatched) " and member number" else "") +
                        " match $patientName's record.",
                    color = fg, style = MaterialTheme.typography.bodySmall,
                )
            }
            IdentityResult.State.MISMATCH -> {
                Text("Identity doesn't match this patient", color = fg, fontWeight = FontWeight.SemiBold)
                Text(
                    "Stop and confirm you're with the right person before charting. Signing is blocked.",
                    color = fg, style = MaterialTheme.typography.bodySmall,
                )
                id.issues.forEach { Text("• $it", color = fg, style = MaterialTheme.typography.bodySmall) }
                if (id.memberOnly && onTypeMember != null) {
                    TextButton(onClick = onTypeMember, contentPadding = PaddingValues(0.dp)) {
                        Text("Type the member number instead")
                    }
                }
            }
            IdentityResult.State.PENDING -> {
                Text("Verify identity", color = fg, fontWeight = FontWeight.SemiBold)
                Text(
                    "Say the patient's ${id.need.joinToString(" and ")} out loud, plus the member number.",
                    color = fg, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun Pill(label: String, fg: Color, bg: Color, modifier: Modifier = Modifier) {
    Text(
        label,
        color = fg,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .background(bg, RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

// ---------------- Chart tab ----------------

@Composable
private fun ChartTab(
    c: ChartData,
    busy: Boolean,
    hasLines: Boolean,
    failed: Boolean,
    recording: Boolean,
    onSign: () -> Unit,
    onSource: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        c.identity?.let { id -> item { IdentityBanner(id, c.header.name) } }
        item { PatientCard(c) }
        if (c.isEmpty) {
            item {
                Text("Nothing charted yet. Values fill in here as the nurse dictates.", color = Muted)
            }
        } else if (c.sources.isNotEmpty()) {
            item {
                Text(
                    "Values with a blue dot came from dictation. Tap one to see what was said." +
                        if (c.isDraft) {
                            " Check means possibly misheard or not found in the dictation. Red means outside normal " +
                                "limits or concerning. Tap any value to fix it, or a blank to fill it in."
                        } else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }
        }
        section("Vitals", c.vitals, c, onSource)
        section("Systems assessment", c.assessment, c, onSource)
        if (c.scores.isNotEmpty()) section("Scored tools", c.scores, c, onSource)
        c.wounds.forEach { w ->
            item {
                SectionCard(w.title) {
                    w.fields.forEach { FieldRow(it, c, onSource) }
                    w.previous?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                }
            }
        }
        item {
            SectionCard("Medication review" + if (c.isDraft) " (${c.meds.size} reviewed)" else "") {
                if (c.meds.isEmpty()) Text("Not reviewed yet.", color = Muted, style = MaterialTheme.typography.bodyMedium)
                c.meds.forEach { MedRow(it, c, onSource) }
            }
        }
        if (c.teaching.isNotEmpty()) section("Teaching", c.teaching, c, onSource)
        if (c.other.isNotEmpty()) section("Other", c.other, c, onSource)
        if (c.coordination.isNotEmpty()) section("Care coordination", c.coordination, c, onSource)
        if (c.corrections.isNotEmpty()) {
            item {
                SectionCard("Corrections (latest value kept)") {
                    c.corrections.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        if (c.isDraft) {
            item { SignChecklist(c, busy, hasLines, failed, recording, onSign) }
        }
        c.signedAt?.let { s ->
            item {
                Text(
                    "Signed ${Repository.fmtDate(s)} at ${Repository.fmtTime(s)}",
                    color = OkGreen,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun SignChecklist(
    c: ChartData,
    busy: Boolean,
    hasLines: Boolean,
    failed: Boolean,
    recording: Boolean,
    onSign: () -> Unit,
) {
    val idOk = c.identity?.state == IdentityResult.State.OK
    val checks = c.checksLeft
    val canSign = idOk && hasLines && !busy && !failed && !recording && checks == 0
    var confirm by remember { mutableStateOf(false) }
    SectionCard("Review and sign") {
        CheckLine(
            ok = idOk,
            warn = false,
            text = when (c.identity?.state) {
                IdentityResult.State.OK -> "Identity verified"
                IdentityResult.State.MISMATCH -> "Identity mismatch: resolve before signing"
                else -> "Identity not verified yet"
            },
        )
        CheckLine(
            ok = hasLines && !busy && !recording,
            warn = false,
            text = when {
                recording -> "Still recording: tap Stop on the Dictate tab"
                !hasLines -> "Nothing dictated yet"
                failed -> "Some lines not charted: tap Retry on the Dictate tab"
                busy -> "Dictation still processing"
                else -> "All dictation charted"
            },
        )
        CheckLine(
            ok = checks == 0,
            warn = false,
            text = if (checks == 0) "Nothing left to check" else
                "Marked Check: " + c.checkList.joinToString(", ") + ". Tap each to confirm (Looks right) or fix it.",
        )
        CheckLine(
            ok = c.missingCore.isEmpty(),
            warn = true,
            text = if (c.missingCore.isEmpty()) "Core sections recorded" else "Not recorded: " + c.missingCore.joinToString(", "),
        )
        Button(onClick = { confirm = true }, enabled = canSign, modifier = Modifier.padding(top = 4.dp)) { Text("Sign visit note") }
        Text(
            if (canSign) "Signing locks the visit and deletes its recording. The transcript and chart are kept."
            else "Clear the items marked ✕ to sign.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Sign this visit note?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("The chart becomes the record and can't be changed. The visit's audio recording is deleted.")
                    if (c.missingCore.isNotEmpty()) {
                        Text(
                            "Not recorded: " + c.missingCore.joinToString(", ") + ". Sign anyway?",
                            color = WarnAmber,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { confirm = false; onSign() }) { Text("Sign", fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CheckLine(ok: Boolean, warn: Boolean, text: String) {
    val (mark, color) = when {
        ok -> "✓" to OkGreen
        warn -> "!" to WarnAmber
        else -> "✕" to AlertRed
    }
    Row(verticalAlignment = Alignment.Top) {
        Text(mark, color = color, fontWeight = FontWeight.Bold, modifier = Modifier.width(22.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun LazyListScope.section(
    title: String,
    fields: List<ChartField>,
    c: ChartData,
    onSource: (String) -> Unit,
) {
    item { SectionCard(title) { fields.forEach { FieldRow(it, c, onSource) } } }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Navy, fontWeight = FontWeight.SemiBold)
            HorizontalDivider()
            content()
        }
    }
}

@Composable
private fun PatientCard(c: ChartData) {
    val h = c.header
    SectionCard("Patient") {
        Text(
            "DOB ${h.dob} · MRN ${h.mrn}" + (h.memberId?.let { " · $it" } ?: ""),
            style = MaterialTheme.typography.bodyMedium,
        )
        listOfNotNull(h.codeStatus, h.livingSituation, h.physician).takeIf { it.isNotEmpty() }?.let {
            Text(it.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = Muted)
        }
        if (h.allergies.isNotEmpty()) {
            Text(
                "Allergies: " + h.allergies.joinToString(", "),
                color = AlertRed,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            Text("No known allergies", style = MaterialTheme.typography.bodyMedium, color = Muted)
        }
        h.diagnoses.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun FieldRow(f: ChartField, c: ChartData, onSource: (String) -> Unit) {
    val hasSource = f.sourceKey != null && c.sources.containsKey(f.sourceKey)
    // On a visit not signed yet every value can be tapped: to hear it, fix it, or fill in a blank.
    val tappable = hasSource || (c.isDraft && f.sourceKey != null)
    val rowModifier = if (tappable) Modifier.clickable { onSource(f.sourceKey!!) } else Modifier
    Row(rowModifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.width(130.dp)) {
            Text(f.label, style = MaterialTheme.typography.bodyMedium, color = Muted)
            if (f.uncertain && f.value != null) Pill("Check", WarnAmber, WarnAmberBg)
            if (f.edited) Pill("Edited", Blue, SourceBg)
        }
        Column(Modifier.weight(1f)) {
            Text(
                f.value ?: "Not charted",
                style = MaterialTheme.typography.bodyMedium,
                color = when {
                    f.value == null -> Color(0xFFB0B5BD)
                    f.abnormal -> AlertRed
                    else -> MaterialTheme.colorScheme.onSurface
                },
                fontWeight = if (f.abnormal) FontWeight.SemiBold else FontWeight.Normal,
            )
            f.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
        }
        if (hasSource) SourceDot()
    }
}

@Composable
private fun MedRow(m: MedView, c: ChartData, onSource: (String) -> Unit) {
    val hasSource = m.sourceKey != null && c.sources.containsKey(m.sourceKey)
    val tappable = hasSource || (c.isDraft && m.uncertain)
    val rowModifier = if (tappable) Modifier.clickable { onSource(m.sourceKey ?: "medications.${m.name}") } else Modifier
    val (label, color) = when (m.status) {
        "taking" -> "Taking" to OkGreen
        "discrepancy" -> "Discrepancy" to AlertRed
        "not_taking" -> "Not taking" to AlertRed
        "partial" -> "Partial" to WarnAmber
        "prn" -> "PRN" to Muted
        null -> "Not reviewed" to Color(0xFFB0B5BD)
        else -> (m.status ?: "").replace('_', ' ') to Muted
    }
    Row(rowModifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    m.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (m.abnormal) AlertRed else MaterialTheme.colorScheme.onSurface,
                )
                if (m.uncertain) {
                    Spacer(Modifier.width(8.dp))
                    Pill("Check", WarnAmber, WarnAmberBg)
                }
            }
            m.saidAs?.let {
                Text("Said: “$it”", style = MaterialTheme.typography.bodySmall, color = Blue)
            }
            if (m.sig.isNotBlank()) Text(m.sig, style = MaterialTheme.typography.bodySmall, color = Muted)
            m.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        Text(label, color = color, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp))
        if (hasSource) SourceDot()
    }
}

@Composable
private fun SourceDot() {
    Box(
        Modifier
            .padding(start = 8.dp, top = 6.dp)
            .size(8.dp)
            .background(Blue, CircleShape),
    )
}

// ---------------- Physician tab ----------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhysicianTab(
    c: ChartData,
    msg: com.laurio.charting.data.MessageView?,
    repo: Repository,
    engine: DictationEngine,
    visitId: Long,
    onConfirm: (String) -> Unit,
) {
    val physician = c.header.physician ?: "the physician"
    val context = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable(visitId) { mutableStateOf(msg?.text ?: "") }
    // A reload that changes the saved text (rebuild, confirm) replaces what's in the box.
    LaunchedEffect(msg?.text) { msg?.let { text = it.text } }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Pair<com.laurio.charting.ai.Reconcile.Result, Boolean>?>(null) }  // result, share?
    var toRemove by remember { mutableStateOf<com.laurio.charting.data.Recommendation?>(null) }
    var editing by remember { mutableStateOf<com.laurio.charting.data.Recommendation?>(null) }
    var adding by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val patientMeds by produceState(emptyList<String>(), visitId) {
        value = withContext(Dispatchers.IO) { repo.patientMedNames(visitId) }
    }
    // A drug name that couldn't be checked offline is checked again when the tab opens.
    val offline = c.recommendations.count { it.rx == "offline" }
    LaunchedEffect(visitId, offline) {
        if (offline > 0) {
            withContext(Dispatchers.IO) { repo.recheckDrugs(visitId) }
            engine.refresh()
        }
    }
    fun saveForm(r: com.laurio.charting.data.Recommendation?, form: org.json.JSONObject) {
        checking = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { repo.saveRequestForm(visitId, r, form) }
            } finally {
                checking = false
            }
            engine.refresh()
        }
    }
    // Once the physician has seen the requests, taking one off is a withdrawal the next message mentions.
    val sentAlready = msg?.sentAt != null
    fun removal(block: () -> Unit) {
        scope.launch {
            withContext(Dispatchers.IO) { block() }
            engine.refresh()
        }
    }

    fun hand(share: Boolean, t: String) {
        if (share) {
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_TEXT, t)
            }
            val teams = android.content.Intent(send).setPackage("com.microsoft.teams")
            try {
                context.startActivity(teams)
            } catch (e: android.content.ActivityNotFoundException) {
                context.startActivity(android.content.Intent.createChooser(send, "Send the message"))
            }
            note = "Shared. Send it in Teams, then tap Mark as sent."
        } else {
            clipboard.setText(androidx.compose.ui.text.AnnotatedString(t))
            note = "Copied. Paste it into Teams, send it, then tap Mark as sent."
        }
    }

    /** Update & Copy, or Share: if her edits might change the requests, Claude checks them first. */
    fun send(share: Boolean) {
        val m = msg ?: return
        error = null
        note = null
        val t = text
        if (t == m.base) {
            scope.launch {
                withContext(Dispatchers.IO) { repo.markCopied(visitId, t) }
                hand(share, t)
                engine.refresh()
            }
            return
        }
        busy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { engine.reconcile(c.recommendations, m.base, t) }
                pending = result to share
            } catch (e: com.laurio.charting.ai.ClaudeClient.ApiException) {
                // No key, no network, busy: say which, as charting does.
                error = "Your edits couldn't be checked. " + e.userMessage
            } catch (e: Exception) {
                error = "Your edits couldn't be checked (${e.javaClass.simpleName}). Tap the button again."
            } finally {
                busy = false
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (c.recommendations.isEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("No recommendations yet.", style = MaterialTheme.typography.titleMedium, color = Navy)
                    Text(
                        "When the nurse says things like “we need to order oxygen” or “let's get you a bath aide,” " +
                            "they show up here as requests for $physician's approval. Nothing is ordered until the physician approves.",
                        color = Muted,
                    )
                }
            }
        } else {
            item {
                Text(
                    "Requests for $physician's approval. Nothing is ordered until the physician approves.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }
            items(c.recommendations) { r ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                r.item,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (r.uncertain) {
                                Spacer(Modifier.width(8.dp))
                                Pill("Check", WarnAmber, WarnAmberBg)
                            }
                            if (r.edited || r.addedByNurse) {
                                Spacer(Modifier.width(8.dp))
                                Pill(if (r.addedByNurse) "Added by nurse" else "Edited", Blue, SourceBg)
                            }
                        }
                        r.details?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        r.rationale?.let { Text("Why: $it", style = MaterialTheme.typography.bodySmall, color = Muted) }
                        if (r.uncertain) {
                            r.question?.let { Text("Question: $it", style = MaterialTheme.typography.bodySmall, color = WarnAmber) }
                        }
                        if (r.missing.isNotEmpty()) {
                            Pill("Needs: " + r.missing.joinToString(", "), WarnAmber, WarnAmberBg)
                        }
                        r.aiText?.let { Text("AI charted: $it", style = MaterialTheme.typography.bodySmall, color = Muted) }
                        // Wraps to a second line when the buttons don't fit (Use "...", Looks right, Edit, Undo edit, Remove).
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            if (r.suggestion != null && c.isDraft) {
                                TextButton(
                                    onClick = { removal { repo.useSuggestion(visitId, r) } },
                                    contentPadding = PaddingValues(0.dp),
                                ) { Text("Use \"${r.suggestion}\"") }
                            }
                            // A request with no drug named can't be confirmed as is: it has to be fixed (Edit) or removed.
                            val noDrug = r.item.startsWith("Unidentified", ignoreCase = true) ||
                                r.missing.any { it.contains("drug name", ignoreCase = true) || it.contains("which drug", ignoreCase = true) }
                            if (r.uncertain && c.isDraft && !noDrug) {
                                TextButton(
                                    onClick = {
                                        if (r.edited || r.addedByNurse) removal { repo.confirmDrug(visitId, r) } else onConfirm(r.item)
                                    },
                                    contentPadding = PaddingValues(0.dp),
                                ) { Text("Looks right") }
                            }
                            if (c.isDraft) {
                                TextButton(onClick = { editing = r }, contentPadding = PaddingValues(0.dp)) { Text("Edit") }
                            }
                            if (r.edited && c.isDraft) {
                                TextButton(
                                    onClick = { removal { repo.undoRequestEdit(visitId, r.key) } },
                                    contentPadding = PaddingValues(0.dp),
                                ) { Text("Undo edit") }
                            }
                            TextButton(onClick = { toRemove = r }, contentPadding = PaddingValues(0.dp)) {
                                Text(if (sentAlready) "Withdraw" else "Remove", color = AlertRed)
                            }
                        }
                    }
                }
            }
        }
        if (c.isDraft) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { adding = true }, enabled = !checking) { Text("+ Add request") }
                    if (checking) Text("Checking the drug name…", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
        }
        if (c.removedRequests.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Removed (${c.removedRequests.size})", style = MaterialTheme.typography.labelMedium, color = Muted)
                    c.removedRequests.forEach { gone ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(gone.name, color = Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            TextButton(onClick = { removal { repo.restoreRequest(visitId, gone.key) } }) { Text("Undo") }
                        }
                    }
                }
            }
        }
        if (msg != null) {
            if (msg.stale) {
                item {
                    Notice("You dictated changes since editing this message.", WarnAmber, WarnAmberBg, "Rebuild") {
                        scope.launch {
                            withContext(Dispatchers.IO) { repo.rebuildMessage(visitId) }
                            engine.refresh()
                        }
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Message to $physician (Teams)",
                            style = MaterialTheme.typography.titleSmall,
                            color = Navy,
                            modifier = Modifier.weight(1f),
                        )
                        val shown = if (text != msg.text) "draft" else msg.status
                        when (shown) {
                            "sent" -> Pill("Sent " + Repository.fmtTime(msg.sentAt) + " · awaiting physician", OkGreen, OkGreenBg)
                            "copied" -> Pill("Copied · not marked sent", WarnAmber, WarnAmberBg)
                            else -> Pill(if (text != msg.base) "Draft · edited" else "Draft · not sent", Muted, Color(0xFFF1F2F4))
                        }
                    }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { v ->
                            text = v
                            val ai = msg.aiBuilt
                            scope.launch { withContext(Dispatchers.IO) { repo.saveMessageText(visitId, v, ai) } }
                            if (note != null) note = if (msg.status != "draft") "Edited after copying. Copy again before sending." else null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 6,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    )
                    // A request still marked Check could carry a misheard word or a dose that doesn't fit: confirm first.
                    val unchecked = c.recommendations.any { it.uncertain }
                    if (unchecked) {
                        Text(
                            "Confirm or fix the requests marked Check first.",
                            style = MaterialTheme.typography.bodySmall,
                            color = WarnAmber,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { send(share = false) }, enabled = !busy && text.isNotBlank() && !unchecked) {
                            Text(if (busy) "Checking your edits…" else "Update & Copy")
                        }
                        OutlinedButton(onClick = { send(share = true) }, enabled = !busy && text.isNotBlank() && !unchecked) {
                            Text("Share to Teams")
                        }
                    }
                    if (msg.status == "copied" && text == msg.text) {
                        OutlinedButton(enabled = !unchecked, onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { repo.markSent(visitId, text) }
                                note = null
                                engine.refresh()
                            }
                        }) { Text("Mark as sent") }
                    }
                    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = AlertRed) }
                }
            }
        }
    }

    editing?.let { r ->
        // Her own form when she has edited or added it; otherwise a form filled from what the AI charted.
        val start = (if (r.edited || r.addedByNurse) r.form?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } else null)
            ?: com.laurio.charting.data.RequestForm.fromAi(r)
        RequestFormDialog("Edit request", start, patientMeds, onDismiss = { editing = null }) { form ->
            editing = null
            saveForm(r, form)
        }
    }
    if (adding) {
        RequestFormDialog("Add request", null, patientMeds, onDismiss = { adding = false }) { form ->
            adding = false
            saveForm(null, form)
        }
    }

    toRemove?.let { r ->
        val item = r.item
        AlertDialog(
            onDismissRequest = { toRemove = null },
            title = { Text((if (sentAlready) "Withdraw " else "Remove ") + item + "?") },
            text = {
                Text(
                    if (sentAlready) {
                        "${c.header.physician ?: "The physician"} already received this request. It comes off the list, " +
                            "and your next message says it's no longer requested. Send that message to let them know."
                    } else {
                        "It comes off the requests and the message. It stays on record under Removed, where Undo puts it back."
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    toRemove = null
                    removal { repo.removeRequest(visitId, r.key, item) }
                }) { Text(if (sentAlready) "Withdraw" else "Remove", color = AlertRed) }
            },
            dismissButton = { TextButton(onClick = { toRemove = null }) { Text("Cancel") } },
        )
    }

    pending?.let { (res, share) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Confirm changes to the requests") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    if (res.onlyWording) {
                        Text("Your edits only changed wording. The requests stay the same.")
                    }
                    res.added.forEach { Text("Added: $it", color = OkGreen) }
                    res.changed.forEach { Text("Changed: ${it.item}: ${it.from} → ${it.to}", color = Navy) }
                    res.removed.forEach { Text("Removed: $it", color = AlertRed) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val t = text
                    val m = msg
                    pending = null
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            repo.confirmMessage(visitId, t, res.recommendations, res.summary(), m?.aiBuilt ?: "")
                        }
                        hand(share, t)
                        engine.refresh()
                    }
                }) { Text(if (share) "Confirm and share" else "Confirm and copy") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Keep editing") } },
        )
    }
}
