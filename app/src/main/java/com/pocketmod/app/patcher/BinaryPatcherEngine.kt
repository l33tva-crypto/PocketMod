package com.pocketmod.app.patcher

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.compose.runtime.Immutable
import com.reandroid.apk.ApkBundle
import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.xml.ResXmlElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Immutable
data class ManifestPatchOptions(
    val setDebuggable: Boolean = true,
    val allowBackup: Boolean = true,
    val exportAllComponents: Boolean = false,
    val stripAdComponents: Boolean = false
    val customAppName: String? = null
)

@Immutable
data class NativeLibEntry(
    val zipPath: String,
    val arch: String,
    val fileName: String,
    val sizeBytes: Long
)

@Immutable
data class HexMatchResult(
    val offset: Long,
    val hexPreview: String,
    val asciiPreview: String
)

enum class Arm64PatchPreset(
    val label: String,
    val description: String,
    val hexBytes: String
) {
    RET_TRUE_1(
        label = "Return TRUE / 1 (MOV W0,#1; RET)",
        description = "Forces a boolean or integer function (e.g. isPremium(), hasVip(), getLives()) to immediately return 1 / true.",
        hexBytes = "20 00 80 52 C0 03 5F D6"
    ),
    RET_FALSE_0(
        label = "Return FALSE / 0 (MOV W0,#0; RET)",
        description = "Forces a boolean or check function (e.g. hasAds(), isBanned(), checkRoot()) to immediately return 0 / false.",
        hexBytes = "00 00 80 52 C0 03 5F D6"
    ),
    NOP_1(
        label = "NOP 1 Instruction (4 bytes)",
        description = "Replaces a single 32-bit ARM64 instruction (such as SUB currency or a conditional branch B.NE) with a no-op.",
        hexBytes = "1F 20 03 D5"
    ),
    NOP_2(
        label = "NOP 2 Instructions (8 bytes)",
        description = "Replaces two consecutive 32-bit ARM64 instructions with no-ops.",
        hexBytes = "1F 20 03 D5 1F 20 03 D5"
    ),
    MAX_INT_999999(
        label = "Return 999,999 (MOVZ/MOVK W0; RET)",
        description = "Forces an integer getter (e.g. getCoins(), getGems()) to return 999,999 (0x000F423F).",
        hexBytes = "E0 47 88 52 E0 01 A0 72 C0 03 5F D6"
    )
}

@Immutable
data class ApkInspectionSummary(
    val sourceName: String,
    val packageName: String,
    val versionName: String,
    val versionCode: String,
    val minSdk: String,
    val targetSdk: String,
    val isDebuggable: Boolean,
    val allowBackup: Boolean,
    val hasUnityIl2Cpp: Boolean,
    val dexCount: Int,
    val nativeLibs: List<NativeLibEntry>,
    val activities: List<String>,
    val adComponentCount: Int,
    val protection: ProtectionReport
)

object BinaryPatcherEngine {

    private const val ATTR_NAME_ID = 0x01010003
    private const val ATTR_DEBUGGABLE_ID = 0x0101000f
    private const val ATTR_EXPORTED_ID = 0x01010010
    private const val ATTR_ALLOW_BACKUP_ID = 0x01010280

    private val adComponentMarkers = listOf(
        "com.google.android.gms.ads",
        "com.applovin.",
        "com.ironsource.",
        "com.unity3d.services.ads",
        "com.vungle.",
        "com.chartboost.",
        "com.mbridge.",
        "com.bytedance.sdk.openadsdk",
        "com.facebook.ads.",
        "com.inmobi.",
        "com.smaato.",
        "com.tapjoy."
    )

