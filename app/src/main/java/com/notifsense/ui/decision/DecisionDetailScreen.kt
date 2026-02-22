package com.notifsense.ui.decision

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.notifsense.data.AppDatabase
import com.notifsense.data.entity.ContextEvent
import com.notifsense.ui.components.ConfidenceBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DecisionDetailScreen(
    eventId: Long,
    onBack: () -> Unit
) {
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var event by remember(eventId) { mutableStateOf<ContextEvent?>(null) }

    LaunchedEffect(eventId) {
        event = withContext(Dispatchers.IO) {
            AppDatabase.getInstance(appContext).contextEventDao().getById(eventId)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedButton(onClick = onBack) {
            Text(text = "Back")
        }

        if (event == null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Text(
                    text = "Loading decision details...",
                    modifier = Modifier.padding(16.dp)
                )
            }
            return@Column
        }

        val loaded = checkNotNull(event)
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
                        text = loaded.appPackage,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = formatTime(loaded.timestamp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        SectionCard(title = "Context") {
            Text(
                text = "Activity: ${loaded.activityLabel}",
                style = MaterialTheme.typography.bodyMedium
            )
            ConfidenceBar(confidence = loaded.confidence)
            Text(
                text = loaded.confidenceBreakdown ?: "Confidence breakdown unavailable.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard(title = "Decision") {
            DecisionBadge(loaded.decision)
            Text(
                text = "Rule: ${loaded.ruleTriggered ?: "N/A"}",
                style = MaterialTheme.typography.bodyMedium
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.padding(end = 2.dp))
                Text("Personalization: ${if (loaded.personalizationApplied) "Yes" else "No"}")
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.SmartToy, contentDescription = null, modifier = Modifier.padding(end = 2.dp))
                Text("LLM used: ${if (loaded.llmUsed) "Yes" else "No"}")
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.VerifiedUser, contentDescription = null, modifier = Modifier.padding(end = 2.dp))
                Text("SafetyGuard: ${loaded.safetyGuardState}")
            }
        }

        SectionCard(title = "Reason") {
            Text(
                text = buildReasonText(loaded),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun DecisionBadge(decision: String) {
    val normalized = decision.uppercase(Locale.US)
    val (labelColor, containerColor) = when (normalized) {
        "ALLOW" -> Color(0xFF10B981) to Color(0xFF10B981).copy(alpha = 0.16f)
        "DELAY" -> Color(0xFFF59E0B) to Color(0xFFF59E0B).copy(alpha = 0.16f)
        "SUPPRESS" -> Color(0xFFEF4444) to Color(0xFFEF4444).copy(alpha = 0.16f)
        else -> MaterialTheme.colorScheme.onSurface to MaterialTheme.colorScheme.surfaceVariant
    }
    Box(
        modifier = Modifier
            .background(containerColor, RoundedCornerShape(999.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = normalized,
            color = labelColor,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            content()
        }
    }
}

private fun buildReasonText(event: ContextEvent): String {
    if (event.llmUsed) {
        return event.llmReasonShort ?: "LLM-assisted decision without short reason."
    }
    return event.ruleTriggered?.let { triggered ->
        "Rule-based decision: ${triggered.lowercase().replace("_", " ")}"
    } ?: "Rule-based decision."
}

private fun formatTime(timestamp: Long): String {
    val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    return formatter.format(Date(timestamp))
}
