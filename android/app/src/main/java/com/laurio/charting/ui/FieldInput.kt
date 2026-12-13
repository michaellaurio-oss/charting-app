package com.laurio.charting.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/**
 * How each chart value is typed on the Chart tab: numbers get the number pad and a believable range (to catch
 * typos like 986 for 98.6, not to judge what's normal: a real SpO2 of 89 saves fine), blood pressure gets two
 * boxes, everything else is free text.
 */
internal object FieldInput {
    enum class Kind { TEXT, NUMBER, BP }

    data class Spec(
        val kind: Kind,
        val min: Double = 0.0,
        val max: Double = 0.0,
        val decimals: Boolean = false,
        val hint: String = "",
    )

    fun spec(key: String): Spec = when (key) {
        "vitals.heart_rate" -> Spec(Kind.NUMBER, 20.0, 250.0, false, "Heart rate is usually 20–250 bpm.")
        "vitals.resp_rate" -> Spec(Kind.NUMBER, 4.0, 60.0, false, "Resp rate is usually 4–60 a minute.")
        "vitals.temp_f" -> Spec(Kind.NUMBER, 90.0, 110.0, true, "Temp is usually 90–110 °F.")
        "vitals.spo2" -> Spec(Kind.NUMBER, 50.0, 100.0, false, "SpO₂ is 50–100%.")
        "vitals.weight_lb" -> Spec(Kind.NUMBER, 50.0, 700.0, true, "Weight is usually 50–700 lb.")
        "vitals.blood_glucose" -> Spec(Kind.NUMBER, 20.0, 800.0, false, "Glucose is usually 20–800 mg/dL.")
        "vitals.pain_score" -> Spec(Kind.NUMBER, 0.0, 10.0, false, "Pain is 0–10.")
        "wound.length_cm", "wound.width_cm", "wound.depth_cm" ->
            Spec(Kind.NUMBER, 0.0, 50.0, true, "Wound size is usually 0–50 cm.")
        "vitals.bp_sitting", "vitals.bp_standing" -> Spec(Kind.BP)
        else -> Spec(Kind.TEXT)
    }

    /** Why the value can't be saved, or null if it can. Blank is allowed: it clears the value. */
    fun problem(key: String, value: String): String? {
        val t = value.trim()
        if (t.isEmpty()) return null
        val s = spec(key)
        return when (s.kind) {
            Kind.TEXT -> null
            Kind.NUMBER -> {
                val n = t.toDoubleOrNull() ?: return "Numbers only."
                when {
                    !s.decimals && t.contains('.') -> "Whole numbers only."
                    n < s.min || n > s.max -> s.hint
                    else -> null
                }
            }
            Kind.BP -> {
                val parts = t.split('/')
                val sys = parts.getOrNull(0)?.trim()?.toIntOrNull()
                val dia = parts.getOrNull(1)?.trim()?.toIntOrNull()
                when {
                    sys == null || dia == null -> "Enter both numbers."
                    sys !in 50..260 -> "The top number is usually 50–260."
                    dia !in 20..160 -> "The bottom number is usually 20–160."
                    sys <= dia -> "The top number should be higher than the bottom."
                    else -> null
                }
            }
        }
    }
}

/** The edit box for one chart value, shaped by [FieldInput.spec]. [value] is "124/74" for blood pressure. */
@Composable
internal fun ValueEditor(key: String, value: String, onChange: (String) -> Unit) {
    val spec = FieldInput.spec(key)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (spec.kind) {
            FieldInput.Kind.TEXT -> OutlinedTextField(
                value = value,
                onValueChange = onChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Value") },
                minLines = 1,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            FieldInput.Kind.NUMBER -> OutlinedTextField(
                value = value,
                // Keep only digits (and one decimal point where decimals make sense), so units can't sneak in.
                onValueChange = { s ->
                    var seenDot = false
                    onChange(
                        s.filter { ch ->
                            ch.isDigit() || (spec.decimals && ch == '.' && !seenDot).also { if (ch == '.') seenDot = true }
                        },
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Value") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (spec.decimals) KeyboardType.Decimal else KeyboardType.Number,
                ),
            )
            FieldInput.Kind.BP -> {
                val sys = value.substringBefore('/', value).trim()
                val dia = if (value.contains('/')) value.substringAfter('/').trim() else ""
                fun digits(s: String) = s.filter { it.isDigit() }.take(3)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = sys,
                        onValueChange = { onChange(digits(it) + "/" + dia) },
                        modifier = Modifier.weight(1f),
                        label = { Text("Top") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Text("/", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(
                        value = dia,
                        onValueChange = { onChange(sys + "/" + digits(it)) },
                        modifier = Modifier.weight(1f),
                        label = { Text("Bottom") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
            }
        }
        val problem = FieldInput.problem(key, if (spec.kind == FieldInput.Kind.BP && value == "/") "" else value)
        problem?.let { Text(it, color = AlertRed, style = MaterialTheme.typography.bodySmall) }
    }
}
