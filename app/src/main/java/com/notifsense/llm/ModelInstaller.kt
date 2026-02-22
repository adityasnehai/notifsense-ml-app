package com.notifsense.llm

import android.content.Context
import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import com.notifsense.data.SettingsDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

object ModelInstaller {
    private const val TAG = "ModelInstaller"
    private const val MODEL_DIR = "llm"
    private const val MODEL_FILE = "tinyllama-1.1b-chat-v1.0.Q3_K_M.gguf"
    private const val MAX_MODEL_BYTES = 6L * 1024L * 1024L * 1024L

    fun isInstalled(context: Context): Boolean {
        val file = File(context.filesDir, "$MODEL_DIR/$MODEL_FILE")
        return file.exists() && file.isFile && file.length() > 0
    }

    fun getModelPath(context: Context): String {
        return File(context.filesDir, "$MODEL_DIR/$MODEL_FILE").absolutePath
    }

    fun suggestedSourcePaths(context: Context): List<String> {
        val appContext = context.applicationContext
        return buildList {
            add("/storage/emulated/0/Download/$MODEL_FILE")
            add(File(Environment.getExternalStorageDirectory(), "Download/$MODEL_FILE").absolutePath)
            appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { dir ->
                add(File(dir, MODEL_FILE).absolutePath)
            }
            appContext.getExternalFilesDir(null)?.let { dir ->
                add(File(dir, "llm/$MODEL_FILE").absolutePath)
            }
        }.distinct()
    }

    suspend fun installFromCommonPaths(context: Context): Boolean {
        return withContext(Dispatchers.IO) {
            runCatching {
                val appContext = context.applicationContext
                val canonicalPath = getModelPath(appContext)
                val canonicalFile = File(canonicalPath)
                if (canonicalFile.exists() && canonicalFile.isFile && canonicalFile.looksLikeGguf()) {
                    SettingsDataStore.setLlamaModelPath(canonicalFile.absolutePath)
                    return@runCatching true
                }

                val internalDir = File(appContext.filesDir, MODEL_DIR)
                val internalCandidates = internalDir.listFiles()
                    ?.filter { file ->
                        file.isFile && file.name.endsWith(".gguf", ignoreCase = true)
                    }
                    .orEmpty()
                internalCandidates.forEach { candidate ->
                    if (candidate.absolutePath == canonicalPath) {
                        if (candidate.looksLikeGguf()) {
                            SettingsDataStore.setLlamaModelPath(candidate.absolutePath)
                            return@runCatching true
                        }
                        return@forEach
                    }
                    if (tryInstallFromFileCandidate(appContext, candidate)) {
                        Log.i(TAG, "Installed model from internal path ${candidate.absolutePath}")
                        return@runCatching true
                    }
                }

                val uriCandidates = appContext.contentResolver.findGgufUrisInDownloads()
                uriCandidates.forEach { uri ->
                    runCatching {
                        appContext.contentResolver.openInputStream(uri)?.use { input ->
                            if (copyModelToInternalStorage(appContext, input)) {
                                Log.i(TAG, "Installed model from uri=$uri")
                                return@runCatching true
                            }
                        }
                        false
                    }.getOrElse { false }.let { installed ->
                        if (installed) return@runCatching true
                    }
                }
                val globalUriCandidates = appContext.contentResolver.findGgufUrisGlobal()
                globalUriCandidates.forEach { uri ->
                    runCatching {
                        appContext.contentResolver.openInputStream(uri)?.use { input ->
                            if (copyModelToInternalStorage(appContext, input)) {
                                Log.i(TAG, "Installed model from global uri=$uri")
                                return@runCatching true
                            }
                        }
                        false
                    }.getOrElse { false }.let { installed ->
                        if (installed) return@runCatching true
                    }
                }

                val exactCandidates = suggestedSourcePaths(appContext).map(::File)
                val wildcardCandidates = exactCandidates
                    .mapNotNull { it.parentFile }
                    .distinctBy { it.absolutePath }
                    .flatMap { dir ->
                        dir.listFiles()
                            ?.filter { file ->
                                file.isFile && file.name.endsWith(".gguf", ignoreCase = true)
                            }
                            .orEmpty()
                    }
                val candidates = (exactCandidates + wildcardCandidates)
                    .distinctBy { it.absolutePath }
                candidates.forEach { candidate ->
                    if (tryInstallFromFileCandidate(appContext, candidate)) {
                        Log.i(TAG, "Installed model from ${candidate.absolutePath}")
                        return@runCatching true
                    }
                }
                false
            }.onFailure { throwable ->
                Log.e(TAG, "Quick import failed", throwable)
            }.getOrDefault(false)
        }
    }

