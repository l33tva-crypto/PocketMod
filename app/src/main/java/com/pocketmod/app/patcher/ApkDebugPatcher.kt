package com.pocketmod.app.patcher

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Immutable
import com.android.apksig.ApkSigner
import com.reandroid.apk.ApkBundle
import com.reandroid.apk.ApkModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.net.Uri
import android.provider.OpenableColumns
import com.android.apksig.ApkVerifier
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

enum class ProtectionLevel(val badgeLabel: String) {
    NONE("No Pairip"),
    SCANNING("Scanning..."),
    PAIRIP_LICENSE("Pairip Check"),
    PAIRIP_NATIVE("Pairip Native")
}

@Immutable
data class ProtectionReport(
    val level: ProtectionLevel,
    val findings: List<String>,
    val summary: String,
    val recommendation: String
) {
    val hasPairip: Boolean
        get() = level == ProtectionLevel.PAIRIP_LICENSE || level == ProtectionLevel.PAIRIP_NATIVE

    val isScanning: Boolean
        get() = level == ProtectionLevel.SCANNING

    companion object {
        val PENDING = ProtectionReport(
            level = ProtectionLevel.SCANNING,
            findings = emptyList(),
            summary = "Checking for Pairip protection...",
            recommendation = ""
        )
    }
}

object ApkDebugPatcher {

    private const val ATTR_DEBUGGABLE_ID = 0x0101000f

    // Cache Pairip results by packageName -> (lastUpdateTime, report) so refreshes are instant
    private val protectionCache = ConcurrentHashMap<String, Pair<Long, ProtectionReport>>()

    fun getCachedProtection(packageName: String, lastUpdateTime: Long): ProtectionReport? {
        val cached = protectionCache[packageName] ?: return null
        return if (cached.first == lastUpdateTime) cached.second else null
    }

