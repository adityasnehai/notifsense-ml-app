package com.notifsense.logging

import android.content.Context
import com.notifsense.core.AIModeEvaluator
import com.notifsense.core.BatteryMonitor
import com.notifsense.core.SystemPerformanceMonitor
import com.notifsense.data.SettingsDataStore
import com.notifsense.utils.FileProviderUtils
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DebugReportExporter {
    private const val HAR_MODEL_FILE = "notifsense_android.ptl"
    private const val HAR_MODEL_VERSION = "HAR-ptl-v1"
    private const val LLM_MODEL_FILE = "tinyllama-1.1b-chat-v1.0.Q3_K_M.gguf"
    private const val LLM_QUANTIZATION = "Q3_K_M"
    private const val LLM_MODEL_VERSION = "tinyllama-1.1b-chat-v1.0"
    private const val INPUT_FEATURES = 79
    private const val OUTPUT_LABELS = 9

    suspend fun exportReport(context: Context, recentLimit: Int = 50): File {
        return exportPerformanceReport(context, recentLimit)
    }

    suspend fun exportPerformanceReport(context: Context, recentLimit: Int = 50): File {
        DecisionTraceLogger.initialize(context)
        SystemPerformanceMonitor.initialize(context)
        val traces = DecisionTraceLogger.getRecentTraces(recentLimit)
        val aggregate = DecisionTraceLogger.getAggregateMetrics()
        val settings = SettingsDataStore.currentSettings()
        val privacyModeEnabled = settings.privacyModeEnabled
        val performanceSnapshot = SystemPerformanceMonitor.getCurrentSnapshot()
        val averagedMetrics = SystemPerformanceMonitor.getAveragedMetrics()
        val batterySnapshot = BatteryMonitor.getCurrentSnapshot()
        val batteryDrain = BatteryMonitor.getDrainEstimate()
        val benchmarkResult = SystemPerformanceMonitor.latestBenchmarkResultFlow.value
        val modeStats = AIModeEvaluator.modeStatsFlow.value

        val reportText = buildString {
            appendLine("NotifSense Performance Report")
            appendLine("Generated: ${formatTimestamp(System.currentTimeMillis())}")
            appendLine()
            appendLine("Device")
            appendLine("- ${DecisionTraceLogger.getDeviceInfoSummary()}")
            appendLine("- App version: ${appVersion(context)}")
            appendLine("- Privacy mode: $privacyModeEnabled")
            appendLine()
            appendLine("Model")
            appendLine("- HAR model: $HAR_MODEL_FILE ($HAR_MODEL_VERSION)")
            appendLine("- HAR input features: $INPUT_FEATURES")
            appendLine("- HAR output labels: $OUTPUT_LABELS")
            appendLine("- LLM model: $LLM_MODEL_FILE ($LLM_MODEL_VERSION)")
            appendLine("- LLM quantization: $LLM_QUANTIZATION")
            appendLine()
            appendLine("System Performance")
            appendLine("- HAR latency (latest ms): ${performanceSnapshot.harInferenceLatencyMs}")
            if (!privacyModeEnabled) {
                appendLine("- LLM latency (latest ms): ${performanceSnapshot.llmLatencyMs}")
                appendLine("- Decision latency (latest ms): ${performanceSnapshot.decisionLatencyMs}")
                appendLine("- Average HAR latency (ms): ${String.format(java.util.Locale.US, "%.2f", averagedMetrics.averageHarLatencyMs)}")
                appendLine("- Average LLM latency (ms): ${String.format(java.util.Locale.US, "%.2f", averagedMetrics.averageLlmLatencyMs)}")
                appendLine("- Average decision latency (ms): ${String.format(java.util.Locale.US, "%.2f", averagedMetrics.averageDecisionLatencyMs)}")
                appendLine("- RAM usage (PSS MB): ${String.format(java.util.Locale.US, "%.2f", performanceSnapshot.appPssKb / 1024f)}")
                appendLine("- RAM peak (PSS MB): ${String.format(java.util.Locale.US, "%.2f", averagedMetrics.peakPssMb)}")
                appendLine("- CPU time delta (ms): ${performanceSnapshot.cpuTimeDeltaMs}")
            } else {
                appendLine("- Extended runtime metrics are hidden in privacy mode.")
            }
            appendLine()
            appendLine("Battery")
            appendLine("- Current battery: ${batterySnapshot.levelPercent}%")
            appendLine("- Charging: ${batterySnapshot.isCharging}")
            appendLine("- Temperature C: ${String.format(java.util.Locale.US, "%.1f", batterySnapshot.temperatureC)}")
            appendLine("- Session battery change (%): ${String.format(java.util.Locale.US, "%.2f", batteryDrain.sessionDeltaPercent)}")
            appendLine("- Estimated HAR drain (%/h): ${String.format(java.util.Locale.US, "%.2f", batteryDrain.harOnlyDrainPerHour)}")
            appendLine("- Estimated HAR+LLM drain (%/h): ${String.format(java.util.Locale.US, "%.2f", batteryDrain.harLlmDrainPerHour)}")
            appendLine()
            appendLine("Decision Aggregate")
            appendLine("- Decision counts: ${aggregate.decisionCounts.ifEmpty { mapOf("none" to 0) }}")
            appendLine("- Top suppressed apps: ${aggregate.topSuppressedApps.ifEmpty { listOf("none" to 0) }}")
            appendLine("- Most common contexts: ${aggregate.mostCommonContexts.ifEmpty { listOf("none" to 0) }}")
            appendLine("- Average confidence: ${String.format(java.util.Locale.US, "%.3f", aggregate.averageConfidence)}")
            appendLine("- Average inference latency (ms): ${String.format(java.util.Locale.US, "%.2f", aggregate.averageLatencyMs)}")
            appendLine()
            appendLine("AI Mode Comparison")
            modeStats.forEach { (mode, stats) ->
                appendLine("- ${mode.storageValue}: samples=${stats.totalSamples}")
                appendLine("  decisionCounts=${stats.decisionCounts.ifEmpty { mapOf("none" to 0) }}")
                if (!privacyModeEnabled) {
                    appendLine(
                        "  avgLatencyMs=${String.format(java.util.Locale.US, "%.2f", stats.averageLatencyMs)} " +
                            "confidenceDelta=${String.format(java.util.Locale.US, "%.3f", stats.contextConfidenceDelta)} " +
                            "llmOverrideRate=${String.format(java.util.Locale.US, "%.3f", stats.llmOverrideRate)} " +
                            "personalizationOverrideRate=${String.format(java.util.Locale.US, "%.3f", stats.personalizationOverrideRate)}"
                    )
                }
            }
            appendLine()
            appendLine("Benchmark")
            if (benchmarkResult == null) {
                appendLine("- No benchmark results yet.")
            } else {
                appendLine("- Started: ${formatTimestamp(benchmarkResult.startedAtMs)}")
                appendLine("- Duration (ms): ${benchmarkResult.durationMs}")
                appendLine("- Include LLM: ${benchmarkResult.includeLlm}")
                appendLine("- HAR avg/max latency (ms): ${String.format(java.util.Locale.US, "%.2f", benchmarkResult.averageHarLatencyMs)}/${benchmarkResult.maxHarLatencyMs}")
                appendLine("- LLM avg/max latency (ms): ${String.format(java.util.Locale.US, "%.2f", benchmarkResult.averageLlmLatencyMs)}/${benchmarkResult.maxLlmLatencyMs}")
                appendLine("- Memory peak (MB): ${String.format(java.util.Locale.US, "%.2f", benchmarkResult.memoryPeakMb)}")
                appendLine("- CPU delta (ms): ${benchmarkResult.cpuDeltaMs}")
                appendLine("- Samples HAR/LLM: ${benchmarkResult.harSamples}/${benchmarkResult.llmSamples}")
            }
            appendLine()
            appendLine("Recent Traces (${traces.size})")
            if (traces.isEmpty()) {
                appendLine("- No trace records available.")
            } else {
                traces.forEachIndexed { index, trace ->
                    appendLine("${index + 1}. ${formatTimestamp(trace.timestamp)}")
                    appendLine("   App=${trace.appPackage} Category=${trace.category} Importance=${trace.importance}")
                    appendLine(
                        "   Context raw=${trace.rawContextLabel} smoothed=${trace.smoothedContextLabel} " +
                            "confidence=${String.format(java.util.Locale.US, "%.3f", trace.smoothedConfidence)}"
                    )
                    appendLine(
                        "   Decisions rule=${trace.ruleDecision} final=${trace.finalDecision} " +
                            "bias=${String.format(java.util.Locale.US, "%.3f", trace.personalizationBiasScore)}"
                    )
                    appendLine(
                        "   Scheduler=${trace.schedulerIntervalMillis}ms " +
                            "Activity=${trace.activityState} Ringer=${trace.ringerMode}"
                    )
                    appendLine(
                        "   Device screenOn=${trace.deviceState.isScreenOn} " +
                            "charging=${trace.deviceState.isCharging} battery=${trace.deviceState.batteryPercent}%"
                    )
                    appendLine(
                        "   Latency infer=${trace.inferenceLatencyMs}ms smooth=${trace.smoothingLatencyMs}ms"
                    )
                    appendLine(
                        "   LLM used=${trace.llmUsed} latency=${trace.llmLatencyMs}ms " +
                            "decision=${trace.llmDecision ?: "none"}"
                    )
                    if (!privacyModeEnabled && !trace.llmReason.isNullOrBlank()) {
                        appendLine("   LLM reason=${trace.llmReason.take(120)}")
                    }
                    if (!privacyModeEnabled) {
                        appendLine("   Explanation=${trace.explanation.take(180)}")
                    }
                }
            }
        }

        val reportFile = File(context.cacheDir, "notifsense_performance_report.txt")
        reportFile.writeText(reportText)
        return reportFile
    }

    fun shareReport(context: Context, reportFile: File) {
        FileProviderUtils.shareTextFile(
            context = context,
            file = reportFile,
            subject = "NotifSense Performance Report",
            chooserTitle = "Share NotifSense Performance Report"
        )
    }

    private fun appVersion(context: Context): String {
        return try {
            @Suppress("DEPRECATION")
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            packageInfo.versionName ?: "unknown"
        } catch (_: Exception) {
            "unknown"
        }
    }

    private fun formatTimestamp(timestamp: Long): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return formatter.format(Date(timestamp))
    }
}
