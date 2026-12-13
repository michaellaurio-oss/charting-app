package com.laurio.charting.data

import org.json.JSONArray
import org.json.JSONObject

/** What the Physician tab shows for the message (see Repository.messageView). */
data class MessageView(
    val text: String,          // what's in the box now
    val base: String,          // the text the requests were last checked against (template, or last confirmed)
    val aiBuilt: String,       // the app's draft from the AI's current requests
    val status: String,        // draft | copied | sent
    val sentAt: String?,
    val stale: Boolean,        // new dictation changed the requests since she edited the message
    val physician: String,
)

/** The message to the physician, built the way version 1 does (visit-app.html, buildDraft). */
object PhysicianMessage {

    fun build(
        physician: String?,
        h: PatientHeader,
        visitDate: String,
        recs: List<Recommendation>,
        nurse: String?,
        withdrawn: List<String> = emptyList(),
        previousSentAt: String? = null,
        added: List<String> = emptyList(),
    ): String {
        if (recs.isEmpty() && withdrawn.isEmpty()) return ""
        val lines = mutableListOf<String>()
        // A follow-up says so first, so a quick glance can't mistake it for an accidental resend.
        if (previousSentAt != null) {
            val changes = listOfNotNull(
                withdrawn.takeIf { it.isNotEmpty() }?.let { "no longer requested: " + it.joinToString(", ") },
                added.takeIf { it.isNotEmpty() }?.let { "new: " + it.joinToString(", ") },
            )
            lines += "UPDATE to my message of ${Repository.fmtDate(previousSentAt).take(5)} at ${Repository.fmtTime(previousSentAt)}." +
                (if (changes.isNotEmpty()) " Changes: " + changes.joinToString("; ") + "." else " Changes to the requests below.")
            lines += ""
        }
        lines += "${physician ?: "Doctor"}: home visit on ${Repository.fmtDate(visitDate)} for ${h.name} " +
            "(DOB ${h.dob}, MRN ${h.mrn}). " + (if (previousSentAt != null) "Current requests:" else "Requesting approval for:")
        lines += ""
        recs.forEachIndexed { i, r ->
            var l = "${i + 1}. ${r.item}"
            r.details?.takeIf { it.isNotBlank() }?.let { l += ", $it" }
            if (r.missing.isNotEmpty()) l += " [" + r.missing.joinToString(" / ") + ": ___]"
            lines += l
            r.rationale?.takeIf { it.isNotBlank() }?.let { lines += "   Reason: $it" }
        }
        if (withdrawn.isNotEmpty()) {
            lines += ""
            lines += "No longer requested, please disregard: " + withdrawn.joinToString(", ") + "."
        }
        lines += ""
        lines += "Please reply with approval or changes. Thank you, ${nurse ?: "the visiting nurse"}"
        return lines.joinToString("\n")
    }

    fun toJson(recs: List<Recommendation>): String {
        val a = JSONArray()
        recs.forEach { r ->
            a.put(
                JSONObject()
                    .put("item", r.item)
                    .put("details", r.details ?: JSONObject.NULL)
                    .put("rationale", r.rationale ?: JSONObject.NULL)
                    .put("missing", JSONArray(r.missing))
                    .put("type", r.type ?: JSONObject.NULL)
                    .put("form", r.form ?: JSONObject.NULL),
            )
        }
        return a.toString()
    }

    fun fromJson(json: String?): List<Recommendation>? = json?.let {
        runCatching { fromArray(JSONArray(it)) }.getOrNull()
    }

    fun fromArray(a: JSONArray): List<Recommendation> = (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        val item = o.optString("item").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        fun s(k: String) = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotBlank() }
        val missing = o.optJSONArray("missing")?.let { m -> (0 until m.length()).map { m.optString(it) }.filter { it.isNotBlank() } }
            ?: emptyList()
        Recommendation(item, s("details"), s("rationale"), missing, type = s("type"), form = s("form"))
    }
}
