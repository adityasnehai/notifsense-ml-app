package com.notifsense.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.notifsense.core.AppStats
import com.notifsense.core.AppStatsEngine
import kotlinx.coroutines.flow.map

@Composable
fun AppDetailScreen(
    appPackage: String,
    onBack: () -> Unit
) {
    val appContext = LocalContext.current.applicationContext
    val appStatsFlow = remember(appContext, appPackage) {
        AppStatsEngine.appStatsFlow(appContext)
            .map { stats -> stats.firstOrNull { it.appPackage == appPackage } }
    }
    val appStats by appStatsFlow
        .collectAsState(initial = null)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedButton(onClick = onBack) {
            Text(text = "Back")
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f)
                            )
                        )
                    )
                    .padding(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "App Intelligence",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = appPackage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        val stats = appStats
        if (stats == null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Text(
                    text = "No app-level data in the last 24 hours.",
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            AppBreakdownCard(stats)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Text(
                    text = appInsight(stats),
                    modifier = Modifier.padding(14.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AppBreakdownCard(stats: AppStats) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Total notifications: ${stats.total}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            DecisionBreakdownRow(
                label = "Allow",
                count = stats.allowCount,
                ratio = safeRatio(stats.allowCount, stats.total),
                barColor = Color(0xFF10B981)
            )
            DecisionBreakdownRow(
                label = "Delay",
                count = stats.delayCount,
                ratio = safeRatio(stats.delayCount, stats.total),
                barColor = Color(0xFFF59E0B)
            )
            DecisionBreakdownRow(
                label = "Suppress",
                count = stats.suppressCount,
                ratio = safeRatio(stats.suppressCount, stats.total),
                barColor = Color(0xFFEF4444)
            )
            Text(
                text = "Suppression rate: ${(stats.suppressRate * 100f).toInt()}%",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "Average confidence: ${(stats.avgConfidence * 100f).toInt()}%",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

private fun appInsight(stats: AppStats): String {
    return when {
        stats.total > 30 && stats.suppressRate < 0.3f ->
            "This app frequently interrupts during active states."

        stats.suppressRate > 0.6f ->
            "This app is well-controlled with strong suppression."

        else ->
            "This app has moderate interruption impact."
    }
}

@Composable
private fun DecisionBreakdownRow(
    label: String,
    count: Int,
    ratio: Float,
    barColor: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "$label: $count",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium
        )
        LinearProgressIndicator(
            progress = { ratio.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
            color = barColor,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
    }
}

private fun safeRatio(part: Int, total: Int): Float {
    if (total <= 0) return 0f
    return part.toFloat() / total.toFloat()
}
