package com.pocketmod.app.editor

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import androidx.compose.runtime.Immutable
import com.pocketmod.app.IModShellService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.StringWriter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import kotlin.math.abs

enum class SaveFormat { XML_PREF, XML_EMBEDDED_JSON, JSON_FILE }

@Immutable
data class SaveEntry(
    val relativePath: String,
    val format: SaveFormat,
    val keyPath: String,
    val valueType: String,
    val value: String
)

@Immutable
data class BatchEntryMutation(
    val keyPath: String,
    val valueType: String,
    val newValue: String,
    val isNewKey: Boolean
)

@Immutable
data class UnparsedSaveFile(
    val relativePath: String,
    val sizeBytes: Long,
    val reason: String
)

@Immutable
data class ScanResult(
    val entries: List<SaveEntry>,
    val unparsedFiles: List<UnparsedSaveFile>,
    val elapsedMs: Long
)

@Immutable
data class BatchUpdateResult(
    val changedCount: Int,
    val updatedEntriesForFile: List<SaveEntry>,
    val verifiedOnDisk: Boolean,
    val elapsedMs: Long
)

@Immutable
data class MultiFileUpdateResult(
    val totalChangedCount: Int,
    val touchedFilesCount: Int,
    val updatedEntriesByFile: Map<String, List<SaveEntry>>,
    val verifiedOnDisk: Boolean,
    val elapsedMs: Long
)

@Immutable
data class BackupInfo(
    val relativePath: String,
    val backupFileName: String,
    val lastModified: Long,
    val sizeBytes: Long
)

object SaveValueEngine {

    const val EMBEDDED_JSON_SEP = " :: "

    private val saveLikeExtensions = setOf(
        ".sav", ".dat", ".data", ".save", ".es3", ".bin", ".db", ".sqlite", ".sqlite3", ".json", ".prefs", ".cfg"
    )

    private const val MAX_BUNDLE_FILE_BYTES = 393_216L
    private const val MAX_ENTRIES_PER_FILE = 1_500
    private const val MAX_TOTAL_SCAN_ENTRIES = 5_000
    private const val MAX_JSON_DEPTH = 10

    fun invalidateScanCache(context: Context, packageName: String) {
        runCatching {
            File(context.cacheDir, "scan_cache/${packageName.replace('.', '_')}.json").delete()
        }
    }

