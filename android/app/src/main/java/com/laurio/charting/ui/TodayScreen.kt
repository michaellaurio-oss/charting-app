package com.laurio.charting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.laurio.charting.data.Repository
import com.laurio.charting.data.TodayData
import com.laurio.charting.data.VisitSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayScreen(repo: Repository, onOpenVisit: (Long) -> Unit, onImportFromEpic: () -> Unit) {
    val data by produceState<TodayData?>(initialValue = null, repo) {
        value = withContext(Dispatchers.IO) { repo.loadToday() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Home visits", fontWeight = FontWeight.SemiBold)
                        Text(
                            LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                actions = {
                    TextButton(onClick = onImportFromEpic) { Text("Import from Epic", color = Color.White) }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Navy,
                    titleContentColor = Color.White,
                ),
            )
        },
    ) { padding ->
        val d = data
        if (d == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { SectionLabel("Today's visits (${d.todays.size})") }
            if (d.todays.isEmpty()) item { Text("No visits scheduled today.", color = Muted) }
            items(d.todays, key = { it.visitId }) { v -> VisitCard(v, showDate = false) { onOpenVisit(v.visitId) } }

            if (d.unsignedEarlier.isNotEmpty()) {
                item { SectionLabel("Unsigned from earlier days", Modifier.padding(top = 8.dp)) }
                items(d.unsignedEarlier, key = { "u${it.visitId}" }) { v -> VisitCard(v, showDate = true) { onOpenVisit(v.visitId) } }
            }
            if (d.recentSigned.isNotEmpty()) {
                item { SectionLabel("Recent signed visits", Modifier.padding(top = 8.dp)) }
                items(d.recentSigned, key = { "r${it.visitId}" }) { v -> VisitCard(v, showDate = true) { onOpenVisit(v.visitId) } }
            }
            item {
                Text(
                    "Prototype, version 2 (2.0-epic.7). Fictional and Epic sandbox test patients only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, style = MaterialTheme.typography.titleSmall, color = Navy, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun VisitCard(v: VisitSummary, showDate: Boolean, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
            Text(
                text = if (showDate) Repository.fmtDate(v.visitDate).take(5) else Repository.fmtTime(v.scheduledTime),
                style = MaterialTheme.typography.titleSmall,
                color = Navy,
                modifier = Modifier.width(72.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(v.patientName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                v.primaryDx?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Muted) }
                val parts = listOfNotNull(
                    v.visitType + (v.visitNumber?.let { n -> " #$n" } ?: ""),
                    v.physician?.let { "Dr. $it" },
                )
                Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Muted)
                // Under the details, so a long tag never squeezes the diagnosis.
                RequestsChip(v)
            }
            StatusChip(v.status, inProgress = v.segmentCount > 0)
        }
    }
}

/** Whether the physician requests on a visit still need to be sent (a follow-up that's easy to forget). */
@Composable
private fun RequestsChip(v: VisitSummary) {
    if (v.requests == 0) return
    val sent = v.requestsSentAt
    val (label, fg, bg) = if (sent != null) {
        Triple("Requests sent " + Repository.fmtTime(sent), OkGreen, OkGreenBg)
    } else {
        Triple("Requests: not sent", WarnAmber, WarnAmberBg)
    }
    Text(
        label,
        color = fg,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier
            .padding(top = 6.dp)
            .background(bg, RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
fun StatusChip(status: String, inProgress: Boolean = false) {
    val (label, fg, bg) = when {
        status == "signed" -> Triple("Signed", OkGreen, OkGreenBg)
        status == "in_review" -> Triple("In review", Blue, SourceBg)
        inProgress -> Triple("In progress", WarnAmber, WarnAmberBg)
        else -> Triple("Not started", Muted, Color(0xFFF1F2F4))
    }
    Text(
        label,
        color = fg,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier
            .padding(start = 8.dp)
            .background(bg, RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}
