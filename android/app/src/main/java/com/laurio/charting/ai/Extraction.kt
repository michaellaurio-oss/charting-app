package com.laurio.charting.ai

import org.json.JSONException
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The extraction prompt and chart shape. Started as version 1's (visit-app.html: SHAPE, extractionPrompt);
 * revised 2026-12-09 after the first Haiku test round (and again after the second: worked example for
 * "right is the same", named days only, reasons only for problems, dose = order on file, tighter abnormal
 * judged against the patient's diagnoses, visit date instead of today; round 4: prior_values for spoken earlier
 * vitals, fixed homes for findings that moved between sections):
 *  - today's date, so relative days ("Monday") become dates
 *  - vital_notes (e.g. "fasting, per patient's meter"), matching vital_sign.qualifier in the database
 *  - abnormal: findings to show in red
 *  - uncertain narrowed to possibly misheard or ambiguous words
 *  - no vital signs restated in the systems assessment; null for systems not discussed
 *  - wound: closure and odor_infection fields (match wound_assessment in the database)
 *  - medications: said_as (Lasix, the oxy), the patient's reason in any problem note, a source per medication
 *  - recommendations: item without physician names; missing lists only what the physician must decide
 * Keep the shape in step with data/DraftChart.kt, which reads it.
 */
object Extraction {

    val SHAPE = """{"identity":{"name":null,"dob":null,"member_id":null},
"vitals":{"bp_sitting":null,"bp_standing":null,"heart_rate":null,"resp_rate":null,"temp_f":null,"spo2":null,"oxygen":null,"weight_lb":null,"blood_glucose":null,"pain_score":null,"pain_location":null},
"vital_notes":{"blood_glucose":"fasting, per patient's meter"},
"prior_values":{"weight_lb":168.8},
"assessment":{"cardiovascular":null,"respiratory":null,"neuro_cognitive":null,"gi_nutrition":null,"gu":null,"integumentary":null,"musculoskeletal":null,"psychosocial":null},
"wound":{"location":null,"length_cm":null,"width_cm":null,"depth_cm":null,"closure":null,"wound_bed":null,"exudate":null,"odor_infection":null,"periwound":null,"treatment":null},
"medications":[{"name":"Furosemide","said_as":"Lasix","dose":"40 mg PO daily","status":"discrepancy","note":"Skipped 12/07 and 12/08; didn't want to keep getting up while alone at home"}],
"teaching":{"taught_to":null,"topics":null,"teach_back":null},
"homebound":null,"home_safety":null,
"recommendations":[{"item":"Home oxygen","type":"equipment","form":null,"details":"2 L/min PRN for SOB","rationale":"SpO2 94% RA, crackles bilateral bases","missing":[],"question":null}],
"corrections":[{"field":"vitals.bp_sitting","from":"138/82","to":"142/84"}],
"sources":{"vitals.weight_lb":"weight today 171.4","medications.Furosemide":"skipped her Lasix Monday and Tuesday"},
"abnormal":["vitals.spo2"],
"uncertain":[]}"""

