package com.laurio.charting.ai

import org.json.JSONException
import org.json.JSONObject

/**
 * Version 1's extraction prompt and chart shape (visit-app.html: SHAPE, extractionPrompt), unchanged
 * except that the patient's medication list now comes from the database.
 */
object Extraction {

    val SHAPE = """{"identity":{"name":null,"dob":null,"member_id":null},
"vitals":{"bp_sitting":null,"bp_standing":null,"heart_rate":null,"resp_rate":null,"temp_f":null,"spo2":null,"oxygen":null,"weight_lb":null,"blood_glucose":null,"pain_score":null,"pain_location":null},
"assessment":{"cardiovascular":null,"respiratory":null,"neuro_cognitive":null,"gi_nutrition":null,"gu":null,"integumentary":null,"musculoskeletal":null,"psychosocial":null},
"wound":{"location":null,"length_cm":null,"width_cm":null,"depth_cm":null,"wound_bed":null,"exudate":null,"periwound":null,"treatment":null},
"medications":[{"name":"Furosemide","dose":"40 mg PO daily","status":"discrepancy","note":"skipped 2 days"}],
"teaching":{"taught_to":null,"topics":null,"teach_back":null},
"homebound":null,"home_safety":null,
"recommendations":[{"item":"Home oxygen","details":"2 L/min PRN for SOB","rationale":"SpO2 94% RA, crackles bilateral bases","missing":[]}],
"corrections":[{"field":"vitals.bp_sitting","from":"138/82","to":"142/84"}],
"sources":{"vitals.weight_lb":"weight today 171.4"},
"uncertain":[]}"""

    fun prompt(medsOnFile: List<String>, lines: List<String>): String {
        val segs = lines.mapIndexed { i, t -> "[${i + 1}] $t" }.joinToString("\n")
        return """You fill a home health skilled nursing visit chart from a nurse's spoken dictation. Only the nurse's voice is captured; she repeats the patient's answers out loud. Ignore greetings, small talk and filler.

Rules:
- Use only what the nurse said. Never invent or assume values. Fields she did not mention stay null.
- Later statements override earlier ones ("actually", "let me retake", "correction"). Record each override in "corrections".
- Resolve references from context ("right is the same" = same finding on the right side).
- identity = exactly what she said aloud for name, birth date (YYYY-MM-DD) and member number. Do not fill identity from anything else.
- vitals: blood pressure as "142/84"; numbers as numbers; "oxygen" is O2 delivery as said (e.g. "room air", "2 L NC").
- assessment: one concise clinical sentence per body system, in nurse charting style (e.g. "+2 pitting edema bilateral ankles (was +1)").
- medications: one entry per medication she mentioned, matched to the patient's medication list where possible (brand names map to generics, e.g. Lasix = Furosemide). status is one of taking | not_taking | partial | prn | discrepancy.
- recommendations: things she says should be ordered, requested or scheduled ("we need to order", "let's get you", "I'll ask the doctor about"). These are proposals needing physician approval, not orders. item = what; details = dose/route/frequency/duration only as stated; rationale = short clinical reasons drawn from findings in this visit; missing = details a physician would need that she did not state (e.g. "dose", "route", "frequency").
- sources: for every non-null scalar field, the short transcript snippet it came from, keyed by path like "vitals.weight_lb" or "assessment.respiratory" or "identity.dob".
- uncertain: paths whose values may be misheard or ambiguous.
Reply with ONLY one JSON object in exactly this shape (example values shown; arrays may be empty):
$SHAPE

Patient's medication list on file: ${medsOnFile.joinToString("; ")}

Transcript so far, oldest first:
$segs"""
    }

    /** Pulls the JSON object out of the reply and checks it has the chart's shape. */
    fun parse(reply: String): JSONObject {
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        if (start < 0 || end <= start) throw unreadable()
        val obj = try {
            JSONObject(reply.substring(start, end + 1))
        } catch (e: JSONException) {
            throw unreadable(e)
        }
        if (!obj.has("vitals")) throw unreadable()
        return obj
    }

    private fun unreadable(cause: Throwable? = null) =
        ClaudeClient.ApiException("The chart update came back unreadable. Tap Retry.", cause)
}
