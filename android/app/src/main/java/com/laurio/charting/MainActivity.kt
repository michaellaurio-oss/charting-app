package com.laurio.charting

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.laurio.charting.ui.ChartingTheme
import com.laurio.charting.ui.EpicImportScreen
import com.laurio.charting.ui.TodayScreen
import com.laurio.charting.ui.VisitScreen

class MainActivity : ComponentActivity() {
    /** Epic's sign-in redirect (com.laurio.charting://epic-callback?code=...), waiting for the import screen. */
    private var epicRedirect by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        takeRedirect(intent)
        val app = application as ChartingApp
        setContent {
            ChartingTheme {
                AppRoot(app, epicRedirect) { epicRedirect = null }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeRedirect(intent)
    }

    private fun takeRedirect(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "com.laurio.charting" && data.host == "epic-callback") epicRedirect = data
    }
}

/** Today's visits, one visit, or Import from Epic. Back returns to the list. */
@Composable
private fun AppRoot(app: ChartingApp, epicRedirect: Uri?, onRedirectHandled: () -> Unit) {
    var openVisitId by rememberSaveable { mutableStateOf<Long?>(null) }
    var importing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(epicRedirect) { if (epicRedirect != null) { importing = true; openVisitId = null } }

    val visitId = openVisitId
    when {
        importing -> {
            BackHandler { importing = false }
            EpicImportScreen(
                epic = app.epic,
                repo = app.repository,
                redirect = epicRedirect,
                onRedirectHandled = onRedirectHandled,
                onOpenVisit = { importing = false; openVisitId = it },
                onBack = { importing = false },
            )
        }
        visitId == null -> TodayScreen(
            repo = app.repository,
            onOpenVisit = { openVisitId = it },
            onImportFromEpic = { importing = true },
        )
        else -> {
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
}
