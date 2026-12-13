package com.laurio.charting.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Turns the AI's chart JSON (shape in ai/Extraction.kt) into what the Chart tab shows.
 * Older drafts without the newer fields (vital_notes, abnormal, closure, said_as...) still display.
 */
object DraftChart {

    private val VITALS = listOf(
        "bp_sitting" to "BP sitting", "bp_standing" to "BP standing", "heart_rate" to "Heart rate",
        "resp_rate" to "Resp rate", "temp_f" to "Temp", "spo2" to "SpO₂", "oxygen" to "Oxygen",
        "weight_lb" to "Weight", "blood_glucose" to "Glucose", "pain_score" to "Pain",
        "pain_location" to "Pain location",
    )
    private val UNITS = mapOf(
        "bp_sitting" to "mmHg", "bp_standing" to "mmHg", "heart_rate" to "bpm", "resp_rate" to "/min",
        "temp_f" to "°F", "spo2" to "%", "weight_lb" to "lb", "blood_glucose" to "mg/dL", "pain_score" to "/10",
    )
    private val WOUND = listOf(
        "length_cm" to "Length cm", "width_cm" to "Width cm", "depth_cm" to "Depth cm",
        "closure" to "Closure", "wound_bed" to "Wound bed", "exudate" to "Drainage",
        "odor_infection" to "Odor / infection", "periwound" to "Periwound", "treatment" to "Treatment",
    )
    private val WOUND_SIZE = listOf("length_cm", "width_cm", "depth_cm")
    private const val NO_SOURCE = "Not found in the dictation"

    /** The last signed weight before this visit, for the change since last visit. */
    data class LastWeight(val lb: Double, val date: String)

    data class Parts(
        val vitals: List<ChartField>,
        val assessment: List<ChartField>,
        val wounds: List<WoundView>,
        val meds: List<MedView>,
        val teaching: List<ChartField>,
        val other: List<ChartField>,
        val corrections: List<String>,
        val recommendations: List<Recommendation>,
        val sources: Map<String, SourceInfo>,
        val saidName: String?,
        val saidDob: String?,
        val saidMember: String?,
        val missingCore: List<String>,
    )