    @Suppress("DEPRECATION")
    fun inspectProtectionForPackage(
        pm: PackageManager,
        packageName: String,
        lastUpdateTime: Long
    ): ProtectionReport {
        getCachedProtection(packageName, lastUpdateTime)?.let { return it }
        val appInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                pm.getApplicationInfo(packageName, 0)
            }
        }.getOrNull() ?: return ProtectionReport(
            level = ProtectionLevel.NONE,
            findings = emptyList(),
            summary = "No Google Play Pairip protection detected.",
            recommendation = "Safe to try patching. Some apps may still run custom signature checks inside their own code."
        )
        return inspectProtection(pm, packageName, appInfo, lastUpdateTime)
    }

    @Suppress("DEPRECATION")
    fun inspectProtection(
        pm: PackageManager,
        packageName: String,
        appInfo: ApplicationInfo,
        lastUpdateTime: Long = 0L
    ): ProtectionReport {
        if (lastUpdateTime > 0L) {
            getCachedProtection(packageName, lastUpdateTime)?.let { return it }
        }

        val findings = mutableListOf<String>()
        var hasNativePairip = false
        var hasManifestPairip = false

        // 1. Inspect manifest components via PackageManager
        val flags = PackageManager.GET_ACTIVITIES or
            PackageManager.GET_PROVIDERS or
            PackageManager.GET_SERVICES

        val detailedPkg = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageInfo(packageName, flags)
            }
        }.getOrNull()

        val appClass = appInfo.className.orEmpty()
        if (appClass.contains("pairip", ignoreCase = true)) {
            hasManifestPairip = true
            findings += "Application class: $appClass"
        }

        detailedPkg?.providers?.forEach { provider ->
            if (provider.name.contains("pairip", ignoreCase = true)) {
                hasManifestPairip = true
                findings += "Provider: ${provider.name}"
            }
        }

        detailedPkg?.activities?.forEach { activity ->
            if (activity.name.contains("pairip", ignoreCase = true)) {
                hasManifestPairip = true
                findings += "Activity: ${activity.name}"
            }
        }

        detailedPkg?.services?.forEach { service ->
            if (service.name.contains("pairip", ignoreCase = true)) {
                hasManifestPairip = true
                findings += "Service: ${service.name}"
            }
        }

        // 2. Scan ZIP central directories of base + split APKs; exit early once native Pairip is confirmed
        val apkPaths = buildList {
            appInfo.publicSourceDir?.let { add(it) }
            appInfo.splitPublicSourceDirs?.forEach { add(it) }
        }

        val seenNativeLibs = linkedSetOf<String>()
        apkLoop@ for ((idx, path) in apkPaths.withIndex()) {
            val apkFile = File(path)
            if (idx > 0 && apkFile.length() > 250L * 1024L * 1024L) continue
            runCatching {
                ZipFile(apkFile).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val name = entries.nextElement().name
                        if (!name.contains("pairip", ignoreCase = true)) continue
                        val lower = name.lowercase(Locale.US)
                        when {
                            lower.endsWith(".so") -> {
                                hasNativePairip = true
                                val libName = name.substringAfterLast('/')
                                if (seenNativeLibs.add(libName)) {
                                    findings += "Native library: $name"
                                }
                                break
                            }
                            lower.startsWith("assets/") || lower.endsWith(".dex") -> {
                                hasManifestPairip = true
                                findings += "APK entry: $name"
                            }
                        }
                    }
                }
            }
            if (hasNativePairip) break@apkLoop
        }

        val uniqueFindings = findings.distinct()

        val report = when {
            hasNativePairip -> ProtectionReport(
                level = ProtectionLevel.PAIRIP_NATIVE,
                findings = uniqueFindings,
                summary = "Google Play Pairip native protection (libpairipcore.so) detected.",
                recommendation = "Patching and re-signing this APK will almost certainly trigger \"Get this app from Play\" or crash on launch. Manifest-only patching and Play installer spoofing cannot bypass native Pairip signature/VM checks."
            )
            hasManifestPairip -> ProtectionReport(
                level = ProtectionLevel.PAIRIP_LICENSE,
                findings = uniqueFindings,
                summary = "Google Play Pairip license/startup check detected in AndroidManifest.",
                recommendation = "Re-signing this APK will likely trigger \"Get this app from Play\" on startup. Installing via Shizuku as Google Play (com.android.vending) can help installer-only checks, but signature checks will still block launch."
            )
            else -> ProtectionReport(
                level = ProtectionLevel.NONE,
                findings = emptyList(),
                summary = "No Google Play Pairip protection detected.",
                recommendation = "Safe to try patching. Some apps may still run custom signature checks inside their own code."
            )
        }

        if (lastUpdateTime > 0L) {
            protectionCache[packageName] = lastUpdateTime to report
        }
        return report
    }

    suspend fun patchInstalledApp(
        context: Context,
        packageName: String,
        onStatus: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
        val workDir = File(context.cacheDir, "work_$packageName").apply {
            deleteRecursively()
            mkdirs()
        }
        val outDir = File(context.cacheDir, "patched").apply { mkdirs() }
        val unsignedApk = File(workDir, "${packageName}_unsigned.apk")
        val signedApk = File(outDir, "${packageName}_debug_signed.apk")

        var apkModule: ApkModule? = null
        try {
            val splits = appInfo.splitPublicSourceDirs
            apkModule = if (!splits.isNullOrEmpty()) {
                onStatus("Copying base + ${splits.size} split APKs...")
                val splitDir = File(workDir, "splits").apply { mkdirs() }
                File(appInfo.publicSourceDir).copyTo(File(splitDir, "base.apk"), overwrite = true)
                splits.forEachIndexed { idx, path ->
                    val src = File(path)
                    src.copyTo(File(splitDir, "split_${idx}_${src.name}"), overwrite = true)
                }
                onStatus("Merging split APKs (ARSCLib)...")
                val bundle = ApkBundle()
                bundle.loadApkDirectory(splitDir, false)
                bundle.mergeModules()
            } else {
                onStatus("Loading APK...")
                ApkModule.loadApkFile(File(appInfo.publicSourceDir))
            }

            onStatus("Injecting android:debuggable=\"true\"...")
            val manifest = apkModule.androidManifest
            val appElement = manifest.getOrCreateApplicationElement()
            appElement.getOrCreateAndroidAttribute("debuggable", ATTR_DEBUGGABLE_ID)
                .setValueAsBoolean(true)
            manifest.refresh()

            onStatus("Repacking APK...")
            apkModule.writeApk(unsignedApk)

            onStatus("Signing APK (v1 + v2 + v3)...")
            signApk(context, unsignedApk, signedApk)

            onStatus("Done: ${signedApk.name}")
            signedApk
        } finally {
            runCatching { apkModule?.close() }
            workDir.deleteRecursively()
        }
    }

    data class ApkSignatureReport(
        val isVerified: Boolean,
        val schemes: List<String>,
        val subjectDn: String,
        val sha256Fingerprint: String,
        val isPocketModKey: Boolean,
        val summary: String
    )

    data class CustomKeystoreConfig(
        val keystoreFileName: String,
        val storeType: String,
        val storePassword: String,
        val keyAlias: String,
        val keyPassword: String
    )

    private const val CUSTOM_KS_PREF = "pocketmod_custom_signer"
    private const val CUSTOM_KS_FILENAME = "custom_signer.ks"

    fun getCustomKeystoreConfig(context: Context): CustomKeystoreConfig? {
        val sp = context.getSharedPreferences(CUSTOM_KS_PREF, Context.MODE_PRIVATE)
        val file = File(context.filesDir, CUSTOM_KS_FILENAME)
        if (!file.exists() || file.length() == 0L) return null
        val origName = sp.getString("orig_name", null) ?: return null
        val storeType = sp.getString("store_type", "PKCS12") ?: "PKCS12"
        val storePass = sp.getString("store_pass", "") ?: ""
        val alias = sp.getString("key_alias", "") ?: ""
        val keyPass = sp.getString("key_pass", "") ?: ""
        if (alias.isBlank()) return null
        return CustomKeystoreConfig(origName, storeType, storePass, alias, keyPass)
    }

    fun saveCustomKeystore(
        context: Context,
        keystoreUri: Uri,
        storePassword: String,
        keyAliasInput: String,
        keyPasswordInput: String
    ): Result<CustomKeystoreConfig> = runCatching {
        val displayName = queryUriDisplayName(context, keystoreUri) ?: "custom_keystore.p12"
        val tempFile = File(context.cacheDir, "tmp_validate_ks_${System.currentTimeMillis()}")
        try {
            context.contentResolver.openInputStream(keystoreUri)?.use { input ->
                tempFile.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IllegalArgumentException("Could not open selected keystore file.")

            require(tempFile.length() > 0L) { "Selected keystore file is empty." }

            val typesToTry = if (displayName.endsWith(".jks", ignoreCase = true) || displayName.endsWith(".bks", ignoreCase = true)) {
                listOf("JKS", "PKCS12")
            } else {
                listOf("PKCS12", "JKS")
            }

            var loadedKs: KeyStore? = null
            var matchedType = "PKCS12"
            var lastErr: Throwable? = null
            for (ksType in typesToTry) {
                try {
                    val candidate = KeyStore.getInstance(ksType)
                    tempFile.inputStream().use { s -> candidate.load(s, storePassword.toCharArray()) }
                    loadedKs = candidate
                    matchedType = ksType
                    break
                } catch (t: Throwable) {
                    lastErr = t
                }
            }
            val ks = loadedKs ?: throw IllegalArgumentException("Could not unlock keystore (check password): ${lastErr?.message}")

            val aliases = ks.aliases().toList()
            require(aliases.isNotEmpty()) { "Keystore contains no key entries." }
            val resolvedAlias = if (keyAliasInput.isNotBlank()) {
                require(ks.containsAlias(keyAliasInput.trim())) {
                    "Alias '${keyAliasInput.trim()}' not found. Available aliases: ${aliases.joinToString(", ")}"
                }
                keyAliasInput.trim()
            } else {
                aliases.firstOrNull { ks.isKeyEntry(it) } ?: aliases.first()
            }

            val effectiveKeyPass = keyPasswordInput.ifEmpty { storePassword }
            val key = ks.getKey(resolvedAlias, effectiveKeyPass.toCharArray()) as? PrivateKey
                ?: throw IllegalArgumentException("Entry '$resolvedAlias' is not a valid PrivateKey (check key password).")
            val cert = ks.getCertificate(resolvedAlias) as? X509Certificate
                ?: throw IllegalArgumentException("No X.509 certificate found for alias '$resolvedAlias'.")
            // Touch key & cert so validation fails fast if corrupted
            require(key.algorithm.isNotBlank() && cert.encoded.isNotEmpty())

            val destFile = File(context.filesDir, CUSTOM_KS_FILENAME)
            tempFile.copyTo(destFile, overwrite = true)

            val cfg = CustomKeystoreConfig(
                keystoreFileName = displayName,
                storeType = matchedType,
                storePassword = storePassword,
                keyAlias = resolvedAlias,
                keyPassword = effectiveKeyPass
            )
            context.getSharedPreferences(CUSTOM_KS_PREF, Context.MODE_PRIVATE).edit()
                .putString("orig_name", cfg.keystoreFileName)
                .putString("store_type", cfg.storeType)
                .putString("store_pass", cfg.storePassword)
                .putString("key_alias", cfg.keyAlias)
                .putString("key_pass", cfg.keyPassword)
                .apply()
            cfg
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    fun clearCustomKeystore(context: Context) {
        runCatching { File(context.filesDir, CUSTOM_KS_FILENAME).delete() }
        context.getSharedPreferences(CUSTOM_KS_PREF, Context.MODE_PRIVATE).edit().clear().apply()
    }

    suspend fun signExternalApkUri(
        context: Context,
        apkUri: Uri,
        onStatus: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val rawName = queryUriDisplayName(context, apkUri) ?: "external_app.apk"
        val baseName = rawName.removeSuffix(".apk").removeSuffix(".APK")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "external_app" }
        val workDir = File(context.cacheDir, "sign_ext_${System.currentTimeMillis()}").apply { mkdirs() }
        val outDir = File(context.cacheDir, "patched").apply { mkdirs() }
        val inputCopy = File(workDir, "${baseName}_in.apk")
        val outputSigned = File(outDir, "${baseName}_signed.apk")

        try {
            onStatus("Copying $rawName...")
            context.contentResolver.openInputStream(apkUri)?.use { input ->
                inputCopy.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IllegalArgumentException("Could not read selected APK file.")

            require(inputCopy.length() > 0L) { "Selected APK file is empty." }

            val customCfg = getCustomKeystoreConfig(context)
            val signerLabel = customCfg?.let { "custom key (${it.keyAlias})" } ?: "PocketMod key"
            onStatus("Signing $rawName with $signerLabel (v1 + v2 + v3)...")
            signApk(context, inputCopy, outputSigned)
            onStatus("Signed: ${outputSigned.name}")
            outputSigned
        } finally {
            workDir.deleteRecursively()
        }
    }

    suspend fun resignApkFile(
        context: Context,
        apkFile: File,
        onStatus: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        require(apkFile.exists() && apkFile.length() > 0L) { "APK file not found." }
        val tmpIn = File(context.cacheDir, "resign_in_${System.currentTimeMillis()}.apk")
        try {
            apkFile.copyTo(tmpIn, overwrite = true)
            val customCfg = getCustomKeystoreConfig(context)
            val signerLabel = customCfg?.let { "custom key (${it.keyAlias})" } ?: "PocketMod key"
            onStatus("Re-signing ${apkFile.name} with $signerLabel (v1 + v2 + v3)...")
            signApk(context, tmpIn, apkFile)
            onStatus("Re-signed: ${apkFile.name}")
            apkFile
        } finally {
            runCatching { tmpIn.delete() }
        }
    }

    suspend fun verifyApkSignature(apkFile: File): ApkSignatureReport = withContext(Dispatchers.IO) {
        runCatching {
            val result = ApkVerifier.Builder(apkFile).build().verify()
            val schemes = buildList {
                if (result.isVerifiedUsingV1Scheme) add("v1")
                if (result.isVerifiedUsingV2Scheme) add("v2")
                if (result.isVerifiedUsingV3Scheme) add("v3")
                if (result.isVerifiedUsingV31Scheme) add("v3.1")
            }
            val cert = result.signerCertificates.firstOrNull()
            val subject = cert?.subjectX500Principal?.name ?: "Unknown signer"
            val sha256 = cert?.let {
                val digest = MessageDigest.getInstance("SHA-256").digest(it.encoded)
                digest.joinToString(":") { b -> "%02X".format(b) }
            } ?: "N/A"
            val isPocketMod = subject.contains("CN=PocketMod", ignoreCase = true)
            val schemeText = if (schemes.isEmpty()) "None" else schemes.joinToString(" + ")
            ApkSignatureReport(
                isVerified = result.isVerified,
                schemes = schemes,
                subjectDn = subject,
                sha256Fingerprint = sha256,
                isPocketModKey = isPocketMod,
                summary = if (result.isVerified) {
                    "Valid signature ($schemeText) • $subject"
                } else {
                    val err = result.allErrors.firstOrNull()?.toString() ?: "Signature verification failed"
                    "Invalid / Unsigned: $err"
                }
            )
        }.getOrElse { err ->
            ApkSignatureReport(
                isVerified = false,
                schemes = emptyList(),
                subjectDn = "Error",
                sha256Fingerprint = "N/A",
                isPocketModKey = false,
                summary = "Verification error: ${err.message}"
            )
        }
    }

    private fun queryUriDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    fun signApk(context: Context, inputApk: File, outputApk: File) {
        val ks = KeyStore.getInstance("PKCS12")
        val customCfg = getCustomKeystoreConfig(context)
        val customFile = File(context.filesDir, CUSTOM_KS_FILENAME)

        val (resolvedKs, alias, keyPass) = if (customCfg != null && customFile.exists()) {
            val cks = KeyStore.getInstance(customCfg.storeType)
            customFile.inputStream().use { stream ->
                cks.load(stream, customCfg.storePassword.toCharArray())
            }
            Triple(cks, customCfg.keyAlias, customCfg.keyPassword)
        } else {
            context.assets.open("mod_signer.p12").use { stream ->
                ks.load(stream, "pocketmod".toCharArray())
            }
            Triple(ks, "modkey", "pocketmod")
        }

        val privateKey = resolvedKs.getKey(alias, keyPass.toCharArray()) as PrivateKey
        val cert = resolvedKs.getCertificate(alias) as X509Certificate

        val signerConfig = ApkSigner.SignerConfig.Builder(
            "POCKETMOD",
            privateKey,
            listOf(cert)
        ).build()

        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(inputApk)
            .setOutputApk(outputApk)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setOtherSignersSignaturesPreserved(false)
            .build()
            .sign()
    }
}