    /**
     * Imports any installed app or external .apk / .apks / .xapk / .zip bundle into a single merged standalone APK ready for binary/manifest modding.
     */
    suspend fun prepareWorkingApkFromInstalled(
        context: Context,
        packageName: String,
        onStatus: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
        val workDir = File(context.cacheDir, "modstudio_work_${System.currentTimeMillis()}").apply { mkdirs() }
        val studioDir = File(context.cacheDir, "modstudio").apply { mkdirs() }
        val outApk = File(studioDir, "${packageName}_base_merged.apk")

        var apkModule: ApkModule? = null
        try {
            val splits = appInfo.splitPublicSourceDirs
            if (!splits.isNullOrEmpty()) {
                onStatus("Extracting base + ${splits.size} split APKs...")
                val splitDir = File(workDir, "splits").apply { mkdirs() }
                File(appInfo.publicSourceDir).copyTo(File(splitDir, "base.apk"), overwrite = true)
                splits.forEachIndexed { idx, path ->
                    val src = File(path)
                    src.copyTo(File(splitDir, "split_${idx}_${src.name}"), overwrite = true)
                }
                onStatus("Merging split APKs into standalone APK (ARSCLib)...")
                val bundle = ApkBundle()
                bundle.loadApkDirectory(splitDir, false)
                apkModule = bundle.mergeModules()
                apkModule.writeApk(outApk)
            } else {
                onStatus("Copying base APK...")
                File(appInfo.publicSourceDir).copyTo(outApk, overwrite = true)
            }
            onStatus("Loaded ${outApk.name}")
            outApk
        } finally {
            runCatching { apkModule?.close() }
            workDir.deleteRecursively()
        }
    }

