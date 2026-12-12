package com.laurio.charting

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.laurio.charting.ui.ChartingTheme
import com.laurio.charting.ui.TodayScreen
import com.laurio.charting.ui.VisitScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ChartingApp
        setContent {
            ChartingTheme {
                AppRoot(app)
            }
        }
    }
}

/** Two screens for Phase 1: Today's visits, and one visit. Back returns to the list. */
@Composable
private fun AppRoot(app: ChartingApp) {
    var openVisitId by rememberSaveable { mutableStateOf<Long?>(null) }
    val visitId = openVisitId
    if (visitId == null) {
        TodayScreen(repo = app.repository, onOpenVisit = { openVisitId = it })
    } else {
        BackHandler { openVisitId = null }
        VisitScreen(
            repo = app.repository,
            engine = app.engine,
            samples = app.samples,
            recorder = app.recorder,
            player = app.player,
            visitId = visitId,
            onBack = { openVisitId = null },
        )
    }
}