    /**
     * [json] is null when nothing has been charted yet. [lastWeight] and [previousWound] come from signed visits.
     */
    fun parts(
        json: String?,
        lastWeight: LastWeight?,
        previousWound: String?,
        edits: Map<String, NurseEdit> = emptyMap(),
        reviews: Map<String, String> = emptyMap(),
    ): Parts {
        val c = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        val uncertain = c.optJSONArray("uncertain").strings().toSet()
        val abnormal = c.optJSONArray("abnormal").strings().map { it.lowercase(Locale.US) }.toSet()
        val vitalNotes = c.optJSONObject("vital_notes") ?: JSONObject()
        val woundJson = c.optJSONObject("wound") ?: JSONObject()

        val sources = HashMap<String, SourceInfo>()
        c.optJSONObject("sources")?.let { o ->
            o.keys().forEach { k ->
                o.str(k)?.let { said -> sources[k] = SourceInfo(said, null, "From this visit's dictation, not yet reviewed") }
            }
        }
        // Measurements said in one breath ("2.8 by 1.9 by 0.2") share one source.
        val sharedSize = WOUND_SIZE.firstNotNullOfOrNull { sources["wound.$it"] }
        if (sharedSize != null) {
            WOUND_SIZE.forEach { k ->
                if (woundJson.str(k) != null && !sources.containsKey("wound.$k")) sources["wound.$k"] = sharedSize
            }
        }

        fun group(name: String) = c.optJSONObject(name) ?: JSONObject()

        // The nurse's edits win over the AI. "Looks right" keeps the AI's value and clears its Check;
        // an edit replaces the value and shows what the AI had charted.
        fun withEdit(ai: ChartField, path: String, unit: String? = null, extraNote: String? = null): ChartField {
            val e = edits[path] ?: return ai
            if (e.confirmed) {
                return ai.copy(
                    uncertain = false,
                    edited = true,
                    note = listOfNotNull(extraNote, "Confirmed by nurse").joinToString(" · "),
                )
            }
            val shown = e.value?.let { if (unit != null && looksNumeric(it)) "$it $unit" else it }
            return ai.copy(
                value = shown,
                raw = e.value,
                abnormal = false,   // the AI's red flag was judged on its own value, not this one
                uncertain = false,
                edited = true,
                note = listOfNotNull(
                    extraNote,
                    "Edited by nurse" + (ai.value?.let { " (AI charted $it)" } ?: ""),
                ).joinToString(" · "),
            )
        }
        fun isAbnormal(path: String) = path.lowercase(Locale.US) in abnormal

        // A value with no matching words in the dictation is still shown, but marked Check with a note,
        // so the nurse sees it isn't backed by what she said.
        fun field(groupName: String, key: String, label: String, unit: String? = null, extraNote: String? = null): ChartField {
            val raw = group(groupName).str(key)
            val value = raw?.let { if (unit != null && looksNumeric(it)) "$it $unit" else it }
            val path = "$groupName.$key"
            val unsourced = value != null && !sources.containsKey(path)
            val notes = listOfNotNull(extraNote, if (unsourced) NO_SOURCE else null)
            val ai = ChartField(
                label = label,
                value = value,
                note = notes.joinToString(" · ").ifBlank { null },
                abnormal = value != null && isAbnormal(path),
                sourceKey = path,
                uncertain = value != null && (path in uncertain || unsourced),
                raw = raw,
            )
            return withEdit(ai, path, unit, extraNote)
        }

        val priorValues = c.optJSONObject("prior_values") ?: JSONObject()
        val vitals = VITALS.map { (k, l) ->
            var note = vitalNotes.str(k)
            if (k != "weight_lb") return@map field("vitals", k, l, UNITS[k], extraNote = note)

            // Weight: the change is calculated by the app from the last signed weight, not taken from the AI.
            // A nurse's edit to the weight is the weight the change is calculated from.
            val now = (edits["vitals.$k"]?.takeIf { !it.confirmed }?.value ?: group("vitals").str(k))?.toDoubleOrNull()
            val saidPrior = priorValues.str(k)?.toDoubleOrNull()
            var flagWeight = false
            var conflict = false
            if (lastWeight != null) {
                val lastText = "${Repository.num(lastWeight.lb)} lb on ${Repository.fmtDate(lastWeight.date)}"
                val change = now?.let { it - lastWeight.lb }
                flagWeight = change != null && change >= 2.0   // the 2 lb rule from the CHF teaching
                // The nurse said an earlier weight that doesn't match the record: one of them is wrong.
                conflict = saidPrior != null && Math.abs(saidPrior - lastWeight.lb) >= 0.5
                val conflictText = if (conflict) {
                    "You said the last weight was ${Repository.num(saidPrior!!)} lb, but the record shows $lastText. " +
                        "Check which is right."
                } else null
                // The conflict message already names the record, so the change line doesn't repeat it.
                val changeText = when {
                    change != null && conflict -> String.format(Locale.US, "%+.1f lb since last visit", change)
                    change != null -> String.format(Locale.US, "%+.1f lb since last visit (%s)", change, lastText)
                    conflict -> null
                    else -> "Last charted: $lastText"
                }
                note = listOfNotNull(conflictText, note, changeText).joinToString(" · ")
            } else if (saidPrior != null) {
                note = listOfNotNull(note, "Earlier weight as said: ${Repository.num(saidPrior)} lb (none on record)")
                    .joinToString(" · ")
            }
            val f = field("vitals", k, l, UNITS[k], extraNote = note)
            f.copy(
                // With a record to compare against, red comes only from the app's own calculation.
                abnormal = if (lastWeight != null) flagWeight && f.value != null else f.abnormal,
                uncertain = !f.edited && (f.uncertain || (conflict && f.value != null)),
            )
        }
        val assessment = Repository.BODY_SYSTEMS.map { (k, l) -> field("assessment", k, l) }

        val woundLocation = woundJson.str("location")
        // Pain is charted once, as a vital sign (as the database stores it). When it's at the wound,
        // the wound card repeats it so the nurse sees it there too.
        val painScore = vitals.first { it.label == "Pain" }
        val painLocation = group("vitals").str("pain_location")
        val painAtWound = painScore.value != null && painLocation != null && (
            Regex("wound|incision|ulcer|surgical site", RegexOption.IGNORE_CASE).containsMatchIn(painLocation) ||
                (woundLocation != null && sharesWord(painLocation, woundLocation))
            )
        val woundPain = if (painAtWound) {
            // The card title already says where; just the context and where it's charted.
            listOf(painScore.copy(note = listOfNotNull(painScore.note, "from Vitals").joinToString(" · ")))
        } else {
            emptyList()
        }
        val woundOwnFields = WOUND.map { (k, l) -> field("wound", k, l) }
        val wounds = if (woundLocation != null || woundOwnFields.any { it.value != null }) {
            listOf(WoundView("Wound" + (woundLocation?.let { ": $it" } ?: ""), woundOwnFields + woundPain, previousWound))
        } else {
            emptyList()
        }

        val meds = c.optJSONArray("medications").objects().map { m ->
            val name = m.str("name") ?: "Unnamed medication"
            val lower = name.lowercase(Locale.US)
            val key = sources.keys.firstOrNull { it.equals("medications.$name", ignoreCase = true) }
                ?: sources.keys.firstOrNull {
                    it.startsWith("medications.", ignoreCase = true) &&
                        lower.startsWith(it.substringAfter('.').lowercase(Locale.US))
                }
            MedView(
                name = name,
                sig = m.str("dose") ?: "",
                status = m.str("status"),
                note = m.str("note"),
                sourceKey = key,
                saidAs = m.str("said_as")?.takeUnless { isJustPartOf(it, name) },
                abnormal = isAbnormal("medications.$name"),
                uncertain = uncertain.any { it.equals("medications.$name", ignoreCase = true) } &&
                    edits["medications.$name"]?.confirmed != true,
            )
        }

        val teaching = listOf(
            field("teaching", "taught_to", "Taught to"),
            field("teaching", "topics", "Topics"),
            field("teaching", "teach_back", "Teach-back"),
        )
        val other = listOfNotNull(
            withEdit(ChartField("Homebound", c.str("homebound"), sourceKey = "homebound", raw = c.str("homebound")), "homebound")
                .takeIf { it.value != null },
            withEdit(ChartField("Home safety", c.str("home_safety"), sourceKey = "home_safety", raw = c.str("home_safety")), "home_safety")
                .takeIf { it.value != null },
        )

        val corrections = c.optJSONArray("corrections").objects().map { x ->
            val field = x.str("field")
            fun shown(v: String?) = when {
                v == null -> "?"
                v.matches(Regex("""\d{4}-\d{2}-\d{2}""")) -> Repository.fmtDate(v)   // 1948-03-04 -> 03/04/1948
                else -> v
            }
            "${pretty(field)}: ${shown(x.str("from"))} → ${shown(x.str("to"))}"
        }
        val recs = c.optJSONArray("recommendations").objects().mapNotNull { r ->
            val item = r.str("item") ?: return@mapNotNull null
            // A misheard-word note from charting, plus the focused review's note if it found a problem.
            val listed = uncertain.any { it.equals("recommendations.$item", ignoreCase = true) }
            val question = listOfNotNull(r.str("question"), reviews[item.lowercase(Locale.US)])
                .joinToString(" ").ifBlank { null }
                ?: if (listed) "A word may have been misheard. Check what was said on the Dictate tab." else null
            Recommendation(
                item, r.str("details"), r.str("rationale"), r.optJSONArray("missing").strings(),
                uncertain = (question != null || listed) &&
                    edits["recommendations.$item"]?.confirmed != true,
                question = question,
                type = r.str("type"),
                form = r.optJSONObject("form")?.toString(),
            )
        }

        // Sign checklist: a value only counts when the dictation backs it (no copied vitals, no guesses).
        fun recorded(f: ChartField): Boolean =
            f.value != null && (f.edited || (f.sourceKey != null && sources.containsKey(f.sourceKey)))
        fun vital(label: String) = vitals.first { it.label == label }
        fun system(label: String) = assessment.first { it.label == label }
        val missing = buildList {
            if (!recorded(vital("BP sitting")) && !recorded(vital("BP standing"))) add("Blood pressure")
            if (!recorded(vital("Heart rate"))) add("Heart rate")
            if (!recorded(vital("Weight"))) add("Weight")
            if (!recorded(vital("Pain"))) add("Pain score")
            if (!recorded(system("Cardiovascular"))) add("Cardiovascular assessment")
            if (!recorded(system("Respiratory"))) add("Respiratory assessment")
            if (meds.isEmpty()) add("Medication review")
        }

        val identity = group("identity")
        return Parts(
            vitals, assessment, wounds, meds, teaching, other, corrections, recs, sources,
            identity.str("name"), identity.str("dob"), identity.str("member_id"), missing,
        )
    }