    fun prompt(
        medsOnFile: List<String>,
        lines: List<String>,
        diagnoses: List<String> = emptyList(),
        visitDate: LocalDate = LocalDate.now(),
    ): String {
        val segs = lines.mapIndexed { i, t -> "[${i + 1}] $t" }.joinToString("\n")
        val todayText = visitDate.format(DateTimeFormatter.ofPattern("EEEE, MM/dd/yyyy", Locale.US))
        return """You fill a home health skilled nursing visit chart from a nurse's spoken dictation. Only the nurse's voice is captured; she repeats the patient's answers out loud. Ignore greetings, small talk and filler.

The visit date is $todayText.

Rules:
- Use only what the nurse said. Never invent or assume values. Fields she did not mention stay null.
- A line "Member number typed from the card: ..." was typed by the nurse from the patient's card and is exact: use it for identity.member_id over any spoken member number.
- Later statements override earlier ones ("actually", "let me retake", "correction", "scratch that"). Record each override in "corrections". The reason given for a correction explains why the earlier value was wrong, so it never becomes a note on the value kept: "weight 152, no, scratch that, he had his shoes on, 150.4" charts weight 150.4 with no note about shoes. Speech recognition often writes "weight" as "wait": "heart rate 76 wait 172" means heart rate 76 and weight 172, not a correction of the heart rate. Treat "wait" followed by a number as a weight when the number fits a weight, and list "vitals.weight_lb" in uncertain. Never let a "correction" move a vital to a far-off value (heart rate 76 to 172) without listing it in uncertain.
- Resolve references from context and chart the resolved finding, never the reference. Example: "Left ankle plus two pitting edema, right is the same" is charted as "+2 pitting edema bilateral ankles". Never leave "the same" in the chart.
- Dates: write named days ("Monday", "yesterday", "last Tuesday") as dates in MM/DD form, counted back from the visit date. Keep spans and durations as said ("the last two days", "three days ago", "this past week") and times of day as said ("this morning at 7").
- identity = exactly what she said aloud for name, birth date (YYYY-MM-DD) and member number. Do not fill identity from anything else.
- vitals: blood pressure as "142/84"; numbers as numbers; "oxygen" is O2 delivery as said (e.g. "room air", "2 L NC").
- vital_notes: context she gave for a vital, keyed by the vitals key (e.g. "fasting, per patient's meter", "per patient's log", "after walking"). Leave out vitals with no context. Do not put earlier values here.
- prior_values: an earlier value she states for a vital (e.g. "last visit was 168.8", "he says it was 151 last week"), keyed by the vitals key, as a number. It is context only; never chart it as today's value. The app compares it with the record.
- assessment: one concise clinical sentence per body system, in nurse charting style (e.g. "+2 pitting edema bilateral ankles (was +1 on 12/07)"), using only findings she described for that system. Do not restate vital sign numbers; they are already in vitals. You may include what she said they mean (e.g. "no dizziness on standing"). If she said nothing about a body system, leave it null; never fill a system from vitals alone.
- Where findings go, so each lands in the same place every visit: breathing findings, shortness of breath and needing extra pillows at night go in respiratory; walking, transfers and weight bearing in musculoskeletal; who helps the patient (family, caregivers) and living situation in psychosocial; physical hazards in the home (low toilet, rugs, stairs) in home_safety. Pain is charted only in vitals (pain_score, pain_location, vital_notes), never repeated in an assessment. Do not repeat a finding in two places.
- integumentary: skin findings other than the wound. Do not repeat the wound described in "wound"; write "see wound" if the wound is the only skin finding.
- wound: measurements only as stated; never infer a width or depth that was not said. closure = staples, sutures or strips and whether edges are approximated. exudate = drainage only. periwound = the skin around the wound, including redness or its absence ("no redness", "mild redness 1 cm"). odor_infection = odor, and signs of infection other than redness (warmth, swelling, pus), as stated.
- medications: one entry per medication on the patient's list that she reviewed (whether and how the patient takes it). A drug she wants started, added or ordered ("let's start her on", "add", "let's order") is a recommendation, not a medication entry, even if a similar drug is on the list. name = the name on the patient's medication list (brand names map to generics, e.g. Lasix = Furosemide). Match a spoken drug to the list by its name or how the name sounds, never by dose, route or frequency: two different drugs can share "40 mg by mouth daily". If you cannot tell which drug she named with confidence, do not guess: in a recommendation use the item "Unidentified medication (heard '<the words heard>')" and set its question; for a medication on the list, leave it out rather than attach her words to the wrong drug. said_as = the exact name she used when it differs from name (e.g. "Lasix", "Lovenox", "the oxy"), otherwise null. dose = the order on file exactly as on the medication list (dose, route, frequency); how she is actually taking it goes in note, stated once. status is one of taking | not_taking | partial | prn | discrepancy. For discrepancy, not_taking or partial, note must say what happened and the reason the patient gave. Never write "reason not given" or similar; for taking or prn, note only adds what she said (e.g. last dose).
- teaching: taught_to only if she said who was taught.
- recommendations: things she says should be ordered, requested or scheduled ("we need to order", "let's get you", "I'll ask the doctor about"). These are proposals needing physician approval, not orders. item = only the thing requested, without physician names or "ask the doctor"; details = dose/route/frequency/duration only as stated; rationale = short clinical reasons drawn from findings in this visit; missing = details the physician must decide that she did not state (for a medication: which drug if not named, dose, route, frequency, duration; for a home health service the agency provides, such as aide or therapy visits: frequency and duration; for a referral to another program or agency, such as social work, Meals on Wheels or a community program: none, since that program decides; for basic equipment such as a shower chair, usually none).
- recommendations type: "medication" (a drug to start, change or stop), "equipment" (durable medical equipment or supplies), "services" (aide, therapy, social work or other visits) or "other". form: for a medication, {"drug","dose","unit","route","frequency","duration"}; for services, {"per_week","weeks","help_with"}; otherwise null. Fill only what she said, null for the rest. dose is the number only; unit is one of mg, mcg, g, units, mL, tablets, puffs, drops, L/min; route is one of by mouth, subcut, IM, IV, inhaled, nebulized, sublingual, topical, transdermal, eye drops, ear drops, nasal, rectal, nasal cannula; frequency is one of once daily, twice daily, three times daily, four times daily, every 4 hours, every 6 hours, every 8 hours, every 12 hours, at bedtime, weekly, as needed, continuous, one time; duration like "14 days" or "ongoing". per_week and weeks are numbers. If what she said fits none of the choices, use null for that field and keep her words in details.
- recommendations question: for every recommendation, set "question" to a short note for the nurse, or null. Set it only when you charted a word differently from what was heard, because speech recognition likely misheard it and the change matters ("Heard 'is needed', charted as 'as needed'"; "Heard 'Duo Nubs', charted as DuoNeb"; "Heard 'eloquist', charted as Eliquis"). Whether a request makes clinical sense is reviewed separately: do not question that here. Never change the request itself because of a question.
- sources: for every non-null scalar field, the short transcript snippet it came from, keyed by path like "vitals.weight_lb", "assessment.respiratory", "identity.dob" or "wound.length_cm"; for each medication, keyed "medications.<name>". When several values were said together (e.g. "2.8 by 1.9 by 0.2"), give each the same snippet.
- abnormal: only findings that are new or worse than before, clearly outside the expected range for this patient given her diagnoses, or that need action (e.g. low SpO2, weight gain, worsening edema, crackles, redness at an incision, a missed medication, constipation on an opioid). Do not mark expected findings: a fasting glucose near target for a diabetic, or serous drainage and some slough in a mostly granular wound already being treated, are not abnormal unless worse. For medications use "medications.<name>".
- uncertain: the dictation comes from speech recognition, so sound-alike errors are common. List a path here only when the charted value or meaning itself might be wrong because of a possibly misheard word: a word you had to correct ("saris" or "Sarah's" drainage charted as serous, "small brews" as small bruises), a medication name that is not a real drug or brand name matched to the list by sound ("love knocks" for Lovenox, "Lent" for Lantus: still chart it under the list name, keep the heard words in said_as, and add "medications.<name>"), or a heard word that reads oddly in context and could change the clinical meaning ("less dose this morning at 7" probably means "last dose"; "four times a day is needed" probably means "as needed": chart what was most likely meant and list the path). This applies to recommendations too, listed as "recommendations.<item>". Do not list a path when only a label word was misheard and the value is clear ("pulls 76 regular" is heart rate 76, "rusp 16" is resp rate 16, "set 97" is SpO2 97, "mildredness" is mild redness). Do not use it for values that are simply patient-reported; put that context in vital_notes.
Reply with ONLY one JSON object in exactly this shape (example values shown; arrays and objects may be empty):
$SHAPE

Patient's diagnoses on file: ${diagnoses.joinToString("; ").ifBlank { "none listed" }}

Patient's medication list on file: ${medsOnFile.joinToString("; ")}

Transcript so far, oldest first:
$segs"""
    }

