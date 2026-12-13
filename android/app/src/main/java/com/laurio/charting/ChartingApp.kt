package com.laurio.charting

import android.app.Application
import com.laurio.charting.ai.ClaudeClient
import com.laurio.charting.ai.DictationEngine
import com.laurio.charting.data.ChartingDb
import com.laurio.charting.data.Repository
import com.laurio.charting.data.SampleScripts
import com.laurio.charting.epic.EpicClient
import com.laurio.charting.speech.ClipPlayer
import com.laurio.charting.speech.VisitRecorder

class ChartingApp : Application() {
    val repository: Repository by lazy { Repository(ChartingDb(this)) }
    val engine: DictationEngine by lazy { DictationEngine(repository, ClaudeClient()) }
    val samples: SampleScripts by lazy { SampleScripts(this) }
    /** SMART on FHIR sign-in and reads against Epic's sandbox (Import from Epic). */
    val epic: EpicClient by lazy { EpicClient(this) }
    /** One recording at a time; each spoken line goes to the dictation engine like a typed one. */
    val player: ClipPlayer by lazy { ClipPlayer() }
    val recorder: VisitRecorder by lazy {
        VisitRecorder(this) { visitId, text, audio -> engine.addLine(visitId, text, audio) }
    }
}
