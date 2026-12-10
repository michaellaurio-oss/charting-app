package com.laurio.charting.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Turns the AI's chart JSON (version 1's shape) into what the Chart tab shows.
 * Field order and labels follow version 1 (VITALS, ASSESS, WOUND in visit-app.html).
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
        "wound_bed" to "Wound bed", "exudate" to "Drainage", "periwound" to "Periwound", "treatment" to "Treatment",
    )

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

    /** [json] is null when nothing has been charted yet. [lastWeight] is the last signed weight, for context. */
    fun parts(json: String?, lastWeight: String?): Parts {
        val c = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        val uncertain = c.optJSONArray("uncertain").strings().toSet()
        val sources = buildMap<String, SourceInfo> {
            c.optJSONObject("sources")?.let { o ->
                o.keys().forEach { k ->
                    o.str(k)?.let { said -> put(k, SourceInfo(said, null, "From this visit's dictation, not yet reviewed")) }
                }
            }
        }

        fun group(name: String) = c.optJSONObject(name) ?: JSONObject()
        fun field(groupName: String, key: String, label: String, unit: String? = null, note: String? = null): ChartField {
            val raw = group(groupName).str(key)
            val value = raw?.let { if (unit != null && looksNumeric(it)) "$it $unit" else it }
            val path = "$groupName.$key"
            return ChartField(label, value, note = note, sourceKey = path, uncertain = path in uncertain)
        }

        val vitals = VITALS.map { (k, l) ->
            field("vitals", k, l, UNITS[k], note = if (k == "weight_lb" && lastWeight != null) "Last charted: $lastWeight" else null)
        }
        val assessment = Repository.BODY_SYSTEMS.map { (k, l) -> field("assessment", k, l) }

        val woundFields = WOUND.map { (k, l) -> field("wound", k, l) }
        val woundLocation = group("wound").str("location")
        val wounds = if (woundLocation != null || woundFields.any { it.value != null }) {
            listOf(WoundView("Wound" + (woundLocation?.let { ": $it" } ?: ""), woundFields, previous = null))
        } else emptyList()

        val meds = c.optJSONArray("medications").objects().map { m ->
            MedView(
                name = m.str("name") ?: "Unnamed medication",
                sig = m.str("dose") ?: "",
                status = m.str("status"),
                note = m.str("note"),
                sourceKey = null,
            )
        }

        val teaching = listOf(
            field("teaching", "taught_to", "Taught to"),
            field("teaching", "topics", "Topics"),
            field("teaching", "teach_back", "Teach-back"),
        )
        val other = listOfNotNull(
            c.str("homebound")?.let { ChartField("Homebound", it, sourceKey = "homebound") },
            c.str("home_safety")?.let { ChartField("Home safety", it, sourceKey = "home_safety") },
        )

        val corrections = c.optJSONArray("corrections").objects().map { x ->
            "${pretty(x.str("field"))}: ${x.str("from") ?: "?"} → ${x.str("to") ?: "?"}"
        }
        val recs = c.optJSONArray("recommendations").objects().mapNotNull { r ->
            val item = r.str("item") ?: return@mapNotNull null
            Recommendation(item, r.str("details"), r.str("rationale"), r.optJSONArray("missing").strings())
        }

        val identity = group("identity")
        val v = group("vitals"); val a = group("assessment")
        val missing = buildList {
            if (v.str("bp_sitting") == null && v.str("bp_standing") == null) add("Blood pressure")
            if (v.str("heart_rate") == null) add("Heart rate")
            if (v.str("weight_lb") == null) add("Weight")
            if (v.str("pain_score") == null) add("Pain score")
            if (a.str("cardiovascular") == null) add("Cardiovascular assessment")
            if (a.str("respiratory") == null) add("Respiratory assessment")
            if (meds.isEmpty()) add("Medication review")
        }

        return Parts(
            vitals, assessment, wounds, meds, teaching, other, corrections, recs, sources,
            identity.str("name"), identity.str("dob"), identity.str("member_id"), missing,
        )
    }

    /** "vitals.bp_sitting" -> "BP sitting" where known, else a readable version of the path. */
    fun pretty(path: String?): String {
        if (path == null) return "Value"
        val key = path.substringAfter('.')
        VITALS.firstOrNull { it.first == key }?.let { return it.second }
        Repository.BODY_SYSTEMS.firstOrNull { it.first == key }?.let { return it.second }
        WOUND.firstOrNull { it.first == key }?.let { return "Wound " + it.second.lowercase() }
        return key.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    private fun looksNumeric(s: String) = s.matches(Regex("""-?\d+(\.\d+)?(/\d+)?"""))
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
