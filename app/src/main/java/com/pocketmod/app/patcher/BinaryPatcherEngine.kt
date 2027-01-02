package com.pocketmod.app.patcher

import androidx.compose.runtime.Immutable

@Immutable
data class ManifestPatchOptions(
    val setDebuggable: Boolean = true,
    val allowBackup: Boolean = true,
    val exportAllComponents: Boolean = false,
    val stripAdComponents: Boolean = false,
    val customAppName: String? = null
)

@Immutable
data class NativeLibEntry(
    val zipPath: String,
    val arch: String,
    val fileName: String,
    val sizeBytes: Long
)

object BinaryPatcherEngine {
    fun normalizeHexOffset(raw: String): Long? {
        val clean = raw.trim().removePrefix("0x").removePrefix("0X")
        return clean.toLongOrNull(16)
    }
}
