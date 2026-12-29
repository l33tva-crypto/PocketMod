package com.pocketmod.app.patcher

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import java.io.File

object AppNamePatcher {

    fun applyCustomAppName(
        manifest: AndroidManifestBlock,
        customAppName: String?
    ): Boolean {
        val label = customAppName?.trim().orEmpty()
        if (label.isEmpty()) return false

        val appElement = manifest.applicationElement ?: return false
        val labelAttr = appElement.getOrCreateAndroidAttribute(
            "label",
            0x01010001 // android.R.attr.label
        )
        labelAttr.setValueAsString(label)
        return true
    }

    fun sanitizeApkFileName(
        customAppName: String?,
        fallback: String = "patched_app"
    ): String {
        val cleaned = customAppName
            ?.trim()
            ?.replace(Regex("""[^\p{L}\p{N}._ -]"""), "_")
            ?.replace(Regex("""\s+"""), "_")
            ?.trim('_')
            .orEmpty()
        return if (cleaned.isNotEmpty()) "$cleaned.apk" else "$fallback.apk"
    }

    fun resolveOutputFile(
        outputDir: File,
        customAppName: String?,
        fallbackBaseName: String = "patched_app"
    ): File = File(outputDir, sanitizeApkFileName(customAppName, fallbackBaseName))
}