    suspend fun installFromUri(context: Context, uri: Uri): Boolean {
        return withContext(Dispatchers.IO) {
            runCatching {
                val appContext = context.applicationContext
                val displayName = appContext.contentResolver.queryDisplayName(uri)
                val hasExtension = displayName?.contains(".") == true
                if (hasExtension && !displayName.endsWith(".gguf", ignoreCase = true)) {
                    throw IllegalArgumentException("Selected file must be a .gguf model")
                }
                val target = File(getModelPath(appContext))
                target.parentFile?.mkdirs()

                val inputStream = appContext.contentResolver.openInputStream(uri)
                    ?: appContext.contentResolver.openFileDescriptor(uri, "r")
                        ?.use { descriptor -> descriptor.fileDescriptor?.let { fd -> fd.toInputStream() } }
                inputStream.use { input ->
                    if (input == null) return@runCatching false
                    if (!copyModelToInternalStorage(appContext, input)) {
                        return@runCatching false
                    }
                }

                SettingsDataStore.setLlamaModelPath(target.absolutePath)
                true
            }.onFailure { throwable ->
                Log.e(TAG, "Model install failed", throwable)
            }.getOrDefault(false)
        }
    }

    suspend fun remove(context: Context): Boolean {
        return withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val file = File(getModelPath(appContext))
            val removed = !file.exists() || file.delete()
            if (removed) {
                SettingsDataStore.setLlamaModelPath(null)
            }
            removed
        }
    }

    private fun android.content.ContentResolver.queryDisplayName(uri: Uri): String? {
        return runCatching {
            query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx < 0) return@use null
                cursor.getString(idx)
            }
        }.getOrNull()
    }

    private fun android.content.ContentResolver.findGgufUrisInDownloads(): List<Uri> {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Files.getContentUri("external")
        }
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            OpenableColumns.DISPLAY_NAME
        )
        val selection = "${OpenableColumns.DISPLAY_NAME} LIKE ? OR ${OpenableColumns.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("%.gguf", "%.GGUF")
        val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        return runCatching {
            query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idIndex = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                if (idIndex < 0) return@use emptyList()
                buildList {
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idIndex)
                        add(Uri.withAppendedPath(collection, id.toString()))
                    }
                }
            }.orEmpty()
        }.getOrElse { throwable ->
            Log.w(TAG, "MediaStore download scan failed", throwable)
            emptyList()
        }
    }

    private fun android.content.ContentResolver.findGgufUrisGlobal(): List<Uri> {
        val collection = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            OpenableColumns.DISPLAY_NAME
        )
        val selection = "${OpenableColumns.DISPLAY_NAME} LIKE ? OR ${OpenableColumns.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("%.gguf", "%.GGUF")
        val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        return runCatching {
            query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idIndex = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                if (idIndex < 0) return@use emptyList()
                buildList {
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idIndex)
                        add(ContentUris.withAppendedId(collection, id))
                    }
                }
            }.orEmpty()
        }.getOrElse { throwable ->
            Log.w(TAG, "MediaStore global scan failed", throwable)
            emptyList()
        }
    }

    private suspend fun tryInstallFromFileCandidate(
        context: Context,
        candidate: File
    ): Boolean {
        if (!candidate.exists() || !candidate.isFile || !candidate.canRead()) return false
        return runCatching {
            candidate.inputStream().use { input ->
                copyModelToInternalStorage(context, input)
            }
        }.getOrElse { throwable ->
            Log.w(TAG, "Skipping unreadable candidate ${candidate.absolutePath}", throwable)
            false
        }
    }

    private fun java.io.FileDescriptor.toInputStream(): java.io.FileInputStream {
        return java.io.FileInputStream(this)
    }

    private suspend fun copyModelToInternalStorage(
        context: Context,
        input: InputStream
    ): Boolean {
        val target = File(getModelPath(context))
        target.parentFile?.mkdirs()
        target.outputStream().use { output ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var copied = 0L
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                copied += read
                if (copied > MAX_MODEL_BYTES) {
                    throw IllegalStateException("Selected file is too large.")
                }
                output.write(buffer, 0, read)
            }
        }
        if (!target.exists() || target.length() <= 0L) {
            target.delete()
            return false
        }
        if (!target.looksLikeGguf()) {
            target.delete()
            throw IllegalArgumentException("Selected file is not a valid GGUF model")
        }
        return true
    }

    private fun File.looksLikeGguf(): Boolean {
        if (!exists() || length() < 4L) return false
        return runCatching {
            inputStream().use { input ->
                val header = ByteArray(4)
                val read = input.read(header)
                read == 4 && String(header, Charsets.US_ASCII) == "GGUF"
            }
        }.getOrDefault(false)
    }
}
