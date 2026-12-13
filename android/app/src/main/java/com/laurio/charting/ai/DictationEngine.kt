package com.laurio.charting.ai

import com.laurio.charting.data.LineAudio
import com.laurio.charting.data.Repository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Turns dictated lines into a chart, the way version 1's processVisit does:
 * after each new line the whole transcript so far goes to Claude, and the reply replaces the visit's draft chart.
 * If a line arrives while a pass is running, one more pass runs right after it.
 *
 * Lives as long as the app, so charting finishes even if the nurse switches tabs or screens.
 * Screens watch [changes] and reload when it ticks.
 */
class DictationEngine(
    private val repo: Repository,
    private val claude: ClaudeClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val rerun: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val errors = ConcurrentHashMap<Long, String>()
    private val errorDetails = ConcurrentHashMap<Long, String>()
    /** Bumped by Clear visit, so a charting pass that started before the clear can't save its result afterwards. */
    private val generation = ConcurrentHashMap<Long, Int>()

    private val _changes = MutableStateFlow(0L)
    /** Ticks whenever a visit's lines or chart change. */
    val changes: StateFlow<Long> = _changes

    val hasApiKey: Boolean get() = claude.hasKey

    fun isProcessing(visitId: Long): Boolean = visitId in running
    fun error(visitId: Long): String? = errors[visitId]
    /** Technical details of the last failure, for the Details button (helps diagnose prompt problems). */
    fun errorDetails(visitId: Long): String? = errorDetails[visitId]

    /** Adds a line (typed, or spoken with [audio]) and starts charting. Ignored for a signed visit. */
    fun addLine(visitId: Long, text: String, audio: LineAudio? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        scope.launch {
            if (repo.addSegment(visitId, clean, audio)) {
                tick()
                process(visitId)
            }
        }
    }

    /** Clears a draft visit's dictation and chart (testing aid). Not while charting is running. */
    fun clearVisit(visitId: Long) {
        synchronized(this) {
            if (visitId in running) return
            generation.merge(visitId, 1) { a, b -> a + b }
            rerun.remove(visitId)
        }
        scope.launch {
            val files = repo.audioFiles(visitId)
            if (repo.clearVisit(visitId)) {
                files.forEach { runCatching { java.io.File(it).delete() } }
                errors.remove(visitId)
                errorDetails.remove(visitId)
                tick()
            }
        }
    }

    /** Runs charting again on the lines already dictated, e.g. after the prompt changes. Also used for Retry. */
    fun retry(visitId: Long) {
        errors.remove(visitId)
        tick()
        scope.launch { process(visitId) }
    }

    private fun process(visitId: Long) {
        synchronized(this) {
            if (visitId in running) {
                rerun.add(visitId)
                return
            }
            running.add(visitId)
        }
        try {
            do {
                rerun.remove(visitId)
                errors.remove(visitId)
                errorDetails.remove(visitId)
                val gen = generation[visitId] ?: 0
                val input = repo.extractionInput(visitId)
                if (input.lines.isEmpty()) break
                repo.setSegmentStatus(input.segmentIds, "working", unlessStatus = "done")
                tick()
                try {
                    val reply = claude.complete(
                        Extraction.prompt(
                            medsOnFile = input.medsOnFile,
                            lines = input.lines,
                            diagnoses = input.diagnoses,
                            visitDate = runCatching { java.time.LocalDate.parse(input.visitDate) }
                                .getOrElse { java.time.LocalDate.now() },
                        ),
                    )
                    val chart = Extraction.parse(reply)
                    // If the visit was cleared while Claude was working, this chart belongs to lines that are gone.
                    if ((generation[visitId] ?: 0) == gen) {
                        repo.saveDraft(visitId, chart.toString(), claude.model)
                        repo.setSegmentStatus(input.segmentIds, "done")
                        reviewRequests(visitId, chart, input)
                    }
                } catch (e: ClaudeClient.ApiException) {
                    errors[visitId] = e.userMessage
                    e.details?.let { errorDetails[visitId] = "Model: ${claude.model}\n" + it }
                    repo.setSegmentStatus(input.segmentIds, "failed", unlessStatus = "done")
                } catch (e: Exception) {
                    errors[visitId] = "The chart couldn't be updated. Tap Retry."
                    errorDetails[visitId] = "Model: ${claude.model}\n" + e.toString()
                    repo.setSegmentStatus(input.segmentIds, "failed", unlessStatus = "done")
                }
                tick()
            } while (visitId in rerun && errors[visitId] == null)
        } finally {
            // A line added just as the loop ended would otherwise wait for a manual Retry.
            val again = synchronized(this) {
                running.remove(visitId)
                visitId in rerun && errors[visitId] == null
            }
            tick()
            if (again) scope.launch { process(visitId) }
        }
    }

    /** Update & Copy: what her edits to the message changed in the requests. Blocking: call off the main thread. */
    fun reconcile(recs: List<com.laurio.charting.data.Recommendation>, original: String, message: String): Reconcile.Result =
        Reconcile.parse(
            Extraction.parse(
                claude.complete(Reconcile.prompt(recs, original, message), maxTokens = 4096),
                requiredKey = "recommendations",
            ),
        )

    /**
     * The focused second look at the physician requests (RequestReview), run only when the requests changed.
     * A failure here never blocks charting: the requests just go without review notes until the next pass.
     */
    private fun reviewRequests(visitId: Long, chart: org.json.JSONObject, input: com.laurio.charting.data.ExtractionInput) {
        val recs = chart.optJSONArray("recommendations")?.let { com.laurio.charting.data.PhysicianMessage.fromArray(it) } ?: emptyList()
        val sig = RequestReview.signature(recs)
        if (repo.reviewFor(visitId) == sig) return
        if (recs.isEmpty()) {
            repo.saveReview(visitId, "{}", sig)
            return
        }
        try {
            val reply = claude.complete(RequestReview.prompt(recs, input.medsOnFile, input.diagnoses), maxTokens = 2048)
            val notes = RequestReview.parse(Extraction.parse(reply, requiredKey = "reviews"), recs)
            repo.saveReview(visitId, org.json.JSONObject(notes as Map<*, *>).toString(), sig)
        } catch (e: Exception) {
            // Leave it unreviewed; the next charting pass tries again.
        }
    }

    /** Tells open screens to reload (e.g. after the nurse edits the chart). */
    fun refresh() = tick()

    private fun tick() {
        _changes.update { it + 1 }   // atomic: two threads ticking at once must not lose a change
    }
}
