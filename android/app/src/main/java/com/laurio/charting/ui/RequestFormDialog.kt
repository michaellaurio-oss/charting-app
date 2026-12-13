package com.laurio.charting.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.laurio.charting.data.RequestForm
import org.json.JSONObject

/**
 * Add or edit a request with a form for its type (Phase 5.7). [initial] null means a new request: pick the type first.
 * [onSave] gets the form as JSON; the drug name is checked when it's saved.
 */
@Composable
internal fun RequestFormDialog(
    title: String,
    initial: JSONObject?,
    patientMeds: List<String>,
    onDismiss: () -> Unit,
    onSave: (JSONObject) -> Unit,
) {
    val start = initial ?: JSONObject()
    fun get(k: String) = RequestForm.s(start, k) ?: ""
    var type by remember { mutableStateOf(RequestForm.s(start, "type")) }
    val f = remember {
        androidx.compose.runtime.mutableStateMapOf<String, String>().apply {
            listOf("drug", "dose", "unit", "route", "freq", "dur", "dur_unit", "item", "details", "per_week", "weeks", "help_with", "why")
                .forEach { put(it, get(it)) }
            if (this["unit"].isNullOrBlank()) put("unit", "mg")
            if (this["dur_unit"].isNullOrBlank()) put("dur_unit", "days")
        }
    }
    // Equipment or a service typed by hand (not on its list) opens with the "Other (type it)" choice.
    var typedItem by remember {
        mutableStateOf(
            when (RequestForm.s(start, "type")) {
                RequestForm.EQUIP -> get("item").isNotBlank() && RequestForm.EQUIPMENT.none { it.equals(get("item"), true) }
                RequestForm.SERVICE -> get("item").isNotBlank() && RequestForm.SERVICES.none { it.equals(get("item"), true) }
                else -> false
            },
        )
    }
    // The routes this drug comes in, looked up from RxNorm a moment after the name stops changing.
    var validRoutes by remember { mutableStateOf<List<String>?>(null) }
    var routesLookedUp by remember { mutableStateOf(false) }
    var routeNote by remember { mutableStateOf<String?>(null) }
    val drugNow = f["drug"] ?: ""
    androidx.compose.runtime.LaunchedEffect(drugNow, type) {
        validRoutes = null
        routesLookedUp = false
        if (type != RequestForm.MED || drugNow.trim().length < 3) return@LaunchedEffect
        kotlinx.coroutines.delay(600)
        val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.laurio.charting.data.RxNorm.routes(drugNow) }
        validRoutes = found
        routesLookedUp = true
        val picked = f["route"] ?: ""
        if (found != null && picked.isNotBlank() && picked !in found) {
            f["route"] = ""
            routeNote = "\"$picked\" isn't a route $drugNow comes in. Pick one of these."
        } else if (found != null) {
            routeNote = null
        }
    }
    val caps = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
    val digits = KeyboardOptions(keyboardType = KeyboardType.Decimal)

    fun form(): JSONObject {
        val o = JSONObject().put("type", type)
        val keys = when (type) {
            RequestForm.MED -> listOf("drug", "dose", "unit", "route", "freq", "dur", "dur_unit")
            RequestForm.SERVICE -> listOf("item", "per_week", "weeks", "help_with")
            else -> listOf("item", "details")
        }
        (keys + "why").forEach { k -> f[k]?.trim()?.takeIf { it.isNotBlank() }?.let { o.put(k, it) } }
        if (type == RequestForm.MED && o.optString("dose").isBlank()) o.remove("unit")
        if (type == RequestForm.MED && o.optString("dur").isBlank() && o.optString("dur_unit") != "ongoing") o.remove("dur_unit")
        return o
    }
    val main = if (type == RequestForm.MED) f["drug"] else f["item"]
    val canSave = type != null && !main.isNullOrBlank() && main != RequestForm.OTHER_CHOICE

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (type == null) {
                    Text("What kind of request?", color = Muted)
                    RequestForm.TYPES.forEach { (k, label) ->
                        OutlinedButton(onClick = { type = k }, modifier = Modifier.fillMaxWidth()) { Text(label) }
                    }
                    return@Column
                }
                Row {
                    Text(RequestForm.TYPES.first { it.first == type }.second, style = MaterialTheme.typography.titleSmall, color = Navy)
                    androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                    Text(
                        "Change type",
                        color = Blue,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.clickable { type = null },
                    )
                }
                when (type) {
                    RequestForm.MED -> {
                        OutlinedTextField(
                            f["drug"] ?: "", { f["drug"] = it }, label = { Text("Drug") },
                            singleLine = true, keyboardOptions = caps, modifier = Modifier.fillMaxWidth(),
                        )
                        val matches = RequestForm.drugMatches(f["drug"] ?: "", patientMeds)
                        matches.forEach { m ->
                            Text(
                                m, color = Blue, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.fillMaxWidth().clickable { f["drug"] = m },
                            )
                        }
                        val drug = f["drug"] ?: ""
                        if (drug.length >= 3 && matches.isEmpty() && !RequestForm.drugKnown(drug, patientMeds)) {
                            Text(
                                "Not on the app's list. It's checked against the national drug list (RxNorm) when you save.",
                                style = MaterialTheme.typography.bodySmall, color = Muted,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                f["dose"] ?: "", { v -> f["dose"] = v.filter { it.isDigit() || it == '.' } },
                                label = { Text("Dose") }, singleLine = true, keyboardOptions = digits, modifier = Modifier.weight(1f),
                            )
                            Pick("Unit", f["unit"] ?: "", RequestForm.UNITS, Modifier.weight(1f)) { f["unit"] = it }
                        }
                        val (top, rest) = RequestForm.routeOrder(validRoutes ?: RequestForm.ROUTES)
                        Pick("Route", f["route"] ?: "", top + rest, divideAfter = top.size) {
                            f["route"] = it
                            routeNote = null
                        }
                        routeNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = WarnAmber) }
                        if (routesLookedUp && validRoutes == null) {
                            Text(
                                "Showing all routes: this drug's forms couldn't be looked up. Pick carefully.",
                                style = MaterialTheme.typography.bodySmall, color = Muted,
                            )
                        }
                        Pick("How often", f["freq"] ?: "", RequestForm.FREQS) { f["freq"] = it }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (f["dur_unit"] != "ongoing") {
                                OutlinedTextField(
                                    f["dur"] ?: "", { v -> f["dur"] = v.filter { it.isDigit() } },
                                    label = { Text("How long") }, singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
                                )
                            }
                            Pick("", f["dur_unit"] ?: "", RequestForm.DURATION_UNITS, Modifier.weight(1f)) { f["dur_unit"] = it }
                        }
                    }
                    RequestForm.EQUIP, RequestForm.SERVICE -> {
                        val options = if (type == RequestForm.EQUIP) RequestForm.EQUIPMENT else RequestForm.SERVICES
                        val label = if (type == RequestForm.EQUIP) "Equipment" else "Service"
                        Pick(label, if (typedItem) RequestForm.OTHER_CHOICE else f["item"] ?: "", options) { v ->
                            typedItem = v == RequestForm.OTHER_CHOICE
                            f["item"] = if (typedItem) "" else v
                        }
                        if (typedItem) {
                            OutlinedTextField(
                                f["item"] ?: "", { f["item"] = it }, label = { Text(label) },
                                singleLine = true, keyboardOptions = caps, modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (type == RequestForm.EQUIP) {
                            OutlinedTextField(
                                f["details"] ?: "", { f["details"] = it }, label = { Text("Details (optional)") },
                                keyboardOptions = caps, modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val n = KeyboardOptions(keyboardType = KeyboardType.Number)
                                OutlinedTextField(
                                    f["per_week"] ?: "", { v -> f["per_week"] = v.filter { it.isDigit() } },
                                    label = { Text("Visits a week") }, singleLine = true, keyboardOptions = n, modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    f["weeks"] ?: "", { v -> f["weeks"] = v.filter { it.isDigit() } },
                                    label = { Text("For weeks") }, singleLine = true, keyboardOptions = n, modifier = Modifier.weight(1f),
                                )
                            }
                            OutlinedTextField(
                                f["help_with"] ?: "", { f["help_with"] = it }, label = { Text("To help with") },
                                keyboardOptions = caps, modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    else -> {
                        OutlinedTextField(
                            f["item"] ?: "", { f["item"] = it }, label = { Text("Item (what you're requesting)") },
                            singleLine = true, keyboardOptions = caps, modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            f["details"] ?: "", { f["details"] = it }, label = { Text("Details") },
                            keyboardOptions = caps, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                OutlinedTextField(
                    f["why"] ?: "", { f["why"] = it }, label = { Text("Why") },
                    keyboardOptions = caps, modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Blank boxes show as ___ in the message for the physician to decide.",
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                )
            }
        },
        confirmButton = { TextButton(enabled = canSave, onClick = { onSave(form()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A dropdown: a button showing the choice, a menu of the options. */
@Composable
private fun Pick(
    label: String,
    value: String,
    options: List<String>,
    modifier: Modifier = Modifier.fillMaxWidth(),
    divideAfter: Int = 0,
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            val shown = if (value.isBlank()) "choose" else value
            Text(if (label.isBlank()) shown else "$label: $shown", color = if (value.isBlank()) Muted else Navy)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEachIndexed { i, o ->
                if (i == divideAfter && i > 0) androidx.compose.material3.HorizontalDivider()
                DropdownMenuItem(text = { Text(o) }, onClick = { onPick(o); open = false })
            }
        }
    }
}
