package com.pocketmod.app.builder

import android.content.Context
import android.util.Base64
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class AppTemplatePreset(
    val id: String,
    val label: String,
    val subtitle: String,
    val defaultAppName: String,
    val defaultPackageSuffix: String,
    val defaultPrompt: String
) {
    CUSTOM_IDEA(
        id = "custom",
        label = "Custom App Idea",
        subtitle = "Describe any tool, tracker, dashboard, or utility you want in plain English.",
        defaultAppName = "MyCustomApp",
        defaultPackageSuffix = "mycustomapp",
        defaultPrompt = "Create a dark AMOLED pink & black daily habit and goal tracker with a clean card list, quick +1 buttons, progress bar, and local SharedPreferences persistence."
    ),
    WEB_WRAPPER(
        id = "web_app",
        label = "Web App / Site Wrapper",
        subtitle = "Turns any URL or web tool into a standalone full-screen Android APK with back navigation.",
        defaultAppName = "WebPortal",
        defaultPackageSuffix = "webportal",
        defaultPrompt = "https://github.com"
    ),
    COUNTER_TRACKER(
        id = "tracker",
        label = "Counter & Ledger Tracker",
        subtitle = "Track numbers, budgets, P&L, workouts, or inventory with history log and reset.",
        defaultAppName = "PocketLedger",
        defaultPackageSuffix = "pocketledger",
        defaultPrompt = "Track daily counts, totals, and notes with +1 / +5 / +10 quick buttons and saved history."
    ),
    FLOATING_NOTES(
        id = "notes",
        label = "Quick Vault Notes",
        subtitle = "Instant offline scratchpad with tagged notes, copy button, and auto-save.",
        defaultAppName = "QuickVault",
        defaultPackageSuffix = "quickvault",
        defaultPrompt = "Fast offline notes and snippet vault with search, one-tap copy, and dark theme."
    ),
    SOUND_BOARD(
        id = "soundboard",
        label = "Tone & Beat Pad",
        subtitle = "Interactive grid of synth/percussion pads powered by Android ToneGenerator / AudioTrack.",
        defaultAppName = "PocketPads",
        defaultPackageSuffix = "pocketpads",
        defaultPrompt = "8-pad interactive beat and tone grid with BPM tempo control and visual flash feedback."
    ),
    VIDEO_3D_FILTER(
        id = "video_3d_filter",
        label = "3D Video Filter Studio",
        subtitle = "Pick any real gallery video, apply animated 3D perspective/hologram/neon/cyber-mesh filters & face-tracked 3D overlays, and export MP4.",
        defaultAppName = "Prism3DVideo",
        defaultPackageSuffix = "prism3dvideo",
        defaultPrompt = "Animated 3D Cyber-Holo & Neon Depth video filter studio with real gallery video picker, live animated 3D wireframe/particle/tilt overlays, and hardware MP4 export."
    ),
    VIGGLE_OVERLAY(
        id = "viggle_overlay",
        label = "Viggle Body Overlay",
        subtitle = "Offline ML Kit Pose Tracking + Selfie Segmentation: pin your character image/rig onto a driving video or cut yourself out onto any background.",
        defaultAppName = "MotionOverlayStudio",
        defaultPackageSuffix = "motionoverlaystudio",
        defaultPrompt = "Offline body-tracked character puppet & video background cutout studio using ML Kit Pose Detection (33 landmarks) and Selfie Segmentation."
    )
}

enum class GeminiModelOption(
    val modelId: String,
    val label: String,
    val badge: String,
    val description: String
) {
    GEMINI_3_8_FLASH(
        modelId = "gemini-3.8-flash",
        label = "Gemini 3.8 Flash",
        badge = "RECOMMENDED",
        description = "Fast, balanced coding & Jetpack Compose UI generation."
    ),
    GEMINI_3_5_FLASH_LITE(
        modelId = "gemini-3.5-flash-lite",
        label = "Gemini 3.5 Flash-Lite",
        badge = "FASTEST / LITE",
        description = "Lowest-latency, lightweight model for rapid app scaffolding."
    ),
    GEMINI_3_1_PRO(
        modelId = "gemini-3.1-pro-preview",
        label = "Gemini 3.1 Pro",
        badge = "DEEP REASONING",
        description = "Complex multi-screen app logic, state management, and math."
    ),
    GEMINI_4_HYDROGEN(
        modelId = "gemini-4-hydrogen",
        label = "Gemini 4 Hydrogen",
        badge = "GEN 4",
        description = "Next-gen everyday coding & multi-step reasoning model."
    ),
    GEMINI_4_CARBON(
        modelId = "gemini-4-carbon",
        label = "Gemini 4 Carbon",
        badge = "FRONTIER",
        description = "Highest-capability frontier model for complex apps (paid API tier)."
    )
}

@Immutable
data class AppBuilderCredentials(
    val geminiApiKey: String = "",
    val geminiModelId: String = GeminiModelOption.GEMINI_3_8_FLASH.modelId,
    val githubToken: String = "",
    val githubOwner: String = "",
    val githubRepo: String = ""
)

@Immutable
data class BuiltProjectResult(
    val zipFile: File,
    val appName: String,
    val packageName: String,
    val usedGeminiAi: Boolean,
    val modelUsed: String,
    val summary: String
)

object SelfBuildAppEngine {

    private const val PREF_NAME = "pocketmod_self_builder"

    fun loadCredentials(context: Context): AppBuilderCredentials {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val savedModel = sp.getString("gemini_model_id", GeminiModelOption.GEMINI_3_8_FLASH.modelId)
            ?.takeIf { it.isNotBlank() }
            ?: GeminiModelOption.GEMINI_3_8_FLASH.modelId
        return AppBuilderCredentials(
            geminiApiKey = sp.getString("gemini_api_key", "") ?: "",
            geminiModelId = savedModel,
            githubToken = sp.getString("github_token", "") ?: "",
            githubOwner = sp.getString("github_owner", "") ?: "",
            githubRepo = sp.getString("github_repo", "") ?: ""
        )
    }

    fun saveCredentials(context: Context, creds: AppBuilderCredentials) {
        val cleanModel = creds.geminiModelId.trim().ifBlank { GeminiModelOption.GEMINI_3_8_FLASH.modelId }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString("gemini_api_key", creds.geminiApiKey.trim())
            .putString("gemini_model_id", cleanModel)
            .putString("github_token", creds.githubToken.trim())
            .putString("github_owner", creds.githubOwner.trim())
            .putString("github_repo", creds.githubRepo.trim())
            .apply()
    }

