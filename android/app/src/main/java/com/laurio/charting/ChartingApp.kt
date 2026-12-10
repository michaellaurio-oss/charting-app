package com.laurio.charting

import android.app.Application
import com.laurio.charting.ai.ClaudeClient
import com.laurio.charting.ai.DictationEngine
import com.laurio.charting.data.ChartingDb
import com.laurio.charting.data.Repository
import com.laurio.charting.data.SampleScripts

class ChartingApp : Application() {
    val repository: Repository by lazy { Repository(ChartingDb(this)) }
    val engine: DictationEngine by lazy { DictationEngine(repository, ClaudeClient()) }
    val samples: SampleScripts by lazy { SampleScripts(this) }
}
