package com.laurio.charting.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laurio.charting.data.Repository
import com.laurio.charting.epic.EpicClient
import com.laurio.charting.epic.EpicImport
import com.laurio.charting.epic.ImportedRow
import com.laurio.charting.epic.PatientImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Epic's sandbox test patients and their FHIR IDs (fhir.epic.com, Documentation > Sandbox Test Data, read 2026-12-13).
 * Opened directly by ID: Epic's Patient search needs more than a name. Elijah Davis first: he has problems,
 * medications and allergies, so the import shows every section.
 */
private val TEST_PATIENTS = listOf(
    "Elijah Davis" to "egqBHVfQlt4Bw3XGXoxVxHg3",
    "Camila Lopez" to "erXuFYUfucBZaryVksYEcMg3",
    "Derrick Lin" to "eq081-VQEgP8drUUqCWzHfw3",
    "Linda Ross" to "eIXesllypH3M9tAA5WdJftQ3",
    "Warren McGinnis" to "e0w0LEDCYtfckT6N.CkJKCw3",
    "Desiree Powell" to "eAB3mDIBBcyUKviyzrxsnAw3",
    "Olivia Roberts" to "eh2xYHuzl9nkSFVvV3osUHg3",
)

private const val WAITING = "Waiting for the Epic sign-in in the browser…"

private sealed interface Phase {
    data object Start : Phase
    data class Working(val what: String) : Phase
    data object Search : Phase
    data class Review(val p: PatientImport, val existingVisit: Long?) : Phase
    data class Failed(val message: String, val details: String?) : Phase
}

