package com.laurio.charting.ai

import com.laurio.charting.data.Repository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

    private val _changes = MutableStateFlow(0L)
    /** Ticks whenever a visit's lines or chart change. */
    val changes: StateFlow<Long> = _changes

    val hasApiKey: Boolean get() = claude.hasKey

    fun isProcessing(visitId: Long): Boolean = visitId in running
    fun error(visitId: Long): String? = errors[visitId]

    /** Adds a line and starts charting. Ignored for a signed visit. */
    fun addLine(visitId: Long, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        scope.launch {
            if (repo.addSegment(visitId, clean)) {
                tick()
                process(visitId)
            }
        }
    }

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
                val input = repo.extractionInput(visitId)
                if (input.lines.isEmpty()) break
                repo.setSegmentStatus(input.segmentIds, "working", unlessStatus = "done")
                tick()
                try {
                    val reply = claude.complete(Extraction.prompt(input.medsOnFile, input.lines))
                    val chart = Extraction.parse(reply)
                    repo.saveDraft(visitId, chart.toString(), claude.model)
                    repo.setSegmentStatus(input.segmentIds, "done")
                } catch (e: ClaudeClient.ApiException) {
                    errors[visitId] = e.userMessage
                    repo.setSegmentStatus(input.segmentIds, "failed", unlessStatus = "done")
                } catch (e: Exception) {
                    errors[visitId] = "The chart couldn't be updated. Tap Retry."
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

    private fun tick() {
        _changes.value = _changes.value + 1
    }
}