    /**
     * Pulls the JSON object out of the reply and checks it has the chart's shape.
     * Tolerates code fences and trailing commas. A reply cut off at the length cap gets its own message.
     */
    fun parse(reply: ClaudeClient.Reply, requiredKey: String = "vitals"): JSONObject {
        val text = reply.text
        val details = buildString {
            append("Stop reason: ${reply.stopReason ?: "unknown"}")
            reply.outputTokens?.let { append(" · output tokens: $it") }
            append(" · reply length: ${text.length} characters\n\n")
            append("Start: ").append(text.take(300).trim()).append("\n\n")
            append("End: ").append(text.takeLast(300).trim())
        }
        if (reply.stopReason == "max_tokens") {
            throw ClaudeClient.ApiException(
                "The chart reply was too long and got cut off. Tap Retry; if it repeats, tell Claude.",
                details = details,
            )
        }
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw unreadable(details)
        val body = text.substring(start, end + 1)
        val obj = try {
            JSONObject(body)
        } catch (e: JSONException) {
            // Common slip: a trailing comma before } or ].
            try {
                JSONObject(body.replace(Regex(""",\s*([}\]])"""), "$1"))
            } catch (e2: JSONException) {
                throw unreadable(details + "\n\nParse error: " + e2.message, e2)
            }
        }
        if (!obj.has(requiredKey)) throw unreadable(details + "\n\nNo \"$requiredKey\" section in the reply.")
        return obj
    }

    private fun unreadable(details: String, cause: Throwable? = null) =
        ClaudeClient.ApiException("The chart update came back unreadable. Tap Retry.", cause, details)
}
