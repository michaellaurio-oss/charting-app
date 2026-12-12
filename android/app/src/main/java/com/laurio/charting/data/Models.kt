package com.laurio.charting.data

/** One row on the Today's visits screen. */
data class VisitSummary(
    val visitId: Long,
    val patientId: Long,
    val patientName: String,
    val visitDate: String,
    val scheduledTime: String?,
    val visitType: String,
    val visitNumber: Int?,
    val status: String,
    val primaryDx: String?,
    val physician: String?,
    val segmentCount: Int,
)

data class TodayData(
    val today: String,
    val todays: List<VisitSummary>,
    /** Unsigned visits from before today that have dictation, so unfinished work never disappears. */
    val unsignedEarlier: List<VisitSummary>,
    val recentSigned: List<VisitSummary>,
)

/** Patient facts shown at the top of a visit. */
data class PatientHeader(
    val name: String,
    val firstName: String,
    val lastName: String,
    val dobIso: String,
    val dob: String,
    val mrn: String,
    val memberId: String?,
    val codeStatus: String?,
    val livingSituation: String?,
    val physician: String?,
    val allergies: List<String>,
    val diagnoses: List<String>,
)

/** Where a charted value came from. */
data class SourceInfo(
    val said: String,
    val confidence: Double?,
    val review: String,
)

/** A labeled chart value. [sourceKey] links to [ChartData.sources] when the value came from dictation. */
data class ChartField(
    val label: String,
    val value: String?,
    val note: String? = null,
    val abnormal: Boolean = false,
    val sourceKey: String? = null,
    /** The AI marked it as possibly misheard or ambiguous: shown with a "Check" tag. */
    val uncertain: Boolean = false,
    /** The value without its unit, as stored (what an edit box starts with). */
    val raw: String? = null,
    /** The nurse edited or confirmed it on the Chart tab. */
    val edited: Boolean = false,
)

/** A nurse's edit to one chart value (table chart_edit). */
data class NurseEdit(
    val value: String?,
    val aiValue: String?,
    val confirmed: Boolean,
    val editedAt: String,
)

data class WoundView(
    val title: String,
    val fields: List<ChartField>,
    val previous: String?,
)

data class MedView(
    val name: String,
    val sig: String,
    val status: String?,
    val note: String?,
    val sourceKey: String?,
    /** The name the nurse actually said when it differs from the chart name (Lasix, the oxy). */
    val saidAs: String? = null,
    val abnormal: Boolean = false,
    /** The name heard isn't a real drug name, so the match was a guess by sound (Lent for Lantus). */
    val uncertain: Boolean = false,
)

/** A recommendation the nurse dictated: a proposal needing physician approval, never an order. */
data class Recommendation(
    val item: String,
    val details: String?,
    val rationale: String?,
    val missing: List<String>,
    /** A word in it may have been misheard (e.g. "is needed" for "as needed"), so the nurse should check it. */
    val uncertain: Boolean = false,
)

/** Result of the on-phone identity check (ported from version 1's identityStatus). */
data class IdentityResult(
    val state: State,
    val issues: List<String> = emptyList(),
    val need: List<String> = emptyList(),
    val memberMatched: Boolean = false,
    /** The only mismatch is the member number: likely misheard digits, not the wrong patient. */
    val memberOnly: Boolean = false,
) {
    enum class State { OK, MISMATCH, PENDING }
}

data class ChartData(
    val visit: VisitSummary,
    val header: PatientHeader,
    val signedAt: String?,
    /** True for a visit not signed yet: the chart comes from the AI draft of this visit's dictation. */
    val isDraft: Boolean,
    val vitals: List<ChartField>,
    val assessment: List<ChartField>,
    val scores: List<ChartField>,
    val wounds: List<WoundView>,
    val meds: List<MedView>,
    val teaching: List<ChartField>,
    val other: List<ChartField>,
    val coordination: List<ChartField>,
    val corrections: List<String>,
    val recommendations: List<Recommendation>,
    val identity: IdentityResult?,
    /** Core items not recorded yet (sign checklist). */
    val missingCore: List<String>,
    val sources: Map<String, SourceInfo>,
) {
    /** Values still marked Check (chart fields, medications, requests): each must be confirmed or fixed to sign. */
    val checksLeft: Int
        get() = (vitals + assessment + wounds.flatMap { it.fields } + teaching + other).count { it.uncertain && it.value != null } +
            meds.count { it.uncertain } + recommendations.count { it.uncertain }

    val isEmpty: Boolean
        get() = vitals.all { it.value == null } && assessment.all { it.value == null } &&
            wounds.isEmpty() && meds.none { it.status != null }
}

/** One dictated line on the Dictate tab. */
data class SegmentView(
    val seq: Int,
    val text: String,
    val status: String,      // queued | working | done | failed
    val addedAt: String?,
    val engine: String? = null,   // typed | on_device | cloud
    val audioPath: String? = null,
    val startMs: Long? = null,
    val endMs: Long? = null,
)

/** Where a spoken line came from: the speech engine and, when the audio was saved, its slice of the recording. */
data class LineAudio(
    val engine: String,           // on_device | cloud (transcript_segment.engine)
    val audioPath: String?,       // the visit's WAV file, or null when the phone couldn't save audio
    val startMs: Long?,
    val endMs: Long?,
    /** The recognizer's pieces joined into this line, each with when it ended, for playing part of a line. */
    val pieces: List<Piece>? = null,
) {
    data class Piece(val text: String, val endMs: Long)
}

/** Everything one visit screen shows. */
data class VisitBundle(
    val chart: ChartData,
    val segments: List<SegmentView>,
    val chartUpdatedAt: String? = null,   // when the AI last saved this visit's draft chart
)

/** What the AI needs to chart a visit. */
data class ExtractionInput(
    val visitId: Long,
    val segmentIds: List<Long>,
    val lines: List<String>,
    val medsOnFile: List<String>,
    /** Lets the AI judge "out of range" for this patient (e.g. diabetic glucose targets). */
    val diagnoses: List<String>,
    /** The visit's own date, so "Monday" is counted back from the visit day, not the day of a later Re-chart. */
    val visitDate: String,
)
