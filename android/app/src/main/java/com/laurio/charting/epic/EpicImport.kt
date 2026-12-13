package com.laurio.charting.epic

import org.json.JSONArray
import org.json.JSONObject

/**
 * What one Epic patient looks like after mapping to this app's tables, before anything is saved.
 * Every row keeps the FHIR resource it came from (tap-to-source on the review screen, and the
 * fhir_source table after import). Missing values stay blank and are flagged; nothing is guessed.
 */
data class ImportedRow(
    val label: String,          // what the review screen shows
    val detail: String?,
    val resourceType: String,
    val resourceId: String,
    val json: String,
    val gaps: List<String>,
)

data class PatientImport(
    val fhirId: String,
    val firstName: String,
    val lastName: String,
    val dob: String?,
    val sex: String,            // F, M, X, U (schema values)
    val mrn: String,            // EPIC-<MRN or FHIR id>
    val address: String?,
    val phone: String?,
    val patientJson: String,
    val diagnoses: List<Dx>,
    val meds: List<Med>,
    val allergies: List<Allergy>,
    val skipped: List<String>,  // resources read but not imported, and why (resolved, stopped, entered in error)
    val notes: List<String>,    // facts worth showing that are not gaps (e.g. "No known allergies" documented)
) {
    data class Dx(val icd10: String, val description: String, val onset: String?, val row: ImportedRow)
    data class Med(val name: String, val dose: String, val route: String, val frequency: String, val prn: Boolean,
                   val start: String?, val row: ImportedRow)
    data class Allergy(val substance: String, val reaction: String?, val row: ImportedRow)

    val flags: List<Pair<String, ImportedRow?>>
        get() = buildList {
            if (dob == null) add("Date of birth missing in Epic" to null)
            (diagnoses.map { it.row } + meds.map { it.row } + allergies.map { it.row }).forEach { r ->
                r.gaps.forEach { add("${r.label}: $it" to r) }
            }
            if (allergies.isEmpty() && notes.none { it.startsWith("No known allergies") }) {
                add("No allergy records returned. That is not the same as \"no known allergies\": confirm with the patient." to null)
            }
            if (diagnoses.isNotEmpty()) add("Epic's problem list does not mark a home health primary diagnosis: none set." to null)
            add("No primary physician linked in this app: Epic's care team is not imported." to null)
        }
}

object EpicImport {

