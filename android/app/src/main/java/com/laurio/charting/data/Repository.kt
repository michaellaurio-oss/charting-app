package com.laurio.charting.data

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate
import java.util.Locale

/** All reads and writes go through here. Call from a background thread (Dispatchers.IO). */
class Repository(private val helper: ChartingDb) {

    private val db: SQLiteDatabase get() = helper.writableDatabase

    // ---------- Today's visits ----------

    fun loadToday(today: LocalDate = LocalDate.now()): TodayData {
        val date = today.toString()
        ensureTodaysVisits(date)
        val todays = visitSummaries("WHERE v.visit_date = ? ORDER BY p.preferred_visit_time, p.last_name", date)
        val unsigned = visitSummaries(
            """WHERE v.status <> 'signed' AND v.visit_date < ?
                 AND EXISTS (SELECT 1 FROM voice_note n WHERE n.visit_id = v.visit_id)
               ORDER BY v.visit_date DESC, p.preferred_visit_time""",
            date,
        )
        val recent = visitSummaries(
            "WHERE v.status = 'signed' AND v.visit_date < ? ORDER BY v.visit_date DESC, v.visit_id DESC LIMIT 10",
            date,
        )
        return TodayData(date, todays, unsigned, recent)
    }

    /** Prototype stand-in for a schedule: every active episode gets one draft visit per day. */
    private fun ensureTodaysVisits(date: String) {
        val d = db
        d.beginTransaction()
        try {
            val episodes = d.rows(
                """SELECT e.episode_id FROM episode e
                   WHERE e.status = 'active'
                     AND NOT EXISTS (SELECT 1 FROM visit v WHERE v.episode_id = e.episode_id AND v.visit_date = ?)""",
                date,
            ) { it.long("episode_id") }
            episodes.forEach { episodeId ->
                d.execSQL(
                    """INSERT INTO visit (episode_id, clinician_id, visit_date, visit_type, visit_number, status)
                       VALUES (?, 1, ?, 'Routine SN',
                               (SELECT COALESCE(MAX(visit_number), 0) + 1 FROM visit WHERE episode_id = ?),
                               'draft')""",
                    arrayOf<Any?>(episodeId, date, episodeId),
                )
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    private fun visitSummaries(whereAndOrder: String, vararg args: Any?): List<VisitSummary> =
        db.rows(
            """SELECT v.visit_id, p.patient_id, p.first_name || ' ' || p.last_name AS patient_name, v.visit_date,
                      p.preferred_visit_time, v.visit_type, v.visit_number, v.status,
                      (SELECT d.description FROM diagnosis d WHERE d.patient_id = p.patient_id
                        ORDER BY d.is_primary DESC, d.diagnosis_id LIMIT 1) AS primary_dx,
                      (SELECT c.full_name FROM clinician c WHERE c.clinician_id = p.primary_physician_id) AS physician,
                      (SELECT COUNT(*) FROM transcript_segment s JOIN voice_note n ON n.voice_note_id = s.voice_note_id
                        WHERE n.visit_id = v.visit_id) AS segment_count
               FROM visit v
               JOIN episode e ON e.episode_id = v.episode_id
               JOIN patient p ON p.patient_id = e.patient_id
               $whereAndOrder""",
            *args,
        ) { it.toVisitSummary() }.map { withRequests(it) }

    /** Adds the physician request count and message status, for the visit list's "Requests" tag. */
    private fun withRequests(v: VisitSummary): VisitSummary {
        val row = msgRow(v.visitId)
        val count = if (v.status == "signed") {
            db.rows("SELECT COUNT(*) AS n FROM proposed_order WHERE visit_id = ?", v.visitId) { it.int("n") }.first()
        } else {
            PhysicianMessage.fromJson(row?.recsJson)?.size
                ?: db.rows("SELECT chart_json FROM chart_draft WHERE visit_id = ?", v.visitId) { it.str("chart_json") }
                    .firstOrNull()
                    ?.let { runCatching { org.json.JSONObject(it).optJSONArray("recommendations")?.length() ?: 0 }.getOrDefault(0) }
                ?: 0
        }
        val e = edits(v.visitId)
        val added = if (v.status == "signed") 0 else e.keys.count { it.startsWith("added.") }
        val removed = removedRequests(e).size
        return v.copy(requests = (count + added - removed).coerceAtLeast(0), requestsSentAt = row?.sentAt?.takeIf { row.status == "sent" })
    }

    private fun Cursor.toVisitSummary() = VisitSummary(
        visitId = long("visit_id"),
        patientId = long("patient_id"),
        patientName = str("patient_name") ?: "",
        visitDate = str("visit_date") ?: "",
        scheduledTime = str("preferred_visit_time"),
        visitType = str("visit_type") ?: "",
        visitNumber = intOrNull("visit_number"),
        status = str("status") ?: "draft",
        primaryDx = str("primary_dx"),
        physician = str("physician"),
        segmentCount = int("segment_count"),
    )

    // ---------- One visit's chart ----------

    /** Everything the visit screen shows: the chart plus the dictated lines. */
    fun loadVisit(visitId: Long): VisitBundle? {
        val chart = loadChart(visitId) ?: return null
        val updated = db.rows("SELECT updated_at FROM chart_draft WHERE visit_id = ?", visitId) { it.str("updated_at") }
            .firstOrNull()
        return VisitBundle(chart, segments(visitId), updated, messageView(visitId, chart))
    }

    fun loadChart(visitId: Long): ChartData? {
        val visit = visitSummaries("WHERE v.visit_id = ?", visitId).firstOrNull() ?: return null
        val signedAt = db.rows("SELECT signed_at FROM visit WHERE visit_id = ?", visitId) { it.str("signed_at") }.first()
        val header = header(visit.patientId)
        return if (visit.status == "signed") signedChart(visit, header, signedAt) else draftChart(visit, header)
    }

    /** A signed visit: read from the chart tables (seed.sql today; Phase 5 writes them at signing). */
    private fun signedChart(visit: VisitSummary, header: PatientHeader, signedAt: String?): ChartData {
        val visitId = visit.visitId
        return ChartData(
            visit = visit,
            header = header,
            signedAt = signedAt,
            isDraft = false,
            vitals = vitals(visitId),
            assessment = assessment(visitId),
            scores = scores(visitId),
            wounds = wounds(visitId, visit.visitDate),
            meds = meds(visit.patientId, visitId),
            teaching = teaching(visitId),
            other = listOfNotNull(
                db.rows("SELECT homebound_narrative FROM visit WHERE visit_id = ?", visitId) { it.str("homebound_narrative") }
                    .firstOrNull()?.let { ChartField("Homebound", it) },
            ) + db.rows("SELECT note FROM home_safety_item WHERE visit_id = ? AND note IS NOT NULL", visitId) {
                ChartField("Home safety", it.str("note"))
            },
            coordination = coordination(visitId),
            corrections = emptyList(),
            recommendations = db.rows(
                "SELECT item, details, rationale, missing_details FROM proposed_order WHERE visit_id = ? ORDER BY proposed_order_id",
                visitId,
            ) {
                Recommendation(
                    it.str("item") ?: "", it.str("details"), it.str("rationale"),
                    it.str("missing_details")?.split(", ")?.filter { m -> m.isNotBlank() } ?: emptyList(),
                )
            }.filterNot { removedRequests(edits(visitId)).contains(it.key) },
            removedRequests = removedList(edits(visitId)),
            identity = null,
            missingCore = emptyList(),
            sources = sources(visitId),
        )
    }

    /** A visit not signed yet: built from the latest AI draft of its dictation (chart_draft). */
    private fun draftChart(visit: VisitSummary, header: PatientHeader): ChartData {
        val json = db.rows("SELECT chart_json FROM chart_draft WHERE visit_id = ?", visit.visitId) { it.str("chart_json") }
            .firstOrNull()
        val lastWeight = db.rows(
            """SELECT vs.value_num, v.visit_date FROM vital_sign vs
               JOIN visit v ON v.visit_id = vs.visit_id
               JOIN episode e ON e.episode_id = v.episode_id
               WHERE e.patient_id = ? AND vs.vital_type = 'weight' AND v.status = 'signed' AND v.visit_date < ?
               ORDER BY v.visit_date DESC, vs.vital_id DESC LIMIT 1""",
            visit.patientId, visit.visitDate,
        ) { DraftChart.LastWeight(it.dbl("value_num"), it.str("visit_date") ?: "") }.firstOrNull()

        // Last signed measurement of this patient's wound(s), so healing can be compared visit to visit.
        val previousWound = db.rows(
            """SELECT w.location, wa.length_cm, wa.width_cm, wa.depth_cm, v.visit_date
               FROM wound_assessment wa
               JOIN wound w ON w.wound_id = wa.wound_id
               JOIN visit v ON v.visit_id = wa.visit_id
               WHERE w.patient_id = ? AND v.status = 'signed' AND v.visit_date < ?
               ORDER BY v.visit_date DESC, wa.wound_assessment_id DESC LIMIT 1""",
            visit.patientId, visit.visitDate,
        ) { c ->
            val dims = listOfNotNull(c.dblOrNull("length_cm"), c.dblOrNull("width_cm"), c.dblOrNull("depth_cm"))
            "Previous (${fmtDate(c.str("visit_date"))}, ${c.str("location")}): " +
                dims.joinToString(" × ") { num(it) } + " cm"
        }.firstOrNull()

        val edits = edits(visit.visitId)
        val p = DraftChart.parts(json, lastWeight, previousWound, edits, reviewNotes(visit.visitId))
        val removed = removedRequests(edits)
        return ChartData(
            visit = visit,
            header = header,
            signedAt = null,
            isDraft = true,
            vitals = p.vitals,
            assessment = p.assessment,
            scores = emptyList(),
            wounds = p.wounds,
            meds = p.meds,
            teaching = p.teaching,
            other = p.other,
            coordination = emptyList(),
            corrections = p.corrections,
            // Requests as the message last confirmed them win over the AI's (Update & Copy).
            // Her card edits and added requests go on top.
            recommendations = withRequestEdits(PhysicianMessage.fromJson(msgRow(visit.visitId)?.recsJson) ?: p.recommendations, edits)
                .filterNot { removed.contains(it.key) },
            aiRecommendations = p.recommendations.filterNot { removed.contains(it.key) },
            removedRequests = removedList(edits),
            // A member number typed from the card is exact: it wins over anything heard, without relying on the AI.
            identity = IdentityCheck.check(header, p.saidName, p.saidDob, typedMemberNumber(visit.visitId) ?: p.saidMember),
            missingCore = p.missingCore,
            sources = p.sources,
        )
    }

    // ---------- Dictation ----------

    /** Dictated lines for a visit, oldest first. A signed seed visit shows its stored transcript instead. */
    fun segments(visitId: Long): List<SegmentView> {
        val segs = db.rows(
            """SELECT s.seq, s.text, s.status, s.created_at, s.engine, s.audio_uri, s.start_ms, s.end_ms
               FROM transcript_segment s
               JOIN voice_note n ON n.voice_note_id = s.voice_note_id
               WHERE n.visit_id = ? ORDER BY s.seq""",
            visitId,
        ) {
            SegmentView(
                it.int("seq"), it.str("text") ?: "", it.str("status") ?: "queued", it.str("created_at"), it.str("engine"),
                audioPath = it.str("audio_uri")?.takeIf { p -> java.io.File(p).exists() },
                startMs = it.longOrNull("start_ms"),
                endMs = it.longOrNull("end_ms"),
            )
        }
        if (segs.isNotEmpty()) return segs
        return db.rows(
            "SELECT transcript, recorded_at FROM voice_note WHERE visit_id = ? AND transcript IS NOT NULL ORDER BY voice_note_id",
            visitId,
        ) { Pair(it.str("transcript") ?: "", it.str("recorded_at")) }
            .mapIndexed { i, pair -> SegmentView(i + 1, pair.first, "done", pair.second) }
    }

    /**
     * Adds a line to the visit's voice note (created on first use): typed, or spoken with [audio] saying which
     * speech engine heard it and where it sits in the saved recording. Returns false if the visit is signed.
     */
    fun addSegment(visitId: Long, text: String, audio: LineAudio? = null): Boolean {
        val d = db
        d.beginTransaction()
        try {
            val status = d.rows("SELECT status FROM visit WHERE visit_id = ?", visitId) { it.str("status") }.firstOrNull()
            if (status == null || status == "signed") return false
            val now = nowIso()
            var noteId = d.rows(
                "SELECT voice_note_id FROM voice_note WHERE visit_id = ? ORDER BY voice_note_id LIMIT 1",
                visitId,
            ) { it.long("voice_note_id") }.firstOrNull()
            if (noteId == null) {
                d.execSQL(
                    """INSERT INTO voice_note (visit_id, clinician_id, recorded_at, transcription_status, extraction_status)
                       VALUES (?, (SELECT clinician_id FROM visit WHERE visit_id = ?), ?, 'done', 'pending')""",
                    arrayOf<Any?>(visitId, visitId, now),
                )
                noteId = d.rows("SELECT last_insert_rowid() AS id") { it.long("id") }.first()
            }
            d.execSQL(
                """INSERT INTO transcript_segment
                     (voice_note_id, seq, text, engine, audio_uri, start_ms, end_ms, pieces_json, status, created_at)
                   VALUES (?, (SELECT COALESCE(MAX(seq), 0) + 1 FROM transcript_segment WHERE voice_note_id = ?),
                           ?, ?, ?, ?, ?, ?, 'queued', ?)""",
                arrayOf<Any?>(
                    noteId, noteId, text, audio?.engine ?: "typed",
                    audio?.audioPath, audio?.startMs, audio?.endMs, audio?.pieces?.let { piecesJson(it) }, now,
                ),
            )
            if (audio?.audioPath != null) {
                // The voice note points at the latest recording; each line keeps its own file and time range.
                d.execSQL(
                    "UPDATE voice_note SET audio_uri = ?, duration_sec = ? WHERE voice_note_id = ?",
                    arrayOf<Any?>(audio.audioPath, audio.endMs?.let { it / 1000 }, noteId),
                )
            }
            d.execSQL(
                """UPDATE voice_note SET extraction_status = 'pending',
                     transcript = (SELECT GROUP_CONCAT(text, char(10)) FROM
                       (SELECT text FROM transcript_segment WHERE voice_note_id = ? ORDER BY seq))
                   WHERE voice_note_id = ?""",
                arrayOf<Any?>(noteId, noteId),
            )
            d.setTransactionSuccessful()
            return true
        } finally {
            d.endTransaction()
        }
    }

    /** All lines so far plus the patient's medication list, for one AI pass. */
    fun extractionInput(visitId: Long): ExtractionInput {
        val rows = db.rows(
            """SELECT s.segment_id, s.text FROM transcript_segment s
               JOIN voice_note n ON n.voice_note_id = s.voice_note_id
               WHERE n.visit_id = ? ORDER BY s.seq""",
            visitId,
        ) { Pair(it.long("segment_id"), it.str("text") ?: "") }
        val meds = db.rows(
            """SELECT m.name, m.dose, m.route, m.frequency FROM medication m
               JOIN episode e ON e.patient_id = m.patient_id
               JOIN visit v ON v.episode_id = e.episode_id
               WHERE v.visit_id = ? AND m.end_date IS NULL ORDER BY m.is_prn, m.medication_id""",
            visitId,
        ) { listOfNotNull(it.str("name"), it.str("dose"), it.str("route"), it.str("frequency")).joinToString(" ") }
        val dx = db.rows(
            """SELECT d.description FROM diagnosis d
               JOIN episode e ON e.patient_id = d.patient_id
               JOIN visit v ON v.episode_id = e.episode_id
               WHERE v.visit_id = ? ORDER BY d.is_primary DESC, d.diagnosis_id""",
            visitId,
        ) { it.str("description") ?: "" }.filter { it.isNotBlank() }
        val visitDate = db.rows("SELECT visit_date FROM visit WHERE visit_id = ?", visitId) { it.str("visit_date") }
            .firstOrNull() ?: java.time.LocalDate.now().toString()
        return ExtractionInput(visitId, rows.map { it.first }, rows.map { it.second }, meds, dx, visitDate)
    }

    /** Sets the status of these lines. With [unlessStatus], lines already in that status are left alone. */
    fun setSegmentStatus(segmentIds: List<Long>, status: String, unlessStatus: String? = null) {
        if (segmentIds.isEmpty()) return
        val marks = segmentIds.joinToString(",") { "?" }
        val args = ArrayList<Any?>()
        args.add(status)
        args.addAll(segmentIds)
        var sql = "UPDATE transcript_segment SET status = ? WHERE segment_id IN ($marks)"
        if (unlessStatus != null) {
            sql += " AND status <> ?"
            args.add(unlessStatus)
        }
        db.execSQL(sql, args.toTypedArray())
    }

    /**
     * Where in the visit's recordings the words [said] were spoken, or null if they came from a typed line or the
     * audio is gone. Used by the source popup's Play button.
     */
    fun audioClip(visitId: Long, said: String): AudioClip? {
        val segs = db.rows(
            """SELECT s.seq, s.text, s.audio_uri, s.start_ms, s.end_ms, s.pieces_json FROM transcript_segment s
               JOIN voice_note n ON n.voice_note_id = s.voice_note_id
               WHERE n.visit_id = ? AND s.audio_uri IS NOT NULL AND s.start_ms IS NOT NULL AND s.end_ms IS NOT NULL
               ORDER BY s.seq""",
            visitId,
        ) {
            ClipMatcher.SegmentAudio(
                seq = it.int("seq"),
                text = it.str("text") ?: "",
                path = it.str("audio_uri")!!,
                startMs = it.long("start_ms"),
                endMs = it.long("end_ms"),
                pieces = it.str("pieces_json")?.let { j -> parsePieces(j) },
            )
        }.filter { java.io.File(it.path).exists() }
        return ClipMatcher.find(said, segs)
    }

    private fun piecesJson(pieces: List<LineAudio.Piece>): String {
        val a = org.json.JSONArray()
        pieces.forEach { a.put(org.json.JSONObject().put("t", it.text).put("e", it.endMs)) }
        return a.toString()
    }

    private fun parsePieces(json: String): List<LineAudio.Piece>? = runCatching {
        val a = org.json.JSONArray(json)
        (0 until a.length()).map { i -> a.getJSONObject(i).let { LineAudio.Piece(it.getString("t"), it.getLong("e")) } }
    }.getOrNull()

    // ---------- Signing (Phase 5.2) ----------

    /**
     * Signs a draft visit: writes the reviewed chart (the AI's draft with the nurse's edits laid over it) into the
     * chart tables, records where each value came from in extracted_field, keeps physician requests as proposed
     * orders, locks the visit, and deletes the visit's audio (retention: deleted at signing). All in one
     * transaction, so a failure leaves the visit unsigned. Returns null when signed, or the reason it can't be.
     */
    fun signVisit(visitId: Long): String? {
        val chart = loadChart(visitId) ?: return "Visit not found."
        if (!chart.isDraft) return "This visit is already signed."
        if (chart.identity?.state != IdentityResult.State.OK) return "Verify the patient's identity first."
        val json = db.rows("SELECT chart_json FROM chart_draft WHERE visit_id = ?", visitId) { it.str("chart_json") }
            .firstOrNull()?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: org.json.JSONObject()
        val edits = edits(visitId)
        val abnormalSet = json.optJSONArray("abnormal")?.let { a -> (0 until a.length()).map { a.optString(it).lowercase(Locale.US) } }
            ?.toSet() ?: emptySet()
        val sourcesJson = json.optJSONObject("sources") ?: org.json.JSONObject()
        fun group(n: String) = json.optJSONObject(n) ?: org.json.JSONObject()
        fun aiValue(path: String): String? {
            val g = path.substringBefore('.', "")
            val k = path.substringAfter('.')
            val o = if (g.isEmpty()) json else group(g)
            return if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotBlank() }
        }
        /** The value that goes on the record: the nurse's edit if she made one, otherwise the AI's. */
        fun finalValue(path: String): String? {
            val e = edits[path]
            return if (e == null || e.confirmed) aiValue(path) else e.value
        }
        fun firstNumber(s: String?): Double? = s?.let { Regex("""-?\d+(\.\d+)?""").find(it)?.value?.toDoubleOrNull() }

        val now = nowIso()
        val d = db
        d.beginTransaction()
        try {
            val status = d.rows("SELECT status FROM visit WHERE visit_id = ?", visitId) { it.str("status") }.firstOrNull()
            if (status == "signed") return "This visit is already signed."
            // Start clean in case an earlier attempt left anything behind.
            listOf("vital_sign", "system_assessment", "wound_assessment", "med_reconciliation", "teaching",
                "home_safety_item", "proposed_order", "identity_check").forEach {
                d.execSQL("DELETE FROM $it WHERE visit_id = ?", arrayOf<Any?>(visitId))
            }
            val noteId = d.rows("SELECT voice_note_id FROM voice_note WHERE visit_id = ? ORDER BY voice_note_id LIMIT 1", visitId) {
                it.long("voice_note_id")
            }.firstOrNull()
            val vitalNotes = group("vital_notes")
            fun vnote(k: String) = if (vitalNotes.isNull(k)) null else vitalNotes.optString(k).takeIf { it.isNotBlank() }

            // Vitals. Blood pressure is two rows (systolic, diastolic) per position.
            fun vital(type: String, value: Double, unit: String?, position: String? = null, site: String? = null, qualifier: String? = null) {
                d.execSQL(
                    """INSERT INTO vital_sign (visit_id, vital_type, value_num, unit, position, site, qualifier, measured_at)
                       VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                    arrayOf<Any?>(visitId, type, value, unit, position, site, qualifier, now),
                )
            }
            for (pos in listOf("sitting", "standing")) {
                val bp = finalValue("vitals.bp_$pos") ?: continue
                val m = Regex("""(\d{2,3})\s*/\s*(\d{2,3})""").find(bp) ?: continue
                vital("bp_systolic", m.groupValues[1].toDouble(), "mmHg", pos, vnote("bp_$pos"))
                vital("bp_diastolic", m.groupValues[2].toDouble(), "mmHg", pos, vnote("bp_$pos"))
            }
            val simple = listOf(
                Triple("heart_rate", "heart_rate", "bpm"), Triple("resp_rate", "resp_rate", "/min"),
                Triple("temp_f", "temp", "F"), Triple("spo2", "spo2", "%"), Triple("weight_lb", "weight", "lb"),
                Triple("blood_glucose", "blood_glucose", "mg/dL"), Triple("pain_score", "pain_score", "0-10"),
            )
            for ((key, type, unit) in simple) {
                val v = firstNumber(finalValue("vitals.$key")) ?: continue
                val qualifier = when (key) {
                    "spo2" -> listOfNotNull(finalValue("vitals.oxygen"), vnote(key)).joinToString(", ").ifBlank { null }
                    else -> vnote(key)
                }
                val site = if (key == "pain_score") finalValue("vitals.pain_location") else null
                vital(type, v, unit, site = site, qualifier = qualifier)
            }

            // Body systems.
            for ((sys, _) in BODY_SYSTEMS) {
                val text = finalValue("assessment.$sys") ?: continue
                // The AI's red flag stands unless the nurse replaced the text (then it was judged on other words).
                val edit = edits["assessment.$sys"]
                val abnormal = "assessment.$sys" in abnormalSet && (edit == null || edit.confirmed)
                d.execSQL(
                    "INSERT INTO system_assessment (visit_id, body_system, findings, abnormal) VALUES (?, ?, ?, ?)",
                    arrayOf<Any?>(visitId, sys, text, if (abnormal) 1 else 0),
                )
            }

            // Wound: matched to the patient's open wound at the same place, or added as a new wound.
            val woundLocation = aiValue("wound.location")
            val woundKeys = listOf("length_cm", "width_cm", "depth_cm", "wound_bed", "exudate", "periwound", "odor_infection", "treatment", "closure")
            if (woundLocation != null || woundKeys.any { finalValue("wound.$it") != null }) {
                val open = d.rows(
                    "SELECT wound_id, location FROM wound WHERE patient_id = ? AND healed_date IS NULL ORDER BY wound_number",
                    chart.visit.patientId,
                ) { it.long("wound_id") to (it.str("location") ?: "") }
                val woundId = open.firstOrNull { (_, loc) ->
                    woundLocation != null && DraftChart.sharesWord(loc, woundLocation)
                }?.first ?: (if (open.size == 1 && woundLocation == null) open.first().first else null) ?: run {
                    val next = d.rows("SELECT COALESCE(MAX(wound_number), 0) + 1 AS n FROM wound WHERE patient_id = ?", chart.visit.patientId) {
                        it.int("n")
                    }.first()
                    val type = if (woundLocation != null && Regex("incision|surgical", RegexOption.IGNORE_CASE).containsMatchIn(woundLocation)) {
                        "surgical"
                    } else "wound"
                    d.execSQL(
                        "INSERT INTO wound (patient_id, wound_number, wound_type, location, identified_date) VALUES (?, ?, ?, ?, ?)",
                        arrayOf<Any?>(chart.visit.patientId, next, type, woundLocation ?: "unspecified", chart.visit.visitDate),
                    )
                    d.rows("SELECT last_insert_rowid() AS id") { it.long("id") }.first()
                }
                // The wound table has no closure column: it's kept with the wound bed.
                val bed = listOfNotNull(finalValue("wound.wound_bed"), finalValue("wound.closure")?.let { "Closure: $it" })
                    .joinToString("; ").ifBlank { null }
                d.execSQL(
                    """INSERT INTO wound_assessment (wound_id, visit_id, length_cm, width_cm, depth_cm, wound_bed, exudate,
                         periwound, odor_infection, treatment) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                    arrayOf<Any?>(
                        woundId, visitId, firstNumber(finalValue("wound.length_cm")), firstNumber(finalValue("wound.width_cm")),
                        firstNumber(finalValue("wound.depth_cm")), bed, finalValue("wound.exudate"), finalValue("wound.periwound"),
                        finalValue("wound.odor_infection"), finalValue("wound.treatment"),
                    ),
                )
            }

            // Medications: matched to her list; one she isn't on the list for is added so the review is kept.
            val medList = d.rows("SELECT medication_id, name FROM medication WHERE patient_id = ? AND end_date IS NULL", chart.visit.patientId) {
                it.long("medication_id") to (it.str("name") ?: "")
            }
            for (m in chart.meds) {
                val status = m.status?.takeIf { it in setOf("taking", "not_taking", "partial", "prn", "discrepancy") } ?: continue
                val medId = medList.firstOrNull { it.second.equals(m.name, ignoreCase = true) }?.first
                    ?: medList.firstOrNull {
                        it.second.substringBefore(' ').equals(m.name.substringBefore(' '), ignoreCase = true)
                    }?.first
                    ?: run {
                        d.execSQL(
                            """INSERT INTO medication (patient_id, name, dose, route, frequency, is_prn, start_date)
                               VALUES (?, ?, 'not on list', 'unknown', 'as reported', 0, ?)""",
                            arrayOf<Any?>(chart.visit.patientId, m.name, chart.visit.visitDate),
                        )
                        d.rows("SELECT last_insert_rowid() AS id") { it.long("id") }.first()
                    }
                val note = listOfNotNull(m.saidAs?.let { "Said as \"$it\"" }, m.note).joinToString("; ").ifBlank { null }
                d.execSQL(
                    "INSERT OR REPLACE INTO med_reconciliation (visit_id, medication_id, status, note) VALUES (?, ?, ?, ?)",
                    arrayOf<Any?>(visitId, medId, status, note),
                )
            }

            // Teaching (needs both who and what).
            val taughtTo = finalValue("teaching.taught_to")
            val topics = finalValue("teaching.topics")
            if (taughtTo != null && topics != null) {
                d.execSQL(
                    "INSERT INTO teaching (visit_id, taught_to, topics, teach_back) VALUES (?, ?, ?, ?)",
                    arrayOf<Any?>(visitId, taughtTo, topics, finalValue("teaching.teach_back")),
                )
            }
            finalValue("home_safety")?.let {
                d.execSQL(
                    "INSERT INTO home_safety_item (visit_id, item, in_place, note) VALUES (?, 'nurse_note', 0, ?)",
                    arrayOf<Any?>(visitId, it),
                )
            }

            // Physician requests are kept as proposals, never orders (the message is sent separately).
            val orderStatus = if (msgRow(visitId)?.status == "sent") "sent" else "draft"
            for (rec in chart.recommendations) {
                d.execSQL(
                    "INSERT INTO proposed_order (visit_id, item, details, rationale, missing_details, status) VALUES (?, ?, ?, ?, ?, ?)",
                    arrayOf<Any?>(visitId, rec.item, rec.details, rec.rationale, rec.missing.joinToString(", ").ifBlank { null }, orderStatus),
                )
            }
            val id = group("identity")
            d.execSQL(
                "INSERT INTO identity_check (visit_id, name_said, dob_said, member_said, result, checked_at) VALUES (?, ?, ?, ?, 'verified', ?)",
                arrayOf<Any?>(visitId, aiValue("identity.name"), aiValue("identity.dob"), typedMemberNumber(visitId) ?: aiValue("identity.member_id"), now),
            )

            // Where each value came from, matching the keys the signed chart shows its blue dots by.
            if (noteId != null) {
                d.execSQL("DELETE FROM extracted_field WHERE voice_note_id = ?", arrayOf<Any?>(noteId))
                val target = mapOf(
                    "vitals.bp_sitting" to "vital_sign.bp_sitting", "vitals.bp_standing" to "vital_sign.bp_standing",
                    "vitals.heart_rate" to "vital_sign.heart_rate", "vitals.resp_rate" to "vital_sign.resp_rate",
                    "vitals.temp_f" to "vital_sign.temp", "vitals.spo2" to "vital_sign.spo2",
                    "vitals.weight_lb" to "vital_sign.weight", "vitals.blood_glucose" to "vital_sign.blood_glucose",
                    "vitals.pain_score" to "vital_sign.pain_score", "wound.length_cm" to "wound_assessment.size",
                    "wound.wound_bed" to "wound_assessment.wound_bed", "wound.exudate" to "wound_assessment.exudate",
                    "wound.periwound" to "wound_assessment.periwound", "wound.treatment" to "wound_assessment.treatment",
                ) + BODY_SYSTEMS.associate { (k, _) -> "assessment.$k" to "system_assessment.$k" }
                val paths = (sourcesJson.keys().asSequence().toSet() + edits.keys)
                for (path in paths) {
                    val t = when {
                        path in target -> target.getValue(path)
                        path.startsWith("medications.", ignoreCase = true) ->
                            "med_reconciliation." + path.substringAfter('.').substringBefore(' ').lowercase(Locale.US)
                        else -> path
                    }
                    val e = edits[path]
                    val ai = if (path.startsWith("medications.", ignoreCase = true)) null else aiValue(path)
                    val fin = if (path.startsWith("medications.", ignoreCase = true)) null else finalValue(path)
                    val said = if (sourcesJson.isNull(path)) null else sourcesJson.optString(path).takeIf { it.isNotBlank() }
                    d.execSQL(
                        """INSERT INTO extracted_field (voice_note_id, target_table, target_field, proposed_value, source_text,
                             review_status, final_value, reviewed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                        arrayOf<Any?>(
                            noteId, t.substringBefore('.'), t.substringAfter('.'), ai ?: fin ?: "",
                            said, if (e != null && !e.confirmed) "edited" else "accepted", fin, now,
                        ),
                    )
                }
            }

            finalValue("homebound")?.let {
                d.execSQL("UPDATE visit SET homebound_narrative = ? WHERE visit_id = ?", arrayOf<Any?>(it, visitId))
            }
            d.execSQL(
                "UPDATE visit SET status = 'signed', signed_at = ?, time_out = COALESCE(time_out, ?) WHERE visit_id = ?",
                arrayOf<Any?>(now, now.substringAfter('T').take(5), visitId),
            )

            // Audio retention: deleted at signing. The log is the proof; transcripts are kept.
            val files = audioFiles(visitId)
            d.execSQL(
                """INSERT INTO audio_retention_log (segment_id, deleted_at, reason)
                   SELECT s.segment_id, ?, 'deleted at signing' FROM transcript_segment s
                   JOIN voice_note n ON n.voice_note_id = s.voice_note_id
                   WHERE n.visit_id = ? AND s.audio_uri IS NOT NULL""",
                arrayOf<Any?>(now, visitId),
            )
            d.execSQL(
                """UPDATE transcript_segment SET audio_uri = NULL
                   WHERE voice_note_id IN (SELECT voice_note_id FROM voice_note WHERE visit_id = ?)""",
                arrayOf<Any?>(visitId),
            )
            d.execSQL(
                "UPDATE voice_note SET audio_uri = NULL, delete_after = ?, extraction_status = 'reviewed' WHERE visit_id = ?",
                arrayOf<Any?>(now, visitId),
            )
            d.setTransactionSuccessful()
            // Only after the record is safely written: remove the audio files themselves.
            files.forEach { runCatching { java.io.File(it).delete() } }
            return null
        } catch (e: Exception) {
            return "Signing failed: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            d.endTransaction()
        }
    }

    // ---------- Request review (Phase 5.5) ----------

    /** Which version of the requests the saved review is for. */
    fun reviewFor(visitId: Long): String? =
        db.rows("SELECT review_for FROM chart_draft WHERE visit_id = ?", visitId) { it.str("review_for") }.firstOrNull()

    fun saveReview(visitId: Long, json: String, signature: String) {
        db.execSQL("UPDATE chart_draft SET review_json = ?, review_for = ? WHERE visit_id = ?", arrayOf<Any?>(json, signature, visitId))
    }

    private fun reviewNotes(visitId: Long): Map<String, String> {
        val json = db.rows("SELECT review_json FROM chart_draft WHERE visit_id = ?", visitId) { it.str("review_json") }.firstOrNull()
            ?: return emptyMap()
        return runCatching {
            val o = org.json.JSONObject(json)
            o.keys().asSequence().associateWith { k -> o.getString(k) }
        }.getOrDefault(emptyMap())
    }

    private fun removedRequests(edits: Map<String, NurseEdit>): Set<String> =
        edits.keys.filter { it.startsWith("removed.") }.map { it.removePrefix("removed.").lowercase(Locale.US) }.toSet()

    /** Removed requests by name, for the Removed list and the "please disregard" line. Older rows stored only the key. */
    private fun removedList(edits: Map<String, NurseEdit>): List<RemovedRequest> =
        edits.filterKeys { it.startsWith("removed.") }.entries.sortedBy { it.value.editedAt }.map { (path, e) ->
            val key = path.removePrefix("removed.")
            RemovedRequest(key.lowercase(Locale.US), e.value?.takeUnless { it == "removed" } ?: key)
        }

    /** Takes a request off the list (kept on record, with Undo). Allowed after signing too: it's a withdrawal. */
    fun removeRequest(visitId: Long, key: String, name: String) {
        db.execSQL(
            """INSERT OR REPLACE INTO chart_edit (visit_id, path, value, ai_value, confirmed, edited_by, edited_at)
               VALUES (?, ?, ?, NULL, 0, (SELECT clinician_id FROM visit WHERE visit_id = ?), ?)""",
            arrayOf<Any?>(visitId, "removed.$key", name, visitId, nowIso()),
        )
        messageFollowsList(visitId)
    }

    fun restoreRequest(visitId: Long, key: String) {
        undoEdit(visitId, "removed.$key")
        messageFollowsList(visitId)
    }

    // ---------- Editing and adding requests on their cards (Phase 5.6) ----------

    /**
     * A saved form as the request it makes. Forms from 5.6 (item/details/rationale, no type) still read as Other.
     * A typed drug name that the check questioned marks the request Check.
     */
    private fun requestFrom(json: String?): Recommendation? {
        val o = json?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: return null
        if (!o.has("type")) {
            val item = RequestForm.s(o, "item") ?: return null
            return Recommendation(item, RequestForm.s(o, "details"), RequestForm.s(o, "rationale"), emptyList(), type = RequestForm.OTHER)
        }
        val r = RequestForm.build(o) ?: return null
        val rx = RequestForm.s(o, "rx")
        val q = RequestForm.rxQuestion(RequestForm.s(o, "drug"), rx)
        return r.copy(rx = rx, uncertain = q != null, question = q?.first, suggestion = q?.second)
    }

    private fun shortText(r: Recommendation) = r.item + (r.details?.let { ", $it" } ?: "")

    /** Her edits replace a request (its Check comes only from the drug-name check); requests she added come last. */
    private fun withRequestEdits(base: List<Recommendation>, edits: Map<String, NurseEdit>): List<Recommendation> {
        val edited = base.map { r ->
            val e = edits["request.${r.key}"] ?: return@map r
            val mine = requestFrom(e.value) ?: return@map r
            mine.copy(key = r.key, edited = true, aiText = requestFrom(e.aiValue)?.let { shortText(it) } ?: e.aiValue)
        }
        val added = edits.filterKeys { it.startsWith("added.") }.entries.sortedBy { it.value.editedAt }.mapNotNull { (path, e) ->
            requestFrom(e.value)?.copy(key = path.removePrefix("added."), addedByNurse = true)
        }
        return edited + added
    }

    /** The patient's current medication names, for the drug search and the drug-name check. */
    fun patientMedNames(visitId: Long): List<String> =
        db.rows(
            """SELECT DISTINCT m.name FROM medication m JOIN episode e ON e.patient_id = m.patient_id
               JOIN visit v ON v.episode_id = e.episode_id WHERE v.visit_id = ? AND m.end_date IS NULL""",
            visitId,
        ) { it.str("name") }.filterNotNull()

    /** A typed drug name not on either list is checked with RxNorm (network: call off the main thread). */
    private fun withDrugCheck(visitId: Long, form: org.json.JSONObject): org.json.JSONObject {
        if (RequestForm.s(form, "type") != RequestForm.MED) return form.apply { remove("rx") }
        val drug = RequestForm.s(form, "drug") ?: return form
        if (RequestForm.s(form, "rx") == "confirmed") return form
        val rx = if (RequestForm.drugKnown(drug, patientMedNames(visitId))) "list" else RxNorm.check(drug)
        // A real drug: its route must be one it comes in ("by mouth" for enoxaparin is caught here).
        val route = RequestForm.s(form, "route")
        if ((rx == "list" || rx == "ok") && route != null) {
            RxNorm.routes(drug)?.let { valid -> if (route !in valid) return form.put("rx", "route:" + valid.joinToString(", ")) }
        }
        return form.put("rx", rx)
    }

    /** Saves a request form: a change to request [r], or a new request when [r] is null. Checks the drug name first. */
    fun saveRequestForm(visitId: Long, r: Recommendation?, form: org.json.JSONObject) {
        val checked = withDrugCheck(visitId, form)
        if (RequestForm.build(checked) == null) return
        when {
            r == null -> saveEdit(visitId, "added.n${System.currentTimeMillis()}", checked.toString(), null)
            r.addedByNurse -> saveEdit(visitId, "added.${r.key}", checked.toString(), null)
            else -> {
                val path = "request.${r.key}"
                // What the AI had, kept from the first edit, for "AI charted" and Undo edit.
                val ai = edits(visitId)[path]?.aiValue ?: shortText(r)
                saveEdit(visitId, path, checked.toString(), ai)
            }
        }
        messageFollowsList(visitId)
    }

    /** "Did you mean": puts the suggested name in and accepts it. */
    fun useSuggestion(visitId: Long, r: Recommendation) {
        val name = r.suggestion ?: return
        val form = r.form?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: return
        saveRequestForm(visitId, r, form.put("drug", name))
    }

    /** "Looks right" on a questioned drug name: she knows the name; no more checks. */
    fun confirmDrug(visitId: Long, r: Recommendation) {
        val form = r.form?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: return
        form.put("rx", "confirmed")
        val path = if (r.addedByNurse) "added.${r.key}" else "request.${r.key}"
        saveEdit(visitId, path, form.toString(), edits(visitId)[path]?.aiValue)
        messageFollowsList(visitId)
    }

    /** Retries drug names that couldn't be checked for lack of a connection. */
    fun recheckDrugs(visitId: Long) {
        edits(visitId).filterKeys { it.startsWith("request.") || it.startsWith("added.") }.forEach { (path, e) ->
            val form = e.value?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: return@forEach
            if (RequestForm.s(form, "rx") != "offline") return@forEach
            val checked = withDrugCheck(visitId, form)
            if (RequestForm.s(checked, "rx") != "offline") saveEdit(visitId, path, checked.toString(), e.aiValue)
        }
    }

    /** Puts the request back the way the AI charted it. */
    fun undoRequestEdit(visitId: Long, key: String) {
        undoEdit(visitId, "request.$key")
        messageFollowsList(visitId)
    }

    /**
     * The request list changed (removed, withdrawn, restored). If the stored message holds no unchecked edits of hers,
     * drop it so the message is rebuilt from the list (with "please disregard" for a withdrawal). If it does, keep
     * her text and show the Rebuild notice instead.
     */
    private fun messageFollowsList(visitId: Long) {
        val row = msgRow(visitId) ?: return
        val text = row.draftText ?: return
        if (row.baseText == null || text == row.baseText) {
            setMsg(visitId, mapOf("draft_text" to null, "base_text" to null, "ai_built" to null))
        } else {
            setMsg(visitId, mapOf("ai_built" to ""))   // differs from any real draft, so "Rebuild" shows
        }
    }

    // ---------- The message to the physician (Phase 5.3) ----------

    private data class MsgRow(
        val id: Long, val draftText: String?, val baseText: String?, val aiBuilt: String?,
        val recsJson: String?, val status: String, val sentAt: String?,
    )

    private fun msgRow(visitId: Long): MsgRow? =
        db.rows(
            """SELECT physician_message_id, draft_text, base_text, ai_built, recs_json, status, sent_at
               FROM physician_message WHERE visit_id = ? ORDER BY physician_message_id DESC LIMIT 1""",
            visitId,
        ) {
            MsgRow(
                it.long("physician_message_id"), it.str("draft_text"), it.str("base_text"), it.str("ai_built"),
                it.str("recs_json"), it.str("status") ?: "draft", it.str("sent_at"),
            )
        }.firstOrNull()

    /** Sets columns on the visit's message row, creating it on first use. */
    private fun setMsg(visitId: Long, values: Map<String, Any?>) {
        val row = msgRow(visitId)
        val all = values + ("updated_at" to nowIso())
        if (row == null) {
            val cols = listOf("visit_id", "physician_id") + all.keys
            db.execSQL(
                "INSERT INTO physician_message (${cols.joinToString(", ")}) VALUES (" +
                    "?, (SELECT p.primary_physician_id FROM visit v JOIN episode e ON e.episode_id = v.episode_id " +
                    "JOIN patient p ON p.patient_id = e.patient_id WHERE v.visit_id = ?)" +
                    all.keys.joinToString("") { ", ?" } + ")",
                (listOf<Any?>(visitId, visitId) + all.values).toTypedArray(),
            )
        } else {
            db.execSQL(
                "UPDATE physician_message SET ${all.keys.joinToString(", ") { "$it = ?" }} WHERE physician_message_id = ?",
                (all.values.toList() + row.id).toTypedArray(),
            )
        }
    }

    private fun nurseName(visitId: Long): String? =
        db.rows(
            """SELECT c.full_name, c.credential FROM visit v JOIN clinician c ON c.clinician_id = v.clinician_id
               WHERE v.visit_id = ?""",
            visitId,
        ) { listOfNotNull(it.str("full_name"), it.str("credential")).joinToString(", ") }.firstOrNull()

    fun messageView(visitId: Long, c: ChartData): MessageView? {
        val row = msgRow(visitId)
        if (c.recommendations.isEmpty() && row == null) return null
        val nurse = nurseName(visitId)
        val physician = c.header.physician ?: "the physician"
        val sentText = db.rows("SELECT sent_text FROM physician_message WHERE physician_message_id = ?", row?.id ?: -1) {
            it.str("sent_text")
        }.firstOrNull()
        // Requests the physician already saw in a sent message, then removed: the next message says so.
        val withdrawn = c.removedRequests.map { it.name }.filter { sentText?.contains(it, ignoreCase = true) == true }
        if (c.recommendations.isEmpty() && withdrawn.isEmpty() && row == null) return null
        // After a message was sent, the next one is a follow-up: say when the first went, and what's new.
        val previous = row?.sentAt?.takeIf { sentText != null }
        fun added(recs: List<Recommendation>) =
            if (sentText == null) emptyList() else recs.map { it.item }.filterNot { sentText.contains(it, ignoreCase = true) }
        fun build(recs: List<Recommendation>) = PhysicianMessage.build(
            c.header.physician, c.header, c.visit.visitDate, recs, nurse, withdrawn, previous, added(recs),
        )
        val template = build(c.recommendations)
        val aiBuilt = c.aiRecommendations?.let { build(it) } ?: template
        val text = row?.draftText ?: template
        return MessageView(
            text = text,
            base = row?.baseText ?: template,
            aiBuilt = aiBuilt,
            // Sent, then the requests changed (e.g. one withdrawn): it's a new draft to send.
            status = if (row?.status == "sent" && sentText != null && text != sentText) "draft" else row?.status ?: "draft",
            sentAt = row?.sentAt,
            // She edited the message (or confirmed changes), then dictated more requests: offer to rebuild it.
            stale = row?.aiBuilt != null && c.aiRecommendations != null && aiBuilt != row.aiBuilt,
            physician = physician,
        )
    }

    /** Saves her typing. Editing after copying or sending makes it a draft again. */
    fun saveMessageText(visitId: Long, text: String, aiBuilt: String) {
        val row = msgRow(visitId)
        setMsg(visitId, mapOf("draft_text" to text, "ai_built" to (row?.aiBuilt ?: aiBuilt), "status" to "draft"))
    }

    /** Update & Copy confirmed: the message's requests become the visit's requests. */
    fun confirmMessage(visitId: Long, text: String, recs: List<Recommendation>, summary: String, aiBuilt: String) {
        val row = msgRow(visitId)
        val earlier = db.rows("SELECT amendments FROM physician_message WHERE physician_message_id = ?", row?.id ?: -1) {
            it.str("amendments")
        }.firstOrNull()
        setMsg(
            visitId,
            mapOf(
                "draft_text" to text, "base_text" to text, "recs_json" to PhysicianMessage.toJson(recs),
                "ai_built" to (row?.aiBuilt ?: aiBuilt), "status" to "copied", "drafted_text" to text,
                "amendments" to listOfNotNull(earlier, "${nowIso()} $summary").joinToString("\n"),
            ),
        )
        // The confirmed list already holds her card edits and added requests, so those edits are folded in.
        db.execSQL(
            "DELETE FROM chart_edit WHERE visit_id = ? AND (path LIKE 'request.%' OR path LIKE 'added.%')",
            arrayOf<Any?>(visitId),
        )
        // After signing, the saved proposals follow the message.
        val signed = db.rows("SELECT status FROM visit WHERE visit_id = ?", visitId) { it.str("status") }.firstOrNull() == "signed"
        if (signed) {
            db.execSQL("DELETE FROM proposed_order WHERE visit_id = ?", arrayOf<Any?>(visitId))
            recs.forEach { r ->
                db.execSQL(
                    "INSERT INTO proposed_order (visit_id, item, details, rationale, missing_details, status) VALUES (?, ?, ?, ?, ?, 'draft')",
                    arrayOf<Any?>(visitId, r.item, r.details, r.rationale, r.missing.joinToString(", ").ifBlank { null }),
                )
            }
        }
    }

    /** Copied or shared without changes to the requests. */
    fun markCopied(visitId: Long, text: String) {
        setMsg(visitId, mapOf("draft_text" to text, "base_text" to text, "drafted_text" to text, "status" to "copied"))
    }

    /** She pressed Send in Teams: the record of exactly what was sent, and when. */
    fun markSent(visitId: Long, text: String) {
        setMsg(visitId, mapOf("sent_text" to text, "sent_at" to nowIso(), "status" to "sent"))
        db.execSQL("UPDATE proposed_order SET status = 'sent' WHERE visit_id = ? AND status = 'draft'", arrayOf<Any?>(visitId))
    }

    /** Starts the message over from the current requests (after new dictation). */
    fun rebuildMessage(visitId: Long) {
        setMsg(visitId, mapOf("draft_text" to null, "base_text" to null, "ai_built" to null, "recs_json" to null, "status" to "draft"))
    }

    // ---------- The nurse's edits (Chart tab) ----------

    fun edits(visitId: Long): Map<String, NurseEdit> =
        db.rows("SELECT path, value, ai_value, confirmed, edited_at FROM chart_edit WHERE visit_id = ?", visitId) {
            it.str("path")!! to NurseEdit(it.str("value"), it.str("ai_value"), it.int("confirmed") == 1, it.str("edited_at") ?: "")
        }.toMap()

    /** Saves the nurse's value for one field, replacing any earlier edit. [aiValue] is what the AI had charted. */
    fun saveEdit(visitId: Long, path: String, value: String?, aiValue: String?, confirmed: Boolean = false) {
        val status = db.rows("SELECT status FROM visit WHERE visit_id = ?", visitId) { it.str("status") }.firstOrNull()
        if (status == null || status == "signed") return
        db.execSQL(
            """INSERT OR REPLACE INTO chart_edit (visit_id, path, value, ai_value, confirmed, edited_by, edited_at)
               VALUES (?, ?, ?, ?, ?, (SELECT clinician_id FROM visit WHERE visit_id = ?), ?)""",
            arrayOf<Any?>(visitId, path, value?.trim()?.ifBlank { null }, aiValue, if (confirmed) 1 else 0, visitId, nowIso()),
        )
    }

    /** Removes the nurse's edit, so the AI's value shows again. */
    fun undoEdit(visitId: Long, path: String) {
        db.execSQL("DELETE FROM chart_edit WHERE visit_id = ? AND path = ?", arrayOf<Any?>(visitId, path))
    }

    /** Words for the speech recognizer to expect on this visit: patient's name, physicians, medications on file. */
    fun biasingWords(visitId: Long): ArrayList<String> {
        val who = db.rows(
            """SELECT p.first_name, p.last_name, p.patient_id FROM visit v JOIN episode e ON e.episode_id = v.episode_id
               JOIN patient p ON p.patient_id = e.patient_id WHERE v.visit_id = ?""",
            visitId,
        ) { Triple(it.str("first_name"), it.str("last_name"), it.long("patient_id")) }.firstOrNull()
            ?: return com.laurio.charting.speech.Biasing.words(null, null, emptyList(), emptyList())
        val meds = db.rows("SELECT name FROM medication WHERE patient_id = ?", who.third) { it.str("name") }.filterNotNull()
        val doctors = db.rows("SELECT full_name FROM clinician WHERE role = 'physician'") { it.str("full_name") }
            .filterNotNull()
            .flatMap { n -> listOf(n, "Dr. " + n.trim().substringAfterLast(' ').removeSuffix(",")) }
        return com.laurio.charting.speech.Biasing.words(who.first, who.second, meds, doctors)
    }

    /** The latest member number typed from the card on the Dictate tab, if any. */
    private fun typedMemberNumber(visitId: Long): String? =
        db.rows(
            """SELECT s.text FROM transcript_segment s JOIN voice_note n ON n.voice_note_id = s.voice_note_id
               WHERE n.visit_id = ? AND s.engine = 'typed' AND s.text LIKE ? ORDER BY s.seq DESC LIMIT 1""",
            visitId, "$TYPED_MEMBER_PREFIX%",
        ) { it.str("text") }.firstOrNull()?.removePrefix(TYPED_MEMBER_PREFIX)?.trim()?.takeIf { it.isNotEmpty() }

    /** Every saved audio file of a visit, so Clear visit (and later, signing) can delete them. */
    fun audioFiles(visitId: Long): List<String> =
        db.rows(
            """SELECT s.audio_uri AS uri FROM transcript_segment s
               JOIN voice_note n ON n.voice_note_id = s.voice_note_id
               WHERE n.visit_id = ? AND s.audio_uri IS NOT NULL
               UNION SELECT audio_uri AS uri FROM voice_note WHERE visit_id = ? AND audio_uri IS NOT NULL""",
            visitId, visitId,
        ) { it.str("uri") }.filterNotNull()

    /**
     * Testing aid: removes a draft visit's dictation and AI chart so a script can be run again from scratch.
     * Refuses a signed visit. Returns true if cleared.
     */
    fun clearVisit(visitId: Long): Boolean {
        val d = db
        d.beginTransaction()
        try {
            val status = d.rows("SELECT status FROM visit WHERE visit_id = ?", visitId) { it.str("status") }.firstOrNull()
            if (status == null || status == "signed") return false
            val notes = "(SELECT voice_note_id FROM voice_note WHERE visit_id = ?)"
            val segs = "(SELECT segment_id FROM transcript_segment WHERE voice_note_id IN $notes)"
            d.execSQL("DELETE FROM extracted_field WHERE voice_note_id IN $notes", arrayOf<Any?>(visitId))
            d.execSQL("DELETE FROM audio_retention_log WHERE segment_id IN $segs", arrayOf<Any?>(visitId))
            d.execSQL("DELETE FROM transcript_segment WHERE voice_note_id IN $notes", arrayOf<Any?>(visitId))
            d.execSQL("DELETE FROM voice_note WHERE visit_id = ?", arrayOf<Any?>(visitId))
            d.execSQL("DELETE FROM chart_draft WHERE visit_id = ?", arrayOf<Any?>(visitId))
            d.execSQL("DELETE FROM chart_edit WHERE visit_id = ?", arrayOf<Any?>(visitId))
            d.execSQL("DELETE FROM physician_message WHERE visit_id = ?", arrayOf<Any?>(visitId))
            d.setTransactionSuccessful()
            return true
        } finally {
            d.endTransaction()
        }
    }

    /** Saves the AI's latest chart for the visit, replacing the previous one. */
    fun saveDraft(visitId: Long, chartJson: String, model: String) {
        val d = db
        d.beginTransaction()
        try {
            d.execSQL(
                // Upsert, so the request review saved beside the draft survives a new chart.
                """INSERT INTO chart_draft (visit_id, chart_json, model, updated_at) VALUES (?, ?, ?, ?)
                   ON CONFLICT(visit_id) DO UPDATE SET chart_json = excluded.chart_json, model = excluded.model,
                     updated_at = excluded.updated_at""",
                arrayOf<Any?>(visitId, chartJson, model, nowIso()),
            )
            d.execSQL("UPDATE voice_note SET extraction_status = 'done' WHERE visit_id = ?", arrayOf<Any?>(visitId))
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    private fun header(patientId: Long): PatientHeader {
        val allergies = db.rows("SELECT substance, reaction FROM allergy WHERE patient_id = ?", patientId) {
            val r = it.str("reaction")
            if (r.isNullOrBlank()) it.str("substance")!! else "${it.str("substance")} (${r.lowercase()})"
        }
        val dx = db.rows(
            "SELECT icd10_code, description FROM diagnosis WHERE patient_id = ? ORDER BY is_primary DESC, diagnosis_id",
            patientId,
        ) { r -> r.str("description") + (r.str("icd10_code")?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") }
        return db.rows(
            """SELECT p.*, c.full_name AS physician FROM patient p
               LEFT JOIN clinician c ON c.clinician_id = p.primary_physician_id
               WHERE p.patient_id = ?""",
            patientId,
        ) {
            PatientHeader(
                name = "${it.str("first_name")} ${it.str("last_name")}",
                firstName = it.str("first_name") ?: "",
                lastName = it.str("last_name") ?: "",
                dobIso = it.str("dob") ?: "",
                dob = fmtDate(it.str("dob")),
                mrn = it.str("mrn") ?: "",
                memberId = it.str("member_id"),
                codeStatus = it.str("code_status"),
                livingSituation = it.str("living_situation"),
                physician = it.str("physician")?.let { name -> "Dr. $name" },
                allergies = allergies,
                diagnoses = dx,
            )
        }.first()
    }

    private data class Vital(val type: String, val value: Double, val unit: String?, val position: String?,
                             val site: String?, val qualifier: String?)

    private fun vitals(visitId: Long): List<ChartField> {
        val rows = db.rows(
            "SELECT vital_type, value_num, unit, position, site, qualifier FROM vital_sign WHERE visit_id = ? ORDER BY vital_id",
            visitId,
        ) { Vital(it.str("vital_type")!!, it.dbl("value_num"), it.str("unit"), it.str("position"), it.str("site"), it.str("qualifier")) }

        fun one(type: String) = rows.lastOrNull { it.type == type } // later rows win (corrections)
        fun bp(position: String): ChartField {
            val sys = rows.lastOrNull { it.type == "bp_systolic" && (it.position ?: "sitting") == position }
            val dia = rows.lastOrNull { it.type == "bp_diastolic" && (it.position ?: "sitting") == position }
            val value = if (sys != null && dia != null) "${num(sys.value)}/${num(dia.value)} mmHg" else null
            return ChartField("BP $position", value, note = sys?.site, sourceKey = "vital_sign.bp_$position")
        }
        fun simple(type: String, label: String, unitOverride: String? = null): ChartField {
            val v = one(type)
            val unit = unitOverride ?: v?.unit
            val value = v?.let { if (unit.isNullOrBlank()) num(it.value) else "${num(it.value)} $unit" }
            val note = listOfNotNull(v?.site, v?.qualifier).joinToString(", ").ifBlank { null }
            return ChartField(label, value, note = note, sourceKey = "vital_sign.$type")
        }

        val weightChange = db.rows("SELECT change_lb FROM v_weight_trend WHERE visit_id = ?", visitId) {
            it.dblOrNull("change_lb")
        }.firstOrNull()
        val weight = simple("weight", "Weight").let { f ->
            if (weightChange == null) f
            else f.copy(
                note = String.format(Locale.US, "%+.1f lb since last visit", weightChange),
                abnormal = weightChange >= 2.0,   // the 2 lb rule from the teaching
            )
        }

        return listOf(
            bp("sitting"),
            bp("standing"),
            simple("heart_rate", "Heart rate"),
            simple("resp_rate", "Resp rate"),
            simple("temp", "Temp", unitOverride = "°F"),
            simple("spo2", "SpO₂"),
            weight,
            simple("blood_glucose", "Glucose"),
            simple("pain_score", "Pain", unitOverride = "/10"),
        )
    }

    private fun assessment(visitId: Long): List<ChartField> {
        val found = db.rows("SELECT body_system, findings, abnormal FROM system_assessment WHERE visit_id = ?", visitId) {
            it.str("body_system")!! to Pair(it.str("findings"), it.int("abnormal") == 1)
        }.toMap()
        return BODY_SYSTEMS.map { (key, label) ->
            val f = found[key]
            ChartField(label, f?.first, abnormal = f?.second == true, sourceKey = "system_assessment.$key")
        }
    }

    private fun scores(visitId: Long): List<ChartField> =
        db.rows("SELECT instrument, score, interpretation FROM assessment_score WHERE visit_id = ?", visitId) {
            ChartField(it.str("instrument")!!, it.int("score").toString(), note = it.str("interpretation"))
        }

    private fun wounds(visitId: Long, visitDate: String): List<WoundView> =
        db.rows(
            """SELECT w.wound_id, w.wound_number, w.wound_type, w.location, wa.*
               FROM wound_assessment wa JOIN wound w ON w.wound_id = wa.wound_id
               WHERE wa.visit_id = ? ORDER BY w.wound_number""",
            visitId,
        ) { c ->
            val woundId = c.long("wound_id")
            val l = c.dblOrNull("length_cm"); val w = c.dblOrNull("width_cm"); val d = c.dblOrNull("depth_cm")
            val size = if (l != null && w != null) listOfNotNull(l, w, d).joinToString(" × ") { num(it) } + " cm" else null
            val title = "Wound #${c.int("wound_number")}: ${c.str("wound_type")}, ${c.str("location")}"
            Triple(woundId, title, listOf(
                ChartField("Size (L × W × D)", size, sourceKey = "wound_assessment.size"),
                ChartField("Wound bed", c.str("wound_bed"), sourceKey = "wound_assessment.wound_bed"),
                ChartField("Drainage", c.str("exudate"), sourceKey = "wound_assessment.exudate"),
                ChartField("Periwound", c.str("periwound"), sourceKey = "wound_assessment.periwound"),
                ChartField("Odor / infection", c.str("odor_infection")),
                ChartField("Treatment", c.str("treatment"), sourceKey = "wound_assessment.treatment"),
                ChartField("Next dressing change", c.str("next_dressing_change")?.let { fmtDate(it) }),
            ))
        }.map { (woundId, title, fields) ->
            val prev = db.rows(
                """SELECT wa.length_cm, wa.width_cm, wa.depth_cm, v.visit_date
                   FROM wound_assessment wa JOIN visit v ON v.visit_id = wa.visit_id
                   WHERE wa.wound_id = ? AND v.visit_date < ? ORDER BY v.visit_date DESC LIMIT 1""",
                woundId, visitDate,
            ) { c ->
                val dims = listOfNotNull(c.dblOrNull("length_cm"), c.dblOrNull("width_cm"), c.dblOrNull("depth_cm"))
                "Previous (${fmtDate(c.str("visit_date"))}): ${dims.joinToString(" × ") { num(it) }} cm"
            }.firstOrNull()
            WoundView(title, fields, prev)
        }

    private fun meds(patientId: Long, visitId: Long): List<MedView> =
        db.rows(
            """SELECT m.name, m.dose, m.route, m.frequency, r.status, r.note
               FROM medication m
               LEFT JOIN med_reconciliation r ON r.medication_id = m.medication_id AND r.visit_id = ?
               WHERE m.patient_id = ? AND m.end_date IS NULL
               ORDER BY m.is_prn, m.medication_id""",
            visitId, patientId,
        ) {
            val name = it.str("name")!!
            MedView(
                name = name,
                sig = "${it.str("dose")} ${it.str("route")} ${it.str("frequency")}",
                status = it.str("status"),
                note = it.str("note"),
                sourceKey = "med_reconciliation." + name.substringBefore(' ').lowercase(),
            )
        }

    private fun teaching(visitId: Long): List<ChartField> =
        db.rows("SELECT taught_to, topics, teach_back, needs_reinforcement FROM teaching WHERE visit_id = ?", visitId) {
            listOf(
                ChartField("Taught to", it.str("taught_to")),
                ChartField("Topics", it.str("topics")),
                ChartField("Teach-back", it.str("teach_back"), abnormal = it.int("needs_reinforcement") == 1,
                    note = if (it.int("needs_reinforcement") == 1) "Needs reinforcement" else null),
            )
        }.firstOrNull() ?: emptyList()

    private fun coordination(visitId: Long): List<ChartField> {
        val calls = db.rows(
            "SELECT occurred_at, contact_with, summary FROM care_coordination WHERE visit_id = ? ORDER BY occurred_at",
            visitId,
        ) { ChartField("${fmtTime(it.str("occurred_at"))} ${it.str("contact_with")}", it.str("summary")) }
        val orders = db.rows(
            """SELECT o.order_text, o.read_back_verified, c.full_name FROM new_order o
               LEFT JOIN clinician c ON c.clinician_id = o.ordered_by_id WHERE o.visit_id = ?""",
            visitId,
        ) {
            ChartField(
                "New order" + (it.str("full_name")?.let { n -> " (Dr. $n)" } ?: ""),
                it.str("order_text"),
                note = if (it.int("read_back_verified") == 1) "Read back and verified" else null,
            )
        }
        return calls + orders
    }

    /** Dictation sources for this visit's charted values. Rejected and superseded values are left out. */
    private fun sources(visitId: Long): Map<String, SourceInfo> =
        db.rows(
            """SELECT f.target_table, f.target_field, f.source_text, f.confidence, f.review_status
               FROM extracted_field f JOIN voice_note n ON n.voice_note_id = f.voice_note_id
               WHERE n.visit_id = ? AND f.review_status <> 'rejected' AND f.superseded_by_id IS NULL
                 AND f.source_text IS NOT NULL""",
            visitId,
        ) {
            "${it.str("target_table")}.${it.str("target_field")}" to
                SourceInfo(it.str("source_text")!!, it.dblOrNull("confidence"), "Nurse review: " + it.str("review_status")!!)
        }.toMap()

    // ---------- Import from Epic (SMART on FHIR, sandbox) ----------

    /** The draft visit of a patient already imported from this Epic patient, if any. */
    fun importedVisit(fhirPatientId: String): Long? =
        db.rows(
            """SELECT v.visit_id FROM fhir_import f
               JOIN episode e ON e.patient_id = f.patient_id
               JOIN visit v ON v.episode_id = e.episode_id
               WHERE f.fhir_patient_id = ?
               ORDER BY v.visit_date DESC, v.visit_id DESC LIMIT 1""",
            fhirPatientId,
        ) { it.long("visit_id") }.firstOrNull()

    /**
     * Creates the patient, problems, medications and allergies exactly as mapped (blanks stay blank),
     * a 60-day episode starting today and a start-of-care visit today. Each row's FHIR resource is kept
     * in fhir_source. Returns the new visit's id.
     */
    fun importEpicPatient(p: com.laurio.charting.epic.PatientImport, fhirServer: String): Long {
        val d = db
        d.beginTransaction()
        try {
            val today = LocalDate.now()
            val now = nowIso()
            fun src(table: String, rowId: Long, r: com.laurio.charting.epic.ImportedRow?, type: String, id: String, json: String) {
                d.execSQL(
                    """INSERT INTO fhir_source (table_name, row_id, resource_type, resource_id, resource_json, imported_at)
                       VALUES (?, ?, ?, ?, ?, ?)""",
                    arrayOf<Any?>(table, rowId, r?.resourceType ?: type, r?.resourceId ?: id, r?.json ?: json, now),
                )
            }
            fun lastId(): Long = d.rows("SELECT last_insert_rowid() AS id") { it.long("id") }.first()

            d.execSQL(
                """INSERT INTO patient (mrn, first_name, last_name, dob, sex, address, phone, preferred_visit_time)
                   VALUES (?, ?, ?, ?, ?, ?, ?, NULL)""",
                arrayOf<Any?>(p.mrn, p.firstName, p.lastName, p.dob ?: "", p.sex, p.address, p.phone),
            )
            val patientId = lastId()
            src("patient", patientId, null, "Patient", p.fhirId, p.patientJson)
            d.execSQL(
                "INSERT INTO fhir_import (patient_id, fhir_server, fhir_patient_id, imported_at) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(patientId, fhirServer, p.fhirId, now),
            )
            p.diagnoses.forEach { x ->
                d.execSQL(
                    "INSERT INTO diagnosis (patient_id, icd10_code, description, is_primary, onset_date) VALUES (?, ?, ?, 0, ?)",
                    arrayOf<Any?>(patientId, x.icd10, x.description, x.onset),
                )
                src("diagnosis", lastId(), x.row, "", "", "")
            }
            p.meds.forEach { m ->
                d.execSQL(
                    """INSERT INTO medication (patient_id, name, dose, route, frequency, is_prn, start_date)
                       VALUES (?, ?, ?, ?, ?, ?, ?)""",
                    arrayOf<Any?>(patientId, m.name, m.dose, m.route, m.frequency, if (m.prn) 1 else 0, m.start),
                )
                src("medication", lastId(), m.row, "", "", "")
            }
            p.allergies.forEach { a ->
                d.execSQL(
                    "INSERT INTO allergy (patient_id, substance, reaction) VALUES (?, ?, ?)",
                    arrayOf<Any?>(patientId, a.substance, a.reaction),
                )
                src("allergy", lastId(), a.row, "", "", "")
            }
            d.execSQL(
                "INSERT INTO episode (patient_id, agency_id, cert_start, cert_end, soc_date) VALUES (?, 1, ?, ?, ?)",
                arrayOf<Any?>(patientId, today.toString(), today.plusDays(59).toString(), today.toString()),
            )
            val episodeId = lastId()
            d.execSQL(
                """INSERT INTO visit (episode_id, clinician_id, visit_date, visit_type, visit_number, status)
                   VALUES (?, 1, ?, 'SOC', 1, 'draft')""",
                arrayOf<Any?>(episodeId, today.toString()),
            )
            val visitId = lastId()
            d.setTransactionSuccessful()
            return visitId
        } finally {
            d.endTransaction()
        }
    }

    companion object {
        /** How the Dictate tab writes a member number typed from the card (see VisitScreen). */
        const val TYPED_MEMBER_PREFIX = "Member number typed from the card:"

        val BODY_SYSTEMS = listOf(
            "cardiovascular" to "Cardiovascular",
            "respiratory" to "Respiratory",
            "neuro_cognitive" to "Neuro / cognitive",
            "gi_nutrition" to "GI / nutrition",
            "gu" to "GU",
            "integumentary" to "Skin",
            "musculoskeletal" to "Musculoskeletal",
            "psychosocial" to "Psychosocial",
        )

        /** "2026-10-01" -> "10/01/2026" */
        fun fmtDate(iso: String?): String {
            if (iso.isNullOrBlank() || iso.length < 10) return iso ?: ""
            return "${iso.substring(5, 7)}/${iso.substring(8, 10)}/${iso.substring(0, 4)}"
        }

        /** "2026-10-01T09:52" or "09:52" -> "9:52 AM" */
        fun fmtTime(value: String?): String {
            if (value.isNullOrBlank()) return ""
            val hm = value.substringAfter('T')
            val h = hm.substringBefore(':').toIntOrNull() ?: return value
            val m = hm.substringAfter(':', "00").take(2)
            val suffix = if (h < 12) "AM" else "PM"
            val h12 = when { h == 0 -> 12; h > 12 -> h - 12; else -> h }
            return "$h12:$m $suffix"
        }

        fun nowIso(): String = java.time.LocalDateTime.now().withNano(0).toString()

        internal fun num(d: Double): String =
            if (d % 1.0 == 0.0) d.toLong().toString() else String.format(Locale.US, "%.1f", d)
    }
}

// ---------- Small cursor helpers ----------

private inline fun <T> SQLiteDatabase.rows(sql: String, vararg args: Any?, map: (Cursor) -> T): List<T> {
    val out = ArrayList<T>()
    rawQuery(sql, args.map { it?.toString() }.toTypedArray()).use { c ->
        while (c.moveToNext()) out.add(map(c))
    }
    return out
}

private fun Cursor.idx(name: String) = getColumnIndexOrThrow(name)
private fun Cursor.str(name: String): String? = idx(name).let { if (isNull(it)) null else getString(it) }
private fun Cursor.long(name: String): Long = getLong(idx(name))
private fun Cursor.longOrNull(name: String): Long? = idx(name).let { if (isNull(it)) null else getLong(it) }
private fun Cursor.int(name: String): Int = getInt(idx(name))
private fun Cursor.intOrNull(name: String): Int? = idx(name).let { if (isNull(it)) null else getInt(it) }
private fun Cursor.dbl(name: String): Double = getDouble(idx(name))
private fun Cursor.dblOrNull(name: String): Double? = idx(name).let { if (isNull(it)) null else getDouble(it) }
