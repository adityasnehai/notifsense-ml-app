package com.notifsense.llm

import android.util.Log

internal object LlamaNativeBridge {
    private const val LIB_NAME = "notifsense_llama"
    private const val TAG = "LlamaNativeBridge"

    @Volatile
    private var loaded = false

    @Volatile
    private var attempted = false

    fun ensureLoaded(): Boolean {
        if (attempted) return loaded
        synchronized(this) {
            if (!attempted) {
                loaded = runCatching {
                    System.loadLibrary(LIB_NAME)
                    true
                }.onFailure { throwable ->
                    Log.e(TAG, "Failed to load native library: $LIB_NAME", throwable)
                }.getOrDefault(false)
                attempted = true
            }
        }
        return loaded
    }

    external fun nativeSupportsBackend(): Boolean

    external fun nativeInit(
        modelPath: String,
        threads: Int,
        ctxTokens: Int
    ): Long

    external fun nativeGenerate(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        stop: String
    ): String?

    external fun nativeFree(handle: Long)
}
