package com.notifsense.core

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Choreographer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class SystemPerformanceSnapshot(
    val timestamp: Long = System.currentTimeMillis(),
    val harInferenceLatencyMs: Long = 0L,
    val llmLatencyMs: Long = 0L,
    val decisionLatencyMs: Long = 0L,
    val schedulerIntervalMs: Long = 0L,
    val cpuTimeMs: Long = 0L,
    val cpuTimeDeltaMs: Long = 0L,
    val availMemBytes: Long = 0L,
    val totalMemBytes: Long = 0L,
    val appPssKb: Long = 0L,
    val lowMemory: Boolean = false,
    val droppedFrames: Int = 0
)

data class AveragedPerformanceMetrics(
    val sampleCount: Int = 0,
    val averageHarLatencyMs: Float = 0f,
    val maxHarLatencyMs: Long = 0L,
    val averageLlmLatencyMs: Float = 0f,
    val maxLlmLatencyMs: Long = 0L,
    val averageDecisionLatencyMs: Float = 0f,
    val averageSchedulerIntervalMs: Float = 0f,
    val averageCpuDeltaMs: Float = 0f,
    val averagePssMb: Float = 0f,
    val peakPssMb: Float = 0f,
    val droppedFrames: Int = 0
)

data class BenchmarkState(
    val isRunning: Boolean = false,
    val startedAtMs: Long = 0L,
    val targetDurationSec: Int = 60,
    val includeLlm: Boolean = false,
    val harSamples: Int = 0,
    val llmSamples: Int = 0
)

data class BenchmarkResult(
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val durationMs: Long,
    val includeLlm: Boolean,
    val averageHarLatencyMs: Float,
    val maxHarLatencyMs: Long,
    val averageLlmLatencyMs: Float,
    val maxLlmLatencyMs: Long,
    val memoryPeakMb: Float,
    val cpuDeltaMs: Long,
    val harSamples: Int,
    val llmSamples: Int
)

object SystemPerformanceMonitor {
    private const val HISTORY_LIMIT = 240
    private const val FRAME_BUDGET_NS = 16_666_667L

    @Volatile
    private var appContext: Context? = null

    private var cpuLastMs: Long = 0L
    private var droppedFrames = 0
    private var frameMonitorStarted = false
    private var lastFrameNs = 0L

    private val harLatenciesMs = ArrayDeque<Long>()
    private val llmLatenciesMs = ArrayDeque<Long>()
    private val decisionLatenciesMs = ArrayDeque<Long>()
    private val schedulerIntervalsMs = ArrayDeque<Long>()
    private val cpuDeltasMs = ArrayDeque<Long>()
    private val pssSamplesKb = ArrayDeque<Long>()

    private val benchmarkHarLatenciesMs = ArrayDeque<Long>()
    private val benchmarkLlmLatenciesMs = ArrayDeque<Long>()
    private var benchmarkPeakPssKb: Long = 0L
    private var benchmarkStartCpuMs: Long = 0L

    private val _currentSnapshotFlow = MutableStateFlow(SystemPerformanceSnapshot())
    val currentSnapshotFlow: StateFlow<SystemPerformanceSnapshot> = _currentSnapshotFlow.asStateFlow()

    private val _averagedMetricsFlow = MutableStateFlow(AveragedPerformanceMetrics())
    val averagedMetricsFlow: StateFlow<AveragedPerformanceMetrics> = _averagedMetricsFlow.asStateFlow()

    private val _benchmarkStateFlow = MutableStateFlow(BenchmarkState())
    val benchmarkStateFlow: StateFlow<BenchmarkState> = _benchmarkStateFlow.asStateFlow()

