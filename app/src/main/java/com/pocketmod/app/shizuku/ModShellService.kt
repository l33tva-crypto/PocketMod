package com.pocketmod.app.shizuku

import android.os.ParcelFileDescriptor
import com.pocketmod.app.IModShellService
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

class ModShellService : IModShellService.Stub() {

    private val safePkgRegex = Regex("^[A-Za-z0-9._]+$")

    @Volatile
    private var activeShellProcess: Process? = null

    private val ignoredExtensions = setOf(
        ".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".ico", ".svg",
        ".mp3", ".ogg", ".wav", ".m4a", ".aac", ".flac", ".mp4", ".webm", ".mkv",
        ".ttf", ".otf", ".woff", ".woff2",
        ".so", ".dex", ".odex", ".vdex", ".art", ".apk", ".zip", ".jar", ".gz", ".xz", ".7z",
        ".obb", ".unity3d", ".bundle", ".ab", ".pak", ".wasm", ".pkm", ".ktx", ".astc",
        ".bak", ".tmp", ".lock", ".lck", ".log", ".journal", ".wal", ".shm"
    )

    private val ignoredPathSegments = listOf(
        "/il2cpp/", "/unityshadercache/", "/shader/", "/cache/", "/caches/",
        "/webview/", "/app_webview/", "/code_cache/", "/crashlytics/", "/firebase/",
        "/google_analytics/", "/adcache/", "/vungle/", "/applovin/", "/mbridge/", "/pangle/"
    )

    override fun destroy() {
        exitProcess(0)
    }

    override fun execAsPackage(packageName: String, command: String): String {
        return runProcess(listOf("run-as", packageName, "sh", "-c", command))
    }

    override fun writeBase64AsPackage(
        packageName: String,
        relativePath: String,
        base64Content: String
    ): String {
        return writeSaveFileBase64(packageName, relativePath, base64Content, true)
    }

    override fun readSaveFile(packageName: String, relativePath: String): String {
        if (!safePkgRegex.matches(packageName)) return ""
        return if (relativePath.startsWith("ext:")) {
            val inner = sanitizeRelPath(relativePath.removePrefix("ext:")) ?: return ""
            val fullPath = "/sdcard/Android/data/$packageName/$inner"
            runProcess(listOf("cat", fullPath))
        } else {
            val safePath = sanitizeRelPath(relativePath) ?: return ""
            val escaped = safePath.replace("\"", "\\\"")
            runProcess(listOf("run-as", packageName, "sh", "-c", "cat \"$escaped\""))
        }
    }

    override fun writeSaveFileBase64(
        packageName: String,
        relativePath: String,
        base64Content: String,
        removeBak: Boolean
    ): String {
        if (!safePkgRegex.matches(packageName)) return "ERR: Invalid package name"

        val isExt = relativePath.startsWith("ext:")
        val innerRaw = if (isExt) relativePath.removePrefix("ext:") else relativePath
        val safeRel = sanitizeRelPath(innerRaw) ?: return "ERR: Invalid path"

        val cmd = if (isExt) {
            val fullPath = "/sdcard/Android/data/$packageName/$safeRel"
            val esc = fullPath.replace("\"", "\\\"")
            val bakCmd = if (removeBak) " && rm -f \"${esc}.bak\"" else ""
            listOf("sh", "-c", "base64 -d > \"$esc\"$bakCmd")
        } else {
            val esc = safeRel.replace("\"", "\\\"")
            val bakCmd = if (removeBak) " && rm -f \"${esc}.bak\"" else ""
            listOf("run-as", packageName, "sh", "-c", "base64 -d > \"$esc\"$bakCmd")
        }

        val pb = ProcessBuilder(cmd)
        pb.redirectErrorStream(true)
        val proc = pb.start()
        try {
            proc.outputStream.use { out ->
                out.write(base64Content.toByteArray(Charsets.UTF_8))
                out.flush()
            }
        } catch (_: IOException) {
            // Capture stderr/stdout below
        }
        val output = BufferedReader(InputStreamReader(proc.inputStream)).readText().trim()
        val code = proc.waitFor()
        return if (code == 0) "OK" else "ERR($code): $output"
    }

