package com.notifsense.llm

import android.content.Context
import android.util.Log
import com.notifsense.data.SettingsDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

object LlamaRuntime {
    private const val TAG = "LlamaRuntime"
    private const val MODEL_DIR = "llm"
    private const val MODEL_FILE = "tinyllama-1.1b-chat-v1.0.Q3_K_M.gguf"
    private const val DEFAULT_CTX_TOKENS = 768
    private const val DEFAULT_MAX_TOKENS = 16
    private const val INIT_TIMEOUT_MS = 2_000L
    private const val GENERATE_TIMEOUT_MS = 1_500L

    private val mutex = Mutex()

    @Volatile
    private var handle: Long = 0L

    @Volatile
    private var loadedModelPath: String? = null

    fun isBackendSupported(): Boolean {
        if (!LlamaNativeBridge.ensureLoaded()) return false
        return runCatching { LlamaNativeBridge.nativeSupportsBackend() }.getOrDefault(false)
    }

    suspend fun init(context: Context, ctxTokens: Int = DEFAULT_CTX_TOKENS): Boolean {
        val appContext = context.applicationContext
        return withContext(Dispatchers.Default) {
            withTimeoutOrNull(INIT_TIMEOUT_MS) {
                mutex.withLock {
                    if (!LlamaNativeBridge.ensureLoaded()) {
                        Log.w(TAG, "Native bridge could not be loaded.")
                        return@withLock false
                    }
                    if (!isBackendSupported()) {
                        Log.w(TAG, "Native llama backend is not available in this build.")
                        return@withLock false
                    }

                    val modelPath = resolveModelPath(appContext)
                    val modelFile = File(modelPath)
                    if (!modelFile.exists() || !modelFile.isFile || modelFile.length() <= 0L) {
                        Log.w(TAG, "Model missing at path: $modelPath")
                        return@withLock false
                    }
                    if (!modelFile.looksLikeGguf()) {
                        Log.w(TAG, "Model does not have GGUF header: ${modelFile.absolutePath}")
                        return@withLock false
                    }

                    if (handle != 0L && loadedModelPath == modelFile.absolutePath) {
                        return@withLock true
                    }

                    if (handle != 0L) {
                        runCatching { LlamaNativeBridge.nativeFree(handle) }
                        handle = 0L
                    }

                    val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 2)
                    val nativeHandle = runCatching {
                        LlamaNativeBridge.nativeInit(
                            modelPath = modelFile.absolutePath,
                            threads = threads,
                            ctxTokens = ctxTokens.coerceIn(256, 4096)
                        )
                    }.getOrElse { throwable ->
                        Log.e(TAG, "nativeInit failed", throwable)
                        0L
                    }

                    if (nativeHandle == 0L) {
                        return@withLock false
                    }

                    handle = nativeHandle
                    loadedModelPath = modelFile.absolutePath
                    true
                }
            } ?: false
        }
    }

    suspend fun generate(
        prompt: String,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        stop: String = "\n"
    ): String? {
        if (prompt.isBlank()) return null
        return withContext(Dispatchers.Default) {
            withTimeoutOrNull(GENERATE_TIMEOUT_MS) {
                mutex.withLock {
                    if (handle == 0L) return@withLock null
                    runCatching {
                        LlamaNativeBridge.nativeGenerate(
                            handle = handle,
                            prompt = prompt,
                            maxTokens = maxTokens.coerceIn(1, 32),
                            temperature = 0.15f,
                            topP = 0.9f,
                            stop = stop
                        )
                    }.onFailure { throwable ->
                        Log.e(TAG, "nativeGenerate failed", throwable)
                    }.getOrNull()
                }
            }
        }
    }

    suspend fun free() {
        withContext(Dispatchers.Default) {
            mutex.withLock {
                if (handle != 0L) {
                    runCatching { LlamaNativeBridge.nativeFree(handle) }
                    handle = 0L
                    loadedModelPath = null
                }
            }
        }
    }

    fun resolveModelPath(context: Context): String {
        val appContext = context.applicationContext
        val configuredPath = SettingsDataStore.currentSettings()
            .llamaModelPath
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(::File)
            ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
            ?.absolutePath
        if (configuredPath != null) return configuredPath

        val canonical = File(appContext.filesDir, "$MODEL_DIR/$MODEL_FILE")
        if (canonical.exists() && canonical.isFile && canonical.length() > 0L) {
            return canonical.absolutePath
        }

        val fallback = File(appContext.filesDir, MODEL_DIR)
            .listFiles()
            ?.asSequence()
            ?.filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) && it.length() > 0L }
            ?.maxByOrNull { it.length() }
            ?.absolutePath
        return fallback ?: canonical.absolutePath
    }

    fun isReady(context: Context): Boolean {
        val file = File(resolveModelPath(context.applicationContext))
        return file.exists() && file.isFile && file.length() > 0L && file.looksLikeGguf()
    }

    private fun File.looksLikeGguf(): Boolean {
        if (!exists() || !isFile || length() < 4L) return false
        return runCatching {
            inputStream().use { input ->
                val header = ByteArray(4)
                val read = input.read(header)
                read == 4 && String(header, Charsets.US_ASCII) == "GGUF"
            }
        }.getOrDefault(false)
    }
}
