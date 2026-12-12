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
        ) { it.toVisitSummary() }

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
        return VisitBundle(chart, segments(visitId), updated)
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
            other = emptyList(),
            coordination = coordination(visitId),
            corrections = emptyList(),
            recommendations = emptyList(),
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

        val p = DraftChart.parts(json, lastWeight, previousWound, edits(visit.visitId))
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
            recommendations = p.recommendations,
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
                "INSERT OR REPLACE INTO chart_draft (visit_id, chart_json, model, updated_at) VALUES (?, ?, ?, ?)",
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
        ) { "${it.str("description")} (${it.str("icd10_code")})" }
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