    private val _latestBenchmarkResultFlow = MutableStateFlow<BenchmarkResult?>(null)
    val latestBenchmarkResultFlow: StateFlow<BenchmarkResult?> = _latestBenchmarkResultFlow.asStateFlow()

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            synchronized(this@SystemPerformanceMonitor) {
                if (lastFrameNs > 0L) {
                    val delta = frameTimeNanos - lastFrameNs
                    if (delta > FRAME_BUDGET_NS) {
                        val missed = (delta / FRAME_BUDGET_NS).toInt() - 1
                        if (missed > 0) {
                            droppedFrames += missed
                        }
                    }
                }
                lastFrameNs = frameTimeNanos
                _currentSnapshotFlow.value = _currentSnapshotFlow.value.copy(
                    timestamp = System.currentTimeMillis(),
                    droppedFrames = droppedFrames
                )
                updateAveragesLocked()
            }
            if (frameMonitorStarted) {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    fun initialize(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
        sampleSystem(context.applicationContext)
    }

    fun getCurrentSnapshot(): SystemPerformanceSnapshot = _currentSnapshotFlow.value

    fun getAveragedMetrics(): AveragedPerformanceMetrics = _averagedMetricsFlow.value

    @Synchronized
    fun recordHarInferenceLatency(latencyMs: Long) {
        val value = latencyMs.coerceAtLeast(0L)
        harLatenciesMs.addLast(value)
        trim(harLatenciesMs)
        _currentSnapshotFlow.value = _currentSnapshotFlow.value.copy(
            timestamp = System.currentTimeMillis(),
            harInferenceLatencyMs = value
        )
        updateAveragesLocked()
    }

    @Synchronized
    fun recordLlmLatency(latencyMs: Long) {
        val value = latencyMs.coerceAtLeast(0L)
        llmLatenciesMs.addLast(value)
        trim(llmLatenciesMs)
        _currentSnapshotFlow.value = _currentSnapshotFlow.value.copy(
            timestamp = System.currentTimeMillis(),
            llmLatencyMs = value
        )
        updateAveragesLocked()
    }

    @Synchronized
    fun recordNotificationDecisionLatency(latencyMs: Long) {
        val value = latencyMs.coerceAtLeast(0L)
        decisionLatenciesMs.addLast(value)
        trim(decisionLatenciesMs)
        _currentSnapshotFlow.value = _currentSnapshotFlow.value.copy(
            timestamp = System.currentTimeMillis(),
            decisionLatencyMs = value
        )
        updateAveragesLocked()
    }

    @Synchronized
    fun recordSchedulerInterval(intervalMs: Long) {
        val value = intervalMs.coerceAtLeast(0L)
        schedulerIntervalsMs.addLast(value)
        trim(schedulerIntervalsMs)
        _currentSnapshotFlow.value = _currentSnapshotFlow.value.copy(
            timestamp = System.currentTimeMillis(),
            schedulerIntervalMs = value
        )
        updateAveragesLocked()
    }

    fun sampleSystem(context: Context? = appContext) {
        val ctx = context ?: return
        val manager = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)

        val cpuNow = Process.getElapsedCpuTime().coerceAtLeast(0L)
        val deltaCpu = if (cpuLastMs > 0L) (cpuNow - cpuLastMs).coerceAtLeast(0L) else 0L
        cpuLastMs = cpuNow

        val pssKb = Debug.getPss().toLong().coerceAtLeast(0L)

        synchronized(this) {
            cpuDeltasMs.addLast(deltaCpu)
            pssSamplesKb.addLast(pssKb)
            trim(cpuDeltasMs)
            trim(pssSamplesKb)

            if (_benchmarkStateFlow.value.isRunning) {
                benchmarkPeakPssKb = maxOf(benchmarkPeakPssKb, pssKb)
            }

            _currentSnapshotFlow.value = _currentSnapshotFlow.value.copy(
                timestamp = System.currentTimeMillis(),
                cpuTimeMs = cpuNow,
                cpuTimeDeltaMs = deltaCpu,
                availMemBytes = info.availMem,
                totalMemBytes = info.totalMem,
                appPssKb = pssKb,
                lowMemory = info.lowMemory
            )
            updateAveragesLocked()
        }
    }