    /**
     * Downloads a direct .apk, .apks, or .xapk file from an HTTP/HTTPS URL into PocketMod's Mod Studio workspace
     * (automatically merging split bundles if needed).
     */
    suspend fun downloadWorkingApkFromUrl(
        context: Context,
        rawUrl: String,
        onStatus: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val trimmedUrl = rawUrl.trim()
        require(trimmedUrl.startsWith("http://", ignoreCase = true) || trimmedUrl.startsWith("https://", ignoreCase = true)) {
            "Enter a valid http:// or https:// direct download link."
        }
        val workDir = File(context.cacheDir, "modstudio_dl_${System.currentTimeMillis()}").apply { mkdirs() }
        val studioDir = File(context.cacheDir, "modstudio").apply { mkdirs() }
        var apkModule: ApkModule? = null
        try {
            onStatus("Connecting to download server...")
            var currentUrl = trimmedUrl
            var conn: HttpURLConnection? = null
            var redirects = 0
            while (redirects < 6) {
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20_000
                    readTimeout = 45_000
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15; Pixel 10) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
                }
                val code = c.responseCode
                if (code in 301..308) {
                    val loc = c.getHeaderField("Location") ?: break
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    c.disconnect()
                    redirects++
                } else {
                    conn = c
                    break
                }
            }
            val activeConn = conn ?: throw IllegalStateException("Too many redirects.")
            try {
                val code = activeConn.responseCode
                require(code in 200..299) { "Server returned HTTP $code." }
                val contentType = activeConn.contentType.orEmpty().lowercase(Locale.US)
                require(!contentType.contains("text/html")) {
                    "That link points to a web page (HTML) rather than a direct APK file. Use the built-in APK site shortcuts below to grab the direct download link."
                }

                val disp = activeConn.getHeaderField("Content-Disposition").orEmpty()
                val dispName = Regex("""filename="?([^";]+)"?""", RegexOption.IGNORE_CASE)
                    .find(disp)?.groupValues?.getOrNull(1)?.trim()
                val urlName = currentUrl.substringBefore('?').substringAfterLast('/').takeIf { it.contains('.') }
                val rawName = (dispName ?: urlName ?: "downloaded_app.apk")
                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                    .ifBlank { "downloaded_app.apk" }

                val downloaded = File(workDir, rawName)
                val totalBytes = activeConn.contentLengthLong
                var downloadedBytes = 0L
                var lastReportMs = 0L

                BufferedInputStream(activeConn.inputStream, 64 * 1024).use { input ->
                    FileOutputStream(downloaded).use { output ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloadedBytes += read
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 350L) {
                                val mb = String.format(Locale.US, "%.1f", downloadedBytes / (1024.0 * 1024.0))
                                if (totalBytes > 0L) {
                                    val pct = ((downloadedBytes * 100L) / totalBytes).coerceIn(0L, 100L)
                                    onStatus("Downloading $rawName ($pct% â€¢ $mb MB)...")
                                } else {
                                    onStatus("Downloading $rawName ($mb MB)...")
                                }
                                lastReportMs = now
                            }
                        }
                    }
                }

                require(downloaded.length() > 0L) { "Downloaded file was empty." }
                val cleanBase = rawName.substringBeforeLast('.').ifBlank { "downloaded_app" }
                val outApk = File(studioDir, "${cleanBase}_downloaded.apk")

                val isBundle = rawName.endsWith(".apks", ignoreCase = true) ||
                    rawName.endsWith(".xapk", ignoreCase = true) ||
                    rawName.endsWith(".zip", ignoreCase = true) ||
                    containsNestedApks(downloaded)

                if (isBundle) {
                    onStatus("Unpacking & merging bundle ($rawName)...")
                    val splitDir = File(workDir, "dl_splits").apply { mkdirs() }
                    var apkCount = 0
                    ZipInputStream(BufferedInputStream(downloaded.inputStream())).use { zis ->
                        while (true) {
                            val entry = zis.nextEntry ?: break
                            if (!entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true)) {
                                val safeName = "split_${apkCount}_${entry.name.substringAfterLast('/')}"
                                File(splitDir, safeName).outputStream().use { out -> zis.copyTo(out) }
                                apkCount++
                            }
                            zis.closeEntry()
                        }
                    }
                    require(apkCount > 0) { "No .apk files found inside downloaded archive." }
                    val bundle = ApkBundle()
                    bundle.loadApkDirectory(splitDir, false)
                    apkModule = bundle.mergeModules()
                    apkModule.writeApk(outApk)
                } else {
                    downloaded.copyTo(outApk, overwrite = true)
                }

                onStatus("Downloaded & ready: ${outApk.name}")
                outApk
            } finally {
                activeConn.disconnect()
            }
        } finally {
            runCatching { apkModule?.close() }
            workDir.deleteRecursively()
        }
    }

    suspend fun prepareWorkingApkFromUri(
        context: Context,
        uri: Uri,
        onStatus: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val rawName = queryDisplayName(context, uri) ?: "imported_package.apk"
        val cleanBase = rawName
            .substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "imported_package" }
        val workDir = File(context.cacheDir, "modstudio_uri_${System.currentTimeMillis()}").apply { mkdirs() }
        val studioDir = File(context.cacheDir, "modstudio").apply { mkdirs() }
        val downloaded = File(workDir, rawName)
        val outApk = File(studioDir, "${cleanBase}_working.apk")

        var apkModule: ApkModule? = null
        try {
            onStatus("Reading $rawName...")
            context.contentResolver.openInputStream(uri)?.use { input ->
                downloaded.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IllegalArgumentException("Could not read selected file.")

            require(downloaded.length() > 0L) { "Selected file is empty." }

            val isBundleArchive = rawName.endsWith(".apks", ignoreCase = true) ||
                rawName.endsWith(".xapk", ignoreCase = true) ||
                rawName.endsWith(".zip", ignoreCase = true) ||
                containsNestedApks(downloaded)

            if (isBundleArchive) {
                onStatus("Unpacking split bundle ($rawName)...")
                val splitDir = File(workDir, "bundle_splits").apply { mkdirs() }
                var apkCount = 0
                ZipInputStream(BufferedInputStream(downloaded.inputStream())).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        if (!entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true)) {
                            val safeName = "split_${apkCount}_${entry.name.substringAfterLast('/')}"
                            File(splitDir, safeName).outputStream().use { out -> zis.copyTo(out) }
                            apkCount++
                        }
                        zis.closeEntry()
                    }
                }
                require(apkCount > 0) { "No .apk files found inside $rawName." }
                onStatus("Merging $apkCount split APKs (ARSCLib)...")
                val bundle = ApkBundle()
                bundle.loadApkDirectory(splitDir, false)
                apkModule = bundle.mergeModules()
                apkModule.writeApk(outApk)
            } else {
                downloaded.copyTo(outApk, overwrite = true)
            }

            onStatus("Ready: ${outApk.name}")
            outApk
        } finally {
            runCatching { apkModule?.close() }
            workDir.deleteRecursively()
        }
    }

    @Suppress("DEPRECATION")
    suspend fun inspectWorkingApk(
        context: Context,
        apkFile: File
    ): ApkInspectionSummary = withContext(Dispatchers.IO) {
        val nativeLibs = mutableListOf<NativeLibEntry>()
        var dexCount = 0
        var hasIl2Cpp = false
        var hasNativePairip = false
        var hasDexPairip = false
        val findings = mutableListOf<String>()

        ZipFile(apkFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (e.isDirectory) continue
                val name = e.name
                val lower = name.lowercase(Locale.US)
                if (lower.endsWith(".dex") && !lower.contains('/')) {
                    dexCount++
                }
                if (lower.startsWith("lib/") && lower.endsWith(".so")) {
                    val parts = name.split('/')
                    val arch = parts.getOrNull(1) ?: "unknown"
                    val soName = parts.lastOrNull() ?: name
                    nativeLibs += NativeLibEntry(
                        zipPath = name,
                        arch = arch,
                        fileName = soName,
                        sizeBytes = e.size.coerceAtLeast(0L)
                    )
                    if (soName.equals("libil2cpp.so", ignoreCase = true)) {
                        hasIl2Cpp = true
                    }
                    if (soName.contains("pairip", ignoreCase = true)) {
                        hasNativePairip = true
                        findings += "Native library: $name"
                    }
                } else if (lower.contains("pairip") && (lower.startsWith("assets/") || lower.endsWith(".dex"))) {
                    hasDexPairip = true
                    findings += "APK entry: $name"
                }
            }
        }

        var pkgName = apkFile.nameWithoutExtension
        var verName = "?"
        var verCode = "?"
        var minSdk = "?"
        var targetSdk = "?"
        var isDebug = false
        var allowBk = true
        val activities = mutableListOf<String>()
        var adCount = 0
        var hasManifestPairip = false

        // 1. Read standard package metadata & components via Android PackageManager
        val pm = context.packageManager
        val flags = PackageManager.GET_ACTIVITIES or
            PackageManager.GET_SERVICES or
            PackageManager.GET_RECEIVERS or
            PackageManager.GET_PROVIDERS
        val archiveInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            }
        }.getOrNull()

        if (archiveInfo != null) {
            pkgName = archiveInfo.packageName ?: pkgName
            verName = archiveInfo.versionName ?: "?"
            verCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                archiveInfo.longVersionCode.toString()
            } else {
                archiveInfo.versionCode.toString()
            }
            archiveInfo.applicationInfo?.let { appInfo ->
                minSdk = appInfo.minSdkVersion.toString()
                targetSdk = appInfo.targetSdkVersion.toString()
                isDebug = (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                allowBk = (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP) != 0
                val appClass = appInfo.className.orEmpty()
                if (appClass.contains("pairip", ignoreCase = true)) {
                    hasManifestPairip = true
                    findings += "Application class: $appClass"
                }
            }
            val allCompNames = buildList {
                archiveInfo.activities?.forEach {
                    activities += it.name
                    add(it.name)
                }
                archiveInfo.services?.forEach { add(it.name) }
                archiveInfo.receivers?.forEach { add(it.name) }
                archiveInfo.providers?.forEach { add(it.name) }
            }
            for (compName in allCompNames) {
                if (compName.contains("pairip", ignoreCase = true)) {
                    hasManifestPairip = true
                    findings += "Manifest component: $compName"
                }
                if (adComponentMarkers.any { compName.startsWith(it, ignoreCase = true) }) {
                    adCount++
                }
            }
        }

        // 2. Also inspect binary AndroidManifest.xml directly via confirmed ARSCLib 1.4.0 APIs
        var mod: ApkModule? = null
        try {
            mod = ApkModule.loadApkFile(apkFile)
            val manifest = mod.androidManifest
            if (manifest.packageName != null) {
                pkgName = manifest.packageName
            }
            val appElem = manifest.getOrCreateApplicationElement()
            val dbgAttr = appElem.getOrCreateAndroidAttribute("debuggable", ATTR_DEBUGGABLE_ID)
            isDebug = dbgAttr.valueAsBoolean
            val bkAttr = appElem.getOrCreateAndroidAttribute("allowBackup", ATTR_ALLOW_BACKUP_ID)
            allowBk = bkAttr.valueAsBoolean
        } catch (_: Throwable) {
        } finally {
            runCatching { mod?.close() }
        }

        val protection = when {
            hasNativePairip -> ProtectionReport(
                level = ProtectionLevel.PAIRIP_NATIVE,
                findings = findings.distinct(),
                summary = "Google Play Pairip native protection (libpairipcore.so) detected.",
                recommendation = "Re-signing this APK will trigger Pairip integrity checks on launch unless native checks are neutralized."
            )
            hasManifestPairip || hasDexPairip -> ProtectionReport(
                level = ProtectionLevel.PAIRIP_LICENSE,
                findings = findings.distinct(),
                summary = "Google Play Pairip license/startup check detected.",
                recommendation = "Install via Shizuku with installer = com.android.vending to pass installer checks."
            )
            else -> ProtectionReport(
                level = ProtectionLevel.NONE,
                findings = emptyList(),
                summary = "No Google Play Pairip protection detected.",
                recommendation = "Clean target for manifest patching, native .so patching, and v1/v2/v3 signing."
            )
        }

        ApkInspectionSummary(
            sourceName = apkFile.name,
            packageName = pkgName,
            versionName = verName,
            versionCode = verCode,
            minSdk = minSdk,
            targetSdk = targetSdk,
            isDebuggable = isDebug,
            allowBackup = allowBk,
            hasUnityIl2Cpp = hasIl2Cpp,
            dexCount = dexCount,
            nativeLibs = nativeLibs.sortedWith(compareBy({ it.arch }, { it.fileName })),
            activities = activities.distinct().sorted(),
            adComponentCount = adCount,
            protection = protection
        )
    }

    /**
     * Signs a merged or working APK directly with v1 + v2 + v3 schemes (using active custom keystore or PocketMod's built-in keystore).
     */
    suspend fun signWorkingApk(
        context: Context,
        inputApk: File,
        onStatus: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val studioDir = File(context.cacheDir, "modstudio").apply { mkdirs() }
        val baseTitle = inputApk.nameWithoutExtension
            .removeSuffix("_base_merged")
            .removeSuffix("_working")
            .removeSuffix("_modded_signed")
            .removeSuffix("_signed")
        val signedOut = File(studioDir, "${baseTitle}_signed_${System.currentTimeMillis() % 10000}.apk")
        val customCfg = ApkDebugPatcher.getCustomKeystoreConfig(context)
        val signerLabel = customCfg?.let { "custom key (${it.keyAlias})" } ?: "PocketMod key"
        onStatus("Signing ${inputApk.name} with $signerLabel (v1 + v2 + v3)...")
        ApkDebugPatcher.signApk(context, inputApk, signedOut)
        onStatus("Signed: ${signedOut.name}")
        signedOut
    }

    /**
     * Applies Manifest patches (debuggable, allowBackup, export components, strip ad SDK components) and re-signs the APK.
     */
    suspend fun applyManifestPatchesAndSign(
        context: Context,
        inputApk: File,
        options: ManifestPatchOptions,
        onStatus: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val workDir = File(context.cacheDir, "manifest_patch_${System.currentTimeMillis()}").apply { mkdirs() }
        val studioDir = File(context.cacheDir, "modstudio").apply { mkdirs() }
        val unsignedOut = File(workDir, "patched_unsigned.apk")
        val baseTitle = inputApk.nameWithoutExtension
            .removeSuffix("_base_merged")
            .removeSuffix("_working")
            .removeSuffix("_modded_signed")
        val signedOut = File(studioDir, "${baseTitle}_modded_signed.apk")

        var mod: ApkModule? = null
        try {
            onStatus("Loading AndroidManifest.xml (ARSCLib)...")
            mod = ApkModule.loadApkFile(inputApk)
            val manifest = mod.androidManifest
            val appElem = manifest.getOrCreateApplicationElement()

            if (options.setDebuggable) {
                appElem.getOrCreateAndroidAttribute("debuggable", ATTR_DEBUGGABLE_ID)
                    .setValueAsBoolean(true)
            }
            if (options.allowBackup) {
                appElem.getOrCreateAndroidAttribute("allowBackup", ATTR_ALLOW_BACKUP_ID)
                    .setValueAsBoolean(true)
            }

            if (options.exportAllComponents || options.stripAdComponents) {
                val pkgName = manifest.packageName.orEmpty()
                val elements = collectChildXmlElements(appElem)
                for (child in elements) {
                    val tag = child.name ?: continue
                    if (tag !in setOf("activity", "activity-alias", "service", "receiver", "provider")) continue
                    val rawName = child.getOrCreateAndroidAttribute("name", ATTR_NAME_ID).valueAsString.orEmpty()
                    val fullName = when {
                        rawName.startsWith(".") && pkgName.isNotEmpty() -> "$pkgName$rawName"
                        !rawName.contains('.') && rawName.isNotEmpty() && pkgName.isNotEmpty() -> "$pkgName.$rawName"
                        else -> rawName
                    }

                    if (options.stripAdComponents &&
                        fullName.isNotEmpty() &&
                        adComponentMarkers.any { fullName.startsWith(it, ignoreCase = true) }
                    ) {
                        // Disable ad component in manifest cleanly without breaking resource indices
                        child.getOrCreateAndroidAttribute("enabled", 0x0101000e)
                            .setValueAsBoolean(false)
                        child.getOrCreateAndroidAttribute("exported", ATTR_EXPORTED_ID)
                            .setValueAsBoolean(false)
                        continue
                    }

                    if (options.exportAllComponents && tag in setOf("activity", "activity-alias")) {
                        child.getOrCreateAndroidAttribute("exported", ATTR_EXPORTED_ID)
                            .setValueAsBoolean(true)
                    }
                }
            }
        AppNamePatcher.applyCustomAppName(manifest, options.customAppName)

            manifest.refresh()
            onStatus("Repacking modified APK...")
            mod.writeApk(unsignedOut)

            onStatus("Signing APK (v1 + v2 + v3)...")
            ApkDebugPatcher.signApk(context, unsignedOut, signedOut)
            onStatus("Done: ${signedOut.name}")
            signedOut
        } finally {
            runCatching { mod?.close() }
            workDir.deleteRecursively()
        }
    }

    private fun collectChildXmlElements(parent: ResXmlElement): List<ResXmlElement> {
        val out = mutableListOf<ResXmlElement>()
        for (child in parent) {
            if (child is ResXmlElement) {
                out += child
            }
        }
        return out
    }

    /**
     * Searches a native .so library inside the APK for a hex byte pattern (e.g. from Il2CppDumper / Ghidra).
     */
    suspend fun searchHexInNativeLib(
        apkFile: File,
        libZipPath: String,
        hexPattern: String,
        maxMatches: Int = 25
    ): List<HexMatchResult> = withContext(Dispatchers.IO) {
        val needle = parseHexBytes(hexPattern)
        require(needle.isNotEmpty()) { "Enter at least 1 valid hex byte (e.g. 20 00 80 52)." }

        ZipFile(apkFile).use { zip ->
            val entry = zip.getEntry(libZipPath)
                ?: throw IllegalArgumentException("Library $libZipPath not found inside APK.")
            val data = zip.getInputStream(entry).use { it.readBytes() }
            val matches = mutableListOf<HexMatchResult>()
            val limit = data.size - needle.size
            var i = 0
            while (i <= limit && matches.size < maxMatches) {
                var matched = true
                for (j in needle.indices) {
                    if (data[i + j] != needle[j]) {
                        matched = false
                        break
                    }
                }
                if (matched) {
                    val previewEnd = minOf(data.size, i + maxOf(needle.size, 12))
                    val slice = data.copyOfRange(i, previewEnd)
                    val hexStr = slice.joinToString(" ") { b -> "%02X".format(b) }
                    val asciiStr = slice.map { b ->
                        val c = b.toInt() and 0xFF
                        if (c in 32..126) c.toChar() else '.'
                    }.joinToString("")
                    matches += HexMatchResult(
                        offset = i.toLong(),
                        hexPreview = hexStr,
                        asciiPreview = asciiStr
                    )
                    i += needle.size
                } else {
                    i++
                }
            }
            matches
        }
    }

    /**
     * Reads a small hex window at a given file offset inside a native .so library.
     */
    suspend fun readHexAtOffset(
        apkFile: File,
        libZipPath: String,
        offset: Long,
        length: Int = 24
    ): HexMatchResult = withContext(Dispatchers.IO) {
        require(offset >= 0L) { "Offset must be >= 0." }
        ZipFile(apkFile).use { zip ->
            val entry = zip.getEntry(libZipPath)
                ?: throw IllegalArgumentException("Library $libZipPath not found.")
            val data = zip.getInputStream(entry).use { it.readBytes() }
            val start = offset.toInt().coerceIn(0, (data.size - 1).coerceAtLeast(0))
            val end = (start + length).coerceAtMost(data.size)
            val slice = if (data.isEmpty()) ByteArray(0) else data.copyOfRange(start, end)
            HexMatchResult(
                offset = start.toLong(),
                hexPreview = slice.joinToString(" ") { b -> "%02X".format(b) },
                asciiPreview = slice.map { b ->
                    val c = b.toInt() and 0xFF
                    if (c in 32..126) c.toChar() else '.'
                }.joinToString("")
            )
        }
    }

    /**
     * Patches bytes at an exact hex/decimal offset inside a native .so library (e.g. libil2cpp.so),
     * preserves STORED/DEFLATED entry mode properly, and re-signs the APK with v1+v2+v3 signatures.
     */
    suspend fun patchNativeLibAtOffsetAndSign(
        context: Context,
        inputApk: File,
        libZipPath: String,
        offset: Long,
        replacementHex: String,
        onStatus: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val patchBytes = parseHexBytes(replacementHex)
        require(patchBytes.isNotEmpty()) { "Enter valid replacement hex bytes." }
        require(offset >= 0L) { "Offset must be >= 0." }

        val workDir = File(context.cacheDir, "so_patch_${System.currentTimeMillis()}").apply { mkdirs() }
        val studioDir = File(context.cacheDir, "modstudio").apply { mkdirs() }
        val repackedUnsigned = File(workDir, "so_patched_unsigned.apk")
        val baseTitle = inputApk.nameWithoutExtension
            .removeSuffix("_base_merged")
            .removeSuffix("_working")
            .removeSuffix("_modded_signed")
        val signedOut = File(studioDir, "${baseTitle}_modded_signed.apk")

        try {
            onStatus("Patching ${libZipPath.substringAfterLast('/')} at 0x${offset.toString(16).uppercase(Locale.US)}...")
            ZipFile(inputApk).use { zipIn ->
                val targetEntry = zipIn.getEntry(libZipPath)
                    ?: throw IllegalArgumentException("Library $libZipPath not found inside APK.")
                val soBytes = zipIn.getInputStream(targetEntry).use { it.readBytes() }
                val start = offset.toInt()
                require(start >= 0 && start + patchBytes.size <= soBytes.size) {
                    "Offset 0x${offset.toString(16)} + ${patchBytes.size} bytes exceeds library size (${soBytes.size} bytes)."
                }
                System.arraycopy(patchBytes, 0, soBytes, start, patchBytes.size)

                onStatus("Repacking APK with patched native library...")
                ZipOutputStream(FileOutputStream(repackedUnsigned)).use { zos ->
                    val entries = zipIn.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val name = entry.name
                        if (name.startsWith("META-INF/") &&
                            (name.endsWith(".SF") || name.endsWith(".RSA") || name.endsWith(".DSA") || name.endsWith(".EC") || name == "META-INF/MANIFEST.MF")
                        ) {
                            continue
                        }
                        if (name == libZipPath) {
                            val newEntry = ZipEntry(name).apply {
                                method = ZipEntry.DEFLATED
                            }
                            zos.putNextEntry(newEntry)
                            zos.write(soBytes)
                            zos.closeEntry()
                        } else if (entry.isDirectory) {
                            zos.putNextEntry(ZipEntry(name))
                            zos.closeEntry()
                        } else {
                            val outEntry = ZipEntry(name).apply {
                                if (entry.method == ZipEntry.STORED && entry.size >= 0L && entry.crc >= 0L) {
                                    method = ZipEntry.STORED
                                    size = entry.size
                                    compressedSize = entry.size
                                    crc = entry.crc
                                } else {
                                    method = ZipEntry.DEFLATED
                                }
                            }
                            zos.putNextEntry(outEntry)
                            zipIn.getInputStream(entry).use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                    }
                }
            }

            onStatus("Signing patched APK (v1 + v2 + v3)...")
            ApkDebugPatcher.signApk(context, repackedUnsigned, signedOut)
            onStatus("Done: ${signedOut.name}")
            signedOut
        } finally {
            workDir.deleteRecursively()
        }
    }

    fun parseOffsetString(raw: String): Long? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        return if (clean.startsWith("0x", ignoreCase = true)) {
            clean.substring(2).toLongOrNull(16)
        } else if (clean.any { it in 'a'..'f' || it in 'A'..'F' }) {
            clean.toLongOrNull(16)
        } else {
            clean.toLongOrNull(10)
        }
    }

    fun parseHexBytes(raw: String): ByteArray {
        val clean = raw.replace(Regex("0x", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[^0-9a-fA-F]"), "")
        require(clean.length % 2 == 0) { "Hex string must have an even number of hex digits." }
        if (clean.isEmpty()) return ByteArray(0)
        return ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }

    private fun containsNestedApks(file: File): Boolean {
        return runCatching {
            ZipFile(file).use { zip ->
                val e = zip.entries()
                while (e.hasMoreElements()) {
                    if (e.nextElement().name.endsWith(".apk", ignoreCase = true)) return@use true
                }
                false
            }
        }.getOrDefault(false)
    }

    @Immutable
    data class ModdedApkArtifact(
        val file: File,
        val fileName: String,
        val packageName: String,
        val appLabel: String,
        val versionName: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val isSigned: Boolean,
        val sourceDirLabel: String
    )

    /**
     * Lists all persistent modded/patched/signed APKs saved in `cacheDir/modstudio` and `cacheDir/patched`
     * so closing a dialog or leaving the screen never loses your built APKs.
     */
    @Suppress("DEPRECATION")
    suspend fun listSavedModdedApks(context: Context): List<ModdedApkArtifact> = withContext(Dispatchers.IO) {
        val dirs = listOf(
            File(context.cacheDir, "modstudio") to "Mod Studio",
            File(context.cacheDir, "patched") to "Quick Patcher"
        )
        val pm = context.packageManager
        val out = mutableListOf<ModdedApkArtifact>()
        for ((dir, sourceLabel) in dirs) {
            if (!dir.exists()) continue
            val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }.orEmpty()
            for (f in files) {
                if (f.length() <= 0L) continue
                val archiveInfo = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageArchiveInfo(f.absolutePath, PackageManager.PackageInfoFlags.of(0))
                    } else {
                        pm.getPackageArchiveInfo(f.absolutePath, 0)
                    }
                }.getOrNull()

                val pkg = archiveInfo?.packageName
                    ?: f.nameWithoutExtension
                        .removeSuffix("_debug_signed")
                        .removeSuffix("_modded_signed")
                        .removeSuffix("_base_merged")
                        .removeSuffix("_working")
                val label = runCatching {
                    archiveInfo?.applicationInfo?.let { ai ->
                        ai.sourceDir = f.absolutePath
                        ai.publicSourceDir = f.absolutePath
                        pm.getApplicationLabel(ai).toString()
                    }
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
                val ver = archiveInfo?.versionName ?: "?"
                val sigReport = ApkDebugPatcher.verifyApkSignature(f)

                out += ModdedApkArtifact(
                    file = f,
                    fileName = f.name,
                    packageName = pkg,
                    appLabel = label,
                    versionName = ver,
                    sizeBytes = f.length(),
                    lastModifiedMs = f.lastModified(),
                    isSigned = sigReport.isVerified,
                    sourceDirLabel = sourceLabel
                )
            }
        }
        out.sortedByDescending { it.lastModifiedMs }
    }

    fun deleteSavedModdedApk(file: File): Boolean {
        return runCatching { file.exists() && file.delete() }.getOrDefault(false)
    }

    fun deleteAllSavedModdedApks(context: Context): Long {
        var freed = 0L
        val dirs = listOf(
            File(context.cacheDir, "modstudio"),
            File(context.cacheDir, "patched")
        )
        for (dir in dirs) {
            if (!dir.exists()) continue
            dir.listFiles()?.filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }?.forEach { f ->
                val len = f.length()
                if (f.delete()) freed += len
            }
        }
        return freed
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }
}