    /**
     * Queries Google's live Gemini API `/v1beta/models` list with the user's API key so they can pick any
     * model enabled on their account.
     */
    suspend fun fetchAvailableGeminiModels(apiKey: String): List<String> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        require(cleanKey.isNotEmpty()) { "Enter your Gemini API key first." }
        val url = "https://generativelanguage.googleapis.com/v1beta/models?key=$cleanKey"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            require(code in 200..299) { "Google API returned HTTP $code: ${body.take(140)}" }
            val modelsArr = JSONObject(body).optJSONArray("models") ?: JSONArray()
            val out = mutableListOf<String>()
            for (i in 0 until modelsArr.length()) {
                val obj = modelsArr.getJSONObject(i)
                val methods = obj.optJSONArray("supportedGenerationMethods") ?: continue
                var supportsGenerate = false
                for (j in 0 until methods.length()) {
                    if (methods.optString(j) == "generateContent") {
                        supportsGenerate = true
                        break
                    }
                }
                if (!supportsGenerate) continue
                val rawName = obj.optString("name").removePrefix("models/")
                if (rawName.startsWith("gemini-", ignoreCase = true) &&
                    !rawName.contains("tts", ignoreCase = true) &&
                    !rawName.contains("image", ignoreCase = true) &&
                    !rawName.contains("audio", ignoreCase = true) &&
                    !rawName.contains("live", ignoreCase = true) &&
                    !rawName.contains("embedding", ignoreCase = true)
                ) {
                    out += rawName
                }
            }
            out.distinct()
        } finally {
            conn.disconnect()
        }
    }

    fun sanitizePackageName(rawAppName: String, customPkg: String): String {
        val trimmedPkg = customPkg.trim().lowercase(Locale.US)
        if (trimmedPkg.matches(Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$"))) {
            return trimmedPkg
        }
        val slug = rawAppName.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]"), "")
            .ifBlank { "customapp" }
            .let { if (it.first().isDigit()) "app$it" else it }
        return "com.pocketmod.generated.$slug"
    }

    /**
     * Generates a complete, ready-to-compile Kotlin + Jetpack Compose + GitHub Actions Android project ZIP.
     * If a Gemini API key is configured, calls Gemini directly from the phone to tailor `MainActivity.kt`
     * to the user's description (with automatic fallback to verified offline Compose templates).
     */
    suspend fun generateAndroidProjectZip(
        context: Context,
        appNameInput: String,
        packageInput: String,
        preset: AppTemplatePreset,
        featureSpec: String,
        geminiApiKey: String,
        geminiModelId: String = GeminiModelOption.GEMINI_3_8_FLASH.modelId,
        onStatus: (String) -> Unit
    ): BuiltProjectResult = withContext(Dispatchers.IO) {
        val appName = appNameInput.trim().ifBlank { preset.defaultAppName }
        val pkgName = sanitizePackageName(appName, packageInput)
        val pkgPath = pkgName.replace('.', '/')
        val spec = featureSpec.trim().ifBlank { preset.defaultPrompt }

        val outDir = File(context.cacheDir, "selfbuilder").apply { mkdirs() }
        val safeFileSlug = appName.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "CustomApp" }
        val zipFile = File(outDir, "${safeFileSlug}_AndroidProject.zip")

        var usedAi = false
        var mainActivityKt: String? = null

        val chosenModel = geminiModelId.trim().ifBlank { GeminiModelOption.GEMINI_3_8_FLASH.modelId }
        if (geminiApiKey.isNotBlank() && preset != AppTemplatePreset.WEB_WRAPPER && preset != AppTemplatePreset.VIDEO_3D_FILTER && preset != AppTemplatePreset.VIGGLE_OVERLAY) {
            onStatus("Generating custom Kotlin Compose UI with $chosenModel...")
            mainActivityKt = runCatching {
                generateComposeScreenWithGemini(
                    apiKey = geminiApiKey.trim(),
                    modelId = chosenModel,
                    appName = appName,
                    packageName = pkgName,
                    userSpec = spec
                )
            }.getOrNull()
            if (!mainActivityKt.isNullOrBlank()) {
                usedAi = true
            } else {
                onStatus("$chosenModel unavailable — using verified offline Compose template...")
            }
        }

        if (mainActivityKt.isNullOrBlank()) {
            onStatus("Building verified offline Jetpack Compose project...")
            mainActivityKt = buildOfflineTemplateMainActivity(
                appName = appName,
                packageName = pkgName,
                preset = preset,
                spec = spec
            )
        }

        onStatus("Packaging Gradle project & GitHub Actions workflow...")
        val files = linkedMapOf<String, ByteArray>()
        files["README.md"] = buildProjectReadme(appName, pkgName, spec, usedAi).toByteArray(Charsets.UTF_8)
        files["settings.gradle.kts"] = buildSettingsGradle(safeFileSlug).toByteArray(Charsets.UTF_8)
        files["build.gradle.kts"] = buildRootGradle().toByteArray(Charsets.UTF_8)
        files["gradle.properties"] = buildGradleProperties().toByteArray(Charsets.UTF_8)
        files["app/build.gradle.kts"] = buildAppGradle(pkgName, preset).toByteArray(Charsets.UTF_8)
        files["app/proguard-rules.pro"] = "# Keep generated classes\n".toByteArray(Charsets.UTF_8)
        files["app/src/main/AndroidManifest.xml"] = buildAndroidManifest(appName, preset == AppTemplatePreset.WEB_WRAPPER).toByteArray(Charsets.UTF_8)
        files["app/src/main/java/$pkgPath/MainActivity.kt"] = mainActivityKt.toByteArray(Charsets.UTF_8)
        files[".github/workflows/build-apk.yml"] = buildGitHubWorkflowYml(safeFileSlug).toByteArray(Charsets.UTF_8)

        // Reuse PocketMod's bundled signing keystore so generated APKs also support in-place updates
        runCatching {
            context.assets.open("mod_signer.p12").use { input ->
                files["app/release-signer.p12"] = input.readBytes()
            }
        }

        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            for ((path, bytes) in files) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(bytes)
                zos.closeEntry()
            }
        }

        onStatus("Created ${zipFile.name}")
        BuiltProjectResult(
            zipFile = zipFile,
            appName = appName,
            packageName = pkgName,
            usedGeminiAi = usedAi,
            modelUsed = if (usedAi) chosenModel else "Offline Template",
            summary = if (usedAi) {
                "Generated custom Kotlin + Compose project with $chosenModel ($pkgName)."
            } else {
                "Generated verified offline Kotlin + Compose project ($pkgName)."
            }
        )
    }

    /**
     * Pushes the generated project ZIP directly to the user's GitHub repository via GitHub Contents API,
     * polls GitHub Actions until the APK finishes compiling, downloads the `app-release.apk` artifact,
     * and saves it straight into PocketMod's `cacheDir/modstudio` vault ready to install!
     */
    suspend fun pushAndBuildOnGitHub(
        context: Context,
        projectZip: File,
        creds: AppBuilderCredentials,
        onStatus: (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val token = creds.githubToken.trim()
        val owner = creds.githubOwner.trim()
        val repo = creds.githubRepo.trim()
        require(token.isNotEmpty() && owner.isNotEmpty() && repo.isNotEmpty()) {
            "Enter your GitHub Token, Username/Owner, and Repository name first."
        }

        // 0. Check repo access & auto-detect default branch (main vs master)
        onStatus("Checking $owner/$repo on GitHub...")
        ensureRepositoryExists(
        token = token,
        owner = owner,
        repoName = repo,
        isPrivate = true
    ).getOrThrow()
        val repoUrl = "https://api.github.com/repos/$owner/$repo"
        val repoConn = (URL(repoUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "PocketMod-SelfBuilder")
        }
        val repoCode = repoConn.responseCode
        val repoBody = (if (repoCode in 200..299) repoConn.inputStream else repoConn.errorStream)
            ?.bufferedReader()?.readText().orEmpty()
        repoConn.disconnect()
        require(repoCode in 200..299) {
            when (repoCode) {
                401 -> "GitHub token rejected (HTTP 401). Double-check that your token is copied cleanly and not expired."
                403 -> "GitHub access denied (HTTP 403). Make sure your token has repo + workflow permissions."
                404 -> "Repository $owner/$repo not found (HTTP 404). Check the exact username and repo name (and ensure it has a README/initial commit)."
                else -> "GitHub check failed (HTTP $repoCode): ${repoBody.take(140)}"
            }
        }
        val defaultBranch = JSONObject(repoBody).optString("default_branch", "main").ifBlank { "main" }

        // Helper to upload or update a single file on GitHub Contents API
        fun uploadFileToGitHub(repoPath: String, rawBytes: ByteArray, commitMessage: String): String {
            val fileApiUrl = "https://api.github.com/repos/$owner/$repo/contents/$repoPath"
            var existingSha: String? = null
            runCatching {
                val getConn = (URL("$fileApiUrl?ref=$defaultBranch").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "PocketMod-SelfBuilder")
                }
                if (getConn.responseCode == 200) {
                    val body = getConn.inputStream.bufferedReader().readText()
                    existingSha = JSONObject(body).optString("sha").takeIf { it.isNotBlank() }
                }
                getConn.disconnect()
            }

            val b64Content = Base64.encodeToString(rawBytes, Base64.NO_WRAP)
            val putPayload = JSONObject().apply {
                put("message", commitMessage)
                put("content", b64Content)
                put("branch", defaultBranch)
                if (existingSha != null) put("sha", existingSha)
            }

            val putConn = (URL(fileApiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("User-Agent", "PocketMod-SelfBuilder")
            }
            putConn.outputStream.use { it.write(putPayload.toString().toByteArray(Charsets.UTF_8)) }
            val putCode = putConn.responseCode
            val putResp = (if (putCode in 200..299) putConn.inputStream else putConn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            putConn.disconnect()
            require(putCode in 200..299) {
                if (putCode == 403 || putCode == 404) {
                    "Upload of $repoPath failed (HTTP $putCode). Ensure your token includes 'workflow' + 'repo' (Contents & Workflows Read/Write) scopes."
                } else {
                    "GitHub upload of $repoPath failed (HTTP $putCode): ${putResp.take(180)}"
                }
            }
            return putResp
        }

        // 1. Extract and upload .github/workflows/build-apk.yml directly into the repo so GitHub Actions detects it automatically!
        val workflowBytes = runCatching {
            var found: ByteArray? = null
            ZipInputStream(BufferedInputStream(projectZip.inputStream())).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (!entry.isDirectory && entry.name == ".github/workflows/build-apk.yml") {
                        found = zis.readBytes()
                        break
                    }
                    zis.closeEntry()
                }
            }
            found
        }.getOrNull()

        if (workflowBytes != null && workflowBytes.isNotEmpty()) {
            onStatus("Installing .github/workflows/build-apk.yml on $owner/$repo...")
            uploadFileToGitHub(
                repoPath = ".github/workflows/build-apk.yml",
                rawBytes = workflowBytes,
                commitMessage = "Add build-apk.yml workflow via PocketMod App Maker"
            )
        }

        // 2. Upload project ZIP to the repo root (triggers the workflow automatically)
        val targetPath = projectZip.name
        onStatus("Uploading $targetPath to GitHub ($defaultBranch)...")
        val putResp = uploadFileToGitHub(
            repoPath = targetPath,
            rawBytes = projectZip.readBytes(),
            commitMessage = "Build ${projectZip.nameWithoutExtension} via PocketMod App Maker"
        )

        val commitSha = runCatching {
            JSONObject(putResp).getJSONObject("commit").getString("sha")
        }.getOrNull()

        // 3. Poll GitHub Actions workflow runs for this commit
        onStatus("Waiting for GitHub Actions cloud build to start...")
        delay(5_000L)
        val runsUrl = "https://api.github.com/repos/$owner/$repo/actions/runs?branch=$defaultBranch&per_page=5"
        var completedRunId: Long? = null
        for (attempt in 1..48) {
            val rConn = (URL(runsUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "PocketMod-SelfBuilder")
            }
            val rCode = rConn.responseCode
            val rBody = if (rCode in 200..299) rConn.inputStream.bufferedReader().readText() else ""
            rConn.disconnect()

            if (rCode in 200..299 && rBody.isNotEmpty()) {
                val runs = JSONObject(rBody).optJSONArray("workflow_runs") ?: JSONArray()
                for (i in 0 until runs.length()) {
                    val runObj = runs.getJSONObject(i)
                    val headSha = runObj.optString("head_sha")
                    if (commitSha != null && headSha != commitSha) continue
                    val status = runObj.optString("status")
                    val conclusion = runObj.optString("conclusion")
                    val runId = runObj.optLong("id")
                    if (status == "completed") {
                        require(conclusion == "success") {
                            "GitHub Actions build finished with conclusion: $conclusion (check Actions tab)."
                        }
                        completedRunId = runId
                        break
                    } else {
                        onStatus("Building APK in GitHub Actions ($status • check $attempt/48)...")
                    }
                }
            }
            if (completedRunId != null) break
            delay(5_000L)
        }
        val runId = completedRunId ?: throw IllegalStateException("Timed out waiting for GitHub Actions build.")

        // 4. Download artifact ZIP and extract APK into PocketMod's Modded APKs vault
        onStatus("Downloading built APK artifact...")
        val artifactsUrl = "https://api.github.com/repos/$owner/$repo/actions/runs/$runId/artifacts"
        val aConn = (URL(artifactsUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "PocketMod-SelfBuilder")
        }
        val aBody = aConn.inputStream.bufferedReader().readText()
        aConn.disconnect()
        val artifacts = JSONObject(aBody).optJSONArray("artifacts") ?: JSONArray()
        require(artifacts.length() > 0) { "No APK artifact found on completed workflow run." }
        val downloadUrl = artifacts.getJSONObject(0).getString("archive_download_url")

        val studioDir = File(context.cacheDir, "modstudio").apply { mkdirs() }
        val outApk = File(studioDir, "${projectZip.nameWithoutExtension.removeSuffix("_AndroidProject")}_built.apk")

        var dlUrl = downloadUrl
        var dlConn: HttpURLConnection? = null
        for (hop in 0..4) {
            val c = (URL(dlUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                if (hop == 0) setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("User-Agent", "PocketMod-SelfBuilder")
            }
            val code = c.responseCode
            if (code in 301..308) {
                dlUrl = c.getHeaderField("Location") ?: break
                c.disconnect()
            } else {
                dlConn = c
                break
            }
        }
        val finalConn = dlConn ?: throw IllegalStateException("Failed to follow artifact redirect.")
        try {
            require(finalConn.responseCode in 200..299) { "Artifact download HTTP ${finalConn.responseCode}" }
            ZipInputStream(BufferedInputStream(finalConn.inputStream)).use { zis ->
                var extracted = false
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true)) {
                        outApk.outputStream().use { out -> zis.copyTo(out) }
                        extracted = true
                        break
                    }
                    zis.closeEntry()
                }
                require(extracted && outApk.length() > 0L) { "Artifact archive did not contain an APK." }
            }
        } finally {
            finalConn.disconnect()
        }

        onStatus("Built & ready to install: ${outApk.name}")
        outApk
    }

    /**
     * Reads an existing generated Android project ZIP (`MainActivity.kt`), sends the current code
     * plus the user's update instruction to the selected Gemini model, writes the updated Kotlin code
     * back into a new ZIP (preserving `release-signer.p12`, `build.gradle.kts`, and GitHub workflow),
     * and returns the updated `BuiltProjectResult`.
     */
    suspend fun updateExistingProjectZip(
        context: Context,
        existingProject: BuiltProjectResult,
        updateInstruction: String,
        geminiApiKey: String,
        geminiModelId: String = GeminiModelOption.GEMINI_3_8_FLASH.modelId,
        onStatus: (String) -> Unit
    ): BuiltProjectResult = withContext(Dispatchers.IO) {
        val cleanKey = geminiApiKey.trim()
        require(cleanKey.isNotEmpty()) {
            "Enter and save your Gemini API key in AI Model & GitHub Auto-Builder Keys first."
        }
        val cleanInstruction = updateInstruction.trim()
        require(cleanInstruction.isNotEmpty()) {
            "Describe what you want updated in this app."
        }
        val chosenModel = geminiModelId.trim().ifBlank { GeminiModelOption.GEMINI_3_8_FLASH.modelId }

        onStatus("Reading ${existingProject.zipFile.name}...")
        val entries = linkedMapOf<String, ByteArray>()
        var mainActivityPath: String? = null
        var currentMainKt: String? = null

        ZipInputStream(BufferedInputStream(existingProject.zipFile.inputStream())).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val bytes = zis.readBytes()
                    entries[entry.name] = bytes
                    if (entry.name.endsWith("/MainActivity.kt")) {
                        mainActivityPath = entry.name
                        currentMainKt = bytes.toString(Charsets.UTF_8)
                    }
                }
                zis.closeEntry()
            }
        }

        val targetPath = mainActivityPath
            ?: throw IllegalStateException("MainActivity.kt not found inside ${existingProject.zipFile.name}.")
        val sourceCode = currentMainKt
            ?: throw IllegalStateException("Could not read MainActivity.kt source code.")

        onStatus("Applying your changes with $chosenModel...")
        val updatedKt = updateComposeScreenWithGemini(
            apiKey = cleanKey,
            modelId = chosenModel,
            appName = existingProject.appName,
            packageName = existingProject.packageName,
            currentCode = sourceCode,
            updateInstruction = cleanInstruction
        ) ?: throw IllegalStateException("$chosenModel could not return valid updated Kotlin code. Try again or pick another model.")

        entries[targetPath] = updatedKt.toByteArray(Charsets.UTF_8)

        val outZip = existingProject.zipFile
        ZipOutputStream(FileOutputStream(outZip)).use { zos ->
            for ((path, bytes) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(bytes)
                zos.closeEntry()
            }
        }

        onStatus("Updated ${outZip.name} with $chosenModel!")
        BuiltProjectResult(
            zipFile = outZip,
            appName = existingProject.appName,
            packageName = existingProject.packageName,
            usedGeminiAi = true,
            modelUsed = chosenModel,
            summary = "Updated ${existingProject.appName} with $chosenModel (${existingProject.packageName})."
        )
    }

    private fun updateComposeScreenWithGemini(
        apiKey: String,
        modelId: String,
        appName: String,
        packageName: String,
        currentCode: String,
        updateInstruction: String
    ): String? {
        val safeModel = modelId.removePrefix("models/").trim().ifBlank { GeminiModelOption.GEMINI_3_8_FLASH.modelId }
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$safeModel:generateContent?key=$apiKey"
        val promptText = """
            You are updating an existing Android Jetpack Compose `MainActivity.kt` file for the app "$appName" in package `$packageName`.
            Requirements:
            - Output ONLY the complete, updated, compilable Kotlin source code for `MainActivity.kt`.
            - Keep all existing features, imports, and dependencies intact unless the user explicitly asks to remove them.
            - Use ONLY imports that are already present in the current file or standard `androidx.compose.*` / Android SDK classes.
            - Do NOT wrap output in markdown backticks or explanations.

            USER UPDATE REQUEST:
            $updateInstruction

            CURRENT MainActivity.kt:
            $currentCode
        """.trimIndent()

        val bodyJson = JSONObject().apply {
            put("contents", JSONArray().put(
                JSONObject().put("parts", JSONArray().put(
                    JSONObject().put("text", promptText)
                ))
            ))
        }

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 45_000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        conn.outputStream.use { it.write(bodyJson.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            return null
        }
        val resp = conn.inputStream.bufferedReader().readText()
        conn.disconnect()

        val rawText = JSONObject(resp)
            .getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
            .trim()
            .removePrefix("```kotlin")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        return if (rawText.contains("class MainActivity") && rawText.contains("setContent")) rawText else null
    }

    private fun generateComposeScreenWithGemini(
        apiKey: String,
        modelId: String,
        appName: String,
        packageName: String,
        userSpec: String
    ): String? {
        val safeModel = modelId.removePrefix("models/").trim().ifBlank { GeminiModelOption.GEMINI_3_8_FLASH.modelId }
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$safeModel:generateContent?key=$apiKey"
        val systemInstruction = """
            Output ONLY valid, self-contained Kotlin source code for `MainActivity.kt` in package `$packageName`.
            Requirements:
            - Must compile cleanly with Kotlin 2.0, Android SDK 35, and Jetpack Compose Material 3 (`androidx.compose.material3.*`).
            - Use ONLY standard `androidx.compose.*` and Android SDK imports (no third-party icon libraries like `material-icons-extended`).
            - Persist user data in `context.getSharedPreferences("app_data", Context.MODE_PRIVATE)`.
            - Use a sleek dark AMOLED Black & Pink color scheme (`Color(0xFF07050A)` background, `Color(0xFFFF5CA1)` primary).
            - App title: "$appName".
            - Do NOT wrap output in markdown backticks or explanations.
        """.trimIndent()

        val bodyJson = JSONObject().apply {
            put("contents", JSONArray().put(
                JSONObject().put("parts", JSONArray().put(
                    JSONObject().put("text", "$systemInstruction\n\nBuild this app:\n$userSpec")
                ))
            ))
        }

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 35_000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        conn.outputStream.use { it.write(bodyJson.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            return null
        }
        val resp = conn.inputStream.bufferedReader().readText()
        conn.disconnect()

        val rawText = JSONObject(resp)
            .getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
            .trim()
            .removePrefix("```kotlin")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        return if (rawText.contains("class MainActivity") && rawText.contains("setContent")) rawText else null
    }

    private fun buildSettingsGradle(projectName: String): String = """
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "$projectName"
include(":app")
""".trimIndent() + "\n"

    private fun buildRootGradle(): String = """
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}
""".trimIndent() + "\n"

    private fun buildGradleProperties(): String = """
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
android.useAndroidX=true
kotlin.code.style=official
android.nonTransitiveRClass=true
""".trimIndent() + "\n"

    private fun buildAppGradle(packageName: String, preset: AppTemplatePreset): String {
        val extraDeps = when (preset) {
            AppTemplatePreset.VIDEO_3D_FILTER -> """
    implementation("com.google.mlkit:face-detection:16.1.7")
"""
            AppTemplatePreset.VIGGLE_OVERLAY -> """
    implementation("com.google.mlkit:pose-detection:18.0.0-beta5")
    implementation("com.google.mlkit:segmentation-selfie:16.0.0-beta6")
"""
            else -> ""
        }
        return """
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "$packageName"
    compileSdk = 35

    defaultConfig {
        applicationId = "$packageName"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        create("release") {
            storeFile = file("release-signer.p12")
            storePassword = "pocketmod"
            keyAlias = "modkey"
            keyPassword = "pocketmod"
            storeType = "PKCS12"
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")$extraDeps
}
""".trimIndent() + "\n"
    }

    private fun buildAndroidManifest(appName: String, needsInternet: Boolean): String {
        val internetPerm = if (needsInternet) "    <uses-permission android:name=\"android.permission.INTERNET\" />\n" else ""
        val escapedLabel = appName.replace("\"", "").replace("&", "and").replace("<", "").replace(">", "")
        return """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
$internetPerm    <application
        android:allowBackup="true"
        android:label="$escapedLabel"
        android:supportsRtl="true"
        android:theme="@android:style/Theme.Material.NoActionBar">
        <activity
            android:name=".MainActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
"""
    }

    private fun buildGitHubWorkflowYml(projectSlug: String): String = """
name: Build $projectSlug APK

on:
  push:
    branches: [ main ]
  workflow_dispatch:

jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4

      - name: Unzip generated project if uploaded as zip
        run: |
          ZIP_FILE=${'$'}(ls -v *_AndroidProject.zip 2>/dev/null | tail -n 1 || true)
          if [ -n "${'$'}ZIP_FILE" ]; then
            unzip -o "${'$'}ZIP_FILE"
          fi

      - name: Set up JDK 17
        uses: actions/setup-java@v5
        with:
          distribution: temurin
          java-version: 17

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v6
        with:
          gradle-version: '8.10.2'

      - name: Build Release APK
        run: gradle assembleRelease --stacktrace

      - name: Upload Built APK
        uses: actions/upload-artifact@v4
        with:
          name: ${projectSlug}-APK
          path: app/build/outputs/apk/release/app-release.apk
""".trimIndent() + "\n"

    private fun buildProjectReadme(appName: String, pkgName: String, spec: String, usedAi: Boolean): String = """
# $appName (`$pkgName`)

Generated directly on-device by **PocketMod App Maker** (${if (usedAi) "Gemini AI + Jetpack Compose" else "Offline Jetpack Compose Template"}).

## App Specification
$spec

## Build Instructions
1. Upload this ZIP to a GitHub repository (`main` branch) or use PocketMod's built-in **Push & Build APK on GitHub** button.
2. GitHub Actions compiles `app-release.apk` automatically using JDK 17 and Gradle 8.10.2.
""".trimIndent() + "\n"

    private fun buildOfflineTemplateMainActivity(
        appName: String,
        packageName: String,
        preset: AppTemplatePreset,
        spec: String
    ): String {
        val safeTitle = appName.replace("\"", "\\\"")
        val safeSpec = spec.replace("\"", "\\\"").replace("\n", " ")

        return when (preset) {
            AppTemplatePreset.WEB_WRAPPER -> {
                val targetUrl = if (spec.startsWith("http://", true) || spec.startsWith("https://", true)) {
                    spec.trim().replace("\"", "")
                } else {
                    "https://www.google.com/search?q=" + spec.trim().replace(" ", "+").replace("\"", "")
                }
                """package $packageName

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView

class MainActivity : ComponentActivity() {
    @SuppressLint("SetJavaScriptEnabled")
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scheme = darkColorScheme(
            primary = Color(0xFFFF66A8),
            background = Color(0xFF07050A),
            surface = Color(0xFF100B15),
            onSurface = Color(0xFFF9FAFB)
        )
        setContent {
            MaterialTheme(colorScheme = scheme) {
                var webViewRef by remember { mutableStateOf<WebView?>(null) }
                var canGoBack by remember { mutableStateOf(false) }

                BackHandler(enabled = canGoBack) {
                    webViewRef?.goBack()
                }

                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("$safeTitle", fontWeight = FontWeight.Bold) },
                            actions = {
                                TextButton(onClick = { webViewRef?.reload() }) {
                                    Text("Reload")
                                }
                            }
                        )
                    }
                ) { padding ->
                    AndroidView(
                        modifier = Modifier.padding(padding).fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        canGoBack = view?.canGoBack() == true
                                    }
                                }
                                loadUrl("$targetUrl")
                                webViewRef = this
                            }
                        }
                    )
                }
            }
        }
    }
}
"""
            }

            AppTemplatePreset.SOUND_BOARD -> {
                """package $packageName

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val toneGen = ToneGenerator(AudioManager.STREAM_MUSIC, 90)
        val pads = listOf(
            "Kick / Low" to ToneGenerator.TONE_DTMF_1,
            "Snare / Mid" to ToneGenerator.TONE_DTMF_4,
            "Hat / Crisp" to ToneGenerator.TONE_DTMF_7,
            "808 Sub" to ToneGenerator.TONE_DTMF_0,
            "Chord A" to ToneGenerator.TONE_DTMF_2,
            "Chord B" to ToneGenerator.TONE_DTMF_5,
            "Lead Stab" to ToneGenerator.TONE_DTMF_8,
            "FX Ping" to ToneGenerator.TONE_PROP_BEEP2
        )
        val scheme = darkColorScheme(
            primary = Color(0xFFFF66A8),
            onPrimary = Color.White,
            background = Color(0xFF07050A),
            surface = Color(0xFF120C18),
            onSurface = Color(0xFFF9FAFB),
            surfaceVariant = Color(0xFF1F1528),
            onSurfaceVariant = Color(0xFFE5D4DF)
        )
        setContent {
            MaterialTheme(colorScheme = scheme) {
                var lastHit by remember { mutableStateOf("Tap any pad to trigger sound") }
                Scaffold(
                    topBar = {
                        TopAppBar(title = { Text("$safeTitle", fontWeight = FontWeight.Bold) })
                    }
                ) { padding ->
                    Column(Modifier.padding(padding).fillMaxSize().padding(14.dp)) {
                        Text(lastHit, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(12.dp))
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(pads) { (label, tone) ->
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    onClick = {
                                        lastHit = "Triggered: ${'$'}label"
                                        toneGen.startTone(tone, 140)
                                    },
                                    modifier = Modifier.height(110.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(label, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
"""
            }

            AppTemplatePreset.VIDEO_3D_FILTER -> {
                """package $packageName

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.cos
import kotlin.math.sin

enum class Filter3DStyle(val label: String, val subtitle: String) {
    CYBER_HOLO("3D Cyber Holo", "3D perspective tilt, depth scanlines & orbiting neon rings"),
    FACE_3D_VISOR("3D Face Visor & Crown", "ML Kit 3D head-tracked cyberpunk visor & floating 3D halo"),
    PRISM_DEPTH("3D Chromatic Prism", "3D RGB depth parallax split + rotating wireframe cube"),
    VORTEX_TUNNEL("3D Neon Tunnel", "Animated 3D perspective portal grid & energy particles")
}

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scheme = darkColorScheme(
            primary = Color(0xFFFF66A8),
            onPrimary = Color.White,
            primaryContainer = Color(0xFF5A1438),
            onPrimaryContainer = Color(0xFFFFE6F2),
            background = Color(0xFF060409),
            surface = Color(0xFF100B15),
            onSurface = Color(0xFFF9FAFB),
            surfaceVariant = Color(0xFF1C1422),
            onSurfaceVariant = Color(0xFFE5D4DF)
        )

        setContent {
            MaterialTheme(colorScheme = scheme) {
                var selectedVideoUri by remember { mutableStateOf<Uri?>(null) }
                var selectedStyle by remember { mutableStateOf(Filter3DStyle.FACE_3D_VISOR) }
                var intensity by remember { mutableFloatStateOf(0.85f) }
                var isExporting by remember { mutableStateOf(false) }
                var exportProgress by remember { mutableFloatStateOf(0f) }
                var exportStatus by remember { mutableStateOf("Pick a real video from your gallery to preview & render 3D filters.") }
                val scope = rememberCoroutineScope()

                val videoPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.GetContent()
                ) { uri ->
                    if (uri != null) {
                        selectedVideoUri = uri
                        exportStatus = "Video loaded! Live 3D filter preview active."
                    }
                }

                val infiniteTransition = rememberInfiniteTransition(label = "anim3d")
                val phase by infiniteTransition.animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 3200, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart
                    ),
                    label = "phase3d"
                )

                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("$safeTitle", fontWeight = FontWeight.Bold) },
                            actions = {
                                TextButton(onClick = { videoPicker.launch("video/*") }) {
                                    Text("Pick Video")
                                }
                            }
                        )
                    }
                ) { padding ->
                    Column(
                        modifier = Modifier
                            .padding(padding)
                            .fillMaxSize()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Live Video + 3D Animated Overlay Viewport
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color(0xFF120B18))
                                .border(1.dp, Color(0x55FF66A8), RoundedCornerShape(20.dp))
                        ) {
                            val vUri = selectedVideoUri
                            if (vUri == null) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(20.dp)
                                ) {
                                    Text(
                                        text = "3D Animated Video Filter Studio",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "Select any real video from your Pixel gallery to apply 3D head-tracked visors, 3D perspective tilt, and neon wireframe animations.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Button(onClick = { videoPicker.launch("video/*") }) {
                                        Text("Choose Real Video from Gallery")
                                    }
                                }
                            } else {
                                AndroidView(
                                    factory = { ctx ->
                                        VideoView(ctx).apply {
                                            setVideoURI(vUri)
                                            setOnPreparedListener { mp ->
                                                mp.isLooping = true
                                                start()
                                            }
                                        }
                                    },
                                    update = { view ->
                                        if (!view.isPlaying) {
                                            view.setVideoURI(vUri)
                                            view.start()
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize()
                                )

                                // Real-time 3D perspective & wireframe overlay canvas
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    drawIntoCanvas { canvas ->
                                        render3DOverlayOnCanvas(
                                            canvas = canvas.nativeCanvas,
                                            width = size.width,
                                            height = size.height,
                                            phase = phase,
                                            intensity = intensity,
                                            style = selectedStyle,
                                            detectedFaces = emptyList()
                                        )
                                    }
                                }
                            }
                        }

                        // Filter Style Selector
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(Filter3DStyle.entries) { style ->
                                FilterChip(
                                    selected = selectedStyle == style,
                                    onClick = { selectedStyle = style },
                                    label = { Text(style.label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }

                        Text(
                            text = selectedStyle.subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        // 3D Depth & Animation Intensity Slider
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("3D Depth", style = MaterialTheme.typography.labelMedium)
                            Slider(
                                value = intensity,
                                onValueChange = { intensity = it },
                                valueRange = 0.2f..1.0f,
                                modifier = Modifier.weight(1f)
                            )
                            Text("${'$'}{(intensity * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                        }

                        if (isExporting) {
                            LinearProgressIndicator(
                                progress = { exportProgress },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        Text(
                            text = exportStatus,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )

                        Button(
                            enabled = selectedVideoUri != null && !isExporting,
                            onClick = {
                                val srcUri = selectedVideoUri ?: return@Button
                                isExporting = true
                                exportProgress = 0.05f
                                exportStatus = "Initializing ML Kit 3D Face Tracker & H.264 Encoder..."
                                scope.launch {
                                    val resultMsg = render3DFilteredMp4(
                                        context = this@MainActivity,
                                        sourceUri = srcUri,
                                        style = selectedStyle,
                                        intensity = intensity
                                    ) { pct, msg ->
                                        exportProgress = pct
                                        exportStatus = msg
                                    }
                                    isExporting = false
                                    exportStatus = resultMsg
                                    Toast.makeText(this@MainActivity, resultMsg, Toast.LENGTH_LONG).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (isExporting) "Rendering 3D Video..." else "Export 3D Filtered MP4 to Gallery")
                        }
                    }
                }
            }
        }
    }
}

private fun render3DOverlayOnCanvas(
    canvas: Canvas,
    width: Float,
    height: Float,
    phase: Float,
    intensity: Float,
    style: Filter3DStyle,
    detectedFaces: List<Face>
) {
    val angleRad = phase * 2.0 * Math.PI
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    when (style) {
        Filter3DStyle.CYBER_HOLO -> {
            // 3D tilted holographic rings + depth scanline
            val cx = width * 0.5f
            val cy = height * 0.5f
            val cam = Camera()
            val mat = Matrix()
            cam.save()
            cam.rotateX((sin(angleRad) * 28.0 * intensity).toFloat())
            cam.rotateY((cos(angleRad) * 34.0 * intensity).toFloat())
            cam.getMatrix(mat)
            cam.restore()
            mat.preTranslate(-cx, -cy)
            mat.postTranslate(cx, cy)

            canvas.save()
            canvas.concat(mat)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 4f * intensity + 1.5f
            paint.color = AndroidColor.argb((195 * intensity).toInt(), 255, 92, 161)
            val baseR = minOf(width, height) * 0.34f
            canvas.drawOval(RectF(cx - baseR, cy - baseR * 0.65f, cx + baseR, cy + baseR * 0.65f), paint)
            paint.color = AndroidColor.argb((180 * intensity).toInt(), 56, 189, 248)
            canvas.drawOval(RectF(cx - baseR * 0.78f, cy - baseR * 0.85f, cx + baseR * 0.78f, cy + baseR * 0.85f), paint)
            canvas.restore()

            // Animated holographic scan beam
            val scanY = height * phase
            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(
                0f, scanY - 30f, 0f, scanY + 30f,
                intArrayOf(AndroidColor.TRANSPARENT, AndroidColor.argb((140 * intensity).toInt(), 255, 102, 168), AndroidColor.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, scanY - 30f, width, scanY + 30f, paint)
            paint.shader = null
        }

        Filter3DStyle.FACE_3D_VISOR -> {
            // Uses ML Kit 3D Euler angles (headEulerAngleX/Y/Z) when faces are detected, or centered 3D demo rig in live preview
            val targets = if (detectedFaces.isNotEmpty()) {
                detectedFaces.map { face ->
                    val b = face.boundingBox
                    FloatArray(6) { idx ->
                        when (idx) {
                            0 -> b.centerX().toFloat()
                            1 -> b.centerY().toFloat()
                            2 -> b.width().toFloat()
                            3 -> face.headEulerAngleX
                            4 -> face.headEulerAngleY
                            else -> face.headEulerAngleZ
                        }
                    }
                }
            } else {
                listOf(
                    floatArrayOf(
                        width * 0.5f,
                        height * 0.44f,
                        minOf(width, height) * 0.42f,
                        (sin(angleRad) * 14.0).toFloat(),
                        (cos(angleRad) * 22.0).toFloat(),
                        (sin(angleRad) * 8.0).toFloat()
                    )
                )
            }

            for (t in targets) {
                val fx = t[0]
                val fy = t[1]
                val fw = t[2]
                val rotX = t[3]
                val rotY = t[4]
                val rotZ = t[5]

                val cam = Camera()
                val mat = Matrix()
                cam.save()
                cam.rotateX(rotX)
                cam.rotateY(-rotY)
                cam.rotateZ(-rotZ)
                cam.getMatrix(mat)
                cam.restore()
                mat.preTranslate(-fx, -fy)
                mat.postTranslate(fx, fy)

                canvas.save()
                canvas.concat(mat)

                // 3D Cyber Visor across eyes
                val visorRect = RectF(fx - fw * 0.46f, fy - fw * 0.22f, fx + fw * 0.46f, fy - fw * 0.02f)
                paint.style = Paint.Style.FILL
                paint.shader = LinearGradient(
                    visorRect.left, visorRect.top, visorRect.right, visorRect.bottom,
                    AndroidColor.argb((205 * intensity).toInt(), 255, 64, 148),
                    AndroidColor.argb((205 * intensity).toInt(), 56, 189, 248),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(visorRect, 18f, 18f, paint)
                paint.shader = null

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3.5f
                paint.color = AndroidColor.WHITE
                canvas.drawRoundRect(visorRect, 18f, 18f, paint)

                // Floating 3D Halo Ring above head
                val haloY = fy - fw * 0.68f + (sin(angleRad * 2.0) * 8f).toFloat()
                paint.color = AndroidColor.argb((220 * intensity).toInt(), 255, 142, 194)
                paint.strokeWidth = 4.5f
                canvas.drawOval(RectF(fx - fw * 0.42f, haloY - fw * 0.11f, fx + fw * 0.42f, haloY + fw * 0.11f), paint)
                canvas.restore()
            }
        }

        Filter3DStyle.PRISM_DEPTH -> {
            // Rotating 3D wireframe cube + corner HUD brackets
            val cx = width * 0.5f
            val cy = height * 0.5f
            val r = minOf(width, height) * 0.22f * (0.7f + 0.3f * intensity)
            val verts = arrayOf(
                floatArrayOf(-1f, -1f, -1f), floatArrayOf(1f, -1f, -1f),
                floatArrayOf(1f, 1f, -1f), floatArrayOf(-1f, 1f, -1f),
                floatArrayOf(-1f, -1f, 1f), floatArrayOf(1f, -1f, 1f),
                floatArrayOf(1f, 1f, 1f), floatArrayOf(-1f, 1f, 1f)
            )
            val proj = Array(8) { FloatArray(2) }
            val ca = cos(angleRad).toFloat()
            val sa = sin(angleRad).toFloat()
            val cb = cos(angleRad * 0.7).toFloat()
            val sb = sin(angleRad * 0.7).toFloat()
            for (i in 0..7) {
                val x0 = verts[i][0]
                val y0 = verts[i][1]
                val z0 = verts[i][2]
                val x1 = x0 * ca - z0 * sa
                val z1 = x0 * sa + z0 * ca
                val y2 = y0 * cb - z1 * sb
                val z2 = y0 * sb + z1 * cb
                val fov = 3.2f / (3.2f + z2)
                proj[i][0] = cx + x1 * r * fov
                proj[i][1] = cy + y2 * r * fov
            }
            val edges = arrayOf(
                0 to 1, 1 to 2, 2 to 3, 3 to 0,
                4 to 5, 5 to 6, 6 to 7, 7 to 4,
                0 to 4, 1 to 5, 2 to 6, 3 to 7
            )
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 4f
            for ((idx, edge) in edges.withIndex()) {
                paint.color = if (idx % 2 == 0) AndroidColor.rgb(255, 92, 161) else AndroidColor.rgb(56, 189, 248)
                canvas.drawLine(proj[edge.first][0], proj[edge.first][1], proj[edge.second][0], proj[edge.second][1], paint)
            }
        }

        Filter3DStyle.VORTEX_TUNNEL -> {
            val cx = width * 0.5f
            val cy = height * 0.5f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            for (ring in 1..6) {
                val t = ((ring / 6f) + phase) % 1f
                val scale = t * t
                val rx = width * 0.55f * scale
                val ry = height * 0.55f * scale
                paint.color = AndroidColor.argb((220 * (1f - t) * intensity).toInt().coerceIn(0, 255), 255, 102, 168)
                canvas.drawRoundRect(RectF(cx - rx, cy - ry, cx + rx, cy + ry), 28f * scale, 28f * scale, paint)
            }
        }
    }
}

private suspend fun render3DFilteredMp4(
    context: Context,
    sourceUri: Uri,
    style: Filter3DStyle,
    intensity: Float,
    onProgress: (Float, String) -> Unit
): String = withContext(Dispatchers.IO) {
    val retriever = MediaMetadataRetriever()
    val detectorOpts = FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
        .enableTracking()
        .build()
    val faceDetector = FaceDetection.getClient(detectorOpts)
    val tempOutFile = File(context.cacheDir, "prism3d_${'$'}{System.currentTimeMillis()}.mp4")

    try {
        retriever.setDataSource(context, sourceUri)
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3000L
        val fps = 24
        val totalFrames = ((durationMs.coerceAtMost(15_000L) / 1000.0) * fps).toInt().coerceIn(24, 360)

        val firstFrame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: return@withContext "Could not decode frames from selected video."
        // Ensure even dimensions divisible by 16 for hardware H.264 MediaCodec compatibility
        val targetW = ((firstFrame.width.coerceAtMost(720) / 16) * 16).coerceAtLeast(320)
        val targetH = ((firstFrame.height.coerceAtMost(1280) / 16) * 16).coerceAtLeast(320)
        firstFrame.recycle()

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, targetW, targetH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 3_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()

        val muxer = MediaMuxer(tempOutFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()

        try {
            for (frameIdx in 0 until totalFrames) {
                val timeUs = (frameIdx * 1_000_000L) / fps
                val rawBmp = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                val scaledBmp = if (rawBmp != null) {
                    Bitmap.createScaledBitmap(rawBmp, targetW, targetH, true).also {
                        if (it != rawBmp) rawBmp.recycle()
                    }
                } else {
                    Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                }

                val faces = if (style == Filter3DStyle.FACE_3D_VISOR) {
                    runCatching {
                        Tasks.await(faceDetector.process(InputImage.fromBitmap(scaledBmp, 0)))
                    }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }

                val canvas = Canvas(scaledBmp)
                val phase = (frameIdx % (fps * 3)).toFloat() / (fps * 3).toFloat()
                render3DOverlayOnCanvas(
                    canvas = canvas,
                    width = targetW.toFloat(),
                    height = targetH.toFloat(),
                    phase = phase,
                    intensity = intensity,
                    style = style,
                    detectedFaces = faces
                )

                val inIdx = encoder.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    val inBuf = encoder.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        inBuf.clear()
                        val yuv = bitmapToNv12(scaledBmp, targetW, targetH)
                        inBuf.put(yuv)
                        encoder.queueInputBuffer(inIdx, 0, yuv.size, timeUs, 0)
                    }
                }
                scaledBmp.recycle()

                while (true) {
                    val outIdx = encoder.dequeueOutputBuffer(bufferInfo, 0L)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        trackIndex = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    } else if (outIdx >= 0) {
                        val outBuf = encoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0 && muxerStarted) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                    } else {
                        break
                    }
                }

                if (frameIdx % 6 == 0) {
                    val pct = (frameIdx.toFloat() / totalFrames.toFloat()).coerceIn(0.05f, 0.95f)
                    withContext(Dispatchers.Main) {
                        onProgress(pct, "Rendering 3D frame ${'$'}{frameIdx + 1} / ${'$'}totalFrames...")
                    }
                }
            }

            val eosIdx = encoder.dequeueInputBuffer(10_000L)
            if (eosIdx >= 0) {
                encoder.queueInputBuffer(eosIdx, 0, 0, (totalFrames * 1_000_000L) / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            while (true) {
                val outIdx = encoder.dequeueOutputBuffer(bufferInfo, 10_000L)
                if (outIdx >= 0) {
                    val outBuf = encoder.getOutputBuffer(outIdx)
                    if (outBuf != null && bufferInfo.size > 0 && muxerStarted) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                    }
                    val eos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    encoder.releaseOutputBuffer(outIdx, false)
                    if (eos) break
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    break
                }
            }
        } finally {
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }

        // Save exported MP4 directly into Pixel Gallery (Movies/Prism3DVideo)
        val displayName = "3DFilter_${'$'}{System.currentTimeMillis()}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/$safeTitle")
            }
        }
        val resolver = context.contentResolver
        val destUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        if (destUri != null) {
            resolver.openOutputStream(destUri)?.use { out ->
                tempOutFile.inputStream().use { input -> input.copyTo(out) }
            }
            "Saved 3D filtered video to Gallery: Movies/$safeTitle/${'$'}displayName"
        } else {
            "Rendered ${'$'}{tempOutFile.name} (${'$'}{tempOutFile.length() / 1024} KB)"
        }
    } catch (t: Throwable) {
        "Export error: ${'$'}{t.message}"
    } finally {
        runCatching { retriever.release() }
        runCatching { faceDetector.close() }
        runCatching { tempOutFile.delete() }
    }
}

private fun bitmapToNv12(bitmap: Bitmap, width: Int, height: Int): ByteArray {
    val argb = IntArray(width * height)
    bitmap.getPixels(argb, 0, width, 0, 0, width, height)
    val yuv = ByteArray(width * height * 3 / 2)
    var yIndex = 0
    var uvIndex = width * height
    for (j in 0 until height) {
        for (i in 0 until width) {
            val px = argb[j * width + i]
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
            yuv[yIndex++] = y.coerceIn(0, 255).toByte()
            if (j % 2 == 0 && i % 2 == 0 && uvIndex + 1 < yuv.size) {
                val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                yuv[uvIndex++] = u.coerceIn(0, 255).toByte()
                yuv[uvIndex++] = v.coerceIn(0, 255).toByte()
            }
        }
    }
    return yuv
}
"""
            }

            AppTemplatePreset.VIGGLE_OVERLAY -> {
                """package $packageName

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.atan2
import kotlin.math.hypot

enum class OverlayMode(val label: String, val subtitle: String) {
    CHARACTER_PUPPET("Character Overlay", "Pins & rotates your character image onto the tracked torso & shoulders"),
    HEAD_TRACK("Head Swap Overlay", "Tracks nose/eyes/ears and locks your character image onto the head"),
    SELFIE_CUTOUT("Cutout & Background", "Segments the person out of the video and drops them onto your image"),
    SKELETON_PUPPET("Skeleton + Image", "Draws glowing ML Kit 33-point motion skeleton + your character overlay")
}

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scheme = darkColorScheme(
            primary = Color(0xFFFF66A8),
            onPrimary = Color.White,
            primaryContainer = Color(0xFF5A1438),
            onPrimaryContainer = Color(0xFFFFE6F2),
            background = Color(0xFF060409),
            surface = Color(0xFF100B15),
            onSurface = Color(0xFFF9FAFB),
            surfaceVariant = Color(0xFF1C1422),
            onSurfaceVariant = Color(0xFFE5D4DF)
        )

        setContent {
            MaterialTheme(colorScheme = scheme) {
                var drivingVideoUri by remember { mutableStateOf<Uri?>(null) }
                var characterImageUri by remember { mutableStateOf<Uri?>(null) }
                var previewCharBmp by remember { mutableStateOf<Bitmap?>(null) }
                var selectedMode by remember { mutableStateOf(OverlayMode.CHARACTER_PUPPET) }
                var overlayScale by remember { mutableFloatStateOf(1.15f) }
                var overlayOpacity by remember { mutableFloatStateOf(0.95f) }
                var isExporting by remember { mutableStateOf(false) }
                var exportProgress by remember { mutableFloatStateOf(0f) }
                var statusText by remember { mutableStateOf("Pick a driving video + character/background image to begin.") }
                val scope = rememberCoroutineScope()

                val videoPicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.GetContent()
                ) { uri ->
                    if (uri != null) {
                        drivingVideoUri = uri
                        statusText = "Driving video loaded! Now pick a character or background image."
                    }
                }

                val imagePicker = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.GetContent()
                ) { uri ->
                    if (uri != null) {
                        characterImageUri = uri
                        runCatching {
                            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                        }.onSuccess { bmp ->
                            previewCharBmp = bmp
                            statusText = "Image ready! Tap Export to render body-tracked MP4."
                        }
                    }
                }

                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("$safeTitle", fontWeight = FontWeight.Bold) }
                        )
                    }
                ) { padding ->
                    Column(
                        modifier = Modifier
                            .padding(padding)
                            .fillMaxSize()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Video Preview Viewport
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color(0xFF120B18))
                                .border(1.dp, Color(0x55FF66A8), RoundedCornerShape(20.dp))
                        ) {
                            val vUri = drivingVideoUri
                            if (vUri == null) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(20.dp)
                                ) {
                                    Text(
                                        text = "Viggle-Style Body Overlay",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "Runs 100% offline on your Pixel 10 using ML Kit Pose Detection (33 landmarks) & Selfie Segmentation.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                AndroidView(
                                    factory = { ctx ->
                                        VideoView(ctx).apply {
                                            setVideoURI(vUri)
                                            setOnPreparedListener { mp ->
                                                mp.isLooping = true
                                                start()
                                            }
                                        }
                                    },
                                    update = { view ->
                                        if (!view.isPlaying) {
                                            view.setVideoURI(vUri)
                                            view.start()
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }

                            previewCharBmp?.let { bmp ->
                                if (selectedMode != OverlayMode.SELFIE_CUTOUT) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = "Character Preview",
                                        alpha = 0.45f * overlayOpacity,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .size((120 * overlayScale).dp)
                                            .align(Alignment.Center)
                                    )
                                }
                            }
                        }

                        // Input Pickers Row
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            FilledTonalButton(
                                onClick = { videoPicker.launch("video/*") },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(if (drivingVideoUri == null) "1. Pick Video" else "Video Ready")
                            }
                            FilledTonalButton(
                                onClick = { imagePicker.launch("image/*") },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(if (characterImageUri == null) "2. Pick Image" else "Image Ready")
                            }
                        }

                        // Mode Chips
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(OverlayMode.entries) { mode ->
                                FilterChip(
                                    selected = selectedMode == mode,
                                    onClick = { selectedMode = mode },
                                    label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }

                        Text(
                            text = selectedMode.subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        // Scale & Opacity sliders
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Scale", style = MaterialTheme.typography.labelMedium)
                            Slider(
                                value = overlayScale,
                                onValueChange = { overlayScale = it },
                                valueRange = 0.5f..2.2f,
                                modifier = Modifier.weight(1f)
                            )
                            Text("${'$'}{(overlayScale * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Opacity", style = MaterialTheme.typography.labelMedium)
                            Slider(
                                value = overlayOpacity,
                                onValueChange = { overlayOpacity = it },
                                valueRange = 0.25f..1.0f,
                                modifier = Modifier.weight(1f)
                            )
                            Text("${'$'}{(overlayOpacity * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                        }

                        if (isExporting) {
                            LinearProgressIndicator(
                                progress = { exportProgress },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )

                        Button(
                            enabled = drivingVideoUri != null && characterImageUri != null && !isExporting,
                            onClick = {
                                val vUri = drivingVideoUri ?: return@Button
                                val iUri = characterImageUri ?: return@Button
                                isExporting = true
                                exportProgress = 0.05f
                                statusText = "Initializing ML Kit Pose Tracker & H.264 Encoder..."
                                scope.launch {
                                    val msg = renderViggleOverlayMp4(
                                        context = this@MainActivity,
                                        videoUri = vUri,
                                        imageUri = iUri,
                                        mode = selectedMode,
                                        scaleFactor = overlayScale,
                                        opacity = overlayOpacity
                                    ) { pct, line ->
                                        exportProgress = pct
                                        statusText = line
                                    }
                                    isExporting = false
                                    statusText = msg
                                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (isExporting) "Rendering Body-Tracked MP4..." else "3. Export Overlay MP4 to Gallery")
                        }
                    }
                }
            }
        }
    }
}

private fun drawPoseTrackedOverlay(
    canvas: Canvas,
    frameW: Int,
    frameH: Int,
    pose: Pose,
    charBmp: Bitmap,
    mode: OverlayMode,
    scaleFactor: Float,
    opacity: Float
) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        alpha = (opacity * 255).toInt().coerceIn(0, 255)
    }

    if (mode == OverlayMode.SKELETON_PUPPET) {
        val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(255, 92, 161)
            strokeWidth = 6f
            style = Paint.Style.STROKE
        }
        val connections = listOf(
            PoseLandmark.LEFT_SHOULDER to PoseLandmark.RIGHT_SHOULDER,
            PoseLandmark.LEFT_SHOULDER to PoseLandmark.LEFT_ELBOW,
            PoseLandmark.LEFT_ELBOW to PoseLandmark.LEFT_WRIST,
            PoseLandmark.RIGHT_SHOULDER to PoseLandmark.RIGHT_ELBOW,
            PoseLandmark.RIGHT_ELBOW to PoseLandmark.RIGHT_WRIST,
            PoseLandmark.LEFT_SHOULDER to PoseLandmark.LEFT_HIP,
            PoseLandmark.RIGHT_SHOULDER to PoseLandmark.RIGHT_HIP,
            PoseLandmark.LEFT_HIP to PoseLandmark.RIGHT_HIP,
            PoseLandmark.LEFT_HIP to PoseLandmark.LEFT_KNEE,
            PoseLandmark.LEFT_KNEE to PoseLandmark.LEFT_ANKLE,
            PoseLandmark.RIGHT_HIP to PoseLandmark.RIGHT_KNEE,
            PoseLandmark.RIGHT_KNEE to PoseLandmark.RIGHT_ANKLE
        )
        for ((a, b) in connections) {
            val la = pose.getPoseLandmark(a)
            val lb = pose.getPoseLandmark(b)
            if (la != null && lb != null) {
                canvas.drawLine(la.position.x, la.position.y, lb.position.x, lb.position.y, bonePaint)
            }
        }
    }

    if (mode == OverlayMode.HEAD_TRACK) {
        val nose = pose.getPoseLandmark(PoseLandmark.NOSE)
        val lEar = pose.getPoseLandmark(PoseLandmark.LEFT_EAR)
        val rEar = pose.getPoseLandmark(PoseLandmark.RIGHT_EAR)
        if (nose != null) {
            val headW = if (lEar != null && rEar != null) {
                hypot((rEar.position.x - lEar.position.x).toDouble(), (rEar.position.y - lEar.position.y).toDouble()).toFloat() * 1.9f
            } else {
                frameW * 0.28f
            }
            val angleDeg = if (lEar != null && rEar != null) {
                Math.toDegrees(atan2((rEar.position.y - lEar.position.y).toDouble(), (rEar.position.x - lEar.position.x).toDouble())).toFloat()
            } else 0f
            val drawW = headW * scaleFactor
            val drawH = drawW * (charBmp.height.toFloat() / charBmp.width.toFloat().coerceAtLeast(1f))
            val m = Matrix().apply {
                postScale(drawW / charBmp.width.toFloat(), drawH / charBmp.height.toFloat())
                postTranslate(-drawW / 2f, -drawH / 2f)
                postRotate(angleDeg)
                postTranslate(nose.position.x, nose.position.y)
            }
            canvas.drawBitmap(charBmp, m, paint)
        }
        return
    }

    // Torso / full character pinning
    val lShoulder = pose.getPoseLandmark(PoseLandmark.LEFT_SHOULDER)
    val rShoulder = pose.getPoseLandmark(PoseLandmark.RIGHT_SHOULDER)
    val lHip = pose.getPoseLandmark(PoseLandmark.LEFT_HIP)
    val rHip = pose.getPoseLandmark(PoseLandmark.RIGHT_HIP)

    if (lShoulder != null && rShoulder != null) {
        val shoulderMidX = (lShoulder.position.x + rShoulder.position.x) * 0.5f
        val shoulderMidY = (lShoulder.position.y + rShoulder.position.y) * 0.5f
        val centerX = if (lHip != null && rHip != null) (shoulderMidX + (lHip.position.x + rHip.position.x) * 0.5f) * 0.5f else shoulderMidX
        val centerY = if (lHip != null && rHip != null) (shoulderMidY + (lHip.position.y + rHip.position.y) * 0.5f) * 0.5f else shoulderMidY + frameH * 0.1f

        val shoulderDist = hypot((rShoulder.position.x - lShoulder.position.x).toDouble(), (rShoulder.position.y - lShoulder.position.y).toDouble()).toFloat()
        val angleDeg = Math.toDegrees(atan2((lShoulder.position.y - rShoulder.position.y).toDouble(), (lShoulder.position.x - rShoulder.position.x).toDouble())).toFloat()

        val drawW = (shoulderDist * 2.2f * scaleFactor).coerceAtLeast(frameW * 0.25f)
        val drawH = drawW * (charBmp.height.toFloat() / charBmp.width.toFloat().coerceAtLeast(1f))
        val m = Matrix().apply {
            postScale(drawW / charBmp.width.toFloat(), drawH / charBmp.height.toFloat())
            postTranslate(-drawW / 2f, -drawH / 2f)
            postRotate(angleDeg)
            postTranslate(centerX, centerY)
        }
        canvas.drawBitmap(charBmp, m, paint)
    }
}

private suspend fun renderViggleOverlayMp4(
    context: Context,
    videoUri: Uri,
    imageUri: Uri,
    mode: OverlayMode,
    scaleFactor: Float,
    opacity: Float,
    onProgress: (Float, String) -> Unit
): String = withContext(Dispatchers.IO) {
    val retriever = MediaMetadataRetriever()
    val rawCharBmp = context.contentResolver.openInputStream(imageUri)?.use { BitmapFactory.decodeStream(it) }
        ?: return@withContext "Could not load selected image."

    val poseDetector = PoseDetection.getClient(
        PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
            .build()
    )
    val segmenter = Segmentation.getClient(
        SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
            .build()
    )

    val tempOutFile = File(context.cacheDir, "viggle_overlay_${'$'}{System.currentTimeMillis()}.mp4")
    try {
        retriever.setDataSource(context, videoUri)
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3000L
        val fps = 24
        val totalFrames = ((durationMs.coerceAtMost(15_000L) / 1000.0) * fps).toInt().coerceIn(24, 360)

        val firstFrame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: return@withContext "Could not decode frames from driving video."
        val targetW = ((firstFrame.width.coerceAtMost(720) / 16) * 16).coerceAtLeast(320)
        val targetH = ((firstFrame.height.coerceAtMost(1280) / 16) * 16).coerceAtLeast(320)
        firstFrame.recycle()

        val scaledBgBmp = if (mode == OverlayMode.SELFIE_CUTOUT) {
            Bitmap.createScaledBitmap(rawCharBmp, targetW, targetH, true)
        } else null

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, targetW, targetH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 3_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()

        val muxer = MediaMuxer(tempOutFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()

        try {
            for (frameIdx in 0 until totalFrames) {
                val timeUs = (frameIdx * 1_000_000L) / fps
                val rawBmp = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                val frameBmp = if (rawBmp != null) {
                    Bitmap.createScaledBitmap(rawBmp, targetW, targetH, true).also {
                        if (it != rawBmp) rawBmp.recycle()
                    }
                } else {
                    Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                }

                val outBmp = if (mode == OverlayMode.SELFIE_CUTOUT && scaledBgBmp != null) {
                    val mask = runCatching { Tasks.await(segmenter.process(InputImage.fromBitmap(frameBmp, 0))) }.getOrNull()
                    val composite = scaledBgBmp.copy(Bitmap.Config.ARGB_8888, true)
                    if (mask != null) {
                        val buf = mask.buffer
                        buf.rewind()
                        val mw = mask.width
                        val mh = mask.height
                        val pixels = IntArray(targetW * targetH)
                        frameBmp.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
                        val outPixels = IntArray(targetW * targetH)
                        composite.getPixels(outPixels, 0, targetW, 0, 0, targetW, targetH)
                        for (y in 0 until targetH) {
                            val my = (y * mh) / targetH
                            for (x in 0 until targetW) {
                                val mx = (x * mw) / targetW
                                val conf = buf.getFloat((my * mw + mx) * 4)
                                if (conf > 0.5f) {
                                    outPixels[y * targetW + x] = pixels[y * targetW + x]
                                }
                            }
                        }
                        composite.setPixels(outPixels, 0, targetW, 0, 0, targetW, targetH)
                    }
                    frameBmp.recycle()
                    composite
                } else {
                    val pose = runCatching { Tasks.await(poseDetector.process(InputImage.fromBitmap(frameBmp, 0))) }.getOrNull()
                    if (pose != null) {
                        val canvas = Canvas(frameBmp)
                        drawPoseTrackedOverlay(canvas, targetW, targetH, pose, rawCharBmp, mode, scaleFactor, opacity)
                    }
                    frameBmp
                }

                val inIdx = encoder.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    val inBuf = encoder.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        inBuf.clear()
                        val yuv = viggleBitmapToNv12(outBmp, targetW, targetH)
                        inBuf.put(yuv)
                        encoder.queueInputBuffer(inIdx, 0, yuv.size, timeUs, 0)
                    }
                }
                outBmp.recycle()

                while (true) {
                    val outIdx = encoder.dequeueOutputBuffer(bufferInfo, 0L)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        trackIndex = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    } else if (outIdx >= 0) {
                        val outBuf = encoder.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0 && muxerStarted) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                    } else {
                        break
                    }
                }

                if (frameIdx % 6 == 0) {
                    val pct = (frameIdx.toFloat() / totalFrames.toFloat()).coerceIn(0.05f, 0.95f)
                    withContext(Dispatchers.Main) {
                        onProgress(pct, "Rendering frame ${'$'}{frameIdx + 1} / ${'$'}totalFrames...")
                    }
                }
            }

            val eosIdx = encoder.dequeueInputBuffer(10_000L)
            if (eosIdx >= 0) {
                encoder.queueInputBuffer(eosIdx, 0, 0, (totalFrames * 1_000_000L) / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            while (true) {
                val outIdx = encoder.dequeueOutputBuffer(bufferInfo, 10_000L)
                if (outIdx >= 0) {
                    val outBuf = encoder.getOutputBuffer(outIdx)
                    if (outBuf != null && bufferInfo.size > 0 && muxerStarted) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                    }
                    val eos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    encoder.releaseOutputBuffer(outIdx, false)
                    if (eos) break
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    break
                }
            }
        } finally {
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
            scaledBgBmp?.recycle()
        }

        val displayName = "ViggleOverlay_${'$'}{System.currentTimeMillis()}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/$safeTitle")
            }
        }
        val resolver = context.contentResolver
        val destUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        if (destUri != null) {
            resolver.openOutputStream(destUri)?.use { out ->
                tempOutFile.inputStream().use { input -> input.copyTo(out) }
            }
            "Saved overlay video to Gallery: Movies/$safeTitle/${'$'}displayName"
        } else {
            "Rendered ${'$'}{tempOutFile.name} (${'$'}{tempOutFile.length() / 1024} KB)"
        }
    } catch (t: Throwable) {
        "Export error: ${'$'}{t.message}"
    } finally {
        runCatching { retriever.release() }
        runCatching { poseDetector.close() }
        runCatching { segmenter.close() }
        runCatching { rawCharBmp.recycle() }
        runCatching { tempOutFile.delete() }
    }
}

private fun viggleBitmapToNv12(bitmap: Bitmap, width: Int, height: Int): ByteArray {
    val argb = IntArray(width * height)
    bitmap.getPixels(argb, 0, width, 0, 0, width, height)
    val yuv = ByteArray(width * height * 3 / 2)
    var yIndex = 0
    var uvIndex = width * height
    for (j in 0 until height) {
        for (i in 0 until width) {
            val px = argb[j * width + i]
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
            yuv[yIndex++] = y.coerceIn(0, 255).toByte()
            if (j % 2 == 0 && i % 2 == 0 && uvIndex + 1 < yuv.size) {
                val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                yuv[uvIndex++] = u.coerceIn(0, 255).toByte()
                yuv[uvIndex++] = v.coerceIn(0, 255).toByte()
            }
        }
    }
    return yuv
}
"""
            }

            else -> {
                // Interactive Persistent Item / Counter / Notes / Custom Goal App
                """package $packageName

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("pocketmod_generated_data", Context.MODE_PRIVATE)
        val scheme = darkColorScheme(
            primary = Color(0xFFFF66A8),
            onPrimary = Color.White,
            primaryContainer = Color(0xFF5A1438),
            onPrimaryContainer = Color(0xFFFFE6F2),
            background = Color(0xFF07050A),
            surface = Color(0xFF100B15),
            onSurface = Color(0xFFF9FAFB),
            surfaceVariant = Color(0xFF1C1422),
            onSurfaceVariant = Color(0xFFE5D4DF)
        )
        setContent {
            MaterialTheme(colorScheme = scheme) {
                var counter by remember { mutableIntStateOf(prefs.getInt("main_counter", 0)) }
                var inputTitle by remember { mutableStateOf("") }
                var itemsList by remember {
                    val saved = prefs.getString("items_blob", "") ?: ""
                    mutableStateOf(
                        if (saved.isBlank()) listOf("Welcome to $safeTitle", "$safeSpec")
                        else saved.split("\n").filter { it.isNotBlank() }
                    )
                }

                fun persist(newCount: Int, newList: List<String>) {
                    counter = newCount
                    itemsList = newList
                    prefs.edit()
                        .putInt("main_counter", newCount)
                        .putString("items_blob", newList.joinToString("\n"))
                        .apply()
                }

                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("$safeTitle", fontWeight = FontWeight.Bold) },
                            actions = {
                                TextButton(onClick = { persist(0, emptyList()) }) {
                                    Text("Reset")
                                }
                            }
                        )
                    }
                ) { padding ->
                    Column(
                        modifier = Modifier
                            .padding(padding)
                            .fillMaxSize()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("Total Counter", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Text("${'$'}counter", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { persist(counter + 1, itemsList) }) { Text("+1") }
                                    FilledTonalButton(onClick = { persist(counter + 10, itemsList) }) { Text("+10") }
                                    OutlinedButton(onClick = { persist((counter - 1).coerceAtLeast(0), itemsList) }) { Text("-1") }
                                }
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = inputTitle,
                                onValueChange = { inputTitle = it },
                                label = { Text("Add entry or note") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                enabled = inputTitle.isNotBlank(),
                                onClick = {
                                    persist(counter, listOf(inputTitle.trim()) + itemsList)
                                    inputTitle = ""
                                }
                            ) {
                                Text("Add")
                            }
                        }

                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(itemsList) { idx, entry ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(entry, modifier = Modifier.weight(1f))
                                        TextButton(onClick = {
                                            persist(counter, itemsList.filterIndexed { i, _ -> i != idx })
                                        }) {
                                            Text("Remove", color = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
"""
            }
        }
    }
}
suspend fun ensureRepositoryExists(
    token: String,
    owner: String,
    repoName: String,
    isPrivate: Boolean = true
): Result<Unit> = withContext(Dispatchers.IO) {
    runCatching {
        val checkConn = (URL("https://api.github.com/repos/$owner/$repoName").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connectTimeout = 15_000
            readTimeout = 15_000
        }
        val checkCode = checkConn.responseCode
        checkConn.disconnect()
        if (checkCode == 200) return@runCatching
        check(checkCode == 404) { "Repo check failed with HTTP $checkCode" }

        val payload = JSONObject().apply {
            put("name", repoName)
            put("private", isPrivate)
            put("auto_init", true)
        }.toString()

        val createConn = (URL("https://api.github.com/user/repos").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connectTimeout = 15_000
            readTimeout = 15_000
        }
        createConn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        val createCode = createConn.responseCode
        createConn.disconnect()
        check(createCode in 200..201) { "Failed to create repo $owner/$repoName (HTTP $createCode)" }
    }
}