    private fun loadCachedScan(context: Context, packageName: String, maxAgeMs: Long = 10 * 60 * 1000L): ScanResult? {
        return runCatching {
            val f = File(context.cacheDir, "scan_cache/${packageName.replace('.', '_')}.json")
            if (!f.exists() || System.currentTimeMillis() - f.lastModified() > maxAgeMs) return@runCatching null
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("entries") ?: return@runCatching null
            val entries = ArrayList<SaveEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                entries += SaveEntry(
                    relativePath = o.optString("p"),
                    format = SaveFormat.valueOf(o.optString("f", SaveFormat.XML_PREF.name)),
                    keyPath = o.optString("k"),
                    valueType = o.optString("t"),
                    value = o.optString("v")
                )
            }
            val uArr = root.optJSONArray("unparsed")
            val unparsed = mutableListOf<UnparsedSaveFile>()
            if (uArr != null) {
                for (i in 0 until uArr.length()) {
                    val u = uArr.optJSONObject(i) ?: continue
                    unparsed += UnparsedSaveFile(
                        relativePath = u.optString("p"),
                        sizeBytes = u.optLong("s"),
                        reason = u.optString("r")
                    )
                }
            }
            ScanResult(entries = entries, unparsedFiles = unparsed, elapsedMs = 2L)
        }.getOrNull()
    }

    private fun saveCachedScan(context: Context, packageName: String, result: ScanResult) {
        runCatching {
            val dir = File(context.cacheDir, "scan_cache").apply { mkdirs() }
            val f = File(dir, "${packageName.replace('.', '_')}.json")
            val root = JSONObject()
            val arr = org.json.JSONArray()
            for (e in result.entries) {
                arr.put(
                    JSONObject()
                        .put("p", e.relativePath)
                        .put("f", e.format.name)
                        .put("k", e.keyPath)
                        .put("t", e.valueType)
                        .put("v", e.value)
                )
            }
            val uArr = org.json.JSONArray()
            for (u in result.unparsedFiles) {
                uArr.put(
                    JSONObject()
                        .put("p", u.relativePath)
                        .put("s", u.sizeBytes)
                        .put("r", u.reason)
                )
            }
            root.put("entries", arr)
            root.put("unparsed", uArr)
            f.writeText(root.toString(), Charsets.UTF_8)
        }
    }

    suspend fun scanPackageSavesFast(
        context: Context,
        service: IModShellService,
        packageName: String,
        includeExternal: Boolean = true,
        expandEmbeddedJson: Boolean = true,
        useCache: Boolean = false
    ): ScanResult = withContext(Dispatchers.IO) {
        if (useCache) {
            loadCachedScan(context, packageName)?.let { return@withContext it }
        }
        val startMs = SystemClock.elapsedRealtime()
        val tmpFile = File(context.cacheDir, "scan_${packageName.replace('.', '_')}.bundle")
        val results = mutableListOf<SaveEntry>()
        val unparsed = mutableListOf<UnparsedSaveFile>()

        try {
            val dumpRes = ParcelFileDescriptor.open(
                tmpFile,
                ParcelFileDescriptor.MODE_READ_WRITE or
                    ParcelFileDescriptor.MODE_CREATE or
                    ParcelFileDescriptor.MODE_TRUNCATE
            ).use { pfd ->
                service.dumpPackageSavesToFd(packageName, pfd, includeExternal)
            }

            if (dumpRes == "OK" && tmpFile.exists() && tmpFile.length() > 0L) {
                parseFramedBundleParallel(tmpFile, expandEmbeddedJson, results, unparsed)
            } else if (dumpRes != "OK") {
                runCatching {
                    results += scanPackageSavesLegacy(service, packageName, expandEmbeddedJson)
                }
            }
        } catch (_: Throwable) {
            runCatching {
                results += scanPackageSavesLegacy(service, packageName, expandEmbeddedJson)
            }
        } finally {
            runCatching { tmpFile.delete() }
        }

        val cappedResults = if (results.size > MAX_TOTAL_SCAN_ENTRIES) {
            results.take(MAX_TOTAL_SCAN_ENTRIES)
        } else {
            results
        }

        val finalResult = ScanResult(
            entries = cappedResults,
            unparsedFiles = unparsed.distinctBy { it.relativePath }.take(40),
            elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
        )
        if (finalResult.entries.isNotEmpty()) {
            saveCachedScan(context, packageName, finalResult)
        }
        finalResult
    }

    private suspend fun parseFramedBundleParallel(
        bundleFile: File,
        expandEmbeddedJson: Boolean,
        outEntries: MutableList<SaveEntry>,
        outUnparsed: MutableList<UnparsedSaveFile>
    ) {
        val rawFiles = mutableListOf<Pair<String, ByteArray>>()
        BufferedInputStream(FileInputStream(bundleFile), 64 * 1024).use { input ->
            while (true) {
                val header = readHeaderLine(input) ?: break
                if (header.isEmpty()) continue
                val parts = header.split('\t')
                if (parts.size < 3) continue
                val tag = parts[0]
                val relPath = parts[1]
                val size = parts[2].trim().toLongOrNull() ?: 0L

                when (tag) {
                    "PMS" -> {
                        if (size > MAX_BUNDLE_FILE_BYTES && looksLikeSaveFilename(relPath)) {
                            outUnparsed += UnparsedSaveFile(
                                relativePath = relPath,
                                sizeBytes = size,
                                reason = "Large file (${size / 1024} KB)"
                            )
                        }
                    }
                    "PMF" -> {
                        if (size <= 0L || size > MAX_BUNDLE_FILE_BYTES) continue
                        val rawBytes = readExactBytes(input, size.toInt())
                        if (rawBytes.isEmpty()) continue
                        rawFiles += relPath to rawBytes
                    }
                }
            }
        }

        if (rawFiles.isEmpty()) return

        if (rawFiles.size == 1) {
            val (relPath, rawBytes) = rawFiles[0]
            runCatching {
                inspectAndParseFile(relPath, rawBytes, expandEmbeddedJson, outEntries, outUnparsed)
            }
            return
        }

        val parsedChunks = coroutineScope {
            rawFiles.map { (relPath, rawBytes) ->
                async(Dispatchers.Default) {
                    val fileEntries = mutableListOf<SaveEntry>()
                    val fileUnparsed = mutableListOf<UnparsedSaveFile>()
                    runCatching {
                        inspectAndParseFile(relPath, rawBytes, expandEmbeddedJson, fileEntries, fileUnparsed)
                    }
                    fileEntries to fileUnparsed
                }
            }.awaitAll()
        }

        for ((fileEntries, fileUnparsed) in parsedChunks) {
            if (outEntries.size < MAX_TOTAL_SCAN_ENTRIES && fileEntries.isNotEmpty()) {
                val room = MAX_TOTAL_SCAN_ENTRIES - outEntries.size
                outEntries += if (fileEntries.size <= room) fileEntries else fileEntries.take(room)
            }
            outUnparsed += fileUnparsed
        }
    }

    private fun inspectAndParseFile(
        relPath: String,
        rawBytes: ByteArray,
        expandEmbeddedJson: Boolean,
        outEntries: MutableList<SaveEntry>,
        outUnparsed: MutableList<UnparsedSaveFile>
    ) {
        val lower = relPath.lowercase(Locale.US)
        val firstNonWs = findFirstContentByte(rawBytes)
        val isSqlite = rawBytes.size >= 16 &&
            String(rawBytes, 0, 15, Charsets.US_ASCII) == "SQLite format 3"

        if (isSqlite) {
            outUnparsed += UnparsedSaveFile(relPath, rawBytes.size.toLong(), "SQLite database (.db)")
            return
        }

        val isXml = lower.endsWith(".xml") && firstNonWs == '<'.code
        val isJson = firstNonWs == '{'.code || firstNonWs == '['.code

        when {
            isXml -> {
                val text = decodeUtf8StripBom(rawBytes)
                val parsed = parseSharedPrefsXml(relPath, text, expandEmbeddedJson)
                if (parsed.isNotEmpty()) {
                    outEntries += parsed
                } else if (looksLikeSaveFilename(relPath)) {
                    outUnparsed += UnparsedSaveFile(relPath, rawBytes.size.toLong(), "Non-SharedPrefs XML structure")
                }
            }
            isJson -> {
                val text = decodeUtf8StripBom(rawBytes)
                val parsed = parseJsonEntries(relPath, text)
                if (parsed.isNotEmpty()) {
                    outEntries += parsed
                } else if (looksLikeSaveFilename(relPath)) {
                    outUnparsed += UnparsedSaveFile(relPath, rawBytes.size.toLong(), "Unrecognized JSON structure")
                }
            }
            else -> {
                val looksEncrypted = isLikelyBinaryOrEncrypted(rawBytes)
                if (!looksEncrypted && expandEmbeddedJson) {
                    val text = decodeUtf8StripBom(rawBytes).trim()
                    val decodedJson = StringCodec.extractJsonObject(text)
                    if (decodedJson != null) {
                        val parsed = parseJsonEntries(relPath, text)
                        if (parsed.isNotEmpty()) {
                            outEntries += parsed
                            return
                        }
                    }
                }
                if (looksLikeSaveFilename(relPath)) {
                    val reason = when {
                        lower.endsWith(".es3") -> "Unity EasySave3 (likely encrypted/compressed)"
                        looksEncrypted -> "Binary or encrypted save data"
                        else -> "Non-XML/JSON text save"
                    }
                    outUnparsed += UnparsedSaveFile(relPath, rawBytes.size.toLong(), reason)
                }
            }
        }
    }

    private fun findFirstContentByte(bytes: ByteArray): Int {
        var idx = 0
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            idx = 3
        }
        while (idx < bytes.size) {
            val b = bytes[idx].toInt() and 0xFF
            if (b != 0x20 && b != 0x09 && b != 0x0A && b != 0x0D) return b
            idx++
        }
        return -1
    }

    private fun decodeUtf8StripBom(bytes: ByteArray): String {
        val offset = if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) 3 else 0
        return String(bytes, offset, bytes.size - offset, Charsets.UTF_8)
    }

    private fun isLikelyBinaryOrEncrypted(bytes: ByteArray): Boolean {
        val sampleLen = minOf(bytes.size, 256)
        var nonPrintable = 0
        for (i in 0 until sampleLen) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) return true
            if (b < 32 && b != 9 && b != 10 && b != 13) nonPrintable++
        }
        return nonPrintable > sampleLen / 10
    }

    private fun looksLikeSaveFilename(relPath: String): Boolean {
        val lower = relPath.lowercase(Locale.US)
        val name = lower.substringAfterLast('/')
        if (name.startsWith("com.google.") || name.startsWith("firebase") || name.contains("measurement")) {
            return false
        }
        val dotIdx = name.lastIndexOf('.')
        if (dotIdx > 0 && name.substring(dotIdx) in saveLikeExtensions) return true
        return name.contains("save") || name.contains("player") || name.contains("user") ||
            name.contains("game") || name.contains("progress") || name.contains("profile")
    }

    private fun readHeaderLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString("UTF-8")
            }
            if (b == '\n'.code) {
                return baos.toString("UTF-8").trimEnd('\r')
            }
            baos.write(b)
        }
    }

    private fun readExactBytes(input: BufferedInputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(out, offset, length - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == length) out else out.copyOf(offset)
    }

    private fun scanPackageSavesLegacy(
        service: IModShellService,
        packageName: String,
        expandEmbeddedJson: Boolean
    ): List<SaveEntry> {
        val listCmd = "find shared_prefs files -maxdepth 4 -type f 2>/dev/null"
        val rawFiles = service.execAsPackage(packageName, listCmd)
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("run-as:") }
            .toList()

        val results = mutableListOf<SaveEntry>()
        for (relPath in rawFiles) {
            val isXml = relPath.endsWith(".xml", ignoreCase = true)
            val isJsonCandidate = relPath.endsWith(".json", ignoreCase = true) ||
                relPath.endsWith(".sav", ignoreCase = true) ||
                relPath.endsWith(".dat", ignoreCase = true) ||
                relPath.endsWith(".txt", ignoreCase = true)
            if (!isXml && !isJsonCandidate) continue

            val content = service.readSaveFile(packageName, relPath).trim()
            if (content.isEmpty() || content.length > 512_000) continue
            when {
                isXml && content.startsWith("<") -> results += parseSharedPrefsXml(relPath, content, expandEmbeddedJson)
                content.startsWith("{") -> results += parseJsonEntries(relPath, content)
            }
        }
        return results
    }

    suspend fun updateEntry(
        context: Context,
        service: IModShellService,
        packageName: String,
        entry: SaveEntry,
        newValue: String,
        removeBakOnSave: Boolean = true,
        expandEmbeddedJson: Boolean = true
    ): Result<BatchUpdateResult> {
        return applyBatchUpdates(
            context = context,
            service = service,
            packageName = packageName,
            relativePath = entry.relativePath,
            format = entry.format,
            mutations = listOf(
                BatchEntryMutation(
                    keyPath = entry.keyPath,
                    valueType = entry.valueType,
                    newValue = newValue,
                    isNewKey = false
                )
            ),
            removeBakOnSave = removeBakOnSave,
            expandEmbeddedJson = expandEmbeddedJson
        )
    }

    suspend fun applyBatchUpdates(
        context: Context,
        service: IModShellService,
        packageName: String,
        relativePath: String,
        format: SaveFormat,
        mutations: List<BatchEntryMutation>,
        removeBakOnSave: Boolean = true,
        expandEmbeddedJson: Boolean = true
    ): Result<BatchUpdateResult> = withContext(Dispatchers.IO) {
        runCatching {
            val startMs = SystemClock.elapsedRealtime()
            require(mutations.isNotEmpty()) { "No changes to apply" }

            // 1. Force-stop FIRST so the game isn't racing or flushing stale memory
            service.forceStop(packageName)

            val original = service.readSaveFile(packageName, relativePath)
            require(original.isNotBlank() && !original.startsWith("run-as:")) { "Could not read $relativePath (${original.take(60).trim()})" }

            // 2. Save local backup before overwriting
            val backupDir = File(context.cacheDir, "backups/$packageName").apply { mkdirs() }
            val backupName = encodeBackupFilename(relativePath)
            File(backupDir, backupName).writeText(original)

            // 3. Apply edits (supports mixed plain XML + embedded JSON mutations in the same XML file)
            val updatedText = when (format) {
                SaveFormat.JSON_FILE -> applyJsonBatch(original, mutations)
                SaveFormat.XML_PREF, SaveFormat.XML_EMBEDDED_JSON -> {
                    val embedded = mutations.filter { it.keyPath.contains(EMBEDDED_JSON_SEP) }
                    val embeddedParents = embedded.mapTo(HashSet()) { it.keyPath.substringBefore(EMBEDDED_JSON_SEP) }
                    // Prevent a parent XML <string> edit (e.g. from Set All) from clobbering the JSON blob before child :: edits apply
                    val plain = mutations.filter {
                        !it.keyPath.contains(EMBEDDED_JSON_SEP) && it.keyPath !in embeddedParents
                    }
                    var curXml = original
                    if (plain.isNotEmpty()) curXml = applySharedPrefsXmlBatch(curXml, plain)
                    if (embedded.isNotEmpty()) curXml = applyXmlEmbeddedJsonBatch(curXml, embedded)
                    curXml
                }
            }

            // 4. Write + remove stale .bak file so SharedPreferencesImpl doesn't roll back
            val encoded = Base64.encodeToString(updatedText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val writeRes = service.writeSaveFileBase64(packageName, relativePath, encoded, removeBakOnSave)
            require(writeRes == "OK") { "Write failed: $writeRes" }

            // 5. Verify on disk & re-parse ONLY this 1 file
            val readBack = service.readSaveFile(packageName, relativePath)
            val effectiveText = if (readBack.isNotBlank()) readBack else updatedText
            val updatedEntries = when (format) {
                SaveFormat.XML_PREF, SaveFormat.XML_EMBEDDED_JSON ->
                    parseSharedPrefsXml(relativePath, effectiveText, expandEmbeddedJson)
                SaveFormat.JSON_FILE ->
                    parseJsonEntries(relativePath, effectiveText)
            }

            val firstMut = mutations.first()
            val expectedVal = if (firstMut.valueType.equals("string", true)) {
                firstMut.newValue
            } else {
                firstMut.newValue.trim()
            }
            val expectedNum = expectedVal.toDoubleOrNull()
            val verified = readBack.isNotBlank() && updatedEntries.any { e ->
                if (e.keyPath != firstMut.keyPath) return@any false
                if (e.value == expectedVal) return@any true
                val actualNum = e.value.trim().toDoubleOrNull()
                expectedNum != null && actualNum != null && abs(expectedNum - actualNum) < 1e-6
            }

            invalidateScanCache(context, packageName)
            BatchUpdateResult(
                changedCount = mutations.size,
                updatedEntriesForFile = updatedEntries,
                verifiedOnDisk = verified,
                elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }
    }

    suspend fun applyMultiFileUpdates(
        context: Context,
        service: IModShellService,
        packageName: String,
        edits: List<Pair<SaveEntry, String>>,
        removeBakOnSave: Boolean = true,
        expandEmbeddedJson: Boolean = true
    ): Result<MultiFileUpdateResult> = withContext(Dispatchers.IO) {
        runCatching {
            val startMs = SystemClock.elapsedRealtime()
            require(edits.isNotEmpty()) { "No changes to apply" }

            // 1. Force-stop ONCE before touching any save file
            service.forceStop(packageName)

            val backupDir = File(context.cacheDir, "backups/$packageName").apply { mkdirs() }
            val editsByFile = edits.groupBy { it.first.relativePath }
            val updatedByFile = LinkedHashMap<String, List<SaveEntry>>(editsByFile.size)
            var totalApplied = 0
            var allVerified = true

            for ((relPath, fileEdits) in editsByFile) {
                val original = service.readSaveFile(packageName, relPath)
                require(original.isNotBlank()) { "Could not read $relPath" }

                val backupName = encodeBackupFilename(relPath)
                File(backupDir, backupName).writeText(original)

                // Deduplicate by keyPath (last edit wins if same key appeared twice)
                val dedupMap = LinkedHashMap<String, BatchEntryMutation>()
                for ((entry, newVal) in fileEdits) {
                    dedupMap[entry.keyPath] = BatchEntryMutation(
                        keyPath = entry.keyPath,
                        valueType = entry.valueType,
                        newValue = newVal,
                        isNewKey = false
                    )
                }
                val mutations = dedupMap.values.toList()
                val fileFormat = if (fileEdits.any { it.first.format == SaveFormat.JSON_FILE }) {
                    SaveFormat.JSON_FILE
                } else {
                    SaveFormat.XML_PREF
                }

                val updatedText = when (fileFormat) {
                    SaveFormat.JSON_FILE -> applyJsonBatch(original, mutations)
                    SaveFormat.XML_PREF, SaveFormat.XML_EMBEDDED_JSON -> {
                        val embedded = mutations.filter { it.keyPath.contains(EMBEDDED_JSON_SEP) }
                        val embeddedParents = embedded.mapTo(HashSet()) { it.keyPath.substringBefore(EMBEDDED_JSON_SEP) }
                        val plain = mutations.filter {
                            !it.keyPath.contains(EMBEDDED_JSON_SEP) && it.keyPath !in embeddedParents
                        }
                        var curXml = original
                        if (plain.isNotEmpty()) curXml = applySharedPrefsXmlBatch(curXml, plain)
                        if (embedded.isNotEmpty()) curXml = applyXmlEmbeddedJsonBatch(curXml, embedded)
                        curXml
                    }
                }

                val encoded = Base64.encodeToString(updatedText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                val writeRes = service.writeSaveFileBase64(packageName, relPath, encoded, removeBakOnSave)
                require(writeRes == "OK") { "Write failed for $relPath: $writeRes" }

                val readBack = service.readSaveFile(packageName, relPath)
                val effectiveText = if (readBack.isNotBlank()) readBack else updatedText
                val reparsed = when (fileFormat) {
                    SaveFormat.JSON_FILE -> parseJsonEntries(relPath, effectiveText)
                    SaveFormat.XML_PREF, SaveFormat.XML_EMBEDDED_JSON ->
                        parseSharedPrefsXml(relPath, effectiveText, expandEmbeddedJson)
                }

                val firstMut = mutations.first()
                val expectedVal = if (firstMut.valueType.equals("string", true)) {
                    firstMut.newValue
                } else {
                    firstMut.newValue.trim()
                }
                val expectedNum = expectedVal.toDoubleOrNull()
                val fileVerified = readBack.isNotBlank() && reparsed.any { e ->
                    if (e.keyPath != firstMut.keyPath) return@any false
                    if (e.value == expectedVal) return@any true
                    val actualNum = e.value.trim().toDoubleOrNull()
                    expectedNum != null && actualNum != null && abs(expectedNum - actualNum) < 1e-6
                }
                if (!fileVerified) allVerified = false

                updatedByFile[relPath] = reparsed
                totalApplied += mutations.size
            }

            invalidateScanCache(context, packageName)
            MultiFileUpdateResult(
                totalChangedCount = totalApplied,
                touchedFilesCount = editsByFile.size,
                updatedEntriesByFile = updatedByFile,
                verifiedOnDisk = allVerified,
                elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            )
        }
    }

    fun listBackups(context: Context, packageName: String): List<BackupInfo> {
        val dir = File(context.cacheDir, "backups/$packageName")
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".bak") }
            ?.mapNotNull { f ->
                val rel = decodeBackupFilename(f.name) ?: return@mapNotNull null
                BackupInfo(
                    relativePath = rel,
                    backupFileName = f.name,
                    lastModified = f.lastModified(),
                    sizeBytes = f.length()
                )
            }
            ?.sortedByDescending { it.lastModified }
            .orEmpty()
    }

    suspend fun restoreBackup(
        context: Context,
        service: IModShellService,
        packageName: String,
        backup: BackupInfo
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(context.cacheDir, "backups/$packageName/${backup.backupFileName}")
            require(file.exists()) { "Backup file not found" }
            val content = file.readText()
            service.forceStop(packageName)
            val encoded = Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val res = service.writeSaveFileBase64(packageName, backup.relativePath, encoded, true)
            require(res == "OK") { "Restore failed: $res" }
        }
    }

    private fun encodeBackupFilename(relativePath: String): String {
        val b64 = Base64.encodeToString(
            relativePath.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        return "$b64.bak"
    }

    private fun decodeBackupFilename(fileName: String): String? {
        if (!fileName.endsWith(".bak")) return null
        val base = fileName.removeSuffix(".bak")
        return runCatching {
            val decoded = String(Base64.decode(base, Base64.URL_SAFE), Charsets.UTF_8)
            if (decoded.contains('/') || decoded.startsWith("ext:")) decoded else null
        }.getOrNull()
    }

    fun parseSharedPrefsXml(
        relPath: String,
        xml: String,
        expandEmbeddedJson: Boolean = true
    ): List<SaveEntry> {
        val entries = mutableListOf<SaveEntry>()
        runCatching {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
            val rootElem = doc.documentElement ?: return entries
            val children = rootElem.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i) as? Element ?: continue
                val tag = node.tagName
                if (tag == "set") continue
                val name = node.getAttribute("name")
                if (name.isEmpty()) continue
                val value = if (tag == "string") node.textContent ?: "" else node.getAttribute("value")
                entries += SaveEntry(relPath, SaveFormat.XML_PREF, name, tag, value)

                if (expandEmbeddedJson && tag == "string" && value.length in 2..200_000) {
                    val decodedRoot = tryExtractEmbeddedJsonRoot(value)
                    if (decodedRoot != null) {
                        val embeddedOut = mutableListOf<SaveEntry>()
                        when (decodedRoot) {
                            is JSONObject -> flattenEmbeddedJson(relPath, name, "", decodedRoot, embeddedOut)
                            is JSONArray -> flattenEmbeddedJsonArray(relPath, name, "", decodedRoot, embeddedOut)
                        }
                        entries += embeddedOut
                    }
                }
            }
        }
        return entries
    }

    private fun tryExtractEmbeddedJson(rawString: String): JSONObject? {
        return StringCodec.extractJsonObject(rawString)?.first
    }

    private fun tryExtractEmbeddedJsonRoot(rawString: String): Any? {
        StringCodec.extractJsonObject(rawString)?.first?.let { return it }
        val trimmed = rawString.trim()
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            return runCatching { JSONArray(trimmed) }.getOrNull()
        }
        return null
    }

    private fun flattenEmbeddedJson(
        relPath: String,
        xmlKey: String,
        prefix: String,
        obj: JSONObject,
        out: MutableList<SaveEntry>,
        depth: Int = 0
    ) {
        if (out.size >= 400 || depth > MAX_JSON_DEPTH) return
        val keys = obj.keys()
        while (keys.hasNext() && out.size < 400) {
            val k = keys.next()
            val dotPath = if (prefix.isEmpty()) k else "$prefix.$k"
            val fullKey = "$xmlKey$EMBEDDED_JSON_SEP$dotPath"
            when (val v = obj.opt(k)) {
                is JSONObject -> flattenEmbeddedJson(relPath, xmlKey, dotPath, v, out, depth + 1)
                is JSONArray -> flattenEmbeddedJsonArray(relPath, xmlKey, dotPath, v, out, depth + 1)
                is Number -> out += SaveEntry(relPath, SaveFormat.XML_EMBEDDED_JSON, fullKey, "number", v.toString())
                is Boolean -> out += SaveEntry(relPath, SaveFormat.XML_EMBEDDED_JSON, fullKey, "boolean", v.toString())
                is String -> out += SaveEntry(relPath, SaveFormat.XML_EMBEDDED_JSON, fullKey, "string", v)
            }
        }
    }

    private fun flattenEmbeddedJsonArray(
        relPath: String,
        xmlKey: String,
        prefix: String,
        arr: JSONArray,
        out: MutableList<SaveEntry>,
        depth: Int = 0
    ) {
        if (out.size >= 400 || depth > MAX_JSON_DEPTH) return
        for (i in 0 until arr.length()) {
            if (out.size >= 400) break
            val elemPath = "$prefix[$i]"
            val fullKey = "$xmlKey$EMBEDDED_JSON_SEP$elemPath"
            when (val v = arr.opt(i)) {
                is JSONObject -> flattenEmbeddedJson(relPath, xmlKey, elemPath, v, out, depth + 1)
                is JSONArray -> flattenEmbeddedJsonArray(relPath, xmlKey, elemPath, v, out, depth + 1)
                is Number -> out += SaveEntry(relPath, SaveFormat.XML_EMBEDDED_JSON, fullKey, "number", v.toString())
                is Boolean -> out += SaveEntry(relPath, SaveFormat.XML_EMBEDDED_JSON, fullKey, "boolean", v.toString())
                is String -> out += SaveEntry(relPath, SaveFormat.XML_EMBEDDED_JSON, fullKey, "string", v)
            }
        }
    }

    private fun applyXmlEmbeddedJsonBatch(xml: String, mutations: List<BatchEntryMutation>): String {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
        val root = doc.documentElement
        val nodesByName = HashMap<String, Element>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i) as? Element ?: continue
            val name = node.getAttribute("name")
            if (name.isNotEmpty()) nodesByName[name] = node
        }

        val grouped = LinkedHashMap<String, MutableList<BatchEntryMutation>>()
        for (m in mutations) {
            val sepIdx = m.keyPath.indexOf(EMBEDDED_JSON_SEP)
            require(sepIdx > 0) { "Invalid embedded JSON path: ${m.keyPath}" }
            val xmlKey = m.keyPath.substring(0, sepIdx)
            val jsonPath = m.keyPath.substring(sepIdx + EMBEDDED_JSON_SEP.length)
            grouped.getOrPut(xmlKey) { mutableListOf() }.add(m.copy(keyPath = jsonPath))
        }

        for ((xmlKey, subMutations) in grouped) {
            val node = nodesByName[xmlKey]
                ?: throw IllegalArgumentException("XML string key '$xmlKey' not found")
            val rawStr = (node.textContent ?: "").trim()
            val extracted = StringCodec.extractJsonObject(rawStr)
            if (extracted != null) {
                val plainJson = extracted.second?.decodedText?.trim() ?: rawStr
                val updatedJsonCompact = applyJsonBatchCompact(plainJson, subMutations)
                node.textContent = StringCodec.reencodeJsonMatching(rawStr, updatedJsonCompact)
            } else if (rawStr.startsWith("[") && rawStr.endsWith("]")) {
                node.textContent = applyJsonBatchCompact(rawStr, subMutations)
            } else {
                throw IllegalArgumentException(
                    "XML key '$xmlKey' is no longer a JSON object or array (found '${rawStr.take(32)}'). Edit its fields using '$xmlKey :: field' instead of overwriting '$xmlKey'."
                )
            }
        }

        return serializeXmlDocument(doc)
    }

    private fun applySharedPrefsXmlBatch(xml: String, mutations: List<BatchEntryMutation>): String {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
        val root = doc.documentElement
        val existingNodes = HashMap<String, Element>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i) as? Element ?: continue
            val name = node.getAttribute("name")
            if (name.isNotEmpty()) {
                existingNodes[name] = node
            }
        }

        for (mutation in mutations) {
            val existing = existingNodes[mutation.keyPath]
            if (existing != null) {
                applyXmlNodeValue(existing, mutation.keyPath, mutation.newValue)
            } else {
                require(mutation.isNewKey) { "Key '${mutation.keyPath}' not found in XML" }
                val allowedTag = when (mutation.valueType.lowercase(Locale.US)) {
                    "int", "long", "float", "boolean", "string" -> mutation.valueType.lowercase(Locale.US)
                    else -> "string"
                }
                val newElem = createXmlNode(doc, allowedTag, mutation.keyPath, mutation.newValue)
                root.appendChild(newElem)
                existingNodes[mutation.keyPath] = newElem
            }
        }

        return serializeXmlDocument(doc)
    }

    private fun serializeXmlDocument(doc: Document): String {
        val writer = StringWriter()
        TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.INDENT, "yes")
            transform(DOMSource(doc), StreamResult(writer))
        }
        return writer.toString()
    }

    private fun createXmlNode(doc: Document, tag: String, keyName: String, rawValue: String): Element {
        val elem = doc.createElement(tag)
        elem.setAttribute("name", keyName)
        applyXmlNodeValue(elem, keyName, rawValue)
        return elem
    }

    private fun applyXmlNodeValue(node: Element, keyName: String, newValue: String) {
        val trimmed = newValue.trim()
        when (node.tagName) {
            "string" -> node.textContent = newValue
            "int" -> {
                val parsed = trimmed.toIntOrNull()
                    ?: throw IllegalArgumentException("Expected a 32-bit integer for '$keyName'")
                node.setAttribute("value", parsed.toString())
            }
            "long" -> {
                val parsed = trimmed.toLongOrNull()
                    ?: throw IllegalArgumentException("Expected a whole number for '$keyName'")
                node.setAttribute("value", parsed.toString())
            }
            "float" -> {
                val parsed = trimmed.toFloatOrNull()?.takeIf { it.isFinite() }
                    ?: throw IllegalArgumentException("Expected a decimal number for '$keyName'")
                node.setAttribute("value", parsed.toString())
            }
            "boolean" -> {
                val parsed = trimmed.lowercase(Locale.US).toBooleanStrictOrNull()
                    ?: throw IllegalArgumentException("Expected 'true' or 'false' for '$keyName'")
                node.setAttribute("value", parsed.toString())
            }
            else -> node.setAttribute("value", newValue)
        }
    }

    fun parseJsonEntries(relPath: String, jsonText: String): List<SaveEntry> {
        val entries = mutableListOf<SaveEntry>()
        runCatching {
            val extractedObj = StringCodec.extractJsonObject(jsonText)?.first
            if (extractedObj != null) {
                flattenJson(relPath, "", extractedObj, entries)
                return entries
            }
            val trimmed = jsonText.trim()
            if (trimmed.startsWith("[")) {
                flattenJsonArray(relPath, "", JSONArray(trimmed), entries)
            }
        }
        return entries
    }

    private fun flattenJson(
        relPath: String,
        prefix: String,
        obj: JSONObject,
        out: MutableList<SaveEntry>,
        depth: Int = 0
    ) {
        if (out.size >= MAX_ENTRIES_PER_FILE || depth > MAX_JSON_DEPTH) return
        val keys = obj.keys()
        while (keys.hasNext() && out.size < MAX_ENTRIES_PER_FILE) {
            val k = keys.next()
            val fullKey = if (prefix.isEmpty()) k else "$prefix.$k"
            when (val v = obj.opt(k)) {
                is JSONObject -> flattenJson(relPath, fullKey, v, out, depth + 1)
                is JSONArray -> flattenJsonArray(relPath, fullKey, v, out, depth + 1)
                is Number -> out += SaveEntry(relPath, SaveFormat.JSON_FILE, fullKey, "number", v.toString())
                is Boolean -> out += SaveEntry(relPath, SaveFormat.JSON_FILE, fullKey, "boolean", v.toString())
                is String -> out += SaveEntry(relPath, SaveFormat.JSON_FILE, fullKey, "string", v)
            }
        }
    }

    private fun flattenJsonArray(
        relPath: String,
        prefix: String,
        arr: JSONArray,
        out: MutableList<SaveEntry>,
        depth: Int = 0
    ) {
        if (out.size >= MAX_ENTRIES_PER_FILE || depth > MAX_JSON_DEPTH) return
        for (i in 0 until arr.length()) {
            if (out.size >= MAX_ENTRIES_PER_FILE) break
            val elemKey = "$prefix[$i]"
            when (val v = arr.opt(i)) {
                is JSONObject -> flattenJson(relPath, elemKey, v, out, depth + 1)
                is JSONArray -> flattenJsonArray(relPath, elemKey, v, out, depth + 1)
                is Number -> out += SaveEntry(relPath, SaveFormat.JSON_FILE, elemKey, "number", v.toString())
                is Boolean -> out += SaveEntry(relPath, SaveFormat.JSON_FILE, elemKey, "boolean", v.toString())
                is String -> out += SaveEntry(relPath, SaveFormat.JSON_FILE, elemKey, "string", v)
            }
        }
    }

    private fun applyJsonBatch(jsonText: String, mutations: List<BatchEntryMutation>): String {
        val decodedMeta = StringCodec.extractJsonObject(jsonText)?.second
        return if (decodedMeta != null) {
            val updatedCompact = serializeJsonRoot(
                applyJsonMutationsToRoot(decodedMeta.decodedText.trim(), mutations),
                indent = null
            )
            StringCodec.reencodeMatching(updatedCompact, decodedMeta)
        } else {
            serializeJsonRoot(applyJsonMutationsToRoot(jsonText, mutations), indent = 2)
        }
    }

    private fun applyJsonBatchCompact(jsonText: String, mutations: List<BatchEntryMutation>): String {
        return serializeJsonRoot(applyJsonMutationsToRoot(jsonText, mutations), indent = null)
    }

    private fun serializeJsonRoot(root: Any, indent: Int?): String = when (root) {
        is JSONObject -> if (indent != null) root.toString(indent) else root.toString()
        is JSONArray -> if (indent != null) root.toString(indent) else root.toString()
        else -> root.toString()
    }

    private fun applyJsonMutationsToRoot(jsonText: String, mutations: List<BatchEntryMutation>): Any {
        val trimmedJson = jsonText.trim()
        val root: Any = when {
            trimmedJson.startsWith("{") -> JSONObject(trimmedJson)
            trimmedJson.startsWith("[") -> JSONArray(trimmedJson)
            else -> throw IllegalArgumentException(
                "Expected a JSON object or array, but found '${trimmedJson.take(32)}'"
            )
        }
        for (mutation in mutations) {
            val trimmed = mutation.newValue.trim()
            val typedVal: Any = when (mutation.valueType.lowercase(Locale.US)) {
                "number", "int", "long", "float", "double" -> trimmed.toLongOrNull()
                    ?: trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
                    ?: throw IllegalArgumentException("Expected a valid number for '${mutation.keyPath}'")
                "boolean" -> trimmed.lowercase(Locale.US).toBooleanStrictOrNull()
                    ?: throw IllegalArgumentException("Expected 'true' or 'false' for '${mutation.keyPath}'")
                else -> mutation.newValue
            }
            putAtJsonPath(root, mutation.keyPath, typedVal, mutation.isNewKey)
        }
        return root
    }

    private fun putAtJsonPath(root: Any, fullPath: String, value: Any, allowCreate: Boolean) {
        var curr: Any = root
        var remaining = fullPath

        while (true) {
            when (curr) {
                is JSONObject -> {
                    if (curr.has(remaining) && curr.opt(remaining) !is JSONObject && curr.opt(remaining) !is JSONArray) {
                        curr.put(remaining, value)
                        return
                    }

                    var matchedObjPrefix: String? = null
                    var matchedArrPrefix: String? = null
                    val keys = curr.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val child = curr.opt(k)
                        if (child is JSONObject && remaining.startsWith("$k.")) {
                            if (matchedObjPrefix == null || k.length > matchedObjPrefix.length) {
                                matchedObjPrefix = k
                            }
                        } else if (child is JSONArray && remaining.startsWith("$k[")) {
                            if (matchedArrPrefix == null || k.length > matchedArrPrefix.length) {
                                matchedArrPrefix = k
                            }
                        }
                    }

                    val bestObjLen = matchedObjPrefix?.length ?: -1
                    val bestArrLen = matchedArrPrefix?.length ?: -1
                    if (bestObjLen >= 0 && bestObjLen >= bestArrLen) {
                        val key = matchedObjPrefix!!
                        curr = curr.getJSONObject(key)
                        remaining = remaining.substring(key.length + 1)
                        continue
                    }
                    if (bestArrLen >= 0) {
                        val key = matchedArrPrefix!!
                        curr = curr.getJSONArray(key)
                        remaining = remaining.substring(key.length)
                        continue
                    }

                    val dotIdx = remaining.indexOf('.')
                    val bracketIdx = remaining.indexOf('[')
                    if (dotIdx < 0 && bracketIdx < 0) {
                        require(allowCreate || curr.has(remaining)) { "JSON path '$fullPath' not found" }
                        curr.put(remaining, value)
                        return
                    }

                    require(dotIdx >= 0 && (bracketIdx < 0 || dotIdx < bracketIdx)) {
                        "JSON array path '$fullPath' not found"
                    }
                    val seg = remaining.substring(0, dotIdx)
                    val existing = curr.optJSONObject(seg)
                    curr = if (existing != null) {
                        existing
                    } else {
                        require(allowCreate) { "JSON path '$fullPath' not found" }
                        JSONObject().also { curr.put(seg, it) }
                    }
                    remaining = remaining.substring(dotIdx + 1)
                }

                is JSONArray -> {
                    require(remaining.startsWith("[")) { "Expected array index in '$fullPath'" }
                    val closeIdx = remaining.indexOf(']')
                    require(closeIdx > 1) { "Invalid array index in '$fullPath'" }
                    val index = remaining.substring(1, closeIdx).toIntOrNull()
                        ?: throw IllegalArgumentException("Invalid array index in '$fullPath'")
                    require(index in 0 until curr.length()) {
                        "Array index $index out of bounds (size ${curr.length()}) in '$fullPath'"
                    }
                    val after = remaining.substring(closeIdx + 1)
                    when {
                        after.isEmpty() -> {
                            curr.put(index, value)
                            return
                        }
                        after.startsWith(".") -> {
                            curr = curr.optJSONObject(index)
                                ?: throw IllegalArgumentException("Expected JSON object at index $index in '$fullPath'")
                            remaining = after.substring(1)
                        }
                        after.startsWith("[") -> {
                            curr = curr.optJSONArray(index)
                                ?: throw IllegalArgumentException("Expected JSON array at index $index in '$fullPath'")
                            remaining = after
                        }
                        else -> throw IllegalArgumentException("Unexpected path syntax '$after' in '$fullPath'")
                    }
                }

                else -> throw IllegalArgumentException("Cannot traverse non-container node in '$fullPath'")
            }
        }
    }
}