/**
 * Import a patient from Epic's FHIR sandbox: sign in on Epic's page (SMART on FHIR standalone launch, PKCE),
 * find a test patient, read Patient, Condition, MedicationRequest and AllergyIntolerance, review the mapping
 * (source tag on every line, gaps flagged), then create the patient with a start-of-care visit today.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EpicImportScreen(
    epic: EpicClient,
    repo: Repository,
    redirect: Uri?,
    onRedirectHandled: () -> Unit,
    onOpenVisit: (Long) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var phase by remember {
        mutableStateOf<Phase>(
            when {
                epic.signedIn() -> Phase.Search
                epic.awaiting -> Phase.Working(WAITING)
                else -> Phase.Start
            },
        )
    }
    var results by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var searched by remember { mutableStateOf<String?>(null) }
    var given by remember { mutableStateOf("") }
    var family by remember { mutableStateOf("") }
    var dob by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf<List<String>>(emptyList()) }
    var source by remember { mutableStateOf<ImportedRow?>(null) }
    var showLog by remember { mutableStateOf(false) }

    fun fail(e: Throwable) {
        phase = Phase.Failed(e.message ?: e.javaClass.simpleName, (e as? EpicClient.EpicException)?.details)
    }

    // The sign-in runs in EpicClient (it survives this screen being rebuilt); the screen only shows where it stands.
    val auth by epic.auth.collectAsState()
    LaunchedEffect(auth) {
        when (val a = auth) {
            EpicClient.AuthState.Waiting -> if (phase == Phase.Start) phase = Phase.Working(WAITING)
            EpicClient.AuthState.Exchanging -> phase = Phase.Working("Exchanging Epic's code for an access token…")
            EpicClient.AuthState.SignedIn -> if (phase == Phase.Start || phase is Phase.Working) phase = Phase.Search
            is EpicClient.AuthState.Failed -> phase = Phase.Failed(a.message, a.details)
            EpicClient.AuthState.Idle -> Unit
        }
    }

    // The "Return to the app" page opened com.laurio.charting://epic-callback (the loopback listener usually got the
    // same reply first; EpicClient uses a code once).
    LaunchedEffect(redirect) {
        val uri = redirect ?: return@LaunchedEffect
        epic.receive(uri)
        onRedirectHandled()
    }

    fun signIn() {
        phase = Phase.Working("Reading Epic's SMART configuration…")
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { epic.loginUrl() } }
                .onSuccess { url ->
                    phase = Phase.Working(WAITING)
                    // A custom tab: a browser window owned by this app, so old Epic tabs do not pile up in Chrome.
                    runCatching { CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, Uri.parse(url)) }
                        .onFailure { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                }
                .onFailure { fail(it) }
        }
    }

    fun search(g: String, f: String, birth: String) {
        if (f.isBlank()) return
        phase = Phase.Working("Searching Epic for $g $f…")
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val q = "Patient?family=${Uri.encode(f.trim())}" +
                        (g.trim().takeIf { it.isNotBlank() }?.let { "&given=${Uri.encode(it)}" } ?: "") +
                        (birth.trim().takeIf { it.isNotBlank() }?.let { "&birthdate=${Uri.encode(it)}" } ?: "")
                    epic.search(q, maxPages = 1)
                }
            }.onSuccess { results = it; notes = epic.lastNotes; searched = "$g $f".trim(); phase = Phase.Search }
                .onFailure { fail(it) }
        }
    }

    fun load(p: JSONObject) {
        val id = p.optString("id")
        phase = Phase.Working("Reading ${EpicImport.summary(p).substringBefore(" ·")}'s chart from Epic…")
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val patient = epic.get("Patient/$id")
                    // Every read must succeed: a failed read is not the same as "none on record".
                    val conditions = epic.search("Condition?patient=$id&category=problem-list-item")
                    val meds = epic.search("MedicationRequest?patient=$id")
                    val allergies = epic.search("AllergyIntolerance?patient=$id")
                    val mapped = EpicImport.build(patient, conditions, meds, allergies)
                    Phase.Review(mapped, repo.importedVisit(mapped.fhirId))
                }
            }.onSuccess { phase = it }.onFailure { fail(it) }
        }
    }

    fun doImport(p: PatientImport) {
        phase = Phase.Working("Creating ${p.firstName} ${p.lastName} with a start-of-care visit…")
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { repo.importEpicPatient(p, epic.fhirBase) } }
                .onSuccess { onOpenVisit(it) }
                .onFailure { fail(it) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Import from Epic", fontWeight = FontWeight.SemiBold)
                        Text("SMART on FHIR · Epic sandbox · test patients only", style = MaterialTheme.typography.bodySmall)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Navy, titleContentColor = Color.White),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (val ph = phase) {
                Phase.Start -> item {
                    Section("Sign in to Epic") {
                        Text(
                            "Opens Epic's sandbox sign-in page in the browser. Sign in with the sandbox clinician account from " +
                                "fhir.epic.com (Sandbox Test Data). Epic sends you back here with a one-time code; this app never sees the password.",
                        )
                        if (!epic.configured) {
                            Warn("No Epic client ID yet. Add epic.clientId=<Non-Production Client ID> to android\\local.properties, then run install.bat.")
                        }
                        Button(onClick = { signIn() }, enabled = epic.configured, modifier = Modifier.padding(top = 8.dp)) {
                            Text("Sign in to Epic sandbox")
                        }
                    }
                }

                is Phase.Working -> item {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 24.dp)) {
                            CircularProgressIndicator(Modifier.padding(end = 14.dp))
                            Text(ph.what)
                        }
                        if (ph.what == WAITING) {
                            Text("Sign in on Epic's page. When it finishes, come back here if the app does not open by itself.",
                                style = MaterialTheme.typography.bodySmall, color = Muted)
                            TextButton(onClick = { epic.signOut(); phase = Phase.Start }) { Text("Cancel") }
                        }
                    }
                }

                is Phase.Failed -> item {
                    Section("Something went wrong") {
                        Text(ph.message, color = AlertRed)
                        ph.details?.let { Mono(it.take(1500)) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                            Button(onClick = { phase = if (epic.signedIn()) Phase.Search else Phase.Start }) { Text("Back") }
                            OutlinedButton(onClick = { epic.signOut(); phase = Phase.Start }) { Text("Sign in again") }
                        }
                    }
                }

                Phase.Search -> {
                    item {
                        Section("Find a patient in Epic") {
                            Text("Epic test patients (opened by FHIR ID):", style = MaterialTheme.typography.bodySmall, color = Muted)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                TEST_PATIENTS.forEach { (name, id) ->
                                    Chip(name) { load(JSONObject().put("id", id).put("resourceType", "Patient").put("name", org.json.JSONArray().put(JSONObject().put("text", name)))) }
                                }
                            }
                            Text("Or search: Epic needs last name, first name and date of birth.", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(top = 10.dp))
                            OutlinedTextField(given, { given = it }, label = { Text("First name") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                            OutlinedTextField(family, { family = it }, label = { Text("Last name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(dob, { dob = it }, label = { Text("Date of birth (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            Button(onClick = { search(given, family, dob) }, enabled = family.isNotBlank(), modifier = Modifier.padding(top = 8.dp)) { Text("Search Epic") }
                        }
                    }
                    searched?.let { s ->
                        item { SectionLabel(if (results.isEmpty()) "No Epic patients found for \"$s\"" else "Results for \"$s\"") }
                        if (results.isEmpty() && notes.isNotEmpty()) item {
                            Warn("Epic said: " + notes.joinToString("; "))
                        }
                        items(results, key = { it.optString("id") }) { p ->
                            Card(Modifier.fillMaxWidth().clickable { load(p) }, colors = CardDefaults.cardColors(containerColor = Color.White)) {
                                Column(Modifier.padding(14.dp)) {
                                    Text(EpicImport.summary(p), fontWeight = FontWeight.SemiBold)
                                    Text("Patient/${p.optString("id")}", style = MaterialTheme.typography.bodySmall, color = Muted, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }

                is Phase.Review -> {
                    val p = ph.p
                    item {
                        Section("${p.firstName} ${p.lastName}") {
                            Text(listOfNotNull(p.dob?.let { "Born $it" }, mapOf("F" to "female", "M" to "male", "X" to "other")[p.sex], "MRN ${p.mrn}").joinToString(" · "))
                            p.address?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
                            Text("Patient/${p.fhirId}", color = Blue, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                                modifier = Modifier.clickable { source = ImportedRow("Patient", null, "Patient", p.fhirId, p.patientJson, emptyList()) })
                        }
                    }
                    val flags = p.flags
                    item {
                        Section("Flagged, not guessed (${flags.size})") {
                            Text("Blanks stay blank in the chart. Nothing below was filled in by the app.", style = MaterialTheme.typography.bodySmall, color = Muted)
                            flags.forEach { (text, row) ->
                                Row(Modifier.padding(top = 6.dp)) {
                                    Text("• $text", color = WarnAmber, modifier = Modifier.weight(1f))
                                    row?.let { SourceTag(it) { source = it } }
                                }
                            }
                            p.notes.forEach { Text("• $it", color = OkGreen, modifier = Modifier.padding(top = 6.dp)) }
                        }
                    }
                    item { RowsSection("Active problems (${p.diagnoses.size})", p.diagnoses.map { it.row }) { source = it } }
                    item { RowsSection("Active medications (${p.meds.size})", p.meds.map { it.row }) { source = it } }
                    item { RowsSection("Allergies (${p.allergies.size})", p.allergies.map { it.row }) { source = it } }
                    if (p.skipped.isNotEmpty()) item {
                        Section("Read but not imported (${p.skipped.size})") {
                            p.skipped.forEach { Text("• $it", color = Muted, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                    item {
                        Column {
                            val existing = ph.existingVisit
                            if (existing != null) {
                                Warn("This Epic patient was already imported.")
                                Button(onClick = { onOpenVisit(existing) }) { Text("Open their visit") }
                            } else {
                                Button(onClick = { doImport(p) }, modifier = Modifier.fillMaxWidth()) {
                                    Text("Import as new patient + start-of-care visit today")
                                }
                            }
                            TextButton(onClick = { phase = Phase.Search }) { Text("Back to search") }
                        }
                    }
                }
            }

            // How it worked: a button, so the long log doesn't push the Import button off the screen.
            if (epic.steps.isNotEmpty() || epic.calls.isNotEmpty()) {
                item(key = "log") {
                    OutlinedButton(onClick = { showLog = true }) {
                        Text("How this worked (${epic.steps.size} steps, ${epic.calls.size} FHIR calls)")
                    }
                }
            }
        }
    }

    if (showLog) {
        AlertDialog(
            onDismissRequest = { showLog = false },
            confirmButton = { TextButton(onClick = { showLog = false }) { Text("Close") } },
            title = { Text("How this worked") },
            text = {
                Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                    Text("The SMART on FHIR sign-in and every FHIR call, with this session's real values.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                    epic.steps.forEachIndexed { i, st ->
                        Text("${i + 1}. ${st.title}", fontWeight = FontWeight.SemiBold, color = if (st.ok) Navy else AlertRed, modifier = Modifier.padding(top = 8.dp))
                        Text(st.detail, style = MaterialTheme.typography.bodySmall)
                    }
                    if (epic.calls.isNotEmpty()) {
                        Text("FHIR calls (${epic.calls.size})", fontWeight = FontWeight.SemiBold, color = Navy, modifier = Modifier.padding(top = 12.dp))
                        epic.calls.takeLast(12).forEach { c ->
                            Text("GET ${c.path}  →  ${c.result}  (${c.ms} ms)", fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                                color = if (c.ok) Color(0xFF344054) else AlertRed, modifier = Modifier.padding(top = 3.dp))
                        }
                    }
                }
            },
        )
    }

    source?.let { r ->
        AlertDialog(
            onDismissRequest = { source = null },
            confirmButton = { TextButton(onClick = { source = null }) { Text("Close") } },
            title = { Text("${r.resourceType}/${r.resourceId}", fontSize = 14.sp, fontFamily = FontFamily.Monospace) },
            text = {
                Box(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                    Text(runCatching { JSONObject(r.json).toString(2) }.getOrDefault(r.json), fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                }
            },
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White), elevation = CardDefaults.cardElevation(1.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Navy, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 6.dp))
            content()
        }
    }
}

@Composable
private fun RowsSection(title: String, rows: List<ImportedRow>, onSource: (ImportedRow) -> Unit) {
    Section(title) {
        if (rows.isEmpty()) Text("None returned by Epic.", color = Muted)
        rows.forEach { r ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(r.label, fontWeight = FontWeight.Medium)
                    r.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                    r.gaps.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = WarnAmber) }
                }
                SourceTag(r) { onSource(r) }
            }
        }
    }
}

@Composable
private fun SourceTag(r: ImportedRow, onClick: () -> Unit) {
    val short = if (r.resourceId.length > 10) r.resourceId.take(8) + "…" else r.resourceId
    Text(
        "${r.resourceType}/$short",
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp,
        color = Blue,
        modifier = Modifier.padding(start = 8.dp).background(SourceBg, RoundedCornerShape(4.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun Chip(text: String, onClick: () -> Unit) {
    Text(
        text,
        color = Navy,
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.background(SourceBg, RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun Warn(text: String) {
    Text(text, color = WarnAmber, modifier = Modifier.padding(vertical = 6.dp).background(WarnAmberBg, RoundedCornerShape(6.dp)).padding(8.dp))
}

@Composable
private fun Mono(text: String) {
    Text(text, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Muted, modifier = Modifier.padding(top = 6.dp))
}