    private val sdkFileMarkers = listOf(
        "com.google.android.gms", "com.google.firebase", "firebase_", "admob", "applovin",
        "ironsource", "vungle", "mbridge", "pangle", "bytedance", "unityads", "unity.services",
        "adjust", "appsflyer", "branch", "crashlytics", "facebook", "fb_", "onesignal",
        "mixpanel", "amplitude", "flurry", "chromium", "webview"
    )

    private fun isSdkClutterFile(relPath: String): Boolean {
        val fileName = relPath.substringAfterLast('/').lowercase(Locale.US)
        return sdkFileMarkers.any { fileName.contains(it) }
    }

    override fun dumpPackageSavesToFd(
        packageName: String,
        outFd: ParcelFileDescriptor,
        includeExternal: Boolean
    ): String {
        if (!safePkgRegex.matches(packageName)) {
            runCatching { outFd.close() }
            return "ERR: Invalid package name"
        }

        return try {
            BufferedOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(outFd), 64 * 1024).use { out ->
                val pruneExpr = "\\( -iname cache -o -iname caches -o -iname il2cpp -o -iname unityshadercache -o -iname shader -o -iname webview -o -iname app_webview -o -iname code_cache -o -iname crashlytics -o -iname adcache -o -iname vungle -o -iname applovin -o -iname mbridge -o -iname pangle -o -iname firebase -o -iname unityanalytics \\) -prune -o -type f -printf '%s\\t%p\\n'"

                // 1. Single-pass find with built-in %s file size (eliminates N subshell forks!)
                val internalRaw = runProcess(
                    listOf("run-as", packageName, "sh", "-c", "find shared_prefs files databases -maxdepth 4 $pruneExpr 2>/dev/null")
                )
                val internalSmall = mutableListOf<String>()
                for (line in internalRaw.lineSequence()) {
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val sz = line.substring(0, tab).trim().toLongOrNull() ?: continue
                    val path = line.substring(tab + 1).trim().removePrefix("./")
                    if (path.isEmpty() || path.startsWith("run-as:") || path.startsWith("find:")) continue
                    if (!isCandidateFile(path) || isSdkClutterFile(path)) continue
                    if (sz in 1L..393_216L) {
                        if (internalSmall.size < 450) internalSmall += path
                    } else if (sz > 393_216L) {
                        out.write("PMS\t$path\t$sz\n".toByteArray(Charsets.UTF_8))
                    }
                }

                if (internalSmall.isNotEmpty()) {
                    val internalScript =
                        "while IFS= read -r f; do " +
                            "if [ -r \"\$f\" ]; then " +
                                "sz=\$(stat -c %s \"\$f\" 2>/dev/null); " +
                                "if [ -n \"\$sz\" ] && [ \"\$sz\" -gt 0 ] && [ \"\$sz\" -le 393216 ]; then " +
                                    "printf 'PMF\\t%s\\t%s\\n' \"\$f\" \"\$sz\"; " +
                                    "cat \"\$f\" 2>/dev/null; " +
                                "fi; " +
                            "fi; " +
                        "done"

                    streamBatchedFiles(
                        cmd = listOf("run-as", packageName, "sh", "-c", internalScript),
                        fileList = internalSmall,
                        out = out
                    )
                }

                // 2. External Android/data/<pkg>/files scan (Unity persistentDataPath)
                if (includeExternal) {
                    val extBase = "/sdcard/Android/data/$packageName"
                    val extRaw = runProcess(
                        listOf("sh", "-c", "if [ -d \"$extBase/files\" ]; then cd \"$extBase\" && find files -maxdepth 4 $pruneExpr 2>/dev/null; fi")
                    )
                    val extSmall = mutableListOf<String>()
                    for (line in extRaw.lineSequence()) {
                        val tab = line.indexOf('\t')
                        if (tab <= 0) continue
                        val sz = line.substring(0, tab).trim().toLongOrNull() ?: continue
                        val path = line.substring(tab + 1).trim().removePrefix("./")
                        if (path.isEmpty() || path.startsWith("find:")) continue
                        if (!isCandidateFile(path) || isSdkClutterFile(path)) continue
                        if (sz in 1L..524_288L) {
                            if (extSmall.size < 300) extSmall += path
                        } else if (sz > 524_288L) {
                            out.write("PMS\text:$path\t$sz\n".toByteArray(Charsets.UTF_8))
                        }
                    }

                    if (extSmall.isNotEmpty()) {
                        val extScript =
                            "cd \"$extBase\" 2>/dev/null || exit 0; " +
                            "while IFS= read -r f; do " +
                                "if [ -r \"\$f\" ]; then " +
                                    "sz=\$(stat -c %s \"\$f\" 2>/dev/null); " +
                                    "if [ -n \"\$sz\" ] && [ \"\$sz\" -gt 0 ] && [ \"\$sz\" -le 524288 ]; then " +
                                        "printf 'PMF\\text:%s\\t%s\\n' \"\$f\" \"\$sz\"; " +
                                        "cat \"\$f\" 2>/dev/null; " +
                                    "fi; " +
                                "fi; " +
                            "done"

                        streamBatchedFiles(
                            cmd = listOf("sh", "-c", extScript),
                            fileList = extSmall,
                            out = out
                        )
                    }
                }
                out.flush()
            }
            "OK"
        } catch (e: Exception) {
            "ERR: ${e.message}"
        }
    }

    private fun streamBatchedFiles(
        cmd: List<String>,
        fileList: List<String>,
        out: BufferedOutputStream
    ) {
        val pb = ProcessBuilder(cmd)
        pb.redirectErrorStream(false)
        val proc = pb.start()

        val writerThread = Thread {
            runCatching {
                proc.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                    for (path in fileList) {
                        writer.write(path)
                        writer.newLine()
                    }
                    writer.flush()
                }
            }
        }
        writerThread.start()

        val buffer = ByteArray(64 * 1024)
        proc.inputStream.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                out.write(buffer, 0, read)
            }
        }
        runCatching { writerThread.join(5000) }
        runCatching { proc.waitFor() }
    }

    private fun isCandidateFile(relPath: String): Boolean {
        val lower = relPath.lowercase(Locale.US)
        val wrapped = "/$lower"
        if (ignoredPathSegments.any { wrapped.contains(it) }) return false
        val fileName = lower.substringAfterLast('/')
        val dotIdx = fileName.lastIndexOf('.')
        if (dotIdx > 0) {
            val ext = fileName.substring(dotIdx)
            if (ext in ignoredExtensions) return false
        }
        return true
    }

    private fun sanitizeRelPath(path: String): String? {
        val clean = path.trim().removePrefix("./")
        if (clean.isEmpty() || clean.startsWith("/") || clean.contains("..") || clean.contains('\n') || clean.contains('\r')) {
            return null
        }
        return clean
    }

    override fun forceStop(packageName: String): String {
        if (!safePkgRegex.matches(packageName)) return "ERR: Invalid package name"
        return runProcess(listOf("am", "force-stop", packageName))
    }

    override fun installApkStream(
        apkFd: ParcelFileDescriptor,
        fileSize: Long,
        installerPackage: String?
    ): String {
        if (fileSize <= 0L) {
            runCatching { apkFd.close() }
            return "ERR: Invalid APK size ($fileSize)"
        }

        val cmd = mutableListOf("pm", "install", "-r")
        if (!installerPackage.isNullOrBlank()) {
            cmd += listOf("-i", installerPackage)
        }
        cmd += listOf("-S", fileSize.toString())

        val pb = ProcessBuilder(cmd)
        pb.redirectErrorStream(true)
        val proc = pb.start()

        try {
            ParcelFileDescriptor.AutoCloseInputStream(apkFd).use { input ->
                proc.outputStream.use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
        } catch (_: IOException) {
            // pm may close stdin early on validation/signature errors; capture stdout below
        }

        val output = BufferedReader(InputStreamReader(proc.inputStream)).readText().trim()
        val code = proc.waitFor()
        return if (code == 0 && output.contains("Success", ignoreCase = true)) {
            "OK: $output"
        } else {
            "ERR($code): ${output.ifBlank { "Install failed with exit code $code" }}"
        }
    }

    override fun dumpUsageStats(): String {
        val pb = ProcessBuilder("dumpsys", "usagestats")
        pb.redirectErrorStream(true)
        val proc = pb.start()

        val sb = StringBuilder(16 * 1024)
        val maxChars = 220_000
        var inUserZero = true
        var inPackagesSection = false

        try {
            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) continue

                    if (trimmed.startsWith("user=")) {
                        inUserZero = trimmed.startsWith("user=0")
                        inPackagesSection = false
                        if (inUserZero && sb.length < maxChars) {
                            sb.append(trimmed).append('\n')
                        }
                        continue
                    }

                    if (!inUserZero) continue

                    when {
                        trimmed.startsWith("In-memory ", ignoreCase = true) -> {
                            inPackagesSection = false
                            if (sb.length < maxChars) sb.append(trimmed).append('\n')
                        }
                        trimmed.startsWith("timeRange=", ignoreCase = true) -> {
                            if (sb.length < maxChars) sb.append(trimmed).append('\n')
                        }
                        trimmed.equals("packages", ignoreCase = true) -> {
                            inPackagesSection = true
                            if (sb.length < maxChars) sb.append("packages\n")
                        }
                        trimmed.equals("configurations", ignoreCase = true) ||
                            trimmed.equals("event aggregations", ignoreCase = true) ||
                            trimmed.equals("events", ignoreCase = true) ||
                            trimmed.startsWith("App Standby", ignoreCase = true) ||
                            trimmed.startsWith("Chooser counts", ignoreCase = true) -> {
                            inPackagesSection = false
                        }
                        inPackagesSection && trimmed.startsWith("package=") -> {
                            if (sb.length < maxChars) sb.append(trimmed).append('\n')
                        }
                    }
                }
            }
        } catch (e: Exception) {
            return "ERR: ${e.message}"
        } finally {
            runCatching { proc.waitFor() }
        }

        return sb.toString()
    }

    override fun resetUsageStats(packageName: String): String {
        if (!safePkgRegex.matches(packageName)) {
            return "ERR: Invalid package name"
        }
        val notes = mutableListOf<String>()

        val delWithUser = runProcessWithCode(listOf("cmd", "usagestats", "delete-package-data", packageName, "-u", "0"))
        val delRes = if (delWithUser.first == 0) {
            delWithUser
        } else {
            runProcessWithCode(listOf("cmd", "usagestats", "delete-package-data", packageName))
        }
        if (delRes.first == 0) {
            notes += "deleted usage data"
        } else if (delRes.second.isNotBlank()) {
            notes += "delete-package-data: ${delRes.second.trim()}"
        }

        val clearTs = runProcessWithCode(listOf("cmd", "usagestats", "clear-last-used-timestamps", packageName))
        if (clearTs.first == 0) {
            notes += "cleared last-used timestamps"
        } else if (clearTs.second.isNotBlank()) {
            notes += "clear-last-used: ${clearTs.second.trim()}"
        }

        return if (delRes.first == 0 || clearTs.first == 0) {
            "OK: ${notes.joinToString(", ")}"
        } else {
            "ERR: ${notes.joinToString(" | ").ifBlank { "Android rejected usagestats reset" }}"
        }
    }

    override fun execShellCommand(
        command: String,
        runAsPackage: String?,
        timeoutSeconds: Int
    ): String {
        val rawTrimmed = command.trim()
        if (rawTrimmed.isEmpty()) {
            return "EXIT:0\n"
        }

        // Automatically strip leading "adb shell " if pasted from a guide (just like aShell)
        val cleanCmd = when {
            rawTrimmed.startsWith("adb shell ", ignoreCase = true) -> rawTrimmed.substring(10).trim()
            rawTrimmed.equals("adb shell", ignoreCase = true) -> ""
            else -> rawTrimmed
        }
        if (cleanCmd.isEmpty()) {
            return "EXIT:0\n"
        }

        val targetPkg = runAsPackage?.trim().orEmpty()
        val cmdList = if (targetPkg.isNotEmpty()) {
            if (!safePkgRegex.matches(targetPkg)) {
                return "EXIT:1\nInvalid package name: $targetPkg"
            }
            listOf("run-as", targetPkg, "sh", "-c", cleanCmd)
        } else {
            listOf("sh", "-c", cleanCmd)
        }

        val timeoutSec = timeoutSeconds.coerceIn(3, 120).toLong()
        val maxChars = 220_000
        val sb = StringBuilder(4096)
        var truncated = false
        var proc: Process? = null

        return try {
            val pb = ProcessBuilder(cmdList)
            pb.redirectErrorStream(true)
            proc = pb.start()
            activeShellProcess = proc

            val p = proc
            val readerThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(p.inputStream)).use { reader ->
                        val buf = CharArray(4096)
                        while (true) {
                            val n = reader.read(buf)
                            if (n <= 0) break
                            synchronized(sb) {
                                if (sb.length < maxChars) {
                                    val allow = (maxChars - sb.length).coerceAtMost(n)
                                    sb.append(buf, 0, allow)
                                    if (allow < n) truncated = true
                                } else {
                                    truncated = true
                                }
                            }
                        }
                    }
                }
            }
            readerThread.start()

            val finished = p.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                runCatching { p.destroyForcibly() }
                runCatching { readerThread.join(1500) }
                val out = synchronized(sb) { sb.toString() }
                "EXIT:124\n$out\n[Command timed out after ${timeoutSec}s — stopped]"
            } else {
                runCatching { readerThread.join(2500) }
                val code = p.exitValue()
                val out = synchronized(sb) { sb.toString() }
                val suffix = if (truncated) "\n\n[Output truncated at 220 KB — narrow your grep/find filter]" else ""
                "EXIT:$code\n$out$suffix"
            }
        } catch (e: Exception) {
            "EXIT:-1\nShell error: ${e.message}"
        } finally {
            if (activeShellProcess === proc) {
                activeShellProcess = null
            }
        }
    }

    override fun cancelActiveShell() {
        val p = activeShellProcess
        if (p != null) {
            runCatching { p.destroyForcibly() }
            activeShellProcess = null
        }
    }

    override fun uninstallPackage(packageName: String, keepData: Boolean): String {
        if (!safePkgRegex.matches(packageName)) {
            return "ERR: Invalid package name"
        }
        // Force-stop first so nothing is locked
        runCatching { runProcess(listOf("am", "force-stop", packageName)) }

        val cmd = mutableListOf("pm", "uninstall")
        if (keepData) cmd += "-k"
        cmd += listOf("--user", "0", packageName)

        var res = runProcessWithCode(cmd)
        if (res.first != 0 || !res.second.contains("Success", ignoreCase = true)) {
            val fallbackCmd = mutableListOf("pm", "uninstall")
            if (keepData) fallbackCmd += "-k"
            fallbackCmd += packageName
            res = runProcessWithCode(fallbackCmd)
        }
        val out = res.second.trim()
        return if (res.first == 0 && out.contains("Success", ignoreCase = true)) {
            "OK: $out"
        } else {
            "ERR(${res.first}): ${out.ifBlank { "Uninstall failed" }}"
        }
    }

    private fun runProcess(cmd: List<String>): String {
        val pb = ProcessBuilder(cmd)
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val out = BufferedReader(InputStreamReader(proc.inputStream)).readText()
        proc.waitFor()
        return out
    }

    private fun runProcessWithCode(cmd: List<String>): Pair<Int, String> {
        val pb = ProcessBuilder(cmd)
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val out = BufferedReader(InputStreamReader(proc.inputStream)).readText()
        val code = proc.waitFor()
        return code to out
    }
}
