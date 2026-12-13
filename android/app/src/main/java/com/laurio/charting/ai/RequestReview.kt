package com.laurio.charting.ai

import com.laurio.charting.data.Recommendation
import org.json.JSONObject

/**
 * A focused second look at the physician requests: one short AI call with only the requests, the medication list
 * and the diagnoses, so a small model does one job well (inside the full charting prompt it missed "a cane twice a
 * day" and questioned a standard nebulizer-plus-inhaler combination). Only very sure problems get a note.
 */
object RequestReview {

    /** Which version of the requests a review belongs to (a new review runs when this changes). */
    fun signature(recs: List<Recommendation>): String =
        recs.joinToString("|") { "${it.item}#${it.details ?: ""}" }

    fun prompt(recs: List<Recommendation>, medsOnFile: List<String>, diagnoses: List<String>): String {
        // Numbered, so each note comes back by number: the model may restate a request's name its own way.
        val list = recs.mapIndexed { i, r -> "${i + 1}. " + r.item + (r.details?.let { ", $it" } ?: "") }.joinToString("\n")
        return """You review requests a home health nurse wants to send to a physician for approval. Flag only requests that any clinician would see at once are wrong as stated. Most requests are fine.

Patient's diagnoses: ${diagnoses.joinToString("; ").ifBlank { "none listed" }}
Patient's current medications: ${medsOnFile.joinToString("; ").ifBlank { "none listed" }}

Requests:
$list

Flag a request only for one of these, and only when there is no reasonable way it could be meant:
1. A schedule or dose given for equipment or a device ("a cane twice a day", "a shower chair daily", "a walker 10 mg").
2. A dose clearly unsafe or off by a unit error ("acetaminophen 5000 mg at once", "prednisone 10 grams").
3. A route the drug does not come in ("enoxaparin by mouth"). Many drugs come in several forms (albuterol: inhaler, nebulizer solution, tablets, syrup); if unsure the form exists, do not flag.
4. Starting a drug the patient already takes, or a second drug of the same class with no word about stopping the first (a second anticoagulant while on enoxaparin; two ACE inhibitors).

Never flag: continuing, extending, restarting, or changing the dose of a current drug; missing details (they are asked for separately); standard combinations used together in practice, such as a rescue inhaler with a nebulizer (albuterol HFA with DuoNeb), a long-acting with a short-acting drug of the same family, or insulin with oral diabetes drugs. When in doubt, do not flag.

Reply with ONLY this JSON, one entry per request, with its number:
{"reviews":[{"n":1,"question":null}]}
"question" is a short note for the nurse saying what looks wrong (e.g. "A schedule doesn't usually apply to a cane; check what was meant."), or null."""
    }

    /** Request name (lowercase) to its note, for the requests that got one, matched by number. */
    fun parse(o: JSONObject, recs: List<Recommendation>): Map<String, String> {
        val a = o.optJSONArray("reviews") ?: return emptyMap()
        return (0 until a.length()).mapNotNull { i ->
            val r = a.optJSONObject(i) ?: return@mapNotNull null
            val q = if (r.isNull("question")) null else r.optString("question").takeIf { it.isNotBlank() }
            val n = r.optInt("n", i + 1)
            val rec = recs.getOrNull(n - 1)
            if (q == null || rec == null) null else rec.item.lowercase() to q
        }.toMap()
    }
}
