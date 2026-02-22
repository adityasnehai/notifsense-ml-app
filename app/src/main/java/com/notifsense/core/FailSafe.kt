package com.notifsense.core

import android.content.Context
import com.notifsense.data.SettingsDataStore
import com.notifsense.logging.DecisionTraceLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeout

data class FailSafeState(
    val failuresInWindow: Int = 0,
    val lastFailureAtMs: Long = 0L,
    val cooldownUntilMs: Long? = null,
    val permanentlyDisabled: Boolean = false,
    val lastReason: String = "No failures."
)

object FailSafe {
    private const val COOLDOWN_MS = 30L * 60L * 1000L
    private const val FAILURE_WINDOW_MS = 10L * 60L * 1000L
    private const val MAX_FAILURES_IN_WINDOW = 3

    private val failureTimestampsMs = ArrayDeque<Long>()
    private val _stateFlow = MutableStateFlow(FailSafeState())
    val stateFlow: StateFlow<FailSafeState> = _stateFlow.asStateFlow()

    suspend fun <T> runLlmGuarded(
        context: Context,
        timeoutMs: Long = 1_500L,
        operationName: String = "llm_call",
        block: suspend () -> T
    ): Result<T> {
        val settings = SettingsDataStore.currentSettings()
        val now = System.currentTimeMillis()
        if (settings.llmPermanentlyDisabled) {
            val message = "LLM disabled until user re-enables."
            updateState(reason = message, cooldownUntilMs = null, permanentlyDisabled = true)
            return Result.failure(IllegalStateException(message))
        }
        if ((settings.llmCooldownUntilMs ?: 0L) > now) {
            val message = "LLM in cooldown until ${settings.llmCooldownUntilMs}."
            updateState(
                reason = message,
                cooldownUntilMs = settings.llmCooldownUntilMs,
                permanentlyDisabled = false
            )
            return Result.failure(IllegalStateException(message))
        }

        return try {
            val output = withTimeout(timeoutMs) { block() }
            Result.success(output)
        } catch (throwable: Throwable) {
            onLlmFailure(context, throwable, operationName)
            Result.failure(throwable)
        }
    }

    suspend fun onLlmFailure(context: Context, throwable: Throwable, operationName: String) {
        val now = System.currentTimeMillis()
        failureTimestampsMs.addLast(now)
        trimFailures(now)

        val isOom = throwable is OutOfMemoryError ||
            throwable.message.orEmpty().contains("outofmemory", ignoreCase = true)
        val repeated = failureTimestampsMs.size >= MAX_FAILURES_IN_WINDOW

        val permanentDisable = isOom || repeated
        val reason = when {
            isOom -> "LLM disabled permanently after OOM in $operationName."
            repeated -> "LLM disabled permanently after repeated failures in $operationName."
            else -> "LLM temporarily disabled for 30 minutes after $operationName failure."
        }

        if (permanentDisable) {
            SettingsDataStore.setLlmPermanentlyDisabled(true)
            SettingsDataStore.setLlmReasoningEnabled(false)
            SettingsDataStore.setLlmCooldownUntilMs(null)
            updateState(
                reason = reason,
                cooldownUntilMs = null,
                permanentlyDisabled = true,
                now = now
            )
        } else {
            val cooldownUntil = now + COOLDOWN_MS
            SettingsDataStore.setLlmCooldownUntilMs(cooldownUntil)
            updateState(
                reason = reason,
                cooldownUntilMs = cooldownUntil,
                permanentlyDisabled = false,
                now = now
            )
        }

        DecisionTraceLogger.logFailSafeEvent(
            reason = reason,
            throwableClass = throwable::class.java.simpleName
        )
    }

    suspend fun resetAfterUserReenable() {
        failureTimestampsMs.clear()
        SettingsDataStore.clearLlmFailSafeState()
        updateState(reason = "LLM fail-safe reset by user.", cooldownUntilMs = null, permanentlyDisabled = false)
    }

    fun currentState(): FailSafeState = _stateFlow.value

    private fun trimFailures(now: Long) {
        while (failureTimestampsMs.isNotEmpty() && now - failureTimestampsMs.first() > FAILURE_WINDOW_MS) {
            failureTimestampsMs.removeFirst()
        }
    }

    private fun updateState(
        reason: String,
        cooldownUntilMs: Long?,
        permanentlyDisabled: Boolean,
        now: Long = System.currentTimeMillis()
    ) {
        _stateFlow.value = FailSafeState(
            failuresInWindow = failureTimestampsMs.size,
            lastFailureAtMs = now,
            cooldownUntilMs = cooldownUntilMs,
            permanentlyDisabled = permanentlyDisabled,
            lastReason = reason
        )
    }
}