    fun build(patient: JSONObject, conditions: List<JSONObject>, meds: List<JSONObject>, allergies: List<JSONObject>): PatientImport {
        val skipped = ArrayList<String>()
        val notes = ArrayList<String>()

        // ---- Patient ----
        val name = patient.optJSONArray("name")?.objects()
            ?.let { list -> list.firstOrNull { it.optString("use") == "official" } ?: list.firstOrNull() }
        val given = name?.optJSONArray("given")?.strings()?.firstOrNull()
            ?: name?.optString("text")?.substringBefore(' ')?.ifBlank { null } ?: "(no first name)"
        val family = name?.optString("family")?.ifBlank { null }
            ?: name?.optString("text")?.substringAfterLast(' ')?.ifBlank { null } ?: "(no last name)"
        val mrnValue = patient.optJSONArray("identifier")?.objects()?.firstOrNull { id ->
            val t = id.optJSONObject("type")?.optString("text").orEmpty()
            t.equals("MRN", true) || t.equals("EPI", true) || t.contains("Medical Record", true)
        }?.optString("value")?.ifBlank { null }
        val sex = when (patient.optString("gender")) {
            "female" -> "F"; "male" -> "M"; "other" -> "X"; else -> "U"
        }
        val addr = patient.optJSONArray("address")?.objects()?.firstOrNull()?.let { a ->
            listOfNotNull(
                a.optJSONArray("line")?.strings()?.joinToString(" ")?.ifBlank { null },
                a.optString("city").ifBlank { null },
                listOfNotNull(a.optString("state").ifBlank { null }, a.optString("postalCode").ifBlank { null }).joinToString(" ").ifBlank { null },
            ).joinToString(", ").ifBlank { null }
        }
        val phone = patient.optJSONArray("telecom")?.objects()?.firstOrNull { it.optString("system") == "phone" }?.optString("value")?.ifBlank { null }

        // ---- Problems (Condition) ----
        val dx = conditions.mapNotNull { c ->
            val status = code(c.optJSONObject("clinicalStatus"))
            val verification = code(c.optJSONObject("verificationStatus"))
            val desc = text(c.optJSONObject("code")) ?: "(unnamed problem)"
            when {
                verification == "entered-in-error" -> { skipped += "$desc: entered in error"; return@mapNotNull null }
                status != null && status !in setOf("active", "recurrence", "relapse") -> { skipped += "$desc: $status"; return@mapNotNull null }
            }
            val icd = c.optJSONObject("code")?.optJSONArray("coding")?.objects()?.firstOrNull {
                val sys = it.optString("system")
                sys == "http://hl7.org/fhir/sid/icd-10-cm" || sys == "urn:oid:2.16.840.1.113883.6.90"
            }?.optString("code")?.ifBlank { null }
            val onset = c.optString("onsetDateTime").ifBlank { null }?.take(10)
            val gaps = buildList {
                if (status == null) add("clinical status not recorded (imported, check it is current)")
                if (icd == null) add("no ICD-10-CM code in Epic's record")
            }
            PatientImport.Dx(icd ?: "", desc, onset, row(c, desc, listOfNotNull(icd, onset?.let { "onset $it" }).joinToString(" · ").ifBlank { null }, gaps))
        }

        // ---- Medications (MedicationRequest) ----
        val medList = meds.mapNotNull { m ->
            val medName = text(m.optJSONObject("medicationCodeableConcept"))
                ?: m.optJSONObject("medicationReference")?.optString("display")?.ifBlank { null }
            val status = m.optString("status")
            if (status.isNotBlank() && status != "active") { skipped += "${medName ?: "medication"}: $status"; return@mapNotNull null }
            val d = m.optJSONArray("dosageInstruction")?.objects()?.firstOrNull()
            val sig = d?.optString("text")?.ifBlank { null }
            val q = d?.optJSONArray("doseAndRate")?.objects()?.firstOrNull()?.optJSONObject("doseQuantity")
            val dose = q?.let { "${num(it.optDouble("value"))} ${it.optString("unit")}".trim() }?.takeIf { it.isNotBlank() && !it.startsWith("NaN") }
            val route = d?.optJSONObject("route")?.let { text(it) }?.let(::route)
            val freq = d?.optJSONObject("timing")?.let { t -> text(t.optJSONObject("code")) ?: repeat(t.optJSONObject("repeat")) }
            val prn = d?.optBoolean("asNeededBoolean", false) == true || d?.has("asNeededCodeableConcept") == true
            val gaps = buildList {
                if (medName == null) add("medication name not in the order")
                if (dose == null) add("dose not structured in Epic" + if (sig != null) " (instructions text kept)" else "")
                if (route == null) add("route not recorded")
                if (freq == null) add("frequency not recorded")
            }
            val label = medName ?: "(unnamed medication)"
            PatientImport.Med(
                name = label,
                // Schema needs text here: blanks stay blank; when Epic only has the instructions text, keep it whole.
                dose = dose ?: if (route == null && freq == null && sig != null) sig else "",
                route = route ?: "",
                frequency = freq ?: "",
                prn = prn,
                start = m.optString("authoredOn").ifBlank { null }?.take(10),
                row = row(m, label, sig ?: listOfNotNull(dose, route, freq).joinToString(" ").ifBlank { null }, gaps),
            )
        }

        // ---- Allergies (AllergyIntolerance) ----
        val allergyList = allergies.mapNotNull { a ->
            val substance = text(a.optJSONObject("code")) ?: "(unnamed substance)"
            val verification = code(a.optJSONObject("verificationStatus"))
            val status = code(a.optJSONObject("clinicalStatus"))
            if (verification == "entered-in-error" || verification == "refuted") { skipped += "$substance: $verification"; return@mapNotNull null }
            if (status == "inactive" || status == "resolved") { skipped += "$substance: $status"; return@mapNotNull null }
            val nka = substance.contains("no known", true) ||
                a.optJSONObject("code")?.optJSONArray("coding")?.objects()?.any { it.optString("code") in NKA_CODES } == true
            if (nka) { notes += "No known allergies documented in Epic ($substance)"; return@mapNotNull null }
            val reaction = a.optJSONArray("reaction")?.objects()?.firstOrNull()?.optJSONArray("manifestation")?.objects()
                ?.mapNotNull { text(it) }?.joinToString(", ")?.ifBlank { null }
            val gaps = if (reaction == null) listOf("reaction not recorded") else emptyList()
            PatientImport.Allergy(substance, reaction, row(a, substance, reaction, gaps))
        }

        return PatientImport(
            fhirId = patient.optString("id"),
            firstName = given,
            lastName = family,
            dob = patient.optString("birthDate").ifBlank { null },
            sex = sex,
            mrn = "EPIC-" + (mrnValue ?: patient.optString("id").take(12)),
            address = addr,
            phone = phone,
            patientJson = patient.toString(),
            diagnoses = dx,
            meds = medList,
            allergies = allergyList,
            skipped = skipped,
            notes = notes,
        )
    }

