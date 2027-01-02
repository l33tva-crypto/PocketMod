package com.pocketmod.app.patcher

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.pocketmod.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

data class ApkExportInfo(
    val file: File,
    val suggestedFileName: String,
    val appLabel: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val sizeBytes: Long,
    val hasSplitApks: Boolean,
    val sourceLabel: String
)

object ApkExportHelper {
    const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val EXPORTS_CACHE_DIR = "exports"
    private const val DOWNLOADS_SUBFOLDER = "PocketMod"

    fun sanitizeApkFileName(rawName: String): String {
        val cleaned = rawName
            .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            .trim('_', '.')
            .ifBlank { "app_export" }
        return if (cleaned.endsWith(".apk", ignoreCase = true)) cleaned else "$cleaned.apk"
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 KB"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            String.format(Locale.US, "%.1f MB", mb)
        } else {
            String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        }
    }

    /**
     * Reads info for PocketMod's own currently installed/built APK (`applicationInfo.sourceDir`).
     */
    @Suppress("DEPRECATION")
    fun getOwnBuiltApkInfo(context: Context): ApkExportInfo? {
        return runCatching {
            val appInfo = context.applicationInfo
            val baseApk = File(appInfo.sourceDir ?: return@runCatching null)
            if (!baseApk.exists() || !baseApk.isFile) return@runCatching null

            val pm = context.packageManager
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                pm.getPackageInfo(context.packageName, 0)
            }
            val versionName = pkgInfo.versionName ?: BuildConfig.VERSION_NAME
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                pkgInfo.versionCode.toLong()
            }
            val label = pm.getApplicationLabel(appInfo).toString().ifBlank { "PocketMod" }
            val suggested = sanitizeApkFileName("${label}_v${versionName}_b${versionCode}.apk")
            val hasSplits = !appInfo.splitSourceDirs.isNullOrEmpty()

            ApkExportInfo(
                file = baseApk,
                suggestedFileName = suggested,
                appLabel = label,
                packageName = context.packageName,
                versionName = versionName,
                versionCode = versionCode,
                sizeBytes = baseApk.length(),
                hasSplitApks = hasSplits,
                sourceLabel = if (hasSplits) "Base APK (split install)" else "Installed APK"
            )
        }.getOrNull()
    }

    /**
     * Streams any local APK file to a user-selected SAF destination URI (zero permissions required).
     */
    suspend fun exportApkToUri(
        context: Context,
        sourceApk: File,
        destUri: Uri
    ): Result<Long> = withContext(Dispatchers.IO) {
        try {
            if (!sourceApk.exists() || !sourceApk.isFile) {
                return@withContext Result.failure(IOException("Source APK file not found."))
            }
            val out = context.contentResolver.openOutputStream(destUri, "w")
                ?: return@withContext Result.failure(IOException("Could not open destination for writing."))
            val bytesCopied = out.use { output ->
                sourceApk.inputStream().buffered(64 * 1024).use { input ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            Result.success(bytesCopied)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Saves an APK directly into `Downloads/PocketMod/` using MediaStore on Android 10+
     * (zero runtime storage permissions required). Returns a user-facing saved location string.
     */
    suspend fun saveApkToDownloads(
        context: Context,
        sourceApk: File,
        displayFileName: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val safeName = sanitizeApkFileName(displayFileName)
        try {
            if (!sourceApk.exists() || !sourceApk.isFile) {
                return@withContext Result.failure(IOException("Source APK file not found."))
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, APK_MIME_TYPE)
                    put(
                        MediaStore.Downloads.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOADS_SUBFOLDER"
                    )
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }

                val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext Result.failure(IOException("Could not create file in Downloads."))

                try {
                    val out = resolver.openOutputStream(itemUri, "w")
                        ?: throw IOException("Could not open Downloads output stream.")
                    out.use { output ->
                        sourceApk.inputStream().buffered(64 * 1024).use { input ->
                            input.copyTo(output, bufferSize = 64 * 1024)
                        }
                    }
                    val doneValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(itemUri, doneValues, null, null)
                } catch (e: Exception) {
                    runCatching { resolver.delete(itemUri, null, null) }
                    throw e
                }
                Result.success("Downloads/$DOWNLOADS_SUBFOLDER/$safeName")
            } else {
                @Suppress("DEPRECATION")
                val publicDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    DOWNLOADS_SUBFOLDER
                )
                val targetDir = if (publicDir.exists() || publicDir.mkdirs()) {
                    publicDir
                } else {
                    val fallback = File(
                        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                        DOWNLOADS_SUBFOLDER
                    )
                    fallback.mkdirs()
                    fallback
                }
                val destFile = resolveUniqueFile(targetDir, safeName)
                sourceApk.inputStream().buffered(64 * 1024).use { input ->
                    destFile.outputStream().buffered(64 * 1024).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                Result.success(destFile.absolutePath)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Ensures the file resides inside a FileProvider-exposed directory (`cacheDir` or `filesDir`).
     * Reuses vault APKs directly to avoid duplicating large files.
     */
    suspend fun prepareShareableApk(
        context: Context,
        sourceApk: File,
        shareFileName: String
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            if (!sourceApk.exists() || !sourceApk.isFile) {
                return@withContext Result.failure(IOException("Source APK file not found."))
            }
            val srcCanonical = sourceApk.canonicalPath
            val cacheCanonical = context.cacheDir.canonicalPath
            val filesCanonical = context.filesDir.canonicalPath

            if (srcCanonical.startsWith(cacheCanonical + File.separator) ||
                srcCanonical.startsWith(filesCanonical + File.separator)
            ) {
                return@withContext Result.success(sourceApk)
            }

            val exportDir = File(context.cacheDir, EXPORTS_CACHE_DIR).apply { mkdirs() }
            // Keep export cache tidy by removing stale copies older than 1 hour.
            val cutoffMs = System.currentTimeMillis() - 60L * 60L * 1000L
            exportDir.listFiles()?.forEach { old ->
                if (old.isFile && old.lastModified() < cutoffMs) {
                    runCatching { old.delete() }
                }
            }

            val safeName = sanitizeApkFileName(shareFileName)
            val dest = File(exportDir, safeName)
            sourceApk.inputStream().buffered(64 * 1024).use { input ->
                dest.outputStream().buffered(64 * 1024).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            Result.success(dest)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Prepares the APK for FileProvider and launches the Android share sheet.
     */
    suspend fun shareApk(
        context: Context,
        sourceApk: File,
        shareFileName: String,
        chooserTitle: String = "Share APK"
    ): Result<Unit> {
        val shareFile = prepareShareableApk(context, sourceApk, shareFileName)
            .getOrElse { return Result.failure(it) }

        return withContext(Dispatchers.Main) {
            try {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${BuildConfig.APPLICATION_ID}.fileprovider",
                    shareFile
                )
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = APK_MIME_TYPE
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, shareFile.name)
                    clipData = ClipData.newRawUri(shareFile.name, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
                    if (context !is Activity) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                context.startActivity(chooser)
                Result.success(Unit)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    private fun resolveUniqueFile(dir: File, fileName: String): File {
        val base = fileName.removeSuffix(".apk")
        var candidate = File(dir, fileName)
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_$counter.apk")
            counter++
        }
        return candidate
    }
}
