package com.laurio.charting.ai

import com.laurio.charting.data.PhysicianMessage
import com.laurio.charting.data.Recommendation
import org.json.JSONObject

/**
 * Update & Copy: after the nurse edits the message, Claude compares it with the dictated requests and says what
 * was added, changed or removed, plus the requests as the message now states them (version 1's updateAndCopy).
 * She confirms before anything changes.
 */
object Reconcile {
    data class Change(val item: String, val from: String, val to: String)

    data class Result(
        val recommendations: List<Recommendation>,
        val added: List<String>,
        val changed: List<Change>,
        val removed: List<String>,
    ) {
        val onlyWording: Boolean get() = added.isEmpty() && changed.isEmpty() && removed.isEmpty()

        /** A short record of the changes, kept with the message. */
        fun summary(): String = buildList {
            added.forEach { add("Added: $it") }
            changed.forEach { add("Changed: ${it.item}: ${it.from} -> ${it.to}") }
            removed.forEach { add("Removed: $it") }
        }.joinToString("; ").ifBlank { "Wording only" }
    }

    fun prompt(recs: List<Recommendation>, original: String, message: String): String = """A nurse dictated these recommendations during a home visit (JSON):
${PhysicianMessage.toJson(recs)}

The app turned them into this message to the physician:
""${'"'}
$original
""${'"'}

She then edited it. Final message text:
""${'"'}
$message
""${'"'}

Compare the final message with the original message, request by request. Report only changes to the requests themselves: a request added or removed, or a change to a request's item, details (dose, route, frequency, duration), reason, or missing details. The opening line (physician, patient name, birth date, MRN, visit date) and the closing line are part of every message: never report them, or changes to their wording, as added, changed or removed. Reply with ONLY one JSON object:
{"recommendations":[{"item":"","details":null,"rationale":null,"missing":[]}],"added":["short description"],"changed":[{"item":"","from":"","to":""}],"removed":["short description"]}
"recommendations" must be the complete final list exactly as the final message states it (keep a rationale only if the message still gives it; "missing" lists details left as blanks or placeholders). Use empty arrays when nothing was added, changed or removed."""

    fun parse(o: JSONObject): Result {
        val recs = o.optJSONArray("recommendations")?.let { PhysicianMessage.fromArray(it) }
            ?: throw IllegalStateException("No recommendations in the reply")
        fun strings(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }
            ?: emptyList()
        val changed = o.optJSONArray("changed")?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                a.optJSONObject(i)?.let { c -> Change(c.optString("item"), c.optString("from"), c.optString("to")) }
            }
        } ?: emptyList()
        return Result(recs, strings("added"), changed, strings("removed"))
    }
}
