package com.notifsense.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.util.concurrent.ConcurrentHashMap

object AppCoroutineScopes {
    private val appJob = SupervisorJob()
    val applicationScope: CoroutineScope = CoroutineScope(appJob + Dispatchers.Default)
    val mainScope: CoroutineScope = CoroutineScope(SupervisorJob(appJob) + Dispatchers.Main.immediate)

    private val serviceScopes = ConcurrentHashMap<String, CoroutineScope>()

    fun serviceScope(key: String): CoroutineScope {
        return serviceScopes.getOrPut(key) {
            CoroutineScope(SupervisorJob(appJob) + Dispatchers.Default)
        }
    }

    fun cancelServiceScope(key: String) {
        serviceScopes.remove(key)?.cancel()
    }

    fun shutdown() {
        serviceScopes.values.forEach { it.cancel() }
        serviceScopes.clear()
        appJob.cancel()
    }
}