    /** "vitals.bp_sitting" -> "BP sitting" where known, else a readable version of the path. */
    fun pretty(path: String?): String {
        if (path == null) return "Value"
        val key = path.substringAfter('.')
        when (key) {
            "dob" -> return "Birth date"
            "member_id" -> return "Member number"
            "name" -> if (path.startsWith("identity")) return "Name"
        }
        VITALS.firstOrNull { it.first == key }?.let { return it.second }
        Repository.BODY_SYSTEMS.firstOrNull { it.first == key }?.let { return it.second }
        WOUND.firstOrNull { it.first == key }?.let { return "Wound " + it.second.lowercase(Locale.US) }
        return key.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    private fun looksNumeric(s: String) = s.matches(Regex("""-?\d+(\.\d+)?(/\d+)?"""))

    /**
     * True when the spoken name adds nothing: every word of it (ignoring "the") is a whole word of the chart name.
     * "Metoprolol" in "Metoprolol succinate" and "the potassium" in "Potassium chloride ER" are hidden;
     * "Lasix" and "the oxy" (not a whole word of "Oxycodone") are kept.
     */
    private fun isJustPartOf(said: String, name: String): Boolean {
        fun words(s: String) = s.lowercase(Locale.US).split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() && it != "the" }
        val saidWords = words(said)
        val nameWords = words(name).toSet()
        return saidWords.isNotEmpty() && saidWords.all { it in nameWords }
    }

    /** True if two phrases share a meaningful word, e.g. "right calf" and "R posterior calf". */
    internal fun sharesWord(a: String, b: String): Boolean {
        val skip = setOf("right", "left", "the", "and", "of", "at", "on", "r", "l")
        fun words(s: String) = s.lowercase(Locale.US).split(Regex("[^a-z]+")).filter { it.length > 2 && it !in skip }.toSet()
        return words(a).intersect(words(b)).isNotEmpty()
    }
}

// ---------- org.json helpers: JSON null and blank count as missing ----------

internal fun JSONObject.str(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val v = opt(key) ?: return null
    if (v is JSONObject || v is JSONArray) return null
    val s = v.toString().trim()
    return s.ifBlank { null }
}

internal fun JSONArray?.strings(): List<String> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { i -> if (isNull(i)) null else opt(i)?.toString()?.trim()?.ifBlank { null } }
}

internal fun JSONArray?.objects(): List<JSONObject> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { i -> optJSONObject(i) }
}