    fun startFrameDropMonitoring() {
        if (frameMonitorStarted) return
        frameMonitorStarted = true
        Handler(Looper.getMainLooper()).post {
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    fun stopFrameDropMonitoring() {
        if (!frameMonitorStarted) return
        frameMonitorStarted = false
        Handler(Looper.getMainLooper()).post {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
    }

    @Synchronized
    fun reset() {
        harLatenciesMs.clear()
        llmLatenciesMs.clear()
        decisionLatenciesMs.clear()
        schedulerIntervalsMs.clear()
        cpuDeltasMs.clear()
        pssSamplesKb.clear()
        droppedFrames = 0
        cpuLastMs = 0L
        _currentSnapshotFlow.value = SystemPerformanceSnapshot()
        _averagedMetricsFlow.value = AveragedPerformanceMetrics()
    }

    @Synchronized
    fun beginBenchmark(includeLlm: Boolean, durationSec: Int = 60) {
        benchmarkHarLatenciesMs.clear()
        benchmarkLlmLatenciesMs.clear()
        benchmarkPeakPssKb = _currentSnapshotFlow.value.appPssKb
        benchmarkStartCpuMs = Process.getElapsedCpuTime().coerceAtLeast(0L)
        _benchmarkStateFlow.value = BenchmarkState(
            isRunning = true,
            startedAtMs = System.currentTimeMillis(),
            targetDurationSec = durationSec,
            includeLlm = includeLlm
        )
    }

    @Synchronized
    fun recordBenchmarkHarSample(latencyMs: Long) {
        if (!_benchmarkStateFlow.value.isRunning) return
        benchmarkHarLatenciesMs.addLast(latencyMs.coerceAtLeast(0L))
        trim(benchmarkHarLatenciesMs)
        _benchmarkStateFlow.value = _benchmarkStateFlow.value.copy(
            harSamples = _benchmarkStateFlow.value.harSamples + 1
        )
    }

    @Synchronized
    fun recordBenchmarkLlmSample(latencyMs: Long) {
        if (!_benchmarkStateFlow.value.isRunning) return
        benchmarkLlmLatenciesMs.addLast(latencyMs.coerceAtLeast(0L))
        trim(benchmarkLlmLatenciesMs)
        _benchmarkStateFlow.value = _benchmarkStateFlow.value.copy(
            llmSamples = _benchmarkStateFlow.value.llmSamples + 1
        )
    }

    @Synchronized
    fun completeBenchmark(): BenchmarkResult? {
        val state = _benchmarkStateFlow.value
        if (!state.isRunning) return _latestBenchmarkResultFlow.value

        val finishedAt = System.currentTimeMillis()
        val cpuDelta = (Process.getElapsedCpuTime() - benchmarkStartCpuMs).coerceAtLeast(0L)
        val result = BenchmarkResult(
            startedAtMs = state.startedAtMs,
            finishedAtMs = finishedAt,
            durationMs = (finishedAt - state.startedAtMs).coerceAtLeast(0L),
            includeLlm = state.includeLlm,
            averageHarLatencyMs = average(benchmarkHarLatenciesMs),
            maxHarLatencyMs = benchmarkHarLatenciesMs.maxOrNull() ?: 0L,
            averageLlmLatencyMs = average(benchmarkLlmLatenciesMs),
            maxLlmLatencyMs = benchmarkLlmLatenciesMs.maxOrNull() ?: 0L,
            memoryPeakMb = benchmarkPeakPssKb.toFloat() / 1024f,
            cpuDeltaMs = cpuDelta,
            harSamples = state.harSamples,
            llmSamples = state.llmSamples
        )

        _latestBenchmarkResultFlow.value = result
        _benchmarkStateFlow.value = state.copy(isRunning = false)
        return result
    }

    fun persistLatestBenchmark(context: Context): File? {
        val result = _latestBenchmarkResultFlow.value ?: return null
        val directory = File(context.filesDir, "performance")
        if (!directory.exists()) {
            directory.mkdirs()
        }
        val file = File(directory, "benchmark_results.txt")
        val line = buildString {
            append("startedAtMs=${result.startedAtMs}")
            append(",durationMs=${result.durationMs}")
            append(",includeLlm=${result.includeLlm}")
            append(",avgHarMs=${String.format(java.util.Locale.US, "%.2f", result.averageHarLatencyMs)}")
            append(",maxHarMs=${result.maxHarLatencyMs}")
            append(",avgLlmMs=${String.format(java.util.Locale.US, "%.2f", result.averageLlmLatencyMs)}")
            append(",maxLlmMs=${result.maxLlmLatencyMs}")
            append(",memoryPeakMb=${String.format(java.util.Locale.US, "%.2f", result.memoryPeakMb)}")
            append(",cpuDeltaMs=${result.cpuDeltaMs}")
            append(",harSamples=${result.harSamples}")
            append(",llmSamples=${result.llmSamples}")
        }
        file.appendText("$line\n")
        return file
    }

    @Synchronized
    fun cancelBenchmark() {
        _benchmarkStateFlow.value = _benchmarkStateFlow.value.copy(isRunning = false)
    }

    @Synchronized
    private fun updateAveragesLocked() {
        val sampleCount = maxOf(
            harLatenciesMs.size,
            llmLatenciesMs.size,
            decisionLatenciesMs.size,
            schedulerIntervalsMs.size,
            pssSamplesKb.size,
            cpuDeltasMs.size
        )
        _averagedMetricsFlow.value = AveragedPerformanceMetrics(
            sampleCount = sampleCount,
            averageHarLatencyMs = average(harLatenciesMs),
            maxHarLatencyMs = harLatenciesMs.maxOrNull() ?: 0L,
            averageLlmLatencyMs = average(llmLatenciesMs),
            maxLlmLatencyMs = llmLatenciesMs.maxOrNull() ?: 0L,
            averageDecisionLatencyMs = average(decisionLatenciesMs),
            averageSchedulerIntervalMs = average(schedulerIntervalsMs),
            averageCpuDeltaMs = average(cpuDeltasMs),
            averagePssMb = average(pssSamplesKb) / 1024f,
            peakPssMb = (pssSamplesKb.maxOrNull() ?: 0L).toFloat() / 1024f,
            droppedFrames = droppedFrames
        )
    }

    private fun average(values: ArrayDeque<Long>): Float {
        if (values.isEmpty()) return 0f
        return values.average().toFloat()
    }

    private fun trim(values: ArrayDeque<Long>) {
        while (values.size > HISTORY_LIMIT) {
            values.removeFirst()
        }
    }
}