    /** Display name and birth date for a Patient search result. */
    fun summary(p: JSONObject): String {
        val n = p.optJSONArray("name")?.objects()?.firstOrNull()
        val name = n?.optString("text")?.ifBlank { null }
            ?: listOfNotNull(n?.optJSONArray("given")?.strings()?.joinToString(" "), n?.optString("family")).joinToString(" ")
        return name + (p.optString("birthDate").ifBlank { null }?.let { " · born $it" } ?: "") +
            (p.optString("gender").ifBlank { null }?.let { " · $it" } ?: "")
    }

    // ---- helpers ----

    private val NKA_CODES = setOf("716186003", "409137002", "428607008") // SNOMED: no known allergy / drug / environmental

    private fun row(r: JSONObject, label: String, detail: String?, gaps: List<String>) =
        ImportedRow(label, detail, r.optString("resourceType"), r.optString("id"), r.toString(), gaps)

    private fun text(cc: JSONObject?): String? = cc?.let { c ->
        c.optString("text").ifBlank { null }
            ?: c.optJSONArray("coding")?.objects()?.firstNotNullOfOrNull { it.optString("display").ifBlank { null } }
    }

    private fun code(cc: JSONObject?): String? =
        cc?.optJSONArray("coding")?.objects()?.firstNotNullOfOrNull { it.optString("code").ifBlank { null } }

    /** Epic's route words to the ones this app's request forms use. */
    private fun route(t: String): String = when (t.lowercase().trim()) {
        "oral", "by mouth", "po" -> "PO"
        "subcutaneous", "subcut", "sc", "sq" -> "subcut"
        "inhalation", "inhaled", "oral inhalation" -> "inhaled"
        "intravenous", "iv" -> "IV"
        "intramuscular", "im" -> "IM"
        "topical" -> "topical"
        "transdermal" -> "transdermal"
        else -> t
    }

    private fun repeat(r: JSONObject?): String? {
        if (r == null) return null
        val f = r.optInt("frequency", 0)
        val p = r.optDouble("period", Double.NaN)
        val u = r.optString("periodUnit")
        if (f <= 0 || p.isNaN() || u.isBlank()) return null
        val unit = mapOf("h" to "hour", "d" to "day", "wk" to "week", "mo" to "month")[u] ?: u
        return if (p == 1.0) "$f times per $unit".replace("1 times per day", "daily") else "$f times every ${num(p)} ${unit}s"
    }

    private fun num(d: Double): String = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
    private fun JSONArray.strings(): List<String> = (0 until length()).mapNotNull { optString(it).ifBlank { null } }
}
