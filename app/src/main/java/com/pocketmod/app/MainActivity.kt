package com.pocketmod.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import com.pocketmod.app.ai.AiAssistantScreen
import com.pocketmod.app.ai.PocketModAiViewModel
import com.pocketmod.app.ai.configureAppCheck
import com.pocketmod.app.builder.AppBuilderCredentials
import com.pocketmod.app.builder.AppTemplatePreset
import com.pocketmod.app.builder.BuiltProjectResult
import com.pocketmod.app.builder.GeminiModelOption
import com.pocketmod.app.builder.SelfBuildAppEngine
import com.pocketmod.app.editor.AutoModBucket
import com.pocketmod.app.editor.AutoModCandidate
import com.pocketmod.app.editor.AutoModEngine
import com.pocketmod.app.editor.AutoModOptions
import com.pocketmod.app.editor.AutoModPlan
import com.pocketmod.app.editor.AutoModPreset
import com.pocketmod.app.editor.AutoModStore
import com.pocketmod.app.editor.BackupInfo
import com.pocketmod.app.editor.BatchEntryMutation
import com.pocketmod.app.editor.CodecFormat
import com.pocketmod.app.editor.CompanionChange
import com.pocketmod.app.editor.DecodedStringResult
import com.pocketmod.app.editor.StringCodec
import com.pocketmod.app.editor.PlaytimeUnit
import com.pocketmod.app.editor.UnparsedSaveFile
import com.pocketmod.app.editor.RiskLevel
import com.pocketmod.app.editor.SaveEntry
import com.pocketmod.app.editor.SaveFormat
import com.pocketmod.app.editor.SaveValueEngine
import com.pocketmod.app.editor.SaveValueExplainer
import com.pocketmod.app.editor.SystemUsageSnapshot
import com.pocketmod.app.editor.TimestampUnit
import com.pocketmod.app.editor.UsageBucket
import com.pocketmod.app.editor.UsageStatsParser
import com.pocketmod.app.editor.ValueCategory
import com.pocketmod.app.editor.ValueExplanation
import com.pocketmod.app.patcher.ApkDebugPatcher
import com.pocketmod.app.patcher.ApkExportHelper
import com.pocketmod.app.patcher.ApkInspectionSummary
import com.pocketmod.app.patcher.Arm64PatchPreset
import com.pocketmod.app.patcher.BinaryPatcherEngine
import com.pocketmod.app.patcher.BinaryPatcherEngine.ModdedApkArtifact
import com.pocketmod.app.patcher.HexMatchResult
import com.pocketmod.app.patcher.ManifestPatchOptions
import com.pocketmod.app.patcher.NativeLibEntry
import com.pocketmod.app.patcher.ProtectionLevel
import com.pocketmod.app.patcher.ProtectionReport
import com.pocketmod.app.shizuku.ModShellService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@Immutable
data class InstalledApp(
    val label: String,
    val packageName: String,
    val isSplit: Boolean,
    val isDebuggable: Boolean,
    val isGame: Boolean,
    val firstInstallTime: Long,
    val lastUpdateTime: Long,
    val protection: ProtectionReport
)

@Immutable
data class ExplainedSaveEntry(
    val uid: String,
    val entry: SaveEntry,
    val explanation: ValueExplanation,
    val searchBlob: String,
    val numericValue: Double?
)

private fun buildExplainedEntries(entries: List<SaveEntry>, singleFile: Boolean = false): List<ExplainedSaveEntry> {
    val pairs = if (singleFile) {
        SaveValueExplainer.explainForFile(entries)
    } else {
        SaveValueExplainer.explainAll(entries)
    }
    return pairs.mapIndexed { idx, (entry, exp) ->
        val blob = buildString(128) {
            append(entry.keyPath.lowercase(Locale.US))
            append('\n')
            append(exp.displayKey.lowercase(Locale.US))
            append('\n')
            append(entry.value.lowercase(Locale.US))
            append('\n')
            append(entry.relativePath.lowercase(Locale.US))
            append('\n')
            append(exp.category.label.lowercase(Locale.US))
            append('\n')
            append(exp.shortSummary.lowercase(Locale.US))
            exp.seriesPattern?.let {
                append('\n')
                append(it.lowercase(Locale.US))
            }
        }
        ExplainedSaveEntry(
            uid = "${entry.relativePath}\u0000${entry.keyPath}\u0000${entry.valueType}\u0000$idx",
            entry = entry,
            explanation = exp,
            searchBlob = blob,
            numericValue = entry.value.trim().toDoubleOrNull()
        )
    }
}

@Immutable
data class BulkEditRequest(
    val title: String,
    val initialFilePath: String,
    val availableFilePaths: List<String>,
    val entriesByFile: Map<String, List<SaveEntry>>,
    val suggestedPrefix: String = "",
    val suggestedSuffix: String = ""
)

enum class AppSortOption(val label: String) {
    GAMES_FIRST("Games First"),
    NO_PAIRIP_FIRST("Patchable First"),
    NEWEST_INSTALLED("Newest"),
    RECENTLY_UPDATED("Updated"),
    DEBUGGABLE_FIRST("Debuggable"),
    NAME_ASC("A–Z"),
    NAME_DESC("Z–A")
}

enum class SaveSortOption(val label: String) {
    GAMEPLAY_FIRST("Gameplay First"),
    CATEGORY("Category"),
    KEY_ASC("Key A–Z"),
    VALUE_DESC("High–Low"),
    VALUE_ASC("Low–High"),
    FILE_PATH("File"),
    TYPE("Type")
}

enum class SaveGroupMode(val label: String) {
    BY_CATEGORY("By Category"),
    BY_SERIES("By Similar Series"),
    BY_FILE("By Save File"),
    FLAT("Flat List")
}

enum class PatcherGroupMode(val label: String) {
    GROUPED("Grouped"),
    ALL("All Games")
}

@Immutable
private data class SaveEntryGroup(
    val id: String,
    val title: String,
    val description: String,
    val badgeColor: Color,
    val items: List<ExplainedSaveEntry>
)

private fun categoryGroupDescription(cat: ValueCategory): String {
    return when (cat) {
        ValueCategory.CURRENCY -> "Spendable wallets like coins, gold, gems, diamonds, cash, and tickets. Raise these directly to afford upgrades."
        ValueCategory.PROGRESSION -> "Active level, stage, chapter, world, and rank pointers. Edit to jump stages or unlock later levels."
        ValueCategory.UNLOCK -> "Ad-removal flags, VIP status, skins, heroes, and feature unlocks. Set flags to true/1 to activate."
        ValueCategory.STATS -> "Character/item power, health, attack, speed, damage, multipliers, and upgrade tiers."
        ValueCategory.INVENTORY -> "Countable inventory stacks such as hints, bombs, potions, keys, shields, and powerups."
        ValueCategory.PLAYTIME -> "Total time played, session duration, and best clear times. Tap any item to use the D/H/M/S Playtime Editor."
        ValueCategory.ENERGY_TIMER -> "Energy/stamina pools, daily reward timestamps, and wait cooldowns. Subtract 24h on timestamps to skip waits."
        ValueCategory.SCORE -> "High scores, best runs, combos, wins, and kill/distance records."
        ValueCategory.SETTINGS -> "Sound, music, vibration, graphics quality, and control preferences."
        ValueCategory.PROFILE -> "Player name, save slot, and packed JSON/Base64 save blobs (tap any blob to auto-decode)."
        ValueCategory.UNKNOWN -> "Other numeric or text game settings found in the save file."
        ValueCategory.SDK_SYSTEM -> "Third-party ad, analytics, and device tracking keys (AdMob, Firebase, AppLovin). Usually safe to ignore."
    }
}

private fun copyToClipboard(context: Context, label: String, text: String, toastMsg: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
}

private fun readFromClipboard(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

class MainActivity : ComponentActivity() {

    private var shellService by mutableStateOf<IModShellService?>(null)
    private var shizukuStatus by mutableStateOf("Checking Shizuku...")
    private var targetRefreshHz by mutableIntStateOf(0)
    private var peakRefreshEnabled by mutableStateOf(true)

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, ModShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("modshell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            shellService = IModShellService.Stub.asInterface(binder)
            shizukuStatus = "Shizuku Connected (UID 2000)"
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            shizukuStatus = "Shizuku Disconnected"
        }
    }

    private val permListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            bindShizuku()
        } else {
            shizukuStatus = "Shizuku Permission Denied"
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        if (shellService == null) {
            checkAndBindShizuku()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shellService = null
        shizukuStatus = "Shizuku stopped — restart Shizuku"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        val aiViewModel = ViewModelProvider(this)[PocketModAiViewModel::class.java]
        peakRefreshEnabled = AppSettingsManager.load(this).peakRefreshRate
        applyRefreshRatePreference(peakRefreshEnabled)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                runCatching {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1002)
                }
            }
        }
        Shizuku.addRequestPermissionResultListener(permListener)
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        checkAndBindShizuku()

        val nightModeScheme = darkColorScheme(
            primary = Color(0xFFFF66A8),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFF5A1438),
            onPrimaryContainer = Color(0xFFFFE6F2),
            secondary = Color(0xFFF472B6),
            onSecondary = Color(0xFFFFFFFF),
            secondaryContainer = Color(0xFF3A1429),
            onSecondaryContainer = Color(0xFFFCE7F3),
            tertiary = Color(0xFFFF8EC2),
            onTertiary = Color(0xFFFFFFFF),
            background = Color(0xFF050407),
            onBackground = Color(0xFFF9FAFB),
            surface = Color(0xFF0F0B13),
            onSurface = Color(0xFFF9FAFB),
            surfaceVariant = Color(0xFF1C1422),
            onSurfaceVariant = Color(0xFFE5D4DF),
            surfaceContainer = Color(0xFF16101B),
            surfaceContainerLow = Color(0xFF110C15),
            surfaceContainerHigh = Color(0xFF211728),
            surfaceContainerHighest = Color(0xFF2A1D33),
            outline = Color(0xFFB8849E),
            outlineVariant = Color(0xFF47293B),
            error = Color(0xFFFF6B93),
            onError = Color(0xFFFFFFFF)
        )

        setContent {
            MaterialTheme(colorScheme = nightModeScheme) {
                PocketModApp(
                    shizukuStatus = shizukuStatus,
                    targetRefreshHz = targetRefreshHz,
                    shellService = shellService,
                    aiViewModel = aiViewModel,
                    onApplyRefreshRate = { enabled ->
                        peakRefreshEnabled = enabled
                        applyRefreshRatePreference(enabled)
                    },
                    onRequestShizuku = { checkAndBindShizuku() },
                    onLoadAppsFast = { loadUserAppsFast() },
                    onInstallApk = { file -> installApk(file) },
                    onUninstallPkg = { pkg -> uninstallPackage(pkg) },
                    onLaunchPkg = { pkg -> launchPackage(pkg) },
                    context = this
                )
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyRefreshRatePreference(peakRefreshEnabled)
    }

    override fun onResume() {
        super.onResume()
        applyRefreshRatePreference(peakRefreshEnabled)
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(permListener)
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
    }

    @Suppress("DEPRECATION")
    private fun applyRefreshRatePreference(enablePeak: Boolean) {
        runCatching {
            val attrs = window.attributes
            if (!enablePeak) {
                if (attrs.preferredDisplayModeId != 0 || attrs.preferredRefreshRate != 0f) {
                    attrs.preferredDisplayModeId = 0
                    attrs.preferredRefreshRate = 0f
                    window.attributes = attrs
                }
                targetRefreshHz = 0
                return
            }

            val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display ?: windowManager.defaultDisplay
            } else {
                windowManager.defaultDisplay
            } ?: return

            val currentMode = activeDisplay.mode
            val bestMode = activeDisplay.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
                ?: activeDisplay.supportedModes.maxByOrNull { it.refreshRate }
                ?: return

            if (attrs.preferredDisplayModeId != bestMode.modeId ||
                attrs.preferredRefreshRate != bestMode.refreshRate
            ) {
                attrs.preferredDisplayModeId = bestMode.modeId
                attrs.preferredRefreshRate = bestMode.refreshRate
                window.attributes = attrs
            }
            targetRefreshHz = bestMode.refreshRate.roundToInt()
        }
    }

    private fun checkAndBindShizuku() {
        if (!Shizuku.pingBinder()) {
            shizukuStatus = "Shizuku not running — start it first"
            return
        }
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            bindShizuku()
        } else {
            shizukuStatus = "Permission needed"
            Shizuku.requestPermission(1001)
        }
    }

    private fun bindShizuku() {
        shizukuStatus = "Binding Shizuku UserService..."
        Shizuku.bindUserService(userServiceArgs, serviceConnection)
    }

    @Suppress("DEPRECATION")
    private fun loadUserAppsFast(): List<InstalledApp> {
        val pm = packageManager
        val packages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else {
            pm.getInstalledPackages(0)
        }

        return packages.mapNotNull { pkgInfo ->
            runCatching {
                val info = pkgInfo.applicationInfo ?: return@runCatching null
                if ((info.flags and ApplicationInfo.FLAG_SYSTEM) != 0) return@runCatching null
                if (pkgInfo.packageName == packageName) return@runCatching null

                val isGame = info.category == ApplicationInfo.CATEGORY_GAME ||
                    (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0

                val cachedProtection = ApkDebugPatcher.getCachedProtection(
                    pkgInfo.packageName,
                    pkgInfo.lastUpdateTime
                ) ?: ProtectionReport.PENDING

                InstalledApp(
                    label = pm.getApplicationLabel(info).toString(),
                    packageName = pkgInfo.packageName,
                    isSplit = !info.splitPublicSourceDirs.isNullOrEmpty(),
                    isDebuggable = (info.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
                    isGame = isGame,
                    firstInstallTime = pkgInfo.firstInstallTime,
                    lastUpdateTime = pkgInfo.lastUpdateTime,
                    protection = cachedProtection
                )
            }.getOrNull()
        }.sortedBy { it.label.lowercase() }
    }

    private fun installApk(apkFile: File) {
        val uri = FileProvider.getUriForFile(this, "${BuildConfig.APPLICATION_ID}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun uninstallPackage(pkg: String) {
        startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")))
    }

    private fun launchPackage(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
            ?: packageManager.getLeanbackLaunchIntentForPackage(pkg)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            runCatching { startActivity(intent) }
                .onFailure { err ->
                    Toast.makeText(this, "Could not launch app: ${err.message}", Toast.LENGTH_SHORT).show()
                }
        } else {
            Toast.makeText(this, "No launcher activity found for $pkg", Toast.LENGTH_SHORT).show()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PocketModApp(
    shizukuStatus: String,
    targetRefreshHz: Int,
    shellService: IModShellService?,
    aiViewModel: PocketModAiViewModel,
    onApplyRefreshRate: (Boolean) -> Unit,
    onRequestShizuku: () -> Unit,
    onLoadAppsFast: () -> List<InstalledApp>,
    onInstallApk: (File) -> Unit,
    onUninstallPkg: (String) -> Unit,
    onLaunchPkg: (String) -> Unit,
    context: ComponentActivity
) {
    var settings by remember { mutableStateOf(AppSettingsManager.load(context)) }
    var showSettingsDialog by remember { mutableStateOf(false) }

    var selectedTab by remember { mutableIntStateOf(0) }
    var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
    var isLoadingApps by remember { mutableStateOf(true) }
    var pairipScanDone by remember { mutableIntStateOf(0) }
    var pairipScanTotal by remember { mutableIntStateOf(0) }
    var pairipScanJob by remember { mutableStateOf<Job?>(null) }

    // Hoisted Save Editor state so tab switches stay instant without rescanning
    var selectedSaveAppPkg by remember { mutableStateOf<String?>(null) }
    var saveEntries by remember { mutableStateOf<List<ExplainedSaveEntry>>(emptyList()) }
    var unparsedSaveFiles by remember { mutableStateOf<List<UnparsedSaveFile>>(emptyList()) }
    var saveSearch by remember { mutableStateOf("") }
    var saveSortOption by remember { mutableStateOf(SaveSortOption.GAMEPLAY_FIRST) }
    var saveHideSdk by remember { mutableStateOf(settings.hideSdkByDefault) }
    var saveStatusMsg by remember { mutableStateOf("") }
    var isScanningSaves by remember { mutableStateOf(false) }

    // Hoisted System Usage Stats state (Tab 3: Playtime)
    var usageSnapshot by remember { mutableStateOf<SystemUsageSnapshot?>(null) }
    var isLoadingUsage by remember { mutableStateOf(false) }
    var usageStatusMsg by remember { mutableStateOf("") }

    // Hoisted Uninstall Dialog state (usable from Patcher & Saves)
    var uninstallCandidate by remember { mutableStateOf<InstalledApp?>(null) }
    var isUninstallingApp by remember { mutableStateOf(false) }

    // Hoisted aShell Terminal state (Tab 4: Shell)
    var shellSelectedPkg by remember { mutableStateOf<String?>(null) }
    var shellCommand by remember { mutableStateOf("") }
    var shellSearchTerm by remember { mutableStateOf("") }
    var shellRunInsideApp by remember { mutableStateOf(false) }
    var shellOutput by remember { mutableStateOf("") }
    var shellMeta by remember { mutableStateOf(ShellRunMeta()) }

    val scope = rememberCoroutineScope()

    val updateSettings: (PocketModSettings) -> Unit = { updated ->
        val old = settings
        settings = updated
        AppSettingsManager.save(context, updated)
        if (updated.peakRefreshRate != old.peakRefreshRate) {
            onApplyRefreshRate(updated.peakRefreshRate)
        }
        if (updated.hideSdkByDefault != old.hideSdkByDefault) {
            saveHideSdk = updated.hideSdkByDefault
        }
    }

    val scanSaveApp: (InstalledApp, String?) -> Unit = { app, forcedSearch ->
        selectedSaveAppPkg = app.packageName
        if (shellSelectedPkg == null) shellSelectedPkg = app.packageName
        if (forcedSearch != null) {
            saveSearch = forcedSearch
            selectedTab = 1
        }
        val svc = shellService
        if (svc == null) {
            saveStatusMsg = "Connect Shizuku first to scan ${app.label}."
        } else {
            PocketModWorkManager.launchTrackedTask(
                context = context,
                title = "Scanning ${app.label}",
                initialDetail = "Reading save files in background...",
                trackForCancel = true
            ) { updateProgress ->
                withContext(Dispatchers.Main) {
                    isScanningSaves = true
                    saveStatusMsg = "Scanning ${app.label} (runs in background)..."
                }
                try {
                    val effectiveExternal = settings.scanExternalData && settings.scanSpeedMode != ScanSpeedMode.TURBO
                    val scanResult = SaveValueEngine.scanPackageSavesFast(
                        context = context,
                        service = svc,
                        packageName = app.packageName,
                        includeExternal = effectiveExternal,
                        expandEmbeddedJson = settings.expandEmbeddedJson,
                        useCache = settings.cacheScanResults && forcedSearch == null
                    )
                    updateProgress("Grouping & explaining ${scanResult.entries.size} value(s)...")
                    val explained = withContext(Dispatchers.Default) {
                        runCatching {
                            buildExplainedEntries(scanResult.entries, singleFile = false)
                        }.getOrElse { emptyList() }
                    }

                    val gameplayCount = explained.count { it.explanation.category.isGameplay }
                    val playtimeCount = explained.count { it.explanation.isPlaytime }
                    val extCount = explained.count { it.entry.relativePath.startsWith("ext:") }
                    val extraSuffix = buildString {
                        if (extCount > 0) append(", $extCount in Android/data")
                        if (scanResult.unparsedFiles.isNotEmpty()) {
                            append(", ${scanResult.unparsedFiles.size} binary/other file(s)")
                        }
                    }
                    val summaryMsg = if (forcedSearch == "playtime") {
                        if (playtimeCount > 0) {
                            "Found $playtimeCount playtime key(s) out of ${explained.size} in ${scanResult.elapsedMs}ms"
                        } else {
                            "No auto-named playtime keys (${explained.size} values in ${scanResult.elapsedMs}ms). Clear search and toggle 'Playtime Editor' inside any key."
                        }
                    } else {
                        "Loaded ${explained.size} values in ${scanResult.elapsedMs}ms ($gameplayCount gameplay$extraSuffix)"
                    }

                    withContext(Dispatchers.Main) {
                        saveEntries = explained
                        unparsedSaveFiles = scanResult.unparsedFiles
                        saveStatusMsg = summaryMsg
                        isScanningSaves = false
                    }
                    summaryMsg
                } catch (t: Throwable) {
                    val errMsg = "Scan error for ${app.label}: ${t.message ?: t.javaClass.simpleName}"
                    withContext(Dispatchers.Main) {
                        saveStatusMsg = errMsg
                        isScanningSaves = false
                    }
                    errMsg
                }
            }
        }
    }

    val refreshUsageStats: () -> Unit = {
        val svc = shellService
        if (svc == null) {
            usageStatusMsg = "Connect Shizuku first to read or reset system usage stats."
        } else {
            scope.launch {
                isLoadingUsage = true
                usageStatusMsg = "Reading Android UsageStats via Shizuku..."
                val raw = withContext(Dispatchers.IO) {
                    runCatching { svc.dumpUsageStats() }.getOrElse { "ERR: ${it.message}" }
                }
                if (raw.startsWith("ERR:")) {
                    usageStatusMsg = raw
                } else {
                    val parsed = withContext(Dispatchers.Default) { UsageStatsParser.parse(raw) }
                    usageSnapshot = parsed
                    val totalToday = parsed.buckets[UsageBucket.DAILY]?.size ?: 0
                    val totalYear = parsed.buckets[UsageBucket.YEARLY]?.size ?: 0
                    usageStatusMsg = "Loaded system usage stats ($totalToday apps today, $totalYear tracked this year)"
                }
                isLoadingUsage = false
            }
        }
    }

    val updateSingleAppProtection: (String, ProtectionReport) -> Unit = { pkg, report ->
        apps = apps.map { if (it.packageName == pkg) it.copy(protection = report) else it }
    }

    val refreshApps: () -> Unit = {
        pairipScanJob?.cancel()
        pairipScanJob = PocketModWorkManager.appScope.launch {
            withContext(Dispatchers.Main) {
                isLoadingApps = true
            }
            val initialApps = withContext(Dispatchers.IO) {
                runCatching { onLoadAppsFast() }.getOrElse { emptyList() }
            }
            val toScan = initialApps.filter { it.protection.isScanning }
            withContext(Dispatchers.Main) {
                apps = initialApps
                isLoadingApps = false
                pairipScanDone = 0
                pairipScanTotal = toScan.size
            }
            if (toScan.isEmpty()) return@launch

            val resultsChannel = Channel<Pair<String, ProtectionReport>>(Channel.UNLIMITED)
            val producer = launch(Dispatchers.IO) {
                val pm = context.packageManager
                val limiter = Semaphore(2)
                try {
                    coroutineScope {
                        toScan.map { app ->
                            async {
                                limiter.withPermit {
                                    val report = runCatching {
                                        ApkDebugPatcher.inspectProtectionForPackage(
                                            pm,
                                            app.packageName,
                                            app.lastUpdateTime
                                        )
                                    }.getOrElse {
                                        ProtectionReport(
                                            level = ProtectionLevel.NONE,
                                            findings = emptyList(),
                                            summary = "Protection scan skipped.",
                                            recommendation = "Safe to try patching."
                                        )
                                    }
                                    resultsChannel.send(app.packageName to report)
                                }
                            }
                        }.awaitAll()
                    }
                } finally {
                    resultsChannel.close()
                }
            }

            val pendingUpdates = HashMap<String, ProtectionReport>()
            var completed = 0
            var lastFlushMs = SystemClock.elapsedRealtime()

            for ((pkg, report) in resultsChannel) {
                pendingUpdates[pkg] = report
                completed++
                val now = SystemClock.elapsedRealtime()
                if (pendingUpdates.size >= 6 || now - lastFlushMs >= 180L) {
                    val snapshot = pendingUpdates.toMap()
                    pendingUpdates.clear()
                    val doneSnapshot = completed
                    withContext(Dispatchers.Main) {
                        apps = apps.map { app ->
                            val updated = snapshot[app.packageName]
                            if (updated != null) app.copy(protection = updated) else app
                        }
                        pairipScanDone = doneSnapshot
                    }
                    lastFlushMs = now
                }
            }

            if (pendingUpdates.isNotEmpty()) {
                val snapshot = pendingUpdates.toMap()
                pendingUpdates.clear()
                withContext(Dispatchers.Main) {
                    apps = apps.map { app ->
                        val updated = snapshot[app.packageName]
                        if (updated != null) app.copy(protection = updated) else app
                    }
                }
            }
            val finalDone = completed
            withContext(Dispatchers.Main) {
                pairipScanDone = finalDone
            }
            producer.join()
        }
    }

    LaunchedEffect(Unit) {
        refreshApps()
    }

    val debuggableApps = remember(apps) { apps.filter { it.isDebuggable } }

    val glassAlpha = (settings.liquidGlassIntensity / 100f).coerceIn(0.35f, 1.0f)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = if (settings.nightModeEnabled) {
                        listOf(
                            Color(0xFF260819).copy(alpha = 0.52f * glassAlpha),
                            Color(0xFF0B070E),
                            Color(0xFF040306)
                        )
                    } else {
                        listOf(
                            Color(0xFF4A1032).copy(alpha = 0.72f * glassAlpha),
                            Color(0xFF1A0C22),
                            Color(0xFF09060D)
                        )
                    },
                    radius = 1200f
                )
            )
    ) {
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF120B17).copy(alpha = 0.76f * glassAlpha)
                ),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppIconPreview(style = settings.iconStyle, sizeDp = 32)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = if (settings.iconStyle == LauncherIconStyle.DISCREET) "Settings" else "PocketMod",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFF9FAFB)
                        )
                    }
                },
                actions = {
                    TextButton(onClick = refreshApps) { Text("Refresh") }
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_settings_gear),
                            contentDescription = "Settings",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            )
        },
        bottomBar = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = Color(0xFF180E1F).copy(alpha = 0.82f * glassAlpha),
                    border = BorderStroke(
                        1.dp,
                        Brush.horizontalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.34f * glassAlpha),
                                Color(0xFFFF5CA1).copy(alpha = 0.42f * glassAlpha),
                                Color.White.copy(alpha = 0.14f)
                            )
                        )
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    NavigationBar(
                        containerColor = Color.Transparent,
                        tonalElevation = 0.dp
                    ) {
                        NavigationBarItem(
                            selected = selectedTab == 0,
                            onClick = { selectedTab = 0 },
                            icon = { Text("APK", fontWeight = FontWeight.Bold) },
                            label = { Text("Modify APK") }
                        )
                        NavigationBarItem(
                            selected = selectedTab == 1,
                            onClick = { selectedTab = 1 },
                            icon = { Text("SAV", fontWeight = FontWeight.Bold) },
                            label = { Text("Save Editor") }
                        )
                        NavigationBarItem(
                            selected = selectedTab == 2,
                            onClick = {
                                selectedTab = 2
                                if (usageSnapshot == null && shellService != null && !isLoadingUsage) {
                                    refreshUsageStats()
                                }
                                if (shellSelectedPkg == null) {
                                    shellSelectedPkg = selectedSaveAppPkg ?: debuggableApps.firstOrNull()?.packageName
                                }
                            },
                            icon = { Text(">_", fontWeight = FontWeight.Bold) },
                            label = { Text("Tools") }
                        )
                    }
                }
            }
        }
    ) { padding ->
        CompositionLocalProvider(LocalContentColor provides Color(0xFFF9FAFB)) {
        Column(Modifier.padding(padding).fillMaxSize()) {
            val activeBgTitle = PocketModWorkManager.activeTaskLabel
            if (activeBgTitle != null) {
                Surface(
                    color = Color(0xFF2B0D1E),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "$activeBgTitle (Background Active)",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFF7EB6),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = PocketModWorkManager.activeTaskDetail ?: "Working in background — safe to switch apps",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFFCE7F3),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(
                            onClick = { PocketModWorkManager.cancelActiveTask(context) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("Stop", color = Color(0xFFFCA5A5), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }

            Box(Modifier.weight(1f).fillMaxSize()) {
                when (selectedTab) {
                0 -> PatcherScreen(
                    apps = apps,
                    isLoadingApps = isLoadingApps,
                    pairipScanDone = pairipScanDone,
                    pairipScanTotal = pairipScanTotal,
                    shizukuStatus = shizukuStatus,
                    shellService = shellService,
                    onRequestShizuku = onRequestShizuku,
                    onRefreshApps = refreshApps,
                    onUpdateAppProtection = updateSingleAppProtection,
                    context = context,
                    onInstallApk = onInstallApk,
                    onUninstallPkg = onUninstallPkg,
                    onRequestUninstallApp = { app -> uninstallCandidate = app }
                )
                1 -> SaveEditorScreen(
                    apps = debuggableApps,
                    selectedAppPkg = selectedSaveAppPkg,
                    onClearSelectedApp = {
                        selectedSaveAppPkg = null
                        saveEntries = emptyList()
                        unparsedSaveFiles = emptyList()
                        saveStatusMsg = ""
                    },
                    onScanApp = { app -> scanSaveApp(app, null) },
                    entries = saveEntries,
                    unparsedFiles = unparsedSaveFiles,
                    isScanning = isScanningSaves,
                    onEntriesChanged = { saveEntries = it },
                    search = saveSearch,
                    onSearchChanged = { saveSearch = it },
                    sortOption = saveSortOption,
                    onSortOptionChanged = { saveSortOption = it },
                    hideSdk = saveHideSdk,
                    onHideSdkChanged = { saveHideSdk = it },
                    statusMsg = saveStatusMsg,
                    onStatusMsgChanged = { saveStatusMsg = it },
                    settings = settings,
                    shizukuStatus = shizukuStatus,
                    shellService = shellService,
                    onRequestShizuku = onRequestShizuku,
                    onLaunchPkg = onLaunchPkg,
                    onRequestUninstallApp = { app -> uninstallCandidate = app },
                    context = context
                )
                else -> ToolsHubScreen(
                    allApps = apps,
                    debuggableApps = debuggableApps,
                    usageSnapshot = usageSnapshot,
                    isLoadingUsage = isLoadingUsage,
                    usageStatusMsg = usageStatusMsg,
                    selectedPkg = shellSelectedPkg,
                    onSelectPkg = { shellSelectedPkg = it },
                    command = shellCommand,
                    onCommandChanged = { shellCommand = it },
                    searchTerm = shellSearchTerm,
                    onSearchTermChanged = { shellSearchTerm = it },
                    runInsideApp = shellRunInsideApp,
                    onRunInsideAppChanged = { shellRunInsideApp = it },
                    output = shellOutput,
                    onOutputChanged = { shellOutput = it },
                    meta = shellMeta,
                    onMetaChanged = { shellMeta = it },
                    shizukuStatus = shizukuStatus,
                    shellService = shellService,
                    onRequestShizuku = onRequestShizuku,
                    onRefreshUsage = refreshUsageStats,
                    onOpenGamePlaytime = { app -> scanSaveApp(app, "playtime") },
                    onResetPackageUsage = { pkg, label ->
                        val svc = shellService
                        if (svc != null) {
                            scope.launch {
                                usageStatusMsg = "Resetting system usage stats for $label..."
                                val res = withContext(Dispatchers.IO) {
                                    runCatching { svc.resetUsageStats(pkg) }.getOrElse { "ERR: ${it.message}" }
                                }
                                usageStatusMsg = if (res.startsWith("OK")) {
                                    "Reset system usage stats for $label ($res)"
                                } else {
                                    "Reset failed for $label: $res"
                                }
                                refreshUsageStats()
                            }
                        }
                    },
                    onLaunchPkg = onLaunchPkg,
                    aiViewModel = aiViewModel,
                    context = context
                )
                }
            }
        }
        }
    }
    }

    if (showSettingsDialog) {
        val selectedApp = apps.firstOrNull { it.packageName == selectedSaveAppPkg }
        SettingsDialog(
            settings = settings,
            selectedApp = selectedApp,
            shellService = shellService,
            context = context,
            onDismiss = { showSettingsDialog = false },
            onSettingsChanged = updateSettings,
            onSwitchIcon = { style ->
                AppSettingsManager.applyLauncherIcon(context, style)
                    .onSuccess {
                        updateSettings(settings.copy(iconStyle = style))
                        Toast.makeText(
                            context,
                            "Switched icon to ${style.label} (launcher refreshes in 1–2s)",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    .onFailure { err ->
                        Toast.makeText(context, "Icon switch failed: ${err.message}", Toast.LENGTH_LONG).show()
                    }
            },
            onRestoreBackup = { backup ->
                val svc = shellService
                val app = selectedApp
                if (svc != null && app != null) {
                    scope.launch {
                        SaveValueEngine.restoreBackup(context, svc, app.packageName, backup)
                            .onSuccess {
                                Toast.makeText(context, "Restored ${backup.relativePath}", Toast.LENGTH_SHORT).show()
                                scanSaveApp(app, null)
                            }
                            .onFailure { err ->
                                Toast.makeText(context, "Restore failed: ${err.message}", Toast.LENGTH_LONG).show()
                            }
                    }
                }
            }
        )
    }

    uninstallCandidate?.let { targetApp ->
        UninstallAppDialog(
            app = targetApp,
            shizukuConnected = shellService != null,
            isUninstalling = isUninstallingApp,
            onDismiss = { if (!isUninstallingApp) uninstallCandidate = null },
            onUninstallViaShizuku = { keepData ->
                val svc = shellService
                if (svc != null) {
                    isUninstallingApp = true
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                svc.uninstallPackage(targetApp.packageName, keepData)
                            }.getOrElse { err -> "ERR: ${err.message}" }
                        }
                        isUninstallingApp = false
                        if (res.startsWith("OK")) {
                            uninstallCandidate = null
                            if (selectedSaveAppPkg == targetApp.packageName) {
                                selectedSaveAppPkg = null
                                saveEntries = emptyList()
                                unparsedSaveFiles = emptyList()
                                saveStatusMsg = "Uninstalled ${targetApp.label}"
                            }
                            if (shellSelectedPkg == targetApp.packageName) {
                                shellSelectedPkg = null
                            }
                            Toast.makeText(
                                context,
                                "Uninstalled ${targetApp.label}${if (keepData) " (kept data)" else ""}",
                                Toast.LENGTH_SHORT
                            ).show()
                            refreshApps()
                        } else {
                            Toast.makeText(context, "Shizuku uninstall failed: $res", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            },
            onUninstallViaSystem = {
                uninstallCandidate = null
                onUninstallPkg(targetApp.packageName)
            }
        )
    }
}

@Composable
fun PatcherScreen(
    apps: List<InstalledApp>,
    isLoadingApps: Boolean,
    pairipScanDone: Int,
    pairipScanTotal: Int,
    shizukuStatus: String,
    shellService: IModShellService?,
    onRequestShizuku: () -> Unit,
    onRefreshApps: () -> Unit,
    onUpdateAppProtection: (String, ProtectionReport) -> Unit,
    context: ComponentActivity,
    onInstallApk: (File) -> Unit,
    onUninstallPkg: (String) -> Unit,
    onRequestUninstallApp: (InstalledApp) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var sortOption by remember { mutableStateOf(AppSortOption.GAMES_FIRST) }
    var groupMode by remember { mutableStateOf(PatcherGroupMode.GROUPED) }
    var collapsedPatchGroups by remember { mutableStateOf<Set<String>>(emptySet()) }
    var hidePairip by remember { mutableStateOf(false) }
    var patchingStatus by remember { mutableStateOf<String?>(null) }
    var readyApk by remember { mutableStateOf<Pair<InstalledApp, File>?>(null) }
    var readyApkSigReport by remember { mutableStateOf<ApkDebugPatcher.ApkSignatureReport?>(null) }
    var externalSignedApk by remember { mutableStateOf<File?>(null) }
    var externalSignedSigReport by remember { mutableStateOf<ApkDebugPatcher.ApkSignatureReport?>(null) }
    var isResigningApk by remember { mutableStateOf(false) }
    var customKeystoreCfg by remember { mutableStateOf(ApkDebugPatcher.getCustomKeystoreConfig(context)) }
    var showKeystoreDialog by remember { mutableStateOf(false) }
    var showDownloadApkDialog by remember { mutableStateOf(false) }
    var showCreateAppDialog by remember { mutableStateOf(false) }
    var showApkGuide by remember { mutableStateOf(false) }
    var selectedModifyApp by remember { mutableStateOf<InstalledApp?>(null) }
    var modStudioWorkingApk by remember { mutableStateOf<File?>(null) }
    var modStudioInitialTab by remember { mutableIntStateOf(0) }
    var savedModdedApks by remember { mutableStateOf<List<ModdedApkArtifact>>(emptyList()) }
    var showModdedVault by remember { mutableStateOf(true) }
    var pairipWarningApp by remember { mutableStateOf<InstalledApp?>(null) }
    var isInstallingShizuku by remember { mutableStateOf(false) }
    var isExportingApk by remember { mutableStateOf(false) }
    var pendingExportApk by remember { mutableStateOf<Pair<File, String>?>(null) }
    val scope = rememberCoroutineScope()

    val exportApkAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(ApkExportHelper.APK_MIME_TYPE)
    ) { destUri ->
        val pending = pendingExportApk
        pendingExportApk = null
        if (destUri != null && pending != null) {
            val (srcFile, fileName) = pending
            isExportingApk = true
            scope.launch {
                val res = ApkExportHelper.exportApkToUri(context, srcFile, destUri)
                isExportingApk = false
                res.onSuccess { bytes ->
                    val size = ApkExportHelper.formatFileSize(bytes)
                    Toast.makeText(context, "Exported $fileName ($size)", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(context, "Export failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val saveApkQuick: (File, String) -> Unit = { file, fileName ->
        if (!isExportingApk) {
            isExportingApk = true
            scope.launch {
                val res = ApkExportHelper.saveApkToDownloads(context, file, fileName)
                isExportingApk = false
                res.onSuccess { location ->
                    patchingStatus = "Saved APK to $location"
                    Toast.makeText(context, "Saved to $location", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(context, "Save failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val shareApkQuick: (File, String, String) -> Unit = { file, fileName, title ->
        if (!isExportingApk) {
            isExportingApk = true
            scope.launch {
                val res = ApkExportHelper.shareApk(context, file, fileName, title)
                isExportingApk = false
                res.onFailure { err ->
                    Toast.makeText(context, "Share failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    LaunchedEffect(readyApk, externalSignedApk, modStudioWorkingApk, apps.size) {
        savedModdedApks = BinaryPatcherEngine.listSavedModdedApks(context)
    }

    LaunchedEffect(readyApk) {
        val file = readyApk?.second
        readyApkSigReport = if (file != null && file.exists()) {
            ApkDebugPatcher.verifyApkSignature(file)
        } else {
            null
        }
    }

    LaunchedEffect(externalSignedApk) {
        val file = externalSignedApk
        externalSignedSigReport = if (file != null && file.exists()) {
            ApkDebugPatcher.verifyApkSignature(file)
        } else {
            null
        }
    }

    val openInstalledInModStudio: (InstalledApp) -> Unit = { app ->
        PocketModWorkManager.launchTrackedTask(
            context = context,
            title = "Opening ${app.label} in Mod Studio",
            initialDetail = "Preparing standalone APK (merging splits if present)...",
            trackForCancel = false
        ) { updateProgress ->
            try {
                val workingFile = BinaryPatcherEngine.prepareWorkingApkFromInstalled(
                    context = context,
                    packageName = app.packageName
                ) { msg ->
                    androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                        patchingStatus = msg
                    }
                    updateProgress(msg)
                }
                withContext(Dispatchers.Main) {
                    patchingStatus = null
                    modStudioInitialTab = 0
                    modStudioWorkingApk = workingFile
                }
                "Opened ${app.label} in Mod Studio"
            } catch (err: Throwable) {
                val errMsg = "Mod Studio error: ${err.message}"
                withContext(Dispatchers.Main) {
                    patchingStatus = errMsg
                }
                errMsg
            }
        }
    }

    val modStudioBundlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            PocketModWorkManager.launchTrackedTask(
                context = context,
                title = "Importing APK / XAPK / APKS",
                initialDetail = "Extracting & merging bundle in background...",
                trackForCancel = false
            ) { updateProgress ->
                try {
                    val workingFile = BinaryPatcherEngine.prepareWorkingApkFromUri(
                        context = context,
                        uri = uri
                    ) { msg ->
                        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                            patchingStatus = msg
                        }
                        updateProgress(msg)
                    }
                    withContext(Dispatchers.Main) {
                        patchingStatus = null
                        modStudioInitialTab = 0
                        modStudioWorkingApk = workingFile
                    }
                    "Imported ${workingFile.name} into Mod Studio"
                } catch (err: Throwable) {
                    val errMsg = "Import failed: ${err.message}"
                    withContext(Dispatchers.Main) {
                        patchingStatus = errMsg
                    }
                    errMsg
                }
            }
        }
    }

    val externalApkPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            externalSignedApk = null
            PocketModWorkManager.launchTrackedTask(
                context = context,
                title = "Signing External APK",
                initialDetail = "Applying v1 + v2 + v3 signature in background...",
                trackForCancel = false
            ) { updateProgress ->
                try {
                    val outFile = ApkDebugPatcher.signExternalApkUri(context, uri) { msg ->
                        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                            patchingStatus = msg
                        }
                        updateProgress(msg)
                    }
                    withContext(Dispatchers.Main) {
                        externalSignedApk = outFile
                        patchingStatus = "Signed ${outFile.name} (v1 + v2 + v3) — ready to install below."
                    }
                    "Signed ${outFile.name} — tap to install"
                } catch (err: Throwable) {
                    val errMsg = "Sign failed: ${err.message}"
                    withContext(Dispatchers.Main) {
                        patchingStatus = errMsg
                    }
                    errMsg
                }
            }
        }
    }

    val pairipCount = remember(apps) { apps.count { it.protection.hasPairip } }
    val isScanningPairip = pairipScanTotal > 0 && pairipScanDone < pairipScanTotal

    val startPatch: (InstalledApp) -> Unit = { app ->
        readyApk = null
        PocketModWorkManager.launchTrackedTask(
            context = context,
            title = "Patching ${app.label}",
            initialDetail = "Injecting debug flag & signing in background...",
            trackForCancel = false
        ) { updateProgress ->
            try {
                val outFile = ApkDebugPatcher.patchInstalledApp(context, app.packageName) { msg ->
                    androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                        patchingStatus = msg
                    }
                    updateProgress(msg)
                }
                withContext(Dispatchers.Main) {
                    readyApk = app to outFile
                    patchingStatus = "Patched ${app.label} — ready to install below."
                }
                "Patched ${app.label} — tap to install"
            } catch (err: Throwable) {
                val errMsg = "Error: ${err.message}"
                withContext(Dispatchers.Main) {
                    patchingStatus = errMsg
                }
                errMsg
            }
        }
    }

    val handlePatchClick: (InstalledApp) -> Unit = { app ->
        if (app.protection.isScanning) {
            scope.launch {
                patchingStatus = "Checking ${app.label} for Pairip protection..."
                val report = withContext(Dispatchers.IO) {
                    ApkDebugPatcher.inspectProtectionForPackage(
                        context.packageManager,
                        app.packageName,
                        app.lastUpdateTime
                    )
                }
                onUpdateAppProtection(app.packageName, report)
                val updated = app.copy(protection = report)
                if (report.hasPairip) {
                    patchingStatus = null
                    pairipWarningApp = updated
                } else {
                    startPatch(updated)
                }
            }
        } else if (app.protection.hasPairip) {
            pairipWarningApp = app
        } else {
            startPatch(app)
        }
    }

    val filtered = remember(apps, query, sortOption, hidePairip) {
        val visible = if (hidePairip) apps.filter { !it.protection.hasPairip } else apps
        val base = if (query.isBlank()) visible else visible.filter {
            it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true)
        }
        when (sortOption) {
            AppSortOption.GAMES_FIRST -> base.sortedWith(
                compareByDescending<InstalledApp> { it.isGame }
                    .thenBy { it.protection.hasPairip }
                    .thenBy { it.label.lowercase() }
            )
            AppSortOption.NO_PAIRIP_FIRST -> base.sortedWith(
                compareBy<InstalledApp> { it.protection.level.ordinal }
                    .thenByDescending { it.isGame }
                    .thenBy { it.label.lowercase() }
            )
            AppSortOption.NEWEST_INSTALLED -> base.sortedByDescending { it.firstInstallTime }
            AppSortOption.RECENTLY_UPDATED -> base.sortedByDescending { it.lastUpdateTime }
            AppSortOption.DEBUGGABLE_FIRST -> base.sortedWith(
                compareByDescending<InstalledApp> { it.isDebuggable }.thenBy { it.label.lowercase() }
            )
            AppSortOption.NAME_ASC -> base.sortedBy { it.label.lowercase() }
            AppSortOption.NAME_DESC -> base.sortedByDescending { it.label.lowercase() }
        }
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search installed games") },
            singleLine = true,
            trailingIcon = if (query.isNotEmpty()) {
                {
                    TextButton(
                        onClick = { query = "" },
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text("Clear")
                    }
                }
            } else null,
            modifier = Modifier.fillMaxWidth()
        )

        val patcherActiveFilterCount =
            (if (groupMode != PatcherGroupMode.GROUPED) 1 else 0) +
                (if (sortOption != AppSortOption.GAMES_FIRST) 1 else 0) +
                (if (hidePairip && pairipCount > 0) 1 else 0)
        val patcherFilterSummary = buildList {
            add(groupMode.label)
            add(sortOption.label)
            if (hidePairip && pairipCount > 0) add("Pairip Hidden")
        }.joinToString(" • ")

        PocketModFilterMenuButton(
            summary = patcherFilterSummary,
            activeCount = patcherActiveFilterCount,
            sections = listOf(
                FilterRadioSection(
                    title = "View",
                    options = PatcherGroupMode.entries.map { it.label },
                    selectedIndex = PatcherGroupMode.entries.indexOf(groupMode),
                    onSelectIndex = { idx -> groupMode = PatcherGroupMode.entries[idx] }
                ),
                FilterRadioSection(
                    title = "Sort",
                    options = AppSortOption.entries.map { it.label },
                    selectedIndex = AppSortOption.entries.indexOf(sortOption),
                    onSelectIndex = { idx -> sortOption = AppSortOption.entries[idx] }
                )
            ),
            toggles = if (pairipCount > 0) {
                listOf(
                    FilterToggleOption(
                        label = "Hide Pairip ($pairipCount)",
                        checked = hidePairip,
                        onToggle = { hidePairip = !hidePairip }
                    )
                )
            } else {
                emptyList()
            },
            actions = if (patcherActiveFilterCount > 0) {
                listOf(
                    FilterActionOption(
                        label = "Reset Filters",
                        onClick = {
                            groupMode = PatcherGroupMode.GROUPED
                            sortOption = AppSortOption.GAMES_FIRST
                            hidePairip = false
                        }
                    )
                )
            } else {
                emptyList()
            },
            testTag = "patcher_filters_menu",
            modifier = Modifier.padding(vertical = 8.dp)
        )

        if (isScanningPairip) {
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Text(
                    text = "Scanning Pairip protection in background ($pairipScanDone / $pairipScanTotal)...",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { pairipScanDone.toFloat() / pairipScanTotal.coerceAtLeast(1).toFloat() },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Step 1: Patch or Download an APK",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    TextButton(
                        onClick = { showApkGuide = !showApkGuide },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Text(
                            text = if (showApkGuide) "Hide Guide" else "How It Works ?",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }

                if (showApkGuide) {
                    Text(
                        text = "• Create App: Build your own custom Android app right inside PocketMod (offline templates or your own Gemini API key + 1-tap GitHub cloud APK build).\n• Quick Patch: Makes an installed game editable in Save Editor.\n• Download / Import: Fetch or open an APK/XAPK in Mod Studio.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = { showCreateAppDialog = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1.15f)
                    ) {
                        Text("+ Create App", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(
                        onClick = { showDownloadApkDialog = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1.05f)
                    ) {
                        Text("Download", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(
                        onClick = { modStudioBundlePicker.launch(arrayOf("*/*")) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(0.95f)
                    ) {
                        Text("Import", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { showKeystoreDialog = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(0.95f)
                    ) {
                        Text(
                            text = customKeystoreCfg?.let { "Key: ${it.keyAlias}" } ?: "Key",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        patchingStatus?.let { status ->
            Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Text(status, modifier = Modifier.padding(12.dp))
            }
        }

        externalSignedApk?.let { extFile ->
            Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Signed APK Ready — ${extFile.name}",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { externalSignedApk = null },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) {
                            Text("Dismiss")
                        }
                    }
                    externalSignedSigReport?.let { sig ->
                        Text(
                            text = sig.summary,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (sig.isVerified) Color(0xFF4ADE80) else Color(0xFFF87171)
                        )
                        Text(
                            text = "Cert SHA-256: ${sig.sha256Fingerprint.take(35)}…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = shellService != null && !isInstallingShizuku,
                            onClick = {
                                val svc = shellService ?: return@Button
                                isInstallingShizuku = true
                                patchingStatus = "Installing ${extFile.name} via Shizuku..."
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            ParcelFileDescriptor.open(extFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                                                svc.installApkStream(pfd, extFile.length(), "com.android.vending")
                                            }
                                        }.getOrElse { err -> "ERR: ${err.message}" }
                                    }
                                    isInstallingShizuku = false
                                    patchingStatus = if (result.startsWith("OK")) {
                                        onRefreshApps()
                                        "Installed ${extFile.name} via Shizuku."
                                    } else {
                                        "Shizuku install failed: $result"
                                    }
                                }
                            }
                        ) {
                            Text(if (isInstallingShizuku) "Installing..." else "Install (Shizuku)")
                        }
                        OutlinedButton(onClick = { onInstallApk(extFile) }) {
                            Text("Standard Install")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            enabled = !isExportingApk,
                            onClick = { saveApkQuick(extFile, extFile.name) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("signed_apk_save_button")
                        ) {
                            Text("Save APK", maxLines = 1)
                        }
                        OutlinedButton(
                            enabled = !isExportingApk,
                            onClick = {
                                val safeName = ApkExportHelper.sanitizeApkFileName(extFile.name)
                                pendingExportApk = extFile to safeName
                                exportApkAsLauncher.launch(safeName)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("signed_apk_save_as_button")
                        ) {
                            Text("Save As…", maxLines = 1)
                        }
                        FilledTonalButton(
                            enabled = !isExportingApk,
                            onClick = { shareApkQuick(extFile, extFile.name, "Share ${extFile.name}") },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("signed_apk_share_button")
                        ) {
                            Text("Share", maxLines = 1)
                        }
                    }
                }
            }
        }

        readyApk?.let { (app, file) ->
            Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Patched APK Ready — ${app.label}", fontWeight = FontWeight.Bold)
                    readyApkSigReport?.let { sig ->
                        Text(
                            text = sig.summary,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (sig.isVerified) Color(0xFF4ADE80) else Color(0xFFF87171)
                        )
                        Text(
                            text = "Cert SHA-256: ${sig.sha256Fingerprint.take(35)}…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        "Uninstall the original first (different signature), then install via Shizuku as Google Play (com.android.vending) or standard install.",
                        style = MaterialTheme.typography.bodySmall
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { onRequestUninstallApp(app) }) {
                            Text("1. Uninstall")
                        }
                        OutlinedButton(
                            enabled = !isResigningApk,
                            onClick = {
                                isResigningApk = true
                                scope.launch {
                                    runCatching {
                                        ApkDebugPatcher.resignApkFile(context, file) { msg ->
                                            patchingStatus = msg
                                        }
                                    }.onSuccess { updatedFile ->
                                        readyApkSigReport = ApkDebugPatcher.verifyApkSignature(updatedFile)
                                        Toast.makeText(context, "Re-signed ${updatedFile.name}!", Toast.LENGTH_SHORT).show()
                                    }.onFailure { err ->
                                        patchingStatus = "Re-sign error: ${err.message}"
                                    }
                                    isResigningApk = false
                                }
                            }
                        ) {
                            Text(if (isResigningApk) "Signing..." else "Re-Sign")
                        }
                        OutlinedButton(onClick = { onInstallApk(file) }) {
                            Text("2b. Standard")
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            enabled = shellService != null && !isInstallingShizuku,
                            onClick = {
                                val svc = shellService ?: return@Button
                                isInstallingShizuku = true
                                patchingStatus = "Installing via Shizuku (installer: com.android.vending)..."
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                                                svc.installApkStream(pfd, file.length(), "com.android.vending")
                                            }
                                        }.getOrElse { err -> "ERR: ${err.message}" }
                                    }
                                    isInstallingShizuku = false
                                    patchingStatus = when {
                                        result.startsWith("OK") -> {
                                            onRefreshApps()
                                            "Installed ${app.label} via Shizuku with installer = com.android.vending. Open Save Editor tab to edit values."
                                        }
                                        result.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE", ignoreCase = true) -> {
                                            "Signature conflict: tap '1. Uninstall Original' first, then tap 'Install as Play Store (Shizuku)' again."
                                        }
                                        else -> "Shizuku install failed: $result"
                                    }
                                }
                            }
                        ) {
                            Text(
                                if (isInstallingShizuku) "Installing..."
                                else "2. Install as Play Store (Shizuku)"
                            )
                        }
                        if (shellService == null) {
                            TextButton(onClick = onRequestShizuku) { Text("Connect Shizuku") }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            enabled = !isExportingApk,
                            onClick = { saveApkQuick(file, file.name) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("patched_apk_save_button")
                        ) {
                            Text("Save APK", maxLines = 1)
                        }
                        OutlinedButton(
                            enabled = !isExportingApk,
                            onClick = {
                                val safeName = ApkExportHelper.sanitizeApkFileName(file.name)
                                pendingExportApk = file to safeName
                                exportApkAsLauncher.launch(safeName)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("patched_apk_save_as_button")
                        ) {
                            Text("Save As…", maxLines = 1)
                        }
                        FilledTonalButton(
                            enabled = !isExportingApk,
                            onClick = { shareApkQuick(file, file.name, "Share ${app.label} APK") },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("patched_apk_share_button")
                        ) {
                            Text("Share", maxLines = 1)
                        }
                    }

                    Text(
                        if (shellService != null) {
                            "Sets installer package to com.android.vending (fixes installer-only checks; full Pairip signature checks still require the original Play signature)."
                        } else {
                            "Shizuku status: $shizukuStatus"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (savedModdedApks.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFF2B0D1E),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val totalVaultBytes = remember(savedModdedApks) {
                        savedModdedApks.sumOf { it.sizeBytes }
                    }
                    val totalVaultMb = String.format(Locale.US, "%.1f MB", totalVaultBytes / (1024.0 * 1024.0))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showModdedVault = !showModdedVault },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f).padding(end = 6.dp)) {
                            Text(
                                text = "Patched & Modded APKs (${savedModdedApks.size} • $totalVaultMb)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFF8EC2)
                            )
                            Text(
                                text = "Taking up $totalVaultMb of cache space — save, share, or delete below.",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFFCE7F3)
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = {
                                    val freed = BinaryPatcherEngine.deleteAllSavedModdedApks(context)
                                    val freedStr = String.format(Locale.US, "%.1f MB", freed / (1024.0 * 1024.0))
                                    scope.launch {
                                        savedModdedApks = BinaryPatcherEngine.listSavedModdedApks(context)
                                    }
                                    Toast.makeText(context, "Deleted all patched APKs ($freedStr freed)", Toast.LENGTH_SHORT).show()
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text("Delete All", color = Color(0xFFFF85A1), style = MaterialTheme.typography.labelSmall)
                            }
                            Text(
                                text = if (showModdedVault) "▼" else "▶",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFFFF8EC2)
                            )
                        }
                    }

                    if (showModdedVault) {
                        savedModdedApks.forEach { artifact ->
                            val installedOrig = apps.firstOrNull { it.packageName == artifact.packageName }
                            val sizeMb = String.format(Locale.US, "%.1f MB", artifact.sizeBytes / (1024.0 * 1024.0))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF09070C),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(Modifier.weight(1f).padding(end = 6.dp)) {
                                            Text(
                                                text = artifact.appLabel,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = Color(0xFFF8FAFC),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${artifact.fileName} • $sizeMb",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color(0xFF94A3B8),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        BadgePill(
                                            text = if (artifact.isSigned) "SIGNED" else "UNSIGNED",
                                            containerColor = if (artifact.isSigned) Color(0xFF166534) else Color(0xFF991B1B),
                                            contentColor = Color.White
                                        )
                                    }

                                    Text(
                                        text = if (installedOrig != null) {
                                            "Original app is installed — uninstall it before installing this APK."
                                        } else {
                                            "Original app not installed — ready to install now."
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (installedOrig != null) Color(0xFFFBBF24) else Color(0xFF4ADE80)
                                    )

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (installedOrig != null) {
                                            OutlinedButton(
                                                onClick = { onRequestUninstallApp(installedOrig) },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFF87171))
                                            ) {
                                                Text("1. Uninstall Original", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                        FilledTonalButton(
                                            onClick = {
                                                modStudioInitialTab = 0
                                                modStudioWorkingApk = artifact.file
                                            },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                        ) {
                                            Text("Mod Studio", style = MaterialTheme.typography.labelSmall)
                                        }
                                        Spacer(Modifier.weight(1f))
                                        OutlinedButton(
                                            onClick = {
                                                BinaryPatcherEngine.deleteSavedModdedApk(artifact.file)
                                                scope.launch {
                                                    savedModdedApks = BinaryPatcherEngine.listSavedModdedApks(context)
                                                }
                                                Toast.makeText(context, "Deleted ${artifact.fileName} ($sizeMb freed)", Toast.LENGTH_SHORT).show()
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF85A1))
                                        ) {
                                            Text("Delete ($sizeMb)", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Button(
                                            enabled = shellService != null && !isInstallingShizuku && artifact.isSigned,
                                            onClick = {
                                                val svc = shellService ?: return@Button
                                                isInstallingShizuku = true
                                                patchingStatus = "Installing ${artifact.fileName} via Shizuku..."
                                                scope.launch {
                                                    val result = withContext(Dispatchers.IO) {
                                                        runCatching {
                                                            ParcelFileDescriptor.open(artifact.file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                                                                svc.installApkStream(pfd, artifact.file.length(), "com.android.vending")
                                                            }
                                                        }.getOrElse { err -> "ERR: ${err.message}" }
                                                    }
                                                    isInstallingShizuku = false
                                                    patchingStatus = when {
                                                        result.startsWith("OK") -> {
                                                            onRefreshApps()
                                                            "Installed ${artifact.appLabel} via Shizuku (installer = com.android.vending). Open Tab 2 (Saves) to edit values."
                                                        }
                                                        result.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE", ignoreCase = true) -> {
                                                            "Signature conflict: tap '1. Uninstall Original' first, then tap 'Install (Shizuku)' again."
                                                        }
                                                        else -> "Shizuku install failed: $result"
                                                    }
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                            modifier = Modifier.weight(1.2f)
                                        ) {
                                            Text(
                                                text = if (isInstallingShizuku) "Installing..." else "Install (Shizuku)",
                                                style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        OutlinedButton(
                                            enabled = artifact.isSigned,
                                            onClick = { onInstallApk(artifact.file) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                            modifier = Modifier.weight(0.9f)
                                        ) {
                                            Text(
                                                text = "Standard",
                                                style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        FilledTonalButton(
                                            enabled = !isExportingApk,
                                            onClick = { saveApkQuick(artifact.file, artifact.fileName) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("vault_export_apk_btn")
                                        ) {
                                            Text("Save APK", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                        }
                                        OutlinedButton(
                                            enabled = !isExportingApk,
                                            onClick = {
                                                val safeName = ApkExportHelper.sanitizeApkFileName(artifact.fileName)
                                                pendingExportApk = artifact.file to safeName
                                                exportApkAsLauncher.launch(safeName)
                                            },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("vault_export_as_apk_btn")
                                        ) {
                                            Text("Save As…", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                        }
                                        FilledTonalButton(
                                            enabled = !isExportingApk,
                                            onClick = {
                                                shareApkQuick(
                                                    artifact.file,
                                                    artifact.fileName,
                                                    "Share ${artifact.appLabel} APK"
                                                )
                                            },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("vault_share_apk_btn")
                                        ) {
                                            Text("Share", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (isLoadingApps && apps.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(top = 24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (filtered.isEmpty()) {
            Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("No matching apps found", fontWeight = FontWeight.Bold)
                    Text(
                        text = if (hidePairip) {
                            "No non-Pairip apps match your current filter. Clear search or disable 'Pairip Hidden'."
                        } else {
                            "No installed apps match \"$query\"."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (query.isNotEmpty()) {
                            OutlinedButton(onClick = { query = "" }) { Text("Clear Search") }
                        }
                        if (hidePairip) {
                            OutlinedButton(onClick = { hidePairip = false }) { Text("Show Pairip Apps") }
                        }
                    }
                }
            }
        } else {
            val appGroups = remember(filtered, groupMode) {
                if (groupMode == PatcherGroupMode.ALL) {
                    emptyList()
                } else {
                    val readyToPatch = filtered.filter { !it.isDebuggable && !it.protection.hasPairip }
                    val alreadyDebug = filtered.filter { it.isDebuggable }
                    val protectedApps = filtered.filter { !it.isDebuggable && it.protection.hasPairip }
                    buildList {
                        if (readyToPatch.isNotEmpty()) {
                            add(
                                Triple(
                                    "ready",
                                    "Ready to Patch (${readyToPatch.size})",
                                    "No Google Play Pairip protection detected — tap Patch to enable save editing."
                                ) to readyToPatch
                            )
                        }
                        if (alreadyDebug.isNotEmpty()) {
                            add(
                                Triple(
                                    "debuggable",
                                    "Already Debuggable (${alreadyDebug.size})",
                                    "Ready for save editing — open Tab 2 (Saves) and tap these games to edit values."
                                ) to alreadyDebug
                            )
                        }
                        if (protectedApps.isNotEmpty()) {
                            add(
                                Triple(
                                    "pairip",
                                    "Pairip Protected (${protectedApps.size})",
                                    "Google Play Pairip detected — re-signing usually triggers 'Get this app from Play'."
                                ) to protectedApps
                            )
                        }
                    }
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 104.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (groupMode == PatcherGroupMode.ALL) {
                    items(
                        items = filtered,
                        key = { it.packageName },
                        contentType = { "app_icon_tile" }
                    ) { app ->
                        AppIconTile(
                            app = app,
                            context = context,
                            onClick = { selectedModifyApp = app }
                        )
                    }
                } else {
                    appGroups.forEach { (meta, groupApps) ->
                        val (gid, gtitle, gdesc) = meta
                        val isCollapsed = gid in collapsedPatchGroups
                        item(
                            key = "pgroup_$gid",
                            span = { GridItemSpan(maxLineSpan) },
                            contentType = { "patch_group_hdr" }
                        ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF1A121D),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        collapsedPatchGroups = if (isCollapsed) {
                                            collapsedPatchGroups - gid
                                        } else {
                                            collapsedPatchGroups + gid
                                        }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            text = gtitle,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFFF8FAFC)
                                        )
                                        Text(
                                            text = gdesc,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFF94A3B8)
                                        )
                                    }
                                    Text(
                                        text = if (isCollapsed) "▶ Show" else "▼ Hide",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color(0xFFFF7EB6)
                                    )
                                }
                            }
                        }
                        if (!isCollapsed) {
                            items(
                                items = groupApps,
                                key = { "${gid}_${it.packageName}" },
                                contentType = { "app_icon_tile" }
                            ) { app ->
                                AppIconTile(
                                    app = app,
                                    context = context,
                                    onClick = { selectedModifyApp = app }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    selectedModifyApp?.let { targetApp ->
        AppActionSubmenuDialog(
            app = targetApp,
            context = context,
            onDismiss = { selectedModifyApp = null },
            onQuickPatch = {
                selectedModifyApp = null
                handlePatchClick(targetApp)
            },
            onOpenModStudio = {
                selectedModifyApp = null
                openInstalledInModStudio(targetApp)
            },
            onUninstallApp = {
                selectedModifyApp = null
                onRequestUninstallApp(targetApp)
            }
        )
    }

    modStudioWorkingApk?.let { workingFile ->
        ApkModStudioDialog(
            workingApk = workingFile,
            initialSection = modStudioInitialTab,
            installedApps = apps,
            shellService = shellService,
            context = context,
            onDismiss = {
                modStudioWorkingApk = null
                scope.launch {
                    savedModdedApks = BinaryPatcherEngine.listSavedModdedApks(context)
                }
            },
            onWorkingApkUpdated = { updatedFile ->
                modStudioWorkingApk = updatedFile
                scope.launch {
                    savedModdedApks = BinaryPatcherEngine.listSavedModdedApks(context)
                }
            },
            onUninstallOriginalApp = { origApp ->
                onRequestUninstallApp(origApp)
            },
            onInstallViaShizuku = { apkToInstall ->
                val svc = shellService
                if (svc != null) {
                    scope.launch {
                        patchingStatus = "Installing ${apkToInstall.name} via Shizuku..."
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                ParcelFileDescriptor.open(apkToInstall, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                                    svc.installApkStream(pfd, apkToInstall.length(), "com.android.vending")
                                }
                            }.getOrElse { err -> "ERR: ${err.message}" }
                        }
                        patchingStatus = if (result.startsWith("OK")) {
                            onRefreshApps()
                            "Installed ${apkToInstall.name} via Shizuku (installer = com.android.vending)."
                        } else {
                            "Shizuku install failed: $result"
                        }
                    }
                }
            },
            onStandardInstall = { apkToInstall ->
                onInstallApk(apkToInstall)
            }
        )
    }

    if (showCreateAppDialog) {
        CreateAppMakerDialog(
            context = context,
            shellService = shellService,
            onDismiss = { showCreateAppDialog = false },
            onBuiltApkReady = { builtApkFile ->
                showCreateAppDialog = false
                scope.launch {
                    savedModdedApks = BinaryPatcherEngine.listSavedModdedApks(context)
                }
                val svc = shellService
                if (svc != null) {
                    isInstallingShizuku = true
                    patchingStatus = "Installing ${builtApkFile.name} via Shizuku..."
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                ParcelFileDescriptor.open(builtApkFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                                    svc.installApkStream(pfd, builtApkFile.length(), "com.android.vending")
                                }
                            }.getOrElse { "ERR: ${it.message}" }
                        }
                        isInstallingShizuku = false
                        patchingStatus = if (res.startsWith("OK")) {
                            onRefreshApps()
                            "Installed your custom app (${builtApkFile.name})!"
                        } else {
                            "Built APK saved to Patched & Modded APKs (${builtApkFile.name}). Tap Standard to install."
                        }
                    }
                } else {
                    onInstallApk(builtApkFile)
                }
            }
        )
    }

    if (showDownloadApkDialog) {
        DownloadApkDialog(
            context = context,
            onDismiss = { showDownloadApkDialog = false },
            onApkDownloaded = { downloadedFile ->
                showDownloadApkDialog = false
                modStudioInitialTab = 0
                modStudioWorkingApk = downloadedFile
                scope.launch {
                    savedModdedApks = BinaryPatcherEngine.listSavedModdedApks(context)
                }
            }
        )
    }

    if (showKeystoreDialog) {
        SigningKeystoreDialog(
            currentConfig = customKeystoreCfg,
            context = context,
            onConfigUpdated = { updatedCfg ->
                customKeystoreCfg = updatedCfg
            },
            onDismiss = { showKeystoreDialog = false }
        )
    }

    pairipWarningApp?.let { app ->
        val report = app.protection
        AlertDialog(
            onDismissRequest = { pairipWarningApp = null },
            title = {
                Column {
                    Text("Pairip Protection Detected")
                    Spacer(Modifier.height(4.dp))
                    BadgePill(
                        text = report.level.badgeLabel,
                        containerColor = protectionBadgeColor(report.level),
                        contentColor = Color.White
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${app.label} (${app.packageName}) uses Google Play Automatic Integrity Protection.",
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = report.recommendation,
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (report.findings.isNotEmpty()) {
                        InfoSectionBox(
                            title = "Detected markers",
                            body = report.findings.joinToString("\n") { "• $it" }
                        )
                    }
                    Text(
                        text = "Tip: Do not uninstall the Play Store version unless you're okay reinstalling it from Google Play if launch is blocked.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFFE5A3)
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    pairipWarningApp = null
                    startPatch(app)
                }) {
                    Text("Patch Anyway")
                }
            },
            dismissButton = {
                TextButton(onClick = { pairipWarningApp = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun AppListCard(
    app: InstalledApp,
    onPatchClick: () -> Unit,
    onModStudioClick: () -> Unit,
    onUninstallClick: () -> Unit
) {
    var expanded by remember(app.packageName) { mutableStateOf(false) }

    Card(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable { expanded = !expanded }
            .testTag("app_list_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = app.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (app.protection.hasPairip) {
                            BadgePill(
                                text = app.protection.level.badgeLabel,
                                containerColor = protectionBadgeColor(app.protection.level),
                                contentColor = Color.White
                            )
                        } else if (app.isDebuggable) {
                            BadgePill(
                                text = "DEBUG",
                                containerColor = Color(0xFF166534),
                                contentColor = Color.White
                            )
                        } else if (app.isGame) {
                            BadgePill(
                                text = "GAME",
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Text(
                            text = if (expanded) "▼ Details" else "▶ Details",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Button(
                    onClick = onPatchClick,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("app_card_patch_btn"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text("Patch", maxLines = 1)
                }
            }

            if (expanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = app.packageName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(if (app.isGame) "Game • " else "App • ")
                            append(if (app.isSplit) "Split APK" else "Single APK")
                            if (app.isDebuggable) append(" • Debuggable")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (app.protection.hasPairip) {
                        Text(
                            text = app.protection.summary,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFFFB74D)
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = onModStudioClick,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("app_card_mod_studio_btn")
                    ) {
                        Text("Mod Studio", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onUninstallClick,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("app_card_uninstall_btn")
                    ) {
                        Text("Uninstall", maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppIconTile(
    app: InstalledApp,
    context: Context,
    onClick: () -> Unit
) {
    val tileShape = RoundedCornerShape(18.dp)
    Surface(
        shape = tileShape,
        color = Color(0xFF1A1021).copy(alpha = 0.68f),
        border = BorderStroke(
            1.dp,
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = 0.28f),
                    Color(0xFFFF5CA1).copy(alpha = 0.22f),
                    Color.White.copy(alpha = 0.06f)
                )
            )
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            InstalledAppIcon(
                packageName = app.packageName,
                label = app.label,
                context = context,
                sizeDp = 52
            )
            Text(
                text = app.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            val statusText = when {
                app.isDebuggable -> "EDITABLE"
                app.protection.hasPairip -> "PAIRIP"
                app.isGame -> "GAME"
                else -> "READY"
            }
            val statusColor = when {
                app.isDebuggable -> Color(0xFF166534)
                app.protection.hasPairip -> Color(0xFF8A6216)
                else -> Color(0xFF4A0E2E)
            }
            BadgePill(
                text = statusText,
                containerColor = statusColor,
                contentColor = Color.White
            )
        }
    }
}

@Composable
private fun AppActionSubmenuDialog(
    app: InstalledApp,
    context: Context,
    onDismiss: () -> Unit,
    onQuickPatch: () -> Unit,
    onOpenModStudio: () -> Unit,
    onUninstallApp: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                InstalledAppIcon(
                    packageName = app.packageName,
                    label = app.label,
                    context = context,
                    sizeDp = 46
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = app.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = app.packageName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = buildString {
                        if (app.isGame) append("Game • ")
                        append(if (app.isSplit) "Split APK Bundle" else "Single APK")
                        if (app.isDebuggable) append(" • Already Debuggable")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )

                if (app.protection.hasPairip) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF2B0D1E),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "${app.protection.summary} ${app.protection.recommendation}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFFFB74D),
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                // Action 1: Quick Patch for Save Editing
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onQuickPatch)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "1. Quick Patch for Save Editor",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = "Enables debug mode, merges split APKs, and signs with your key so you can edit coins, gems, and levels in Tab 2.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }

                // Action 2: APK Mod Studio
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenModStudio)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "2. Open in APK Mod Studio",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Inspect Manifest flags, strip ad-SDK receivers, patch native .so / libil2cpp.so hex bytes, launch hidden activities, or sign.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Action 3: Uninstall Original
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onUninstallApp)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "3. Uninstall Original App",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFF87171)
                        )
                        Text(
                            text = "Removes this installed version so you can install your newly patched & signed APK without a signature conflict.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun SaveEditorScreen(
    apps: List<InstalledApp>,
    selectedAppPkg: String?,
    onClearSelectedApp: () -> Unit,
    onScanApp: (InstalledApp) -> Unit,
    entries: List<ExplainedSaveEntry>,
    unparsedFiles: List<UnparsedSaveFile>,
    isScanning: Boolean,
    onEntriesChanged: (List<ExplainedSaveEntry>) -> Unit,
    search: String,
    onSearchChanged: (String) -> Unit,
    sortOption: SaveSortOption,
    onSortOptionChanged: (SaveSortOption) -> Unit,
    hideSdk: Boolean,
    onHideSdkChanged: (Boolean) -> Unit,
    statusMsg: String,
    onStatusMsgChanged: (String) -> Unit,
    settings: PocketModSettings,
    shizukuStatus: String,
    shellService: IModShellService?,
    onRequestShizuku: () -> Unit,
    onLaunchPkg: (String) -> Unit,
    onRequestUninstallApp: (InstalledApp) -> Unit,
    context: ComponentActivity
) {
    var editingItem by remember { mutableStateOf<ExplainedSaveEntry?>(null) }
    var bulkRequest by remember { mutableStateOf<BulkEditRequest?>(null) }
    var showUnparsedDialog by remember { mutableStateOf(false) }
    var showAutoModDialog by remember { mutableStateOf(false) }
    var autoModOptions by remember { mutableStateOf(AutoModStore.load(context)) }
    var isApplyingAutoMod by remember { mutableStateOf(false) }
    var groupMode by remember { mutableStateOf(SaveGroupMode.BY_CATEGORY) }
    var collapsedGroupIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showSaveGuide by remember { mutableStateOf(false) }
    var filtered by remember { mutableStateOf<List<ExplainedSaveEntry>>(emptyList()) }
    var groupedSections by remember { mutableStateOf<List<SaveEntryGroup>>(emptyList()) }
    var detectedSeries by remember { mutableStateOf<List<List<ExplainedSaveEntry>>>(emptyList()) }
    var liveAutoModPlan by remember {
        mutableStateOf(AutoModPlan(emptyList(), emptyList(), 0, 0, 0, 0, 0))
    }
    val scope = rememberCoroutineScope()

    val quickChips = remember { listOf("coin", "gold", "gem", "level", "xp", "unlock", "playtime", "ads") }

    val sdkCount = remember(entries) {
        entries.count { !it.explanation.category.isGameplay }
    }

    val allEntriesByFile = remember(entries) {
        entries.groupBy { it.entry.relativePath }
            .mapValues { (_, list) -> list.associate { it.entry.keyPath to it.entry } }
    }

    val rawEntriesList = remember(entries) { entries.map { it.entry } }
    val explanationsById = remember(entries) {
        entries.associate { "${it.entry.relativePath}|${it.entry.keyPath}" to it.explanation }
    }

    // Compute Auto-Mod plan off the UI thread so large saves never freeze or crash
    LaunchedEffect(rawEntriesList, explanationsById, autoModOptions) {
        val computed = withContext(Dispatchers.Default) {
            runCatching {
                AutoModEngine.buildPlan(rawEntriesList, explanationsById, autoModOptions)
            }.getOrElse {
                AutoModPlan(emptyList(), emptyList(), 0, 0, 0, 0, 0)
            }
        }
        liveAutoModPlan = computed
    }

    // Off-main-thread debounced filtering, sorting & grouping so typing & 120Hz scrolling stay fast
    LaunchedEffect(entries, search, sortOption, hideSdk, groupMode) {
        if (search.isNotEmpty() && entries.size > 150) {
            delay(55)
        }
        val (sortedList, builtGroups, seriesGroups) = withContext(Dispatchers.Default) {
            val visible = if (hideSdk) {
                entries.filter { it.explanation.category.isGameplay }
            } else {
                entries
            }
            val needle = search.trim().lowercase(Locale.US)
            val base = if (needle.isEmpty()) visible else visible.filter { it.searchBlob.contains(needle) }

            val naturalKeyCmp = Comparator<ExplainedSaveEntry> { a, b ->
                SaveValueExplainer.naturalCompare(a.explanation.displayKey, b.explanation.displayKey)
            }
            val sorted = when (sortOption) {
                SaveSortOption.GAMEPLAY_FIRST -> base.sortedWith(
                    compareBy<ExplainedSaveEntry> { it.explanation.category.priority }
                        .thenBy { it.explanation.risk.ordinal }
                        .then(naturalKeyCmp)
                )
                SaveSortOption.CATEGORY -> base.sortedWith(
                    compareBy<ExplainedSaveEntry> { it.explanation.category.label }
                        .then(naturalKeyCmp)
                )
                SaveSortOption.KEY_ASC -> base.sortedWith(naturalKeyCmp)
                SaveSortOption.VALUE_DESC -> base.sortedWith(
                    compareBy<ExplainedSaveEntry> { it.numericValue == null }
                        .thenByDescending { it.numericValue ?: Double.NEGATIVE_INFINITY }
                        .then(naturalKeyCmp)
                )
                SaveSortOption.VALUE_ASC -> base.sortedWith(
                    compareBy<ExplainedSaveEntry> { it.numericValue == null }
                        .thenBy { it.numericValue ?: Double.POSITIVE_INFINITY }
                        .then(naturalKeyCmp)
                )
                SaveSortOption.FILE_PATH -> base.sortedWith(
                    compareBy<ExplainedSaveEntry> { it.entry.relativePath.lowercase(Locale.US) }
                        .then(naturalKeyCmp)
                )
                SaveSortOption.TYPE -> base.sortedWith(
                    compareBy<ExplainedSaveEntry> { it.entry.valueType.lowercase(Locale.US) }
                        .then(naturalKeyCmp)
                )
            }

            val series = sorted
                .filter { it.explanation.seriesPattern != null && it.explanation.seriesCount >= 2 }
                .groupBy { it.entry.relativePath to (it.explanation.seriesPattern ?: "") }
                .values
                .filter { it.size >= 2 }
                .sortedByDescending { it.size }
                .take(3)

            val groups: List<SaveEntryGroup> = when (groupMode) {
                SaveGroupMode.FLAT -> emptyList()
                SaveGroupMode.BY_CATEGORY -> {
                    sorted.groupBy { it.explanation.category }
                        .entries
                        .sortedBy { it.key.priority }
                        .map { (cat, list) ->
                            SaveEntryGroup(
                                id = "cat_${cat.name}",
                                title = cat.label,
                                description = categoryGroupDescription(cat),
                                badgeColor = categoryBadgeColor(cat.isGameplay),
                                items = list
                            )
                        }
                }
                SaveGroupMode.BY_SERIES -> {
                    val seriesMap = linkedMapOf<String, MutableList<ExplainedSaveEntry>>()
                    val singletonsByCat = linkedMapOf<ValueCategory, MutableList<ExplainedSaveEntry>>()
                    for (item in sorted) {
                        val pat = item.explanation.seriesPattern
                        if (pat != null && item.explanation.seriesCount >= 2) {
                            seriesMap.getOrPut(pat) { mutableListOf() }.add(item)
                        } else {
                            singletonsByCat.getOrPut(item.explanation.category) { mutableListOf() }.add(item)
                        }
                    }
                    buildList {
                        for ((pat, list) in seriesMap) {
                            val firstExp = list.first().explanation
                            add(
                                SaveEntryGroup(
                                    id = "ser_$pat",
                                    title = "Series: $pat",
                                    description = "Similar numbered keys (${list.size} items) — ${firstExp.shortSummary}",
                                    badgeColor = categoryBadgeColor(firstExp.category.isGameplay),
                                    items = list
                                )
                            )
                        }
                        for ((cat, list) in singletonsByCat.entries.sortedBy { it.key.priority }) {
                            add(
                                SaveEntryGroup(
                                    id = "sercat_${cat.name}",
                                    title = "${cat.label} (Individual Keys)",
                                    description = categoryGroupDescription(cat),
                                    badgeColor = categoryBadgeColor(cat.isGameplay),
                                    items = list
                                )
                            )
                        }
                    }
                }
                SaveGroupMode.BY_FILE -> {
                    sorted.groupBy { it.entry.relativePath }
                        .entries
                        .sortedByDescending { it.value.size }
                        .map { (relPath, list) ->
                            val shortFile = relPath.substringAfterLast('/')
                            val gameplayInFile = list.count { it.explanation.category.isGameplay }
                            SaveEntryGroup(
                                id = "file_$relPath",
                                title = shortFile,
                                description = "Path: $relPath • $gameplayInFile gameplay key(s) out of ${list.size} total.",
                                badgeColor = Color(0xFFDB2777),
                                items = list
                            )
                        }
                }
            }

            Triple(sorted, groups, series)
        }
        filtered = sortedList
        groupedSections = builtGroups
        detectedSeries = seriesGroups
    }

    val openGroupBulk: (SaveEntryGroup) -> Unit = { grp ->
        val byFile = grp.items.groupBy { it.entry.relativePath }
            .mapValues { (_, list) ->
                val rawList = list.map { it.entry }
                val expandedParents = rawList
                    .filter { it.keyPath.contains(SaveValueEngine.EMBEDDED_JSON_SEP) }
                    .mapTo(HashSet()) { it.keyPath.substringBefore(SaveValueEngine.EMBEDDED_JSON_SEP) }
                val cleaned = rawList.filterNot {
                    !it.keyPath.contains(SaveValueEngine.EMBEDDED_JSON_SEP) && it.keyPath in expandedParents
                }
                if (cleaned.isNotEmpty()) cleaned else rawList
            }
        val sortedPaths = byFile.keys.sortedByDescending { byFile[it]?.size ?: 0 }
        if (sortedPaths.isNotEmpty()) {
            val primaryPath = sortedPaths.first()
            val commonSeries = grp.items.firstOrNull { it.explanation.seriesPrefix != null }?.explanation
            bulkRequest = BulkEditRequest(
                title = "Edit Group: ${grp.title} (${grp.items.size})",
                initialFilePath = primaryPath,
                availableFilePaths = sortedPaths,
                entriesByFile = byFile,
                suggestedPrefix = commonSeries?.seriesPrefix.orEmpty(),
                suggestedSuffix = commonSeries?.seriesSuffix.orEmpty()
            )
        }
    }

    val openSeriesBulk: (String, String) -> Unit = { filePath, pattern ->
        val matching = entries.filter {
            it.entry.relativePath == filePath && it.explanation.seriesPattern == pattern
        }
        if (matching.isNotEmpty()) {
            val firstExp = matching.first().explanation
            bulkRequest = BulkEditRequest(
                title = "Series: $pattern (${matching.size} keys)",
                initialFilePath = filePath,
                availableFilePaths = listOf(filePath),
                entriesByFile = mapOf(filePath to matching.map { it.entry }),
                suggestedPrefix = firstExp.seriesPrefix.orEmpty(),
                suggestedSuffix = firstExp.seriesSuffix.orEmpty()
            )
        }
    }

    val openFilteredBulk: () -> Unit = {
        val grouped = filtered.groupBy { it.entry.relativePath }
            .mapValues { (_, list) ->
                val rawList = list.map { it.entry }
                val expandedParents = rawList
                    .filter { it.keyPath.contains(SaveValueEngine.EMBEDDED_JSON_SEP) }
                    .mapTo(HashSet()) { it.keyPath.substringBefore(SaveValueEngine.EMBEDDED_JSON_SEP) }
                // Exclude raw parent JSON <string> blobs when their unpacked :: fields are already in this bulk list
                val cleaned = rawList.filterNot {
                    !it.keyPath.contains(SaveValueEngine.EMBEDDED_JSON_SEP) && it.keyPath in expandedParents
                }
                if (cleaned.isNotEmpty()) cleaned else rawList
            }
        val sortedPaths = grouped.keys.sortedByDescending { grouped[it]?.size ?: 0 }
        if (sortedPaths.isNotEmpty()) {
            val primaryPath = sortedPaths.first()
            val primaryList = filtered.filter { it.entry.relativePath == primaryPath }
            val commonSeries = primaryList.firstOrNull { it.explanation.seriesPrefix != null }?.explanation
            bulkRequest = BulkEditRequest(
                title = if (search.isBlank()) "Copy / Paste / Bulk Edit" else "Bulk Edit: \"$search\"",
                initialFilePath = primaryPath,
                availableFilePaths = sortedPaths,
                entriesByFile = grouped,
                suggestedPrefix = commonSeries?.seriesPrefix.orEmpty(),
                suggestedSuffix = commonSeries?.seriesSuffix.orEmpty()
            )
        }
    }

    // Fast incremental update: replaces ONLY modified file(s) instead of rescanning the entire app
    val applyIncrementalMultiFileUpdate: suspend (Map<String, List<SaveEntry>>, String) -> Unit = { updatedByFile, doneMsg ->
        val reExplainedAll = withContext(Dispatchers.Default) {
            updatedByFile.values.flatMap { fileEntries ->
                buildExplainedEntries(fileEntries, singleFile = true)
            }
        }
        val touchedPaths = updatedByFile.keys
        val merged = entries.filterNot { it.entry.relativePath in touchedPaths } + reExplainedAll
        onEntriesChanged(merged)
        onStatusMsgChanged(doneMsg)
    }

    val selectedAppObj = remember(apps, selectedAppPkg) {
        apps.firstOrNull { it.packageName == selectedAppPkg }
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (selectedAppObj == null) "Step 2: Pick a Patched Game" else "Editing: ${selectedAppObj.label}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = shizukuStatus,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { showSaveGuide = !showSaveGuide },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) {
                            Text(if (showSaveGuide) "Hide Guide" else "Guide ?", style = MaterialTheme.typography.labelSmall)
                        }
                        if (shellService == null) {
                            Button(onClick = onRequestShizuku, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                                Text("Connect", style = MaterialTheme.typography.labelSmall)
                            }
                        } else if (selectedAppObj != null) {
                            FilledTonalButton(
                                onClick = { onLaunchPkg(selectedAppObj.packageName) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("Launch", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                if (showSaveGuide) {
                    Text(
                        text = "1. Tap a game chip below to scan its save files.\n2. Use 'Change All Coins, Level & XP' for automatic boosting, or tap any item card to read what it does and edit its exact value.\n3. PocketMod automatically backs up your save and stops the game so your edit sticks.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        if (apps.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("No editable games ready yet", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(
                        text = "Go to the 'Modify APK' tab, tap an app icon, run Quick Patch, uninstall the original copy, and install the patched APK. It will appear here as an icon.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            return
        }

        if (selectedAppObj == null) {
            Text(
                text = "Tap an app icon below to load and edit its save files:",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 100.dp),
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(apps, key = { it.packageName }) { app ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onScanApp(app) }
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            InstalledAppIcon(
                                packageName = app.packageName,
                                label = app.label,
                                context = context,
                                sizeDp = 54
                            )
                            Text(
                                text = app.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                            BadgePill(
                                text = "EDIT SAVES",
                                containerColor = Color(0xFF4A0E2E),
                                contentColor = Color(0xFFFFD9E6)
                            )
                        }
                    }
                }
            }
            return
        }

        // Selected App Sub-Menu Header: Switch App Icon Grid / Rescan Save Files
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            InstalledAppIcon(
                packageName = selectedAppObj.packageName,
                label = selectedAppObj.label,
                context = context,
                sizeDp = 36
            )
            OutlinedButton(
                onClick = { onClearSelectedApp() },
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text("← All Apps", style = MaterialTheme.typography.labelSmall)
            }
            FilledTonalButton(
                enabled = !isScanning,
                onClick = {
                    SaveValueEngine.invalidateScanCache(context, selectedAppObj.packageName)
                    onScanApp(selectedAppObj)
                },
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(if (isScanning) "Scanning..." else "Rescan", style = MaterialTheme.typography.labelSmall)
            }
        }

        if (isScanning) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (entries.isNotEmpty() && selectedAppObj != null) {
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFF24101D),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "Auto-Mod: Coins, Level & XP",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFF7EB6)
                            )
                            Text(
                                text = if (liveAutoModPlan.totalCount > 0) {
                                    "Auto-detected ${liveAutoModPlan.coinsCount} Coins • ${liveAutoModPlan.levelCount} Level • ${liveAutoModPlan.xpCount} XP key(s)"
                                } else {
                                    "No Coins/Level/XP keys in XML/JSON — open Auto-Mod to customize or check >_ Shell"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFCBD5E1)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            enabled = shellService != null && !isApplyingAutoMod,
                            onClick = { showAutoModDialog = true },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1.35f)
                        ) {
                            Text(
                                text = "Change All Coins, Level & XP",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (liveAutoModPlan.totalCount > 0) {
                            FilledTonalButton(
                                enabled = shellService != null && !isApplyingAutoMod,
                                onClick = {
                                    val svc = shellService
                                    val pkg = selectedAppPkg
                                    if (svc != null && pkg != null) {
                                        isApplyingAutoMod = true
                                        scope.launch {
                                            val edits = liveAutoModPlan.candidates.map { it.entry to it.proposedValue }
                                            onStatusMsgChanged("Auto-Mod applying ${edits.size} change(s)...")
                                            SaveValueEngine.applyMultiFileUpdates(
                                                context = context,
                                                service = svc,
                                                packageName = pkg,
                                                edits = edits,
                                                removeBakOnSave = settings.removeBakOnSave,
                                                expandEmbeddedJson = settings.expandEmbeddedJson
                                            )
                                                .onSuccess { res ->
                                                    val vTag = if (res.verifiedOnDisk) "Verified on disk" else "Written"
                                                    applyIncrementalMultiFileUpdate(
                                                        res.updatedEntriesByFile,
                                                        "Auto-Mod updated ${res.totalChangedCount} key(s) (${liveAutoModPlan.coinsCount} Coins, ${liveAutoModPlan.levelCount} Level, ${liveAutoModPlan.xpCount} XP) in ${res.elapsedMs}ms ($vTag)"
                                                    )
                                                    Toast.makeText(
                                                        context,
                                                        "Updated ${res.totalChangedCount} Coins/Level/XP key(s)!",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                                .onFailure { err ->
                                                    onStatusMsgChanged("Auto-Mod failed: ${err.message}")
                                                }
                                            isApplyingAutoMod = false
                                        }
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.weight(0.85f)
                            ) {
                                Text(
                                    text = if (isApplyingAutoMod) "Applying..." else "1-Tap Apply (${liveAutoModPlan.totalCount})",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = search,
            onValueChange = onSearchChanged,
            label = { Text("Search key, value, category, or effect (e.g. coins, level, ads)") },
            singleLine = true,
            trailingIcon = if (search.isNotEmpty()) {
                {
                    TextButton(
                        onClick = { onSearchChanged("") },
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text("Clear")
                    }
                }
            } else null,
            modifier = Modifier.fillMaxWidth()
        )

        val defaultHideSdk = settings.hideSdkByDefault
        val saveActiveFilterCount =
            (if (groupMode != SaveGroupMode.BY_CATEGORY) 1 else 0) +
                (if (sortOption != SaveSortOption.GAMEPLAY_FIRST) 1 else 0) +
                (if (sdkCount > 0 && hideSdk != defaultHideSdk) 1 else 0)
        val saveFilterSummary = buildList {
            add(groupMode.label)
            add(sortOption.label)
            if (sdkCount > 0 && hideSdk) add("SDK Hidden")
        }.joinToString(" • ")

        val saveMenuActions = buildList {
            if (groupMode != SaveGroupMode.FLAT && groupedSections.size >= 2) {
                val anyExpanded = groupedSections.any { it.id !in collapsedGroupIds }
                add(
                    FilterActionOption(
                        label = if (anyExpanded) "Collapse All Groups" else "Expand All Groups",
                        onClick = {
                            collapsedGroupIds = if (anyExpanded) {
                                groupedSections.mapTo(HashSet()) { it.id }
                            } else {
                                emptySet()
                            }
                        }
                    )
                )
            }
            if (saveActiveFilterCount > 0) {
                add(
                    FilterActionOption(
                        label = "Reset Filters",
                        onClick = {
                            groupMode = SaveGroupMode.BY_CATEGORY
                            onSortOptionChanged(SaveSortOption.GAMEPLAY_FIRST)
                            onHideSdkChanged(defaultHideSdk)
                        }
                    )
                )
            }
        }

        PocketModFilterMenuButton(
            summary = saveFilterSummary,
            activeCount = saveActiveFilterCount,
            sections = listOf(
                FilterRadioSection(
                    title = "Group",
                    options = SaveGroupMode.entries.map { it.label },
                    selectedIndex = SaveGroupMode.entries.indexOf(groupMode),
                    onSelectIndex = { idx -> groupMode = SaveGroupMode.entries[idx] }
                ),
                FilterRadioSection(
                    title = "Sort",
                    options = SaveSortOption.entries.map { it.label },
                    selectedIndex = SaveSortOption.entries.indexOf(sortOption),
                    onSelectIndex = { idx -> onSortOptionChanged(SaveSortOption.entries[idx]) }
                )
            ),
            toggles = if (sdkCount > 0) {
                listOf(
                    FilterToggleOption(
                        label = "Hide SDK / system keys ($sdkCount)",
                        checked = hideSdk,
                        onToggle = { onHideSdkChanged(!hideSdk) }
                    )
                )
            } else {
                emptyList()
            },
            actions = saveMenuActions,
            testTag = "save_filters_menu",
            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
        )

        LazyRow(
            Modifier.padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (unparsedFiles.isNotEmpty()) {
                item(key = "unparsed_files") {
                    AssistChip(
                        onClick = { showUnparsedDialog = true },
                        label = { Text("Other Files (${unparsedFiles.size})") }
                    )
                }
            }
            items(quickChips, key = { it }) { chip ->
                AssistChip(onClick = { onSearchChanged(chip) }, label = { Text(chip) })
            }
        }

        if (filtered.isNotEmpty()) {
            LazyRow(
                Modifier.padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item(key = "bulk_filtered") {
                    FilledTonalButton(
                        onClick = openFilteredBulk,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "Copy / Paste / Bulk (${filtered.size})",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
                items(
                    items = detectedSeries.distinctBy { "${it.first().entry.relativePath}:${it.first().explanation.seriesPattern}" },
                    key = { "${it.first().entry.relativePath}:${it.first().explanation.seriesPattern}" }
                ) { group ->
                    val first = group.first()
                    val pattern = first.explanation.seriesPattern ?: return@items
                    AssistChip(
                        onClick = { openSeriesBulk(first.entry.relativePath, pattern) },
                        label = { Text("Edit $pattern (${group.size})") }
                    )
                }
            }
        }

        if (statusMsg.isNotEmpty()) {
            Text(statusMsg, style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(4.dp))
        }

        if (!isScanning && selectedAppObj != null && entries.isNotEmpty() && filtered.isEmpty()) {
            Card(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("No matching save keys", fontWeight = FontWeight.Bold)
                    Text(
                        text = "No keys match your current filter${if (hideSdk) " (with $sdkCount SDK/system keys hidden)" else ""}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (search.isNotEmpty()) {
                            OutlinedButton(onClick = { onSearchChanged("") }) { Text("Clear Search") }
                        }
                        if (hideSdk && sdkCount > 0) {
                            OutlinedButton(onClick = { onHideSdkChanged(false) }) { Text("Show SDK Keys ($sdkCount)") }
                        }
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (groupMode == SaveGroupMode.FLAT) {
                items(
                    items = filtered,
                    key = { it.uid },
                    contentType = { "save_card" }
                ) { item ->
                    SaveEntryCard(
                        item = item,
                        onClick = { editingItem = item }
                    )
                }
            } else {
                groupedSections.forEach { grp ->
                    val isCollapsed = grp.id in collapsedGroupIds
                    item(key = "grp_hdr_${grp.id}", contentType = { "save_group_header" }) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF1A121D),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    collapsedGroupIds = if (isCollapsed) {
                                        collapsedGroupIds - grp.id
                                    } else {
                                        collapsedGroupIds + grp.id
                                    }
                                }
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = if (isCollapsed) "▶" else "▼",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Color(0xFFFF7EB6)
                                        )
                                        Text(
                                            text = grp.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFFF8FAFC),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        BadgePill(
                                            text = "${grp.items.size}",
                                            containerColor = grp.badgeColor,
                                            contentColor = Color.White
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    FilledTonalButton(
                                        onClick = { openGroupBulk(grp) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                    ) {
                                        Text("Edit Group", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                Text(
                                    text = grp.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFCBD5E1),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    if (!isCollapsed) {
                        items(
                            items = grp.items,
                            key = { "${grp.id}_${it.uid}" },
                            contentType = { "save_card" }
                        ) { item ->
                            SaveEntryCard(
                                item = item,
                                onClick = { editingItem = item }
                            )
                        }
                    }
                }
            }
        }
    }

    editingItem?.let { item ->
        EditSaveValueDialog(
            item = item,
            allRawEntries = rawEntriesList,
            autoSyncDefault = settings.autoSyncCompanions,
            autoLaunchAfterSave = settings.autoLaunchAfterSave,
            appLabel = selectedAppObj?.label ?: "Game",
            context = context,
            onDismiss = { editingItem = null },
            onJumpToRelatedKey = { relatedDisplayKey ->
                val target = entries.firstOrNull {
                    it.entry.relativePath == item.entry.relativePath &&
                        (it.explanation.displayKey.equals(relatedDisplayKey, ignoreCase = true) ||
                            it.entry.keyPath.equals(relatedDisplayKey, ignoreCase = true))
                } ?: entries.firstOrNull {
                    it.explanation.displayKey.equals(relatedDisplayKey, ignoreCase = true)
                }
                if (target != null) {
                    editingItem = target
                } else {
                    onSearchChanged(relatedDisplayKey)
                    editingItem = null
                }
            },
            onOpenSeriesBulk = {
                val pattern = item.explanation.seriesPattern
                if (pattern != null) {
                    editingItem = null
                    openSeriesBulk(item.entry.relativePath, pattern)
                }
            },
            onConfirmSave = { newVal, selectedCompanions, launchGame ->
                val svc = shellService
                val pkg = selectedAppPkg
                if (svc != null && pkg != null) {
                    scope.launch {
                        val allEdits = buildList {
                            add(item.entry to newVal)
                            selectedCompanions.forEach { comp ->
                                add(comp.targetEntry to comp.proposedValue)
                            }
                        }
                        onStatusMsgChanged(
                            if (selectedCompanions.isNotEmpty()) {
                                "Saving ${item.explanation.displayKey} + ${selectedCompanions.size} companion key(s)..."
                            } else {
                                "Saving ${item.explanation.displayKey}..."
                            }
                        )
                        SaveValueEngine.applyMultiFileUpdates(
                            context = context,
                            service = svc,
                            packageName = pkg,
                            edits = allEdits,
                            removeBakOnSave = settings.removeBakOnSave,
                            expandEmbeddedJson = settings.expandEmbeddedJson
                        )
                            .onSuccess { res ->
                                val vTag = if (res.verifiedOnDisk) "Verified on disk" else "Written"
                                val syncSuffix = if (selectedCompanions.isNotEmpty()) {
                                    " + auto-synced ${selectedCompanions.size} companion key(s)"
                                } else ""
                                applyIncrementalMultiFileUpdate(
                                    res.updatedEntriesByFile,
                                    "Saved ${item.explanation.displayKey} = $newVal$syncSuffix in ${res.elapsedMs}ms ($vTag)"
                                )
                                editingItem = null
                                if (launchGame || settings.autoLaunchAfterSave) {
                                    delay(160)
                                    onLaunchPkg(pkg)
                                }
                            }
                            .onFailure { err ->
                                onStatusMsgChanged("Save failed: ${err.message}")
                                editingItem = null
                            }
                    }
                }
            }
        )
    }

    bulkRequest?.let { req ->
        BulkEditDialog(
            request = req,
            allEntriesByFile = allEntriesByFile,
            autoLaunchAfterSave = settings.autoLaunchAfterSave,
            context = context,
            onDismiss = { bulkRequest = null },
            onApplyBatch = { targetPath, format, mutations, launchGame ->
                val svc = shellService
                val pkg = selectedAppPkg
                if (svc != null && pkg != null) {
                    scope.launch {
                        onStatusMsgChanged("Applying ${mutations.size} change(s)...")
                        SaveValueEngine.applyBatchUpdates(
                            context = context,
                            service = svc,
                            packageName = pkg,
                            relativePath = targetPath,
                            format = format,
                            mutations = mutations,
                            removeBakOnSave = settings.removeBakOnSave,
                            expandEmbeddedJson = settings.expandEmbeddedJson
                        )
                            .onSuccess { res ->
                                val vTag = if (res.verifiedOnDisk) "Verified" else "Written"
                                applyIncrementalMultiFileUpdate(
                                    mapOf(targetPath to res.updatedEntriesForFile),
                                    "Applied ${res.changedCount} change(s) to $targetPath in ${res.elapsedMs}ms ($vTag)"
                                )
                                bulkRequest = null
                                if (launchGame || settings.autoLaunchAfterSave) {
                                    delay(160)
                                    onLaunchPkg(pkg)
                                }
                            }
                            .onFailure { err ->
                                onStatusMsgChanged("Bulk save failed: ${err.message}")
                                bulkRequest = null
                            }
                    }
                }
            }
        )
    }

    if (showUnparsedDialog) {
        AlertDialog(
            onDismissRequest = { showUnparsedDialog = false },
            title = { Text("Other Save Files Detected (${unparsedFiles.size})") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "If editing XML/JSON values in this game doesn't change what loads in-game, the game is likely reading its real progress from one of these binary, encrypted, or SQLite files instead (or syncing from cloud/server):",
                        style = MaterialTheme.typography.bodySmall
                    )
                    unparsedFiles.forEach { uf ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(8.dp)) {
                                Text(
                                    text = uf.relativePath,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${uf.reason} • ${uf.sizeBytes} bytes",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showUnparsedDialog = false }) { Text("Close") }
            }
        )
    }

    if (showAutoModDialog) {
        AutoModDialog(
            appLabel = selectedAppObj?.label ?: "Game",
            rawEntries = rawEntriesList,
            explanationsById = explanationsById,
            initialOptions = autoModOptions,
            autoLaunchAfterSave = settings.autoLaunchAfterSave,
            isApplying = isApplyingAutoMod,
            onOptionsChanged = { updatedOpts ->
                autoModOptions = updatedOpts
                AutoModStore.save(context, updatedOpts)
            },
            onDismiss = { if (!isApplyingAutoMod) showAutoModDialog = false },
            onApplySelected = { selectedCandidates, launchGame ->
                val svc = shellService
                val pkg = selectedAppPkg
                if (svc != null && pkg != null && selectedCandidates.isNotEmpty()) {
                    isApplyingAutoMod = true
                    scope.launch {
                        val edits = selectedCandidates.map { it.entry to it.proposedValue }
                        onStatusMsgChanged("Auto-Mod writing ${edits.size} key(s)...")
                        SaveValueEngine.applyMultiFileUpdates(
                            context = context,
                            service = svc,
                            packageName = pkg,
                            edits = edits,
                            removeBakOnSave = settings.removeBakOnSave,
                            expandEmbeddedJson = settings.expandEmbeddedJson
                        )
                            .onSuccess { res ->
                                val cCnt = selectedCandidates.count { it.bucket == AutoModBucket.COINS_CURRENCY }
                                val lCnt = selectedCandidates.count { it.bucket == AutoModBucket.LEVEL_STAGE }
                                val xCnt = selectedCandidates.count { it.bucket == AutoModBucket.XP_EXPERIENCE }
                                val vTag = if (res.verifiedOnDisk) "Verified on disk" else "Written"
                                applyIncrementalMultiFileUpdate(
                                    res.updatedEntriesByFile,
                                    "Auto-Mod updated ${res.totalChangedCount} key(s) ($cCnt Coins, $lCnt Level, $xCnt XP) in ${res.elapsedMs}ms ($vTag)"
                                )
                                isApplyingAutoMod = false
                                showAutoModDialog = false
                                if (launchGame || settings.autoLaunchAfterSave) {
                                    delay(160)
                                    onLaunchPkg(pkg)
                                }
                            }
                            .onFailure { err ->
                                isApplyingAutoMod = false
                                onStatusMsgChanged("Auto-Mod failed: ${err.message}")
                            }
                    }
                }
            }
        )
    }
}

@Composable
private fun SaveEntryCard(
    item: ExplainedSaveEntry,
    onClick: () -> Unit
) {
    val entry = item.entry
    val exp = item.explanation
    var expanded by remember(entry.relativePath, entry.keyPath) { mutableStateOf(false) }

    val shortTitle = remember(exp.displayKey) {
        SaveValueExplainer.summarizeKeyTitle(exp.displayKey)
    }
    val valuePreview = remember(entry.value, entry.valueType) {
        SaveValueExplainer.summarizeValuePreview(entry.value, entry.valueType)
    }
    val fileName = remember(entry.relativePath) {
        SaveValueExplainer.shortFileName(entry.relativePath)
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable { expanded = !expanded }
            .testTag("save_entry_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = shortTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                BadgePill(
                    text = exp.category.label,
                    containerColor = categoryBadgeColor(exp.category.isGameplay),
                    contentColor = Color.White
                )
                Text(
                    text = if (expanded) "▼" else "▶",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = valuePreview,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text(
                    text = "(${entry.valueType})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (expanded) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    modifier = Modifier.padding(vertical = 2.dp)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BadgePill(
                        text = exp.risk.label,
                        containerColor = riskBadgeColor(exp.risk),
                        contentColor = Color.White
                    )
                    if (exp.seriesCount >= 2) {
                        BadgePill(
                            text = "Series ×${exp.seriesCount}",
                            containerColor = Color(0xFF3E4C66),
                            contentColor = Color.White
                        )
                    }
                    Text(
                        text = fileName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (exp.displayKey != shortTitle) {
                    Text(
                        text = "Key: ${exp.displayKey}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = exp.shortSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(2.dp))
                FilledTonalButton(
                    onClick = onClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("save_entry_edit_btn")
                ) {
                    Text("Edit Full Value")
                }
            }
        }
    }
}

@Composable
private fun EditSaveValueDialog(
    item: ExplainedSaveEntry,
    allRawEntries: List<SaveEntry>,
    autoSyncDefault: Boolean,
    autoLaunchAfterSave: Boolean,
    appLabel: String,
    context: Context,
    onDismiss: () -> Unit,
    onJumpToRelatedKey: (String) -> Unit,
    onOpenSeriesBulk: () -> Unit,
    onConfirmSave: (String, List<CompanionChange>, Boolean) -> Unit
) {
    val entry = item.entry
    val exp = item.explanation
    var newVal by remember(entry) { mutableStateOf(entry.value) }
    val isBoolType = entry.valueType.equals("boolean", ignoreCase = true)
    val isStringType = entry.valueType.equals("string", ignoreCase = true)
    val initialCodec = remember(entry) {
        if (isStringType) StringCodec.detectAndDecode(entry.value) else null
    }
    var showCodecEditor by remember(entry) { mutableStateOf(initialCodec != null) }
    var selectedCodecFormat by remember(entry) {
        mutableStateOf(initialCodec?.format ?: CodecFormat.BASE64)
    }
    var showPlaytimeEditor by remember(entry) { mutableStateOf(exp.isPlaytime) }
    var selectedPlaytimeUnit by remember(entry) {
        mutableStateOf(exp.playtimeUnit ?: SaveValueExplainer.inferPlaytimeUnit(entry))
    }
    val effectiveExp = remember(exp, showPlaytimeEditor, selectedPlaytimeUnit) {
        if (showPlaytimeEditor) {
            exp.copy(isPlaytime = true, playtimeUnit = selectedPlaytimeUnit)
        } else {
            exp
        }
    }
    val preview = remember(entry, effectiveExp, newVal) {
        SaveValueExplainer.previewChange(entry, effectiveExp, newVal)
    }
    val companionChanges = remember(entry, effectiveExp, newVal, allRawEntries) {
        SaveValueExplainer.computeCompanionChanges(entry, effectiveExp, newVal, allRawEntries)
    }
    // User toggle overrides per companion id
    var companionOverrides by remember(entry) { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    val activeCompanions = remember(companionChanges, companionOverrides, autoSyncDefault) {
        companionChanges.filter { ch ->
            companionOverrides[ch.id] ?: (autoSyncDefault && ch.recommendedByDefault)
        }
    }
    val canPrettyJson = remember(newVal) {
        isStringType && SaveValueExplainer.tryPrettyPrintJson(newVal) != null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(
                    text = "Edit ${exp.displayKey}",
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BadgePill(
                        text = exp.category.label,
                        containerColor = categoryBadgeColor(exp.category.isGameplay),
                        contentColor = Color.White
                    )
                    BadgePill(
                        text = exp.risk.label,
                        containerColor = riskBadgeColor(exp.risk),
                        contentColor = Color.White
                    )
                    if (exp.seriesCount >= 2) {
                        BadgePill(
                            text = "Series ×${exp.seriesCount}",
                            containerColor = Color(0xFF3E4C66),
                            contentColor = Color.White
                        )
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                InfoSectionBox(
                    title = "What this value does",
                    body = exp.whatItDoes
                )

                // Highlighted actionable recipe box
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF1E3247),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "How to get the value you want",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF8CC8FF)
                        )
                        Text(
                            text = exp.howToGetValue,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFE6F1FF)
                        )
                    }
                }

                if (exp.relatedKeys.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Related keys in this save (tap to open):",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val uniqueRelated = remember(exp.relatedKeys) { exp.relatedKeys.distinct() }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(uniqueRelated, key = { it }) { relKey ->
                                AssistChip(
                                    onClick = { onJumpToRelatedKey(relKey) },
                                    label = { Text(relKey) }
                                )
                            }
                        }
                    }
                }

                if (exp.seriesPattern != null && exp.seriesCount >= 2) {
                    OutlinedButton(
                        onClick = onOpenSeriesBulk,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Copy / Paste / Bulk Edit ${exp.seriesPattern} (${exp.seriesCount} keys)")
                    }
                }

                InfoSectionBox(
                    title = "What it changes",
                    body = exp.whatItChanges
                )

                OutlinedTextField(
                    value = newVal,
                    onValueChange = { newVal = it },
                    label = { Text("New value (${entry.valueType})") },
                    isError = !preview.isValid,
                    singleLine = !isStringType,
                    minLines = if (isStringType) 2 else 1,
                    maxLines = if (isStringType) 6 else 1,
                    textStyle = if (isStringType) {
                        TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                    } else {
                        LocalTextStyle.current
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                // Copy & Paste toolbar for single key/value
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item(key = "copy_key") {
                        AssistChip(
                            onClick = {
                                copyToClipboard(context, "Save Key", entry.keyPath, "Copied key: ${entry.keyPath}")
                            },
                            label = { Text("Copy Key") }
                        )
                    }
                    item(key = "copy_val") {
                        AssistChip(
                            onClick = {
                                copyToClipboard(context, "Save Value", newVal, "Copied value")
                            },
                            label = { Text("Copy Value") }
                        )
                    }
                    item(key = "copy_pair") {
                        AssistChip(
                            onClick = {
                                copyToClipboard(
                                    context,
                                    "Save Key=Value",
                                    "${entry.keyPath}=$newVal",
                                    "Copied key=value"
                                )
                            },
                            label = { Text("Copy Pair") }
                        )
                    }
                    item(key = "paste_val") {
                        AssistChip(
                            onClick = {
                                val pasted = readFromClipboard(context)
                                if (pasted != null) {
                                    newVal = pasted
                                    Toast.makeText(context, "Pasted from clipboard", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                }
                            },
                            label = { Text("Paste") }
                        )
                    }
                    if (isStringType) {
                        item(key = "toggle_codec_editor") {
                            FilterChip(
                                selected = showCodecEditor,
                                onClick = { showCodecEditor = !showCodecEditor },
                                label = {
                                    Text(
                                        if (initialCodec != null) "Auto-Decode (${initialCodec.format.label})"
                                        else "Decode / Encode"
                                    )
                                }
                            )
                        }
                    }
                    if (!isBoolType) {
                        item(key = "toggle_playtime_editor") {
                            FilterChip(
                                selected = showPlaytimeEditor,
                                onClick = { showPlaytimeEditor = !showPlaytimeEditor },
                                label = { Text("Playtime Editor") }
                            )
                        }
                    }
                    if (canPrettyJson) {
                        item(key = "pretty_json") {
                            AssistChip(
                                onClick = {
                                    SaveValueExplainer.tryPrettyPrintJson(newVal)?.let { newVal = it }
                                },
                                label = { Text("Format JSON") }
                            )
                        }
                    }
                }

                if (showCodecEditor && isStringType) {
                    StringCodecPanel(
                        rawEncodedValue = newVal,
                        initialDetected = initialCodec,
                        selectedFormat = selectedCodecFormat,
                        onFormatChange = { selectedCodecFormat = it },
                        onRawEncodedChange = { newVal = it }
                    )
                }

                if (showPlaytimeEditor && !isBoolType) {
                    PlaytimeEditorPanel(
                        valueType = entry.valueType,
                        rawValue = newVal,
                        unit = selectedPlaytimeUnit,
                        onUnitChange = { selectedPlaytimeUnit = it },
                        onRawValueChange = { newVal = it }
                    )
                }

                QuickValueActions(
                    entry = entry,
                    explanation = exp,
                    currentValue = newVal,
                    onValueSelected = { newVal = it }
                )

                val previewContainer = when {
                    !preview.isValid -> MaterialTheme.colorScheme.errorContainer
                    preview.warning != null -> Color(0xFF423214)
                    preview.hasChanged -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant
                }
                val previewContent = when {
                    !preview.isValid -> MaterialTheme.colorScheme.onErrorContainer
                    preview.warning != null -> Color(0xFFFFE5A3)
                    preview.hasChanged -> MaterialTheme.colorScheme.onPrimaryContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = previewContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "When you save this change",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = previewContent
                        )
                        Text(
                            text = preview.headline,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = previewContent
                        )
                        Text(
                            text = preview.effectDescription,
                            style = MaterialTheme.typography.bodySmall,
                            color = previewContent
                        )
                        preview.warning?.let { warn ->
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 4.dp),
                                color = previewContent.copy(alpha = 0.25f)
                            )
                            Text(
                                text = "Warning: $warn",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = previewContent
                            )
                        }
                    }
                }

                // Auto-Sync Companion Keys panel
                if (companionChanges.isNotEmpty()) {
                    val allChecked = activeCompanions.size == companionChanges.size
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF1F2B3D),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Auto-Sync Companion Keys (${activeCompanions.size}/${companionChanges.size})",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFFF7EB6),
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = {
                                        val nextVal = !allChecked
                                        companionOverrides = companionChanges.associate { it.id to nextVal }
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                ) {
                                    Text(
                                        text = if (allChecked) "Uncheck All" else "Check All",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                            Text(
                                text = "PocketMod detected companion string(s) that should update alongside this edit so the game accepts it:",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFCBD5E1)
                            )
                            companionChanges.forEach { ch ->
                                val isChecked = companionOverrides[ch.id]
                                    ?: (autoSyncDefault && ch.recommendedByDefault)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            companionOverrides = companionOverrides + (ch.id to !isChecked)
                                        }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = { checked ->
                                            companionOverrides = companionOverrides + (ch.id to checked)
                                        }
                                    )
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(top = 6.dp)
                                    ) {
                                        Text(
                                            text = "${ch.displayKey}: ${ch.currentValue} → ${ch.proposedValue}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White
                                        )
                                        Text(
                                            text = ch.reason,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFFCBD5E1)
                                        )
                                        if (ch.targetEntry.relativePath != entry.relativePath) {
                                            Text(
                                                text = "File: ${ch.targetEntry.relativePath}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color(0xFFFF7EB6)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val totalWriteCount = 1 + activeCompanions.size
            val saveEnabled = preview.isValid && preview.hasChanged
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!autoLaunchAfterSave) {
                    OutlinedButton(
                        enabled = saveEnabled,
                        onClick = { onConfirmSave(newVal, activeCompanions, false) }
                    ) {
                        Text(if (totalWriteCount > 1) "Save ($totalWriteCount)" else "Save")
                    }
                }
                Button(
                    enabled = saveEnabled,
                    onClick = { onConfirmSave(newVal, activeCompanions, true) }
                ) {
                    Text(
                        if (totalWriteCount > 1) "Save ($totalWriteCount) & Launch"
                        else "Save & Launch"
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun BulkEditDialog(
    request: BulkEditRequest,
    allEntriesByFile: Map<String, Map<String, SaveEntry>>,
    autoLaunchAfterSave: Boolean,
    context: Context,
    onDismiss: () -> Unit,
    onApplyBatch: (String, SaveFormat, List<BatchEntryMutation>, Boolean) -> Unit
) {
    var selectedFilePath by remember(request) { mutableStateOf(request.initialFilePath) }
    val selectedFileEntries = remember(request, selectedFilePath) {
        request.entriesByFile[selectedFilePath].orEmpty()
    }
    val existingInFile = remember(allEntriesByFile, selectedFilePath) {
        allEntriesByFile[selectedFilePath].orEmpty()
    }
    val fileFormat = remember(selectedFileEntries, existingInFile) {
        selectedFileEntries.firstOrNull()?.format
            ?: existingInFile.values.firstOrNull()?.format
            ?: SaveFormat.XML_PREF
    }
    val allowedNewTypes = remember(fileFormat) {
        if (fileFormat == SaveFormat.XML_PREF) {
            listOf("int", "long", "float", "boolean", "string")
        } else {
            listOf("number", "boolean", "string")
        }
    }
    val dominantType = remember(selectedFileEntries, allowedNewTypes) {
        selectedFileEntries
            .groupingBy { it.valueType.lowercase() }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
            ?.takeIf { it in allowedNewTypes }
            ?: allowedNewTypes.first()
    }

    var newKeyType by remember(selectedFilePath, dominantType) { mutableStateOf(dominantType) }
    val initialText = remember(selectedFilePath, selectedFileEntries) {
        SaveValueExplainer.formatEntriesAsText(selectedFileEntries)
    }
    var editorText by remember(selectedFilePath, initialText) { mutableStateOf(initialText) }
    var setAllValue by remember(selectedFilePath) {
        mutableStateOf(selectedFileEntries.firstOrNull()?.value ?: "1")
    }

    // Range generator state (for series like level_played_1 .. level_played_50)
    var showRangeTool by remember(request) { mutableStateOf(request.suggestedPrefix.isNotEmpty()) }
    var rangePrefix by remember(request, selectedFilePath) { mutableStateOf(request.suggestedPrefix) }
    var rangeSuffix by remember(request, selectedFilePath) { mutableStateOf(request.suggestedSuffix) }
    var rangeStart by remember(request) { mutableStateOf("1") }
    var rangeEnd by remember(request) { mutableStateOf("20") }
    var rangeVal by remember(request) { mutableStateOf("1") }

    val parsed = remember(editorText, existingInFile, newKeyType) {
        SaveValueExplainer.parseBulkEditorText(editorText, existingInFile, newKeyType)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(
                    text = request.title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = selectedFilePath,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (request.availableFilePaths.size > 1) {
                    Text(
                        text = "Target save file:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(request.availableFilePaths, key = { it }) { path ->
                            val shortName = path.substringAfterLast('/')
                            FilterChip(
                                selected = path == selectedFilePath,
                                onClick = { selectedFilePath = path },
                                label = { Text("$shortName (${request.entriesByFile[path]?.size ?: 0})") }
                            )
                        }
                    }
                }

                // Set All quick row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = setAllValue,
                        onValueChange = { setAllValue = it },
                        label = { Text("Set all listed to") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = {
                            val outcome = SaveValueExplainer.setAllValuesInText(
                                text = editorText,
                                newValue = setAllValue,
                                existingInFile = existingInFile
                            )
                            editorText = outcome.updatedText
                            val msg = if (outcome.skippedProtected > 0) {
                                "Updated ${outcome.changedLines} line(s) (safely skipped ${outcome.skippedProtected} JSON/incompatible line(s))"
                            } else {
                                "Updated ${outcome.changedLines} line(s)"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Text("Set All")
                    }
                }

                // Clipboard & utility toolbar
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item(key = "copy_all") {
                        AssistChip(
                            onClick = {
                                copyToClipboard(
                                    context,
                                    "PocketMod Bulk Values",
                                    editorText,
                                    "Copied ${editorText.lines().count { it.isNotBlank() }} lines"
                                )
                            },
                            label = { Text("Copy All") }
                        )
                    }
                    item(key = "paste_replace") {
                        AssistChip(
                            onClick = {
                                val clip = readFromClipboard(context)
                                if (!clip.isNullOrBlank()) {
                                    editorText = clip
                                    Toast.makeText(context, "Pasted (replaced editor)", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                }
                            },
                            label = { Text("Paste Replace") }
                        )
                    }
                    item(key = "paste_append") {
                        AssistChip(
                            onClick = {
                                val clip = readFromClipboard(context)
                                if (!clip.isNullOrBlank()) {
                                    editorText = if (editorText.isBlank()) clip else "$editorText\n$clip"
                                    Toast.makeText(context, "Appended from clipboard", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                }
                            },
                            label = { Text("Paste Append") }
                        )
                    }
                    item(key = "toggle_range") {
                        FilterChip(
                            selected = showRangeTool,
                            onClick = { showRangeTool = !showRangeTool },
                            label = { Text("Add Range") }
                        )
                    }
                    item(key = "reset_bulk") {
                        AssistChip(
                            onClick = { editorText = initialText },
                            label = { Text("Reset") }
                        )
                    }
                }

                // Collapsible Numbered Range Generator (e.g. level_played_1 .. level_played_50 = 1)
                if (showRangeTool) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Generate / Update Numbered Keys (e.g. level_played_1..50)",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(
                                    value = rangePrefix,
                                    onValueChange = { rangePrefix = it },
                                    label = { Text("Prefix") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1.4f)
                                )
                                OutlinedTextField(
                                    value = rangeSuffix,
                                    onValueChange = { rangeSuffix = it },
                                    label = { Text("Suffix") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(
                                    value = rangeStart,
                                    onValueChange = { rangeStart = it },
                                    label = { Text("From") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = rangeEnd,
                                    onValueChange = { rangeEnd = it },
                                    label = { Text("To") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = rangeVal,
                                    onValueChange = { rangeVal = it },
                                    label = { Text("Value") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            val sInt = rangeStart.trim().toIntOrNull()
                            val eInt = rangeEnd.trim().toIntOrNull()
                            Button(
                                enabled = rangePrefix.isNotBlank() && sInt != null && eInt != null,
                                onClick = {
                                    if (sInt != null && eInt != null) {
                                        editorText = SaveValueExplainer.applyRangeToText(
                                            currentText = editorText,
                                            prefix = rangePrefix,
                                            suffix = rangeSuffix,
                                            start = sInt,
                                            end = eInt,
                                            value = rangeVal
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Add / Update Range in Editor")
                            }
                        }
                    }
                }

                // Default type picker for newly added keys
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "New key type:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(allowedNewTypes, key = { it }) { t ->
                            FilterChip(
                                selected = newKeyType == t,
                                onClick = { newKeyType = t },
                                label = { Text(t) }
                            )
                        }
                    }
                }

                Text(
                    text = "Format: one `key=value` per line (also accepts pasted Android XML tags). Add new lines to create new keys.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = editorText,
                    onValueChange = { editorText = it },
                    label = { Text("Keys & Values") },
                    isError = !parsed.isValid,
                    minLines = 7,
                    maxLines = 12,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    modifier = Modifier.fillMaxWidth()
                )

                // Live Bulk Change Preview
                val previewBg = when {
                    !parsed.isValid -> MaterialTheme.colorScheme.errorContainer
                    parsed.totalChanges > 0 -> MaterialTheme.colorScheme.primaryContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant
                }
                val previewFg = when {
                    !parsed.isValid -> MaterialTheme.colorScheme.onErrorContainer
                    parsed.totalChanges > 0 -> MaterialTheme.colorScheme.onPrimaryContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = previewBg,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (!parsed.isValid) {
                                "Fix ${parsed.errors.size} formatting/type error(s)"
                            } else if (parsed.totalChanges == 0) {
                                "No changes yet (${parsed.unchangedCount} unchanged)"
                            } else {
                                "Updating ${parsed.updatedCount} existing • Adding ${parsed.addedCount} new (${parsed.unchangedCount} unchanged)"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = previewFg
                        )
                        if (!parsed.isValid) {
                            Text(
                                text = parsed.errors.take(5).joinToString("\n"),
                                style = MaterialTheme.typography.bodySmall,
                                color = previewFg
                            )
                        } else if (parsed.previewLines.isNotEmpty()) {
                            val extra = parsed.totalChanges - parsed.previewLines.size
                            val body = parsed.previewLines.joinToString("\n") +
                                if (extra > 0) "\n… and $extra more change(s)" else ""
                            Text(
                                text = body,
                                style = MaterialTheme.typography.bodySmall,
                                color = previewFg
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            val canApply = parsed.isValid && parsed.mutations.isNotEmpty()
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!autoLaunchAfterSave) {
                    OutlinedButton(
                        enabled = canApply,
                        onClick = { onApplyBatch(selectedFilePath, fileFormat, parsed.mutations, false) }
                    ) {
                        Text(if (parsed.totalChanges > 0) "Apply (${parsed.totalChanges})" else "Apply")
                    }
                }
                Button(
                    enabled = canApply,
                    onClick = { onApplyBatch(selectedFilePath, fileFormat, parsed.mutations, true) }
                ) {
                    Text(
                        if (parsed.totalChanges > 0) "Apply (${parsed.totalChanges}) & Launch"
                        else "Apply & Launch"
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun QuickValueActions(
    entry: SaveEntry,
    explanation: ValueExplanation,
    currentValue: String,
    onValueSelected: (String) -> Unit
) {
    val type = entry.valueType.lowercase()
    val buttons = mutableListOf<Pair<String, () -> Unit>>()

    if (currentValue != entry.value) {
        buttons += "Reset" to { onValueSelected(entry.value) }
    }

    when {
        type == "boolean" -> {
            buttons += "true" to { onValueSelected("true") }
            buttons += "false" to { onValueSelected("false") }
        }
        explanation.isTimestamp && explanation.timestampUnit != null -> {
            val step = if (explanation.timestampUnit == TimestampUnit.MILLIS) 86_400_000L else 86_400L
            val cur = currentValue.trim().toLongOrNull()
            if (cur != null) {
                buttons += "-24h (Skip wait)" to { onValueSelected((cur - step).toString()) }
                buttons += "-7d" to { onValueSelected((cur - step * 7).toString()) }
            }
        }
        type in setOf("int", "long", "number") && explanation.risk != RiskLevel.HIGH -> {
            val curLong = currentValue.trim().toLongOrNull()
            if (curLong != null) {
                if (explanation.isLowerBetter) {
                    buttons += "0" to { onValueSelected("0") }
                    buttons += "Half" to { onValueSelected((curLong / 2).toString()) }
                } else {
                    if (type != "int" || curLong <= Int.MAX_VALUE - 1_000L) {
                        buttons += "+1,000" to { onValueSelected((curLong + 1_000L).toString()) }
                    }
                    if (curLong in 1L..99_999_999L) {
                        buttons += "×10" to { onValueSelected((curLong * 10L).toString()) }
                    }
                    buttons += "999,999" to { onValueSelected("999999") }
                }
            }
        }
        type == "float" && explanation.risk != RiskLevel.HIGH -> {
            val origFloat = entry.value.trim().toFloatOrNull()
            if (origFloat != null && origFloat in 0.0f..1.0f) {
                buttons += "0.0" to { onValueSelected("0.0") }
                buttons += "0.5" to { onValueSelected("0.5") }
                buttons += "1.0" to { onValueSelected("1.0") }
            }
        }
    }

    if (buttons.isNotEmpty()) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(buttons, key = { it.first }) { (label, action) ->
                AssistChip(onClick = action, label = { Text(label) })
            }
        }
    }
}

@Composable
private fun PlaytimeEditorPanel(
    valueType: String,
    rawValue: String,
    unit: PlaytimeUnit,
    onUnitChange: (PlaytimeUnit) -> Unit,
    onRawValueChange: (String) -> Unit
) {
    val allowedUnits = remember(valueType) {
        if (valueType.equals("string", ignoreCase = true)) {
            PlaytimeUnit.entries.toList()
        } else {
            listOf(
                PlaytimeUnit.SECONDS,
                PlaytimeUnit.MILLISECONDS,
                PlaytimeUnit.MINUTES,
                PlaytimeUnit.HOURS
            )
        }
    }
    val activeUnit = if (unit in allowedUnits) unit else allowedUnits.first()
    val parsedSeconds = remember(rawValue, activeUnit) {
        SaveValueExplainer.parsePlaytimeToSeconds(rawValue, activeUnit)
    }
    val parts = remember(parsedSeconds) {
        SaveValueExplainer.secondsToParts(parsedSeconds ?: 0.0)
    }

    var lastPushedRaw by remember { mutableStateOf(rawValue) }
    var daysText by remember(activeUnit) { mutableStateOf(parts.days.toString()) }
    var hoursText by remember(activeUnit) { mutableStateOf(parts.hours.toString()) }
    var minsText by remember(activeUnit) { mutableStateOf(parts.minutes.toString()) }
    var secsText by remember(activeUnit) { mutableStateOf(parts.seconds.toString()) }

    LaunchedEffect(rawValue, activeUnit) {
        if (rawValue != lastPushedRaw) {
            val freshSec = SaveValueExplainer.parsePlaytimeToSeconds(rawValue, activeUnit) ?: 0.0
            val freshParts = SaveValueExplainer.secondsToParts(freshSec)
            daysText = freshParts.days.toString()
            hoursText = freshParts.hours.toString()
            minsText = freshParts.minutes.toString()
            secsText = freshParts.seconds.toString()
            lastPushedRaw = rawValue
        }
    }

    fun pushParts(dStr: String, hStr: String, mStr: String, sStr: String) {
        val d = dStr.trim().toLongOrNull() ?: 0L
        val h = hStr.trim().toLongOrNull() ?: 0L
        val m = mStr.trim().toLongOrNull() ?: 0L
        val s = sStr.trim().toLongOrNull() ?: 0L
        val totalSec = SaveValueExplainer.partsToSeconds(d, h, m, s)
        val formatted = SaveValueExplainer.formatSecondsToRawValue(totalSec, activeUnit, valueType)
        lastPushedRaw = formatted
        onRawValueChange(formatted)
    }

    fun addDeltaSeconds(deltaSec: Long) {
        val base = parsedSeconds ?: 0.0
        val next = (base + deltaSec.toDouble()).coerceAtLeast(0.0)
        val updatedParts = SaveValueExplainer.secondsToParts(next)
        daysText = updatedParts.days.toString()
        hoursText = updatedParts.hours.toString()
        minsText = updatedParts.minutes.toString()
        secsText = updatedParts.seconds.toString()
        val formatted = SaveValueExplainer.formatSecondsToRawValue(next, activeUnit, valueType)
        lastPushedRaw = formatted
        onRawValueChange(formatted)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF1C2D2B),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Playtime Editor",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF7CE8D2)
                )
                Text(
                    text = parsedSeconds?.let { SaveValueExplainer.formatDurationHuman(it) } ?: "Invalid",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFD9FFF7)
                )
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(allowedUnits, key = { it.name }) { u ->
                    FilterChip(
                        selected = activeUnit == u,
                        onClick = { onUnitChange(u) },
                        label = { Text(u.label) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = daysText,
                    onValueChange = { v ->
                        val clean = v.filter { it.isDigit() }.take(5)
                        daysText = clean
                        pushParts(clean, hoursText, minsText, secsText)
                    },
                    label = { Text("Days") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = hoursText,
                    onValueChange = { v ->
                        val clean = v.filter { it.isDigit() }.take(5)
                        hoursText = clean
                        pushParts(daysText, clean, minsText, secsText)
                    },
                    label = { Text("Hrs") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = minsText,
                    onValueChange = { v ->
                        val clean = v.filter { it.isDigit() }.take(5)
                        minsText = clean
                        pushParts(daysText, hoursText, clean, secsText)
                    },
                    label = { Text("Min") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = secsText,
                    onValueChange = { v ->
                        val clean = v.filter { it.isDigit() }.take(5)
                        secsText = clean
                        pushParts(daysText, hoursText, minsText, clean)
                    },
                    label = { Text("Sec") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "pt_p15m") {
                    AssistChip(onClick = { addDeltaSeconds(15 * 60L) }, label = { Text("+15m") })
                }
                item(key = "pt_p1h") {
                    AssistChip(onClick = { addDeltaSeconds(3600L) }, label = { Text("+1h") })
                }
                item(key = "pt_p10h") {
                    AssistChip(onClick = { addDeltaSeconds(10 * 3600L) }, label = { Text("+10h") })
                }
                item(key = "pt_p24h") {
                    AssistChip(onClick = { addDeltaSeconds(24 * 3600L) }, label = { Text("+24h") })
                }
                item(key = "pt_m1h") {
                    AssistChip(onClick = { addDeltaSeconds(-3600L) }, label = { Text("-1h") })
                }
                item(key = "pt_reset0") {
                    AssistChip(
                        onClick = {
                            onRawValueChange(SaveValueExplainer.formatSecondsToRawValue(0.0, activeUnit, valueType))
                        },
                        label = { Text("Reset 0s") }
                    )
                }
            }
        }
    }
}

@Composable
fun PlaytimeScreen(
    allApps: List<InstalledApp>,
    debuggableApps: List<InstalledApp>,
    usageSnapshot: SystemUsageSnapshot?,
    isLoadingUsage: Boolean,
    usageStatusMsg: String,
    shizukuStatus: String,
    shellService: IModShellService?,
    onRequestShizuku: () -> Unit,
    onRefreshUsage: () -> Unit,
    onOpenGamePlaytime: (InstalledApp) -> Unit,
    onResetPackageUsage: (String, String) -> Unit
) {
    var selectedBucket by remember { mutableStateOf(UsageBucket.DAILY) }
    var search by remember { mutableStateOf("") }
    var gamesOnly by remember { mutableStateOf(false) }
    var sortByTime by remember { mutableStateOf(true) }
    var confirmResetTarget by remember { mutableStateOf<Pair<String, String>?>(null) }

    val appsByPkg = remember(allApps) { allApps.associateBy { it.packageName } }

    val bucketEntries = remember(usageSnapshot, selectedBucket, appsByPkg, search, gamesOnly, sortByTime) {
        val raw = usageSnapshot?.buckets?.get(selectedBucket).orEmpty()
        // Only display installed user apps (matched against allApps) or explicit search hits
        val matched = raw.filter { item ->
            val app = appsByPkg[item.packageName]
            if (gamesOnly && (app == null || !app.isGame)) return@filter false
            if (search.isBlank()) {
                app != null && item.totalTimeMs > 0L
            } else {
                val label = app?.label.orEmpty()
                label.contains(search, ignoreCase = true) ||
                    item.packageName.contains(search, ignoreCase = true)
            }
        }
        if (sortByTime) {
            matched.sortedByDescending { it.totalTimeMs }
        } else {
            matched.sortedBy { (appsByPkg[it.packageName]?.label ?: it.packageName).lowercase() }
        }
    }

    val activeRange = usageSnapshot?.timeRanges?.get(selectedBucket).orEmpty()

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(12.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(shizukuStatus, modifier = Modifier.weight(1f))
                if (shellService == null) {
                    Button(onClick = onRequestShizuku) { Text("Connect") }
                } else {
                    FilledTonalButton(
                        enabled = !isLoadingUsage,
                        onClick = onRefreshUsage
                    ) {
                        Text(if (isLoadingUsage) "Loading..." else "Reload Usage")
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Section 1: In-Game Save File Playtime shortcut
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xFF1C2D2B),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "1. In-Game Save Playtime (Editable to Any Duration)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF7CE8D2)
                )
                Text(
                    text = "Tap a patched game below to jump straight to its save playtime keys with the Days / Hours / Min / Sec editor.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFD9FFF7)
                )
                if (debuggableApps.isEmpty()) {
                    Text(
                        text = "No patched/debuggable games yet — patch a game in Tab 1 first.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFA9D6CC)
                    )
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(debuggableApps, key = { it.packageName }) { app ->
                            AssistChip(
                                onClick = { onOpenGamePlaytime(app) },
                                label = { Text("${app.label} →") }
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Section 2: System Usage Stats viewer & reset
        Text(
            text = "2. Android System Usage Stats (View & Reset via Shizuku)",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Reads Android's UsageStatsService foreground time and lets you reset a package's usage history. Non-root Shizuku cannot inject fake system screen time.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(6.dp))

        val usageActiveFilterCount =
            (if (selectedBucket != UsageBucket.DAILY) 1 else 0) +
                (if (gamesOnly) 1 else 0) +
                (if (!sortByTime) 1 else 0)
        val usageFilterSummary = buildList {
            add(selectedBucket.label)
            add(if (sortByTime) "Most Played" else "A–Z")
            if (gamesOnly) add("Games Only")
        }.joinToString(" • ")

        PocketModFilterMenuButton(
            summary = usageFilterSummary,
            activeCount = usageActiveFilterCount,
            sections = listOf(
                FilterRadioSection(
                    title = "Time Period",
                    options = UsageBucket.entries.map { it.label },
                    selectedIndex = UsageBucket.entries.indexOf(selectedBucket),
                    onSelectIndex = { idx -> selectedBucket = UsageBucket.entries[idx] }
                ),
                FilterRadioSection(
                    title = "Sort",
                    options = listOf("Most Played", "A–Z"),
                    selectedIndex = if (sortByTime) 0 else 1,
                    onSelectIndex = { idx -> sortByTime = (idx == 0) }
                )
            ),
            toggles = listOf(
                FilterToggleOption(
                    label = "Games Only",
                    checked = gamesOnly,
                    onToggle = { gamesOnly = !gamesOnly }
                )
            ),
            actions = if (usageActiveFilterCount > 0) {
                listOf(
                    FilterActionOption(
                        label = "Reset Filters",
                        onClick = {
                            selectedBucket = UsageBucket.DAILY
                            gamesOnly = false
                            sortByTime = true
                        }
                    )
                )
            } else {
                emptyList()
            },
            testTag = "usage_filters_menu"
        )

        Spacer(Modifier.height(6.dp))

        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            label = { Text("Filter apps by name or package") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        if (activeRange.isNotEmpty() || usageStatusMsg.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = listOfNotNull(
                    usageStatusMsg.takeIf { it.isNotEmpty() },
                    activeRange.takeIf { it.isNotEmpty() }?.let { "Window: $it" }
                ).joinToString(" • "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(6.dp))

        if (isLoadingUsage && usageSnapshot == null) {
            Box(Modifier.fillMaxWidth().padding(top = 24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (shellService == null) {
            Text(
                text = "Start & connect Shizuku to view or reset Android system usage stats.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (bucketEntries.isEmpty()) {
            Text(
                text = "No usage entries found for ${selectedBucket.label}. Tap 'Reload Usage' or switch timeframe.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            val expandedUsagePkgState = remember { mutableStateOf<String?>(null) }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(
                    items = bucketEntries,
                    key = { "${selectedBucket.name}:${it.packageName}" },
                    contentType = { "usage_card" }
                ) { item ->
                    val app = appsByPkg[item.packageName]
                    val displayLabel = app?.label ?: item.packageName
                    val isExpanded = expandedUsagePkgState.value == item.packageName
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateContentSize()
                            .clickable {
                                expandedUsagePkgState.value =
                                    if (isExpanded) null else item.packageName
                            }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                ) {
                                    Text(
                                        text = displayLabel,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (app?.isGame == true) {
                                        BadgePill(
                                            text = "GAME",
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = UsageStatsParser.formatMsReadable(item.totalTimeMs),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = if (isExpanded) "▼" else "▶",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (isExpanded) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                )
                                Text(
                                    text = item.packageName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (item.lastTimeUsed.isNotEmpty()) {
                                    Text(
                                        text = "Last used: ${item.lastTimeUsed}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.outline
                                    )
                                }
                                OutlinedButton(
                                    onClick = { confirmResetTarget = item.packageName to displayLabel },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text("Reset Usage Stats")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    confirmResetTarget?.let { (pkg, label) ->
        AlertDialog(
            onDismissRequest = { confirmResetTarget = null },
            title = { Text("Reset System Usage Stats?") },
            text = {
                Text(
                    "This runs Android's `cmd usagestats delete-package-data` and `clear-last-used-timestamps` for $label ($pkg) via Shizuku.\n\nIt clears system screen-time/usage history for this app without deleting its save data."
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmResetTarget = null
                    onResetPackageUsage(pkg, label)
                }) {
                    Text("Reset Stats")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetTarget = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

private val appIconMemoryCache = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()

@Composable
private fun InstalledAppIcon(
    packageName: String,
    label: String,
    context: Context,
    sizeDp: Int = 52
) {
    var bitmap by remember(packageName) { mutableStateOf(appIconMemoryCache[packageName]) }

    LaunchedEffect(packageName) {
        if (bitmap == null) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val drawable = context.packageManager.getApplicationIcon(packageName)
                    val bmp = if (drawable is BitmapDrawable && drawable.bitmap != null) {
                        drawable.bitmap
                    } else {
                        val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: 128
                        val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: 128
                        val out = Bitmap.createBitmap(w.coerceAtMost(192), h.coerceAtMost(192), Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(out)
                        drawable.setBounds(0, 0, canvas.width, canvas.height)
                        drawable.draw(canvas)
                        out
                    }
                    bmp.asImageBitmap()
                }.getOrNull()
            }
            if (loaded != null) {
                appIconMemoryCache[packageName] = loaded
                bitmap = loaded
            }
        }
    }

    val img = bitmap
    if (img != null) {
        Image(
            bitmap = img,
            contentDescription = label,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(RoundedCornerShape(14.dp))
        )
    } else {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF331124))
        ) {
            Text(
                text = label.take(2).uppercase(Locale.US),
                fontWeight = FontWeight.Bold,
                color = Color(0xFFFF7EB6),
                style = MaterialTheme.typography.titleMedium
            )
        }
    }
}

@Composable
private fun AppIconPreview(
    style: LauncherIconStyle,
    sizeDp: Int
) {
    when (style) {
        LauncherIconStyle.CUSTOM -> {
            Image(
                painter = painterResource(id = R.drawable.app_logo),
                contentDescription = style.label,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(sizeDp.dp)
                    .clip(CircleShape)
            )
        }
        LauncherIconStyle.REGULAR -> {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(sizeDp.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1A121D))
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_regular_foreground),
                    contentDescription = style.label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        LauncherIconStyle.DISCREET -> {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(sizeDp.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF334155))
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_discreet_foreground),
                    contentDescription = style.label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Composable
private fun SettingsDialog(
    settings: PocketModSettings,
    selectedApp: InstalledApp?,
    shellService: IModShellService?,
    context: Context,
    onDismiss: () -> Unit,
    onSettingsChanged: (PocketModSettings) -> Unit,
    onSwitchIcon: (LauncherIconStyle) -> Unit,
    onRestoreBackup: (BackupInfo) -> Unit
) {
    val backups = remember(selectedApp) {
        selectedApp?.let { SaveValueEngine.listBackups(context, it.packageName) }.orEmpty()
    }
    val ownApkInfo = remember(context) { ApkExportHelper.getOwnBuiltApkInfo(context) }
    val scope = rememberCoroutineScope()
    var isExportingOwnApk by remember { mutableStateOf(false) }
    var exportStatus by remember { mutableStateOf<String?>(null) }

    val saveOwnApkAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(ApkExportHelper.APK_MIME_TYPE)
    ) { destUri ->
        val info = ownApkInfo ?: return@rememberLauncherForActivityResult
        if (destUri != null) {
            isExportingOwnApk = true
            exportStatus = "Exporting ${info.suggestedFileName}…"
            scope.launch {
                val res = ApkExportHelper.exportApkToUri(context, info.file, destUri)
                isExportingOwnApk = false
                res.onSuccess { bytes ->
                    val sizeText = ApkExportHelper.formatFileSize(bytes)
                    exportStatus = "Exported ${info.suggestedFileName} ($sizeText)"
                    Toast.makeText(context, "APK exported ($sizeText)", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    exportStatus = "Export failed: ${err.message}"
                    Toast.makeText(context, "Export failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("PocketMod Settings")
                Text(
                    text = "v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Export & Share This App (APK)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (ownApkInfo != null) {
                            Text(
                                text = "${ownApkInfo.appLabel} v${ownApkInfo.versionName} • Build ${ownApkInfo.versionCode} • ${ApkExportHelper.formatFileSize(ownApkInfo.sizeBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = ownApkInfo.suggestedFileName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (ownApkInfo.hasSplitApks) {
                                Text(
                                    text = "Note: split APK install detected — exporting base APK only.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFFBBF24)
                                )
                            }
                            if (isExportingOwnApk) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = exportStatus ?: "Working…",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else if (exportStatus != null) {
                                Text(
                                    text = exportStatus.orEmpty(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Button(
                                enabled = !isExportingOwnApk,
                                onClick = {
                                    isExportingOwnApk = true
                                    exportStatus = "Saving to Downloads/PocketMod…"
                                    scope.launch {
                                        val res = ApkExportHelper.saveApkToDownloads(
                                            context,
                                            ownApkInfo.file,
                                            ownApkInfo.suggestedFileName
                                        )
                                        isExportingOwnApk = false
                                        res.onSuccess { location ->
                                            exportStatus = "Saved to $location"
                                            Toast.makeText(context, "Saved to $location", Toast.LENGTH_LONG).show()
                                        }.onFailure { err ->
                                            exportStatus = "Save failed: ${err.message}"
                                            Toast.makeText(context, "Save failed: ${err.message}", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("settings_export_downloads_btn")
                            ) {
                                Text("Save APK to Downloads")
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    enabled = !isExportingOwnApk,
                                    onClick = { saveOwnApkAsLauncher.launch(ownApkInfo.suggestedFileName) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_export_save_as_btn")
                                ) {
                                    Text("Save As…", maxLines = 1)
                                }
                                FilledTonalButton(
                                    enabled = !isExportingOwnApk,
                                    onClick = {
                                        isExportingOwnApk = true
                                        exportStatus = "Preparing APK to share…"
                                        scope.launch {
                                            val res = ApkExportHelper.shareApk(
                                                context,
                                                ownApkInfo.file,
                                                ownApkInfo.suggestedFileName,
                                                "Share ${ownApkInfo.appLabel} APK"
                                            )
                                            isExportingOwnApk = false
                                            res.onSuccess {
                                                exportStatus = "Share sheet opened"
                                            }.onFailure { err ->
                                                exportStatus = "Share failed: ${err.message}"
                                                Toast.makeText(context, "Share failed: ${err.message}", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("settings_share_apk_btn")
                                ) {
                                    Text("Share APK", maxLines = 1)
                                }
                            }
                        } else {
                            Text(
                                text = "Could not locate the installed APK file in app storage.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                SettingsSectionCard(title = "App Icon") {
                    LauncherIconStyle.entries.forEach { style ->
                        val isSelected = settings.iconStyle == style
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (!isSelected) onSwitchIcon(style)
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                AppIconPreview(style = style, sizeDp = 36)
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = style.label,
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        text = style.subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { if (!isSelected) onSwitchIcon(style) }
                                )
                            }
                        }
                    }
                }

                SettingsSectionCard(title = "Appearance") {
                    SettingsSwitchRow(
                        title = "AMOLED Night Mode",
                        subtitle = "Pure-black surfaces with high contrast",
                        checked = settings.nightModeEnabled,
                        onCheckedChange = { onSettingsChanged(settings.copy(nightModeEnabled = it)) }
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Glass Intensity", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text("${settings.liquidGlassIntensity}%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(
                            value = settings.liquidGlassIntensity.toFloat(),
                            onValueChange = { onSettingsChanged(settings.copy(liquidGlassIntensity = it.roundToInt())) },
                            valueRange = 35f..100f
                        )
                    }
                    SettingsSwitchRow(
                        title = "120Hz Peak Refresh",
                        subtitle = "Use your display's highest refresh rate",
                        checked = settings.peakRefreshRate,
                        onCheckedChange = { onSettingsChanged(settings.copy(peakRefreshRate = it)) }
                    )
                }

                SettingsSectionCard(title = "Scanning") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ScanSpeedMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.scanSpeedMode == mode,
                                onClick = { onSettingsChanged(settings.copy(scanSpeedMode = mode)) },
                                label = { Text(mode.label, style = MaterialTheme.typography.labelSmall, maxLines = 1) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                            )
                        }
                    }
                    Text(
                        text = settings.scanSpeedMode.description,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SettingsSwitchRow(
                        title = "Scan Cache (10 min)",
                        subtitle = "Re-open recent scans instantly",
                        checked = settings.cacheScanResults,
                        onCheckedChange = { onSettingsChanged(settings.copy(cacheScanResults = it)) }
                    )
                    SettingsSwitchRow(
                        title = "Skip SDK XML Files",
                        subtitle = "Ignore AdMob, Firebase, and analytics files",
                        checked = settings.skipSdkFilesDuringScan,
                        onCheckedChange = { onSettingsChanged(settings.copy(skipSdkFilesDuringScan = it)) }
                    )
                    SettingsSwitchRow(
                        title = "Scan Android/data Saves",
                        subtitle = "Disable for faster internal-only scans",
                        checked = settings.scanExternalData,
                        onCheckedChange = { onSettingsChanged(settings.copy(scanExternalData = it)) }
                    )
                }

                SettingsSectionCard(title = "Save Editor") {
                    SettingsSwitchRow(
                        title = "Auto-Decode Strings",
                        subtitle = "Unpack Base64, URL, Gzip & JSON values",
                        checked = settings.expandEmbeddedJson,
                        onCheckedChange = { onSettingsChanged(settings.copy(expandEmbeddedJson = it)) }
                    )
                    SettingsSwitchRow(
                        title = "Hide SDK Keys",
                        subtitle = "Filter ad and analytics noise by default",
                        checked = settings.hideSdkByDefault,
                        onCheckedChange = { onSettingsChanged(settings.copy(hideSdkByDefault = it)) }
                    )
                    SettingsSwitchRow(
                        title = "Clear .xml.bak on Save",
                        subtitle = "Stop games from rolling back edits",
                        checked = settings.removeBakOnSave,
                        onCheckedChange = { onSettingsChanged(settings.copy(removeBakOnSave = it)) }
                    )
                    SettingsSwitchRow(
                        title = "Sync Companion Keys",
                        subtitle = "Update linked totals and caps together",
                        checked = settings.autoSyncCompanions,
                        onCheckedChange = { onSettingsChanged(settings.copy(autoSyncCompanions = it)) }
                    )
                    SettingsSwitchRow(
                        title = "Auto-Launch After Save",
                        subtitle = "Open the game right after saving",
                        checked = settings.autoLaunchAfterSave,
                        onCheckedChange = { onSettingsChanged(settings.copy(autoLaunchAfterSave = it)) }
                    )
                    OutlinedButton(
                        onClick = {
                            val freedBytes = AppSettingsManager.clearAllCaches(context)
                            val freedMb = String.format(Locale.US, "%.1f MB", freedBytes / (1024.0 * 1024.0))
                            Toast.makeText(context, "Cleared cache ($freedMb freed)", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text("Clear Scan & APK Cache")
                    }
                }

                if (selectedApp != null && backups.isNotEmpty()) {
                    SettingsSectionCard(title = "Backups • ${selectedApp.label}") {
                        backups.take(5).forEach { bk ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = bk.relativePath.substringAfterLast('/'),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${bk.sizeBytes} bytes",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(
                                    enabled = shellService != null,
                                    onClick = { onRestoreBackup(bk) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Restore")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        }
    )
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun StringCodecPanel(
    rawEncodedValue: String,
    initialDetected: DecodedStringResult?,
    selectedFormat: CodecFormat,
    onFormatChange: (CodecFormat) -> Unit,
    onRawEncodedChange: (String) -> Unit
) {
    val decodedNow = remember(rawEncodedValue, selectedFormat) {
        StringCodec.decodeAs(rawEncodedValue, selectedFormat)
    }
    var decodedText by remember(selectedFormat) {
        mutableStateOf(decodedNow ?: "")
    }
    var lastEncodedByPanel by remember { mutableStateOf(rawEncodedValue) }

    // Keep decoded text synchronized if user pasted or changed rawEncodedValue externally
    LaunchedEffect(rawEncodedValue, selectedFormat) {
        if (rawEncodedValue != lastEncodedByPanel) {
            decodedText = StringCodec.decodeAs(rawEncodedValue, selectedFormat) ?: ""
            lastEncodedByPanel = rawEncodedValue
        }
    }

    val urlSafe = initialDetected?.takeIf { it.format == selectedFormat }?.isUrlSafeBase64 ?: false
    val b64Pad = initialDetected?.takeIf { it.format == selectedFormat }?.hasBase64Padding ?: true
    val upperHex = initialDetected?.takeIf { it.format == selectedFormat }?.isUpperHex ?: false

    val originalWasCompactJson = remember(initialDetected) {
        val origDec = initialDetected?.decodedText?.trim().orEmpty()
        origDec.startsWith("{") && origDec.endsWith("}") && !origDec.contains('\n')
    }

    fun pushDecodedEdit(nextPlain: String) {
        decodedText = nextPlain
        val payloadToEncode = if (originalWasCompactJson) {
            val trimmed = nextPlain.trim()
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                runCatching { org.json.JSONObject(trimmed).toString() }.getOrDefault(nextPlain)
            } else {
                nextPlain
            }
        } else {
            nextPlain
        }
        val reencoded = StringCodec.encode(
            plainText = payloadToEncode,
            format = selectedFormat,
            urlSafeBase64 = urlSafe,
            base64Padding = b64Pad,
            upperHex = upperHex
        )
        lastEncodedByPanel = reencoded
        onRawEncodedChange(reencoded)
    }

    val canFormatDecodedJson = remember(decodedText) {
        SaveValueExplainer.tryPrettyPrintJson(decodedText) != null
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF1F1D36),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Auto-Decode & Re-Encode (${selectedFormat.label})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFC4B5FD)
                )
                if (initialDetected?.format == selectedFormat) {
                    BadgePill(
                        text = "AUTO",
                        containerColor = Color(0xFF5B21B6),
                        contentColor = Color.White
                    )
                }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(CodecFormat.entries, key = { it.name }) { fmt ->
                    FilterChip(
                        selected = selectedFormat == fmt,
                        onClick = { onFormatChange(fmt) },
                        label = { Text(fmt.label) }
                    )
                }
            }

            if (decodedNow == null && decodedText.isEmpty()) {
                Text(
                    text = "Current value could not be decoded as ${selectedFormat.label}. Switch format above or type plain text below to encode it as ${selectedFormat.label}.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFFDE68A)
                )
            } else {
                Text(
                    text = "Edit the readable text below — PocketMod automatically re-encodes it back into ${selectedFormat.label} in real time.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFDDD6FE)
                )
            }

            OutlinedTextField(
                value = decodedText,
                onValueChange = { pushDecodedEdit(it) },
                label = { Text("Decoded text (${selectedFormat.label})") },
                minLines = 2,
                maxLines = 8,
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                modifier = Modifier.fillMaxWidth()
            )

            if (canFormatDecodedJson) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(
                        onClick = {
                            SaveValueExplainer.tryPrettyPrintJson(decodedText)?.let { pretty ->
                                // Display pretty JSON while keeping compact JSON in the re-encoded string?
                                // Push pretty or let user minify back; both are valid JSON!
                                pushDecodedEdit(pretty)
                            }
                        },
                        label = { Text("Format Decoded JSON") }
                    )
                    AssistChip(
                        onClick = {
                            val compact = runCatching {
                                org.json.JSONObject(decodedText.trim()).toString()
                            }.getOrNull()
                            if (compact != null) pushDecodedEdit(compact)
                        },
                        label = { Text("Minify JSON") }
                    )
                }
            }
        }
    }
}

@Composable
private fun UninstallAppDialog(
    app: InstalledApp,
    shizukuConnected: Boolean,
    isUninstalling: Boolean,
    onDismiss: () -> Unit,
    onUninstallViaShizuku: (Boolean) -> Unit,
    onUninstallViaSystem: () -> Unit
) {
    var keepData by remember(app.packageName) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Uninstall ${app.label}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = if (shizukuConnected) {
                        "Uninstall instantly via Shizuku (no Android confirmation popup), or use Android's standard uninstall prompt."
                    } else {
                        "Shizuku is not connected — tap System Uninstall to remove the app using Android's standard uninstall dialog."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                if (shizukuConnected) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isUninstalling) { keepData = !keepData },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = keepData,
                            enabled = !isUninstalling,
                            onCheckedChange = { keepData = it }
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "Keep app data (-k)",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Leave UNCHECKED when removing an original app before installing a patched APK.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (isUninstalling) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    enabled = !isUninstalling,
                    onClick = onUninstallViaSystem
                ) {
                    Text("System")
                }
                if (shizukuConnected) {
                    Button(
                        enabled = !isUninstalling,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C)),
                        onClick = { onUninstallViaShizuku(keepData) }
                    ) {
                        Text(if (isUninstalling) "Removing..." else "Uninstall (Shizuku)")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isUninstalling,
                onClick = onDismiss
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun AutoModDialog(
    appLabel: String,
    rawEntries: List<SaveEntry>,
    explanationsById: Map<String, ValueExplanation>,
    initialOptions: AutoModOptions,
    autoLaunchAfterSave: Boolean,
    isApplying: Boolean,
    onOptionsChanged: (AutoModOptions) -> Unit,
    onDismiss: () -> Unit,
    onApplySelected: (List<AutoModCandidate>, Boolean) -> Unit
) {
    var options by remember { mutableStateOf(initialOptions) }
    var showSkippedNotes by remember { mutableStateOf(false) }

    var plan by remember {
        mutableStateOf(AutoModPlan(emptyList(), emptyList(), 0, 0, 0, 0, 0))
    }
    LaunchedEffect(rawEntries, explanationsById, options) {
        delay(35)
        val built = withContext(Dispatchers.Default) {
            runCatching {
                AutoModEngine.buildPlan(rawEntries, explanationsById, options)
            }.getOrElse {
                AutoModPlan(emptyList(), emptyList(), 0, 0, 0, 0, 0)
            }
        }
        plan = built
    }

    var excludedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val activeCandidates = remember(plan, excludedIds) {
        plan.candidates.filter { it.id !in excludedIds }
    }

    fun updateOpts(next: AutoModOptions) {
        options = next
        onOptionsChanged(next)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("Auto-Mod: Coins, Level & XP")
                Text(
                    text = "$appLabel • ${activeCandidates.size} key(s) ready to update",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Quick Presets",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(AutoModPreset.entries, key = { it.name }) { preset ->
                            val isCurrent = options.coinsTarget == preset.coins &&
                                options.levelTarget == preset.level &&
                                options.xpTarget == preset.xp
                            FilterChip(
                                selected = isCurrent,
                                onClick = { updateOpts(options.applyPreset(preset)) },
                                label = { Text(preset.label) }
                            )
                        }
                    }
                    val matchingPreset = AutoModPreset.entries.firstOrNull {
                        options.coinsTarget == it.coins && options.levelTarget == it.level && options.xpTarget == it.xp
                    }
                    Text(
                        text = matchingPreset?.description
                            ?: "Custom targets: ${options.coinsTarget} Coins • Level ${options.levelTarget} • ${options.xpTarget} XP.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider()

                AutoModCategoryBox(
                    title = "1. Coins & Currency (${plan.coinsCount} found)",
                    explanation = "Automatically finds spendable wallet balances (coins, gold, gems, diamonds, cash, tickets, stars) and sets them to your target amount. Protects item prices/costs and multipliers so upgrades don't become expensive.",
                    checked = options.includeCoins,
                    onCheckedChange = { updateOpts(options.copy(includeCoins = it)) },
                    valueLabel = "Target Coins / Gems amount",
                    value = options.coinsTarget,
                    onValueChange = { updateOpts(options.copy(coinsTarget = it)) }
                )

                AutoModCategoryBox(
                    title = "2. Level & Stage (${plan.levelCount} found)",
                    explanation = "Automatically finds active progression pointers (current level, stage, chapter, world, wave, tier) and sets them to your target stage. Safely skips audio/volume levels, tutorial flags, and per-stage star history arrays.",
                    checked = options.includeLevel,
                    onCheckedChange = { updateOpts(options.copy(includeLevel = it)) },
                    valueLabel = "Target Level / Stage",
                    value = options.levelTarget,
                    onValueChange = { updateOpts(options.copy(levelTarget = it)) }
                )

                AutoModCategoryBox(
                    title = "3. XP & Experience (${plan.xpCount} found)",
                    explanation = "Automatically finds current XP / experience progress keys and boosts them to trigger rank-ups. Safely skips XP requirement thresholds and XP multipliers so leveling up never becomes harder.",
                    checked = options.includeXp,
                    onCheckedChange = { updateOpts(options.copy(includeXp = it)) },
                    valueLabel = "Target XP amount",
                    value = options.xpTarget,
                    onValueChange = { updateOpts(options.copy(xpTarget = it)) }
                )

                HorizontalDivider()

                Text(
                    text = "Smart Sync & Extra Options",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )

                AutoModToggleCard(
                    title = "Sync Max / Unlocked & Companion Keys",
                    subtitle = "Automatically raises paired max_level / unlocked_level keys and mirrored string copies alongside active level so the game does not snap you back on launch.",
                    checked = options.syncMaxAndCompanions,
                    onCheckedChange = { updateOpts(options.copy(syncMaxAndCompanions = it)) }
                )

                AutoModToggleCard(
                    title = "Include Lifetime / Total Earned Counters",
                    subtitle = "Also updates lifetime history keys (such as total_coins_earned or total_xp). Leave OFF for most games; turn ON if a game checks wallet balance against total earned.",
                    checked = options.includeLifetimeCounters,
                    onCheckedChange = { updateOpts(options.copy(includeLifetimeCounters = it)) }
                )

                AutoModToggleCard(
                    title = "Also Boost Items & Boosters (${plan.itemsCount} found)",
                    subtitle = "Refills countable inventory items and powerups (hints, bombs, potions, keys, shields, lives) to ${options.itemsTarget} while leaving equipped item IDs untouched.",
                    checked = options.includeItems,
                    onCheckedChange = { updateOpts(options.copy(includeItems = it)) }
                )

                AutoModToggleCard(
                    title = "Also Enable No-Ads & VIP Flags (${plan.noAdsCount} found)",
                    subtitle = "Sets local remove_ads / no_ads / vip flags to true (1) and turns inverted show_ads / ads_enabled flags to false (0).",
                    checked = options.includeNoAdsVip,
                    onCheckedChange = { updateOpts(options.copy(includeNoAdsVip = it)) }
                )

                HorizontalDivider()

                Text(
                    text = "Detected Keys to Change (${activeCandidates.size} / ${plan.candidates.size} selected)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )

                if (plan.candidates.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "No matching Coins, Level, or XP keys were found in this game's XML/JSON files. If the game stores progress in a SQLite database or binary file, use Tab 4 (>_ Shell) -> Changed Files / SQLite DBs.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                } else {
                    plan.candidates.forEach { cand ->
                        val isChecked = cand.id !in excludedIds
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    excludedIds = if (isChecked) excludedIds + cand.id else excludedIds - cand.id
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(8.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        excludedIds = if (checked) excludedIds - cand.id else excludedIds + cand.id
                                    }
                                )
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(top = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = cand.displayKey,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        BadgePill(
                                            text = cand.bucket.label,
                                            containerColor = Color(cand.bucket.badgeHex),
                                            contentColor = Color.White
                                        )
                                    }
                                    Text(
                                        text = "${cand.currentValue} → ${cand.proposedValue}  (${cand.entry.valueType})",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = cand.reason,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = cand.entry.relativePath,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.outline,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                if (plan.skippedNotes.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { showSkippedNotes = !showSkippedNotes },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (showSkippedNotes) "Hide Protected / Skipped Keys (${plan.skippedNotes.size})"
                            else "Why Some Keys Were Safely Skipped (${plan.skippedNotes.size})"
                        )
                    }
                    if (showSkippedNotes) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF1A121D),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                plan.skippedNotes.forEach { note ->
                                    Text(
                                        text = "• ${note.displayKey}: ${note.reason}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFFCBD5E1)
                                    )
                                }
                            }
                        }
                    }
                }

                if (isApplying) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            val canApply = activeCandidates.isNotEmpty() && !isApplying
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!autoLaunchAfterSave) {
                    OutlinedButton(
                        enabled = canApply,
                        onClick = { onApplySelected(activeCandidates, false) }
                    ) {
                        Text("Apply (${activeCandidates.size})")
                    }
                }
                Button(
                    enabled = canApply,
                    onClick = { onApplySelected(activeCandidates, true) }
                ) {
                    Text(
                        if (isApplying) "Applying..."
                        else "Apply (${activeCandidates.size}) & Launch"
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isApplying,
                onClick = onDismiss
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun AutoModCategoryBox(
    title: String,
    explanation: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    valueLabel: String,
    value: String,
    onValueChange: (String) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onCheckedChange(!checked) },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = checked,
                    onCheckedChange = onCheckedChange
                )
            }
            Text(
                text = explanation,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (checked) {
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    label = { Text(valueLabel) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun AutoModToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange
            )
        }
    }
}

@Composable
private fun ApkModStudioDialog(
    workingApk: File,
    initialSection: Int,
    installedApps: List<InstalledApp>,
    shellService: IModShellService?,
    context: ComponentActivity,
    onDismiss: () -> Unit,
    onWorkingApkUpdated: (File) -> Unit,
    onUninstallOriginalApp: (InstalledApp) -> Unit,
    onInstallViaShizuku: (File) -> Unit,
    onStandardInstall: (File) -> Unit
) {
    var activeTab by remember { mutableIntStateOf(initialSection) }
    var inspection by remember(workingApk) { mutableStateOf<ApkInspectionSummary?>(null) }
    var sigReport by remember(workingApk) { mutableStateOf<ApkDebugPatcher.ApkSignatureReport?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    // Manifest patch options
    var optDebuggable by remember { mutableStateOf(true) }
    var optAllowBackup by remember { mutableStateOf(true) }
    var optExportAll by remember { mutableStateOf(false) }
    var optStripAds by remember { mutableStateOf(false) }

    // Native .so hex/ARM64 patcher state
    var selectedLibPath by remember { mutableStateOf<String?>(null) }
    var hexSearchPattern by remember { mutableStateOf("") }
    var hexMatches by remember { mutableStateOf<List<HexMatchResult>>(emptyList()) }
    var offsetInput by remember { mutableStateOf("") }
    var offsetPreview by remember { mutableStateOf<HexMatchResult?>(null) }
    var replacementHex by remember { mutableStateOf(Arm64PatchPreset.RET_TRUE_1.hexBytes) }

    val scope = rememberCoroutineScope()

    LaunchedEffect(workingApk) {
        val info = BinaryPatcherEngine.inspectWorkingApk(context, workingApk)
        inspection = info
        sigReport = ApkDebugPatcher.verifyApkSignature(workingApk)
        if (selectedLibPath == null || info.nativeLibs.none { it.zipPath == selectedLibPath }) {
            selectedLibPath = info.nativeLibs.firstOrNull { it.fileName.equals("libil2cpp.so", ignoreCase = true) }?.zipPath
                ?: info.nativeLibs.firstOrNull()?.zipPath
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = {
            Column {
                Text("APK Mod Studio")
                Text(
                    text = inspection?.let { "${it.packageName} • v${it.versionName} (${workingApk.length() / (1024 * 1024)} MB)" }
                        ?: workingApk.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val tabs = listOf("Overview", "Manifest", "Native .so", "Activities")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(tabs.indices.toList(), key = { it }) { idx ->
                        FilterChip(
                            selected = activeTab == idx,
                            onClick = { activeTab = idx },
                            label = { Text(tabs[idx]) }
                        )
                    }
                }

                statusBanner?.let { msg ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF2B0D1E),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFFCE7F3),
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                if (isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                val info = inspection
                if (info == null) {
                    Text("Inspecting APK structure...", style = MaterialTheme.typography.bodySmall)
                } else {
                    when (activeTab) {
                        0 -> {
                            // OVERVIEW TAB
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text("Package & Build Info", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                                    Text("Package: ${info.packageName}", style = MaterialTheme.typography.labelSmall)
                                    Text("Version: ${info.versionName} (code ${info.versionCode}) • SDK ${info.minSdk}–${info.targetSdk}", style = MaterialTheme.typography.labelSmall)
                                    Text(
                                        text = "Engine: ${if (info.hasUnityIl2Cpp) "Unity IL2CPP (libil2cpp.so)" else "Dalvik/ART (${info.dexCount} DEX file(s))"} • ${info.nativeLibs.size} native .so libs",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "Flags: debuggable=${info.isDebuggable} • allowBackup=${info.allowBackup} • Ad components=${info.adComponentCount}",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text("Protection & Signature Status", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                                    Text(
                                        text = info.protection.summary,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (info.protection.hasPairip) Color(0xFFFFB74D) else Color(0xFF4ADE80)
                                    )
                                    sigReport?.let { sig ->
                                        Text(
                                            text = sig.summary,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (sig.isVerified) Color(0xFF4ADE80) else Color(0xFFF87171)
                                        )
                                        Text(
                                            text = "SHA-256: ${sig.sha256Fingerprint.take(35)}…",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    val isCurrentlyValid = sigReport?.isVerified == true
                                    if (isCurrentlyValid) {
                                        FilledTonalButton(
                                            enabled = !isBusy,
                                            onClick = {
                                                isBusy = true
                                                scope.launch {
                                                    runCatching {
                                                        BinaryPatcherEngine.signWorkingApk(context, workingApk) { msg ->
                                                            statusBanner = msg
                                                        }
                                                    }.onSuccess { signedFile ->
                                                        onWorkingApkUpdated(signedFile)
                                                        statusBanner = "Re-signed ${signedFile.name} (v1 + v2 + v3)!"
                                                    }.onFailure { err ->
                                                        statusBanner = "Sign failed: ${err.message}"
                                                    }
                                                    isBusy = false
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("Re-Sign Working APK (v1 + v2 + v3)")
                                        }
                                    } else {
                                        Button(
                                            enabled = !isBusy,
                                            onClick = {
                                                isBusy = true
                                                scope.launch {
                                                    runCatching {
                                                        BinaryPatcherEngine.signWorkingApk(context, workingApk) { msg ->
                                                            statusBanner = msg
                                                        }
                                                    }.onSuccess { signedFile ->
                                                        onWorkingApkUpdated(signedFile)
                                                        statusBanner = "Signed ${signedFile.name} (v1 + v2 + v3) — ready to install!"
                                                    }.onFailure { err ->
                                                        statusBanner = "Sign failed: ${err.message}"
                                                    }
                                                    isBusy = false
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("Sign Working APK (v1 + v2 + v3)")
                                        }
                                    }
                                }
                            }
                        }

                        1 -> {
                            // MANIFEST PATCHER TAB
                            Text(
                                text = "Modify binary AndroidManifest.xml flags, strip ad-SDK receivers/activities, and re-sign with v1 + v2 + v3 schemes.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            AutoModToggleCard(
                                title = "Enable android:debuggable=\"true\"",
                                subtitle = "Unlocks Shizuku run-as save editing and WebView remote inspection.",
                                checked = optDebuggable,
                                onCheckedChange = { optDebuggable = it }
                            )
                            AutoModToggleCard(
                                title = "Enable android:allowBackup=\"true\"",
                                subtitle = "Allows ADB backup/restore of app data.",
                                checked = optAllowBackup,
                                onCheckedChange = { optAllowBackup = it }
                            )
                            AutoModToggleCard(
                                title = "Export All Activities (android:exported=\"true\")",
                                subtitle = "Allows launching hidden debug/test screens directly from the Activities tab.",
                                checked = optExportAll,
                                onCheckedChange = { optExportAll = it }
                            )
                            AutoModToggleCard(
                                title = "Strip Ad-SDK Activities & Services (${info.adComponentCount} found)",
                                subtitle = "Removes AdMob, AppLovin, IronSource, UnityAds, Vungle, and Pangle components from AndroidManifest.xml.",
                                checked = optStripAds,
                                onCheckedChange = { optStripAds = it }
                            )
                            Button(
                                enabled = !isBusy,
                                onClick = {
                                    isBusy = true
                                    scope.launch {
                                        runCatching {
                                            BinaryPatcherEngine.applyManifestPatchesAndSign(
                                                context = context,
                                                inputApk = workingApk,
                                                options = ManifestPatchOptions(
                                                    setDebuggable = optDebuggable,
                                                    allowBackup = optAllowBackup,
                                                    exportAllComponents = optExportAll,
                                                    stripAdComponents = optStripAds
                                                )
                                            ) { msg -> statusBanner = msg }
                                        }.onSuccess { updated ->
                                            onWorkingApkUpdated(updated)
                                            statusBanner = "Manifest patched & signed: ${updated.name}"
                                        }.onFailure { err ->
                                            statusBanner = "Manifest patch failed: ${err.message}"
                                        }
                                        isBusy = false
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Apply Manifest Patches & Sign")
                            }
                        }

                        2 -> {
                            // NATIVE .SO HEX / ARM64 PATCHER TAB
                            if (info.nativeLibs.isEmpty()) {
                                Text(
                                    text = "This APK contains no native .so libraries (pure Dalvik/DEX app).",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            } else {
                                Text(
                                    text = "Select Native Library (.so):",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(info.nativeLibs, key = { it.zipPath }) { lib ->
                                        FilterChip(
                                            selected = selectedLibPath == lib.zipPath,
                                            onClick = {
                                                selectedLibPath = lib.zipPath
                                                hexMatches = emptyList()
                                                offsetPreview = null
                                            },
                                            label = { Text("${lib.fileName} (${lib.arch})") }
                                        )
                                    }
                                }

                                // Hex Byte Search
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    OutlinedTextField(
                                        value = hexSearchPattern,
                                        onValueChange = { hexSearchPattern = it },
                                        label = { Text("Search Hex Pattern") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    FilledTonalButton(
                                        enabled = !isBusy && selectedLibPath != null && hexSearchPattern.isNotBlank(),
                                        onClick = {
                                            val libPath = selectedLibPath ?: return@FilledTonalButton
                                            isBusy = true
                                            scope.launch {
                                                runCatching {
                                                    BinaryPatcherEngine.searchHexInNativeLib(workingApk, libPath, hexSearchPattern)
                                                }.onSuccess { found ->
                                                    hexMatches = found
                                                    statusBanner = "Found ${found.size} hex match(es) in ${libPath.substringAfterLast('/')}."
                                                }.onFailure { err ->
                                                    statusBanner = "Hex search error: ${err.message}"
                                                }
                                                isBusy = false
                                            }
                                        }
                                    ) {
                                        Text("Find")
                                    }
                                }

                                if (hexMatches.isNotEmpty()) {
                                    hexMatches.take(8).forEach { m ->
                                        val hexOff = "0x${m.offset.toString(16).uppercase(Locale.US)}"
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.surfaceVariant,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    offsetInput = hexOff
                                                    offsetPreview = m
                                                }
                                        ) {
                                            Column(Modifier.padding(6.dp)) {
                                                Text(
                                                    text = "Offset $hexOff (tap to load)",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                                Text(
                                                    text = m.hexPreview,
                                                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                                                )
                                            }
                                        }
                                    }
                                }

                                // Offset + Inspect
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    OutlinedTextField(
                                        value = offsetInput,
                                        onValueChange = { offsetInput = it },
                                        label = { Text("File Offset (e.g. 0x1A4F20)") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    FilledTonalButton(
                                        enabled = !isBusy && selectedLibPath != null && offsetInput.isNotBlank(),
                                        onClick = {
                                            val libPath = selectedLibPath ?: return@FilledTonalButton
                                            val off = BinaryPatcherEngine.parseOffsetString(offsetInput)
                                            if (off == null) {
                                                statusBanner = "Invalid hex or decimal offset."
                                            } else {
                                                isBusy = true
                                                scope.launch {
                                                    runCatching {
                                                        BinaryPatcherEngine.readHexAtOffset(workingApk, libPath, off)
                                                    }.onSuccess { prev ->
                                                        offsetPreview = prev
                                                    }.onFailure { err ->
                                                        statusBanner = "Read error: ${err.message}"
                                                    }
                                                    isBusy = false
                                                }
                                            }
                                        }
                                    ) {
                                        Text("Read")
                                    }
                                }

                                offsetPreview?.let { prev ->
                                    Text(
                                        text = "Current @ 0x${prev.offset.toString(16).uppercase(Locale.US)}: ${prev.hexPreview}",
                                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                                        color = Color(0xFFFF7EB6)
                                    )
                                }

                                Text(
                                    text = "ARM64 Assembly Presets:",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(Arm64PatchPreset.entries, key = { it.name }) { preset ->
                                        FilterChip(
                                            selected = replacementHex.equals(preset.hexBytes, ignoreCase = true),
                                            onClick = { replacementHex = preset.hexBytes },
                                            label = { Text(preset.label) }
                                        )
                                    }
                                }
                                Arm64PatchPreset.entries.firstOrNull {
                                    it.hexBytes.equals(replacementHex, ignoreCase = true)
                                }?.let { matchedPreset ->
                                    Text(
                                        text = matchedPreset.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                OutlinedTextField(
                                    value = replacementHex,
                                    onValueChange = { replacementHex = it },
                                    label = { Text("Replacement Hex Bytes") },
                                    singleLine = true,
                                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                                    modifier = Modifier.fillMaxWidth()
                                )

                                Button(
                                    enabled = !isBusy && selectedLibPath != null && offsetInput.isNotBlank() && replacementHex.isNotBlank(),
                                    onClick = {
                                        val libPath = selectedLibPath ?: return@Button
                                        val off = BinaryPatcherEngine.parseOffsetString(offsetInput)
                                        if (off == null) {
                                            statusBanner = "Invalid hex or decimal offset."
                                        } else {
                                            isBusy = true
                                            scope.launch {
                                                runCatching {
                                                    BinaryPatcherEngine.patchNativeLibAtOffsetAndSign(
                                                        context = context,
                                                        inputApk = workingApk,
                                                        libZipPath = libPath,
                                                        offset = off,
                                                        replacementHex = replacementHex
                                                    ) { msg -> statusBanner = msg }
                                                }.onSuccess { updated ->
                                                    onWorkingApkUpdated(updated)
                                                    offsetPreview = BinaryPatcherEngine.readHexAtOffset(updated, libPath, off)
                                                    statusBanner = "Patched ${libPath.substringAfterLast('/')} & signed APK!"
                                                }.onFailure { err ->
                                                    statusBanner = "Patch failed: ${err.message}"
                                                }
                                                isBusy = false
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Patch .so Bytes & Sign APK")
                                }
                            }
                        }

                        3 -> {
                            // ACTIVITIES / HIDDEN DEBUG LAUNCHER TAB
                            Text(
                                text = "Declared Activities (${info.activities.size}) — launch exported or debug screens via Shizuku (`am start`).",
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (info.activities.isEmpty()) {
                                Text("No activities found in manifest.", style = MaterialTheme.typography.labelSmall)
                            } else {
                                info.activities.take(40).forEach { actName ->
                                    val isDebugLike = actName.contains("debug", true) ||
                                        actName.contains("dev", true) ||
                                        actName.contains("test", true) ||
                                        actName.contains("internal", true) ||
                                        actName.contains("cheat", true)
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(Modifier.weight(1f).padding(end = 6.dp)) {
                                                Text(
                                                    text = actName.substringAfterLast('.'),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isDebugLike) Color(0xFFFF7EB6) else MaterialTheme.colorScheme.onSurface
                                                )
                                                Text(
                                                    text = actName,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            FilledTonalButton(
                                                enabled = shellService != null,
                                                onClick = {
                                                    val svc = shellService ?: return@FilledTonalButton
                                                    scope.launch {
                                                        val cmd = "am start -n ${info.packageName}/$actName"
                                                        val out = withContext(Dispatchers.IO) {
                                                            runCatching { svc.execShellCommand(cmd, "", 10) }
                                                                .getOrElse { "ERR: ${it.message}" }
                                                        }
                                                        statusBanner = out.lineSequence().firstOrNull { it.isNotBlank() } ?: "Sent start intent"
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                            ) {
                                                Text("Start", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val matchedInstalled = inspection?.let { info ->
                installedApps.firstOrNull { it.packageName == info.packageName }
            }
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (matchedInstalled != null) {
                    OutlinedButton(
                        onClick = { onUninstallOriginalApp(matchedInstalled) },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFF87171))
                    ) {
                        Text("1. Uninstall Original (${matchedInstalled.label})")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { onStandardInstall(workingApk) }) {
                        Text("Standard Install")
                    }
                    Button(
                        enabled = shellService != null,
                        onClick = { onInstallViaShizuku(workingApk) }
                    ) {
                        Text("Install (Shizuku)")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isBusy,
                onClick = onDismiss
            ) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun SigningKeystoreDialog(
    currentConfig: ApkDebugPatcher.CustomKeystoreConfig?,
    context: ComponentActivity,
    onConfigUpdated: (ApkDebugPatcher.CustomKeystoreConfig?) -> Unit,
    onDismiss: () -> Unit
) {
    var pickedUri by remember { mutableStateOf<Uri?>(null) }
    var pickedLabel by remember { mutableStateOf("") }
    var storePassword by remember { mutableStateOf("") }
    var keyAlias by remember { mutableStateOf("") }
    var keyPassword by remember { mutableStateOf("") }
    var statusError by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val ksPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pickedUri = uri
            pickedLabel = uri.lastPathSegment?.substringAfterLast('/') ?: "Selected keystore"
            statusError = null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("APK Signing Keystore")
                Text(
                    text = currentConfig?.let { "Active: Custom (${it.keystoreFileName} • alias: ${it.keyAlias})" }
                        ?: "Active: Built-in PocketMod Key (CN=PocketMod)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "PocketMod automatically signs every patched APK with v1 + v2 + v3 schemes. By default it uses its persistent built-in keystore so patched updates keep the exact same signature.",
                    style = MaterialTheme.typography.bodySmall
                )

                if (currentConfig != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF1A121D),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Custom Keystore Loaded",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFF7EB6)
                            )
                            Text(
                                text = "File: ${currentConfig.keystoreFileName} (${currentConfig.storeType}) • Alias: ${currentConfig.keyAlias}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFCBD5E1)
                            )
                            OutlinedButton(
                                onClick = {
                                    ApkDebugPatcher.clearCustomKeystore(context)
                                    onConfigUpdated(null)
                                    Toast.makeText(context, "Switched back to built-in PocketMod keystore", Toast.LENGTH_SHORT).show()
                                }
                            ) {
                                Text("Revert to Built-In PocketMod Key")
                            }
                        }
                    }
                }

                HorizontalDivider()

                Text(
                    text = "Import Custom .p12 / .jks Keystore (Optional)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )

                OutlinedButton(
                    onClick = { ksPicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (pickedLabel.isNotEmpty()) "Selected: $pickedLabel" else "Choose .p12 / .jks Keystore File...")
                }

                OutlinedTextField(
                    value = storePassword,
                    onValueChange = { storePassword = it },
                    label = { Text("Keystore Password") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = keyAlias,
                    onValueChange = { keyAlias = it },
                    label = { Text("Key Alias (leave blank for first key)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = keyPassword,
                    onValueChange = { keyPassword = it },
                    label = { Text("Key Password (leave blank if same)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                statusError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFF87171)
                    )
                }

                Button(
                    enabled = pickedUri != null && !isSaving,
                    onClick = {
                        val uri = pickedUri ?: return@Button
                        isSaving = true
                        statusError = null
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                ApkDebugPatcher.saveCustomKeystore(
                                    context = context,
                                    keystoreUri = uri,
                                    storePassword = storePassword,
                                    keyAliasInput = keyAlias,
                                    keyPasswordInput = keyPassword
                                )
                            }
                            isSaving = false
                            res.onSuccess { savedCfg ->
                                onConfigUpdated(savedCfg)
                                pickedUri = null
                                pickedLabel = ""
                                Toast.makeText(context, "Saved custom signing key (${savedCfg.keyAlias})!", Toast.LENGTH_SHORT).show()
                            }.onFailure { err ->
                                statusError = err.message ?: "Invalid keystore"
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isSaving) "Validating Keystore..." else "Save & Activate Custom Key")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        }
    )
}

@Composable
private fun ToolsHubScreen(
    allApps: List<InstalledApp>,
    debuggableApps: List<InstalledApp>,
    usageSnapshot: SystemUsageSnapshot?,
    isLoadingUsage: Boolean,
    usageStatusMsg: String,
    selectedPkg: String?,
    onSelectPkg: (String?) -> Unit,
    command: String,
    onCommandChanged: (String) -> Unit,
    searchTerm: String,
    onSearchTermChanged: (String) -> Unit,
    runInsideApp: Boolean,
    onRunInsideAppChanged: (Boolean) -> Unit,
    output: String,
    onOutputChanged: (String) -> Unit,
    meta: ShellRunMeta,
    onMetaChanged: (ShellRunMeta) -> Unit,
    shizukuStatus: String,
    shellService: IModShellService?,
    onRequestShizuku: () -> Unit,
    onRefreshUsage: () -> Unit,
    onOpenGamePlaytime: (InstalledApp) -> Unit,
    onResetPackageUsage: (String, String) -> Unit,
    onLaunchPkg: (String) -> Unit,
    aiViewModel: PocketModAiViewModel,
    context: ComponentActivity
) {
    var toolSubTab by remember { mutableIntStateOf(0) }

    Column(Modifier.fillMaxSize()) {
        var showToolsAppMaker by remember { mutableStateOf(false) }
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            item(key = "subtab_playtime") {
                FilterChip(
                    selected = toolSubTab == 0,
                    onClick = { toolSubTab = 0 },
                    label = { Text("Playtime Editor") }
                )
            }
            item(key = "subtab_shell") {
                FilterChip(
                    selected = toolSubTab == 1,
                    onClick = { toolSubTab = 1 },
                    label = { Text(">_ Shell & SQLite") }
                )
            }
            item(key = "subtab_gemini") {
                FilterChip(
                    selected = toolSubTab == 2,
                    onClick = { toolSubTab = 2 },
                    label = { Text("Gemini AI") }
                )
            }
            item(key = "tools_app_maker") {
                FilledTonalButton(
                    onClick = { showToolsAppMaker = true },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("+ App Maker", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (showToolsAppMaker) {
            CreateAppMakerDialog(
                context = context,
                shellService = shellService,
                onDismiss = { showToolsAppMaker = false },
                onBuiltApkReady = { builtApk ->
                    showToolsAppMaker = false
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", builtApk)
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(intent) }
                }
            )
        }

        when (toolSubTab) {
            0 -> PlaytimeScreen(
                allApps = allApps,
                debuggableApps = debuggableApps,
                usageSnapshot = usageSnapshot,
                isLoadingUsage = isLoadingUsage,
                usageStatusMsg = usageStatusMsg,
                shizukuStatus = shizukuStatus,
                shellService = shellService,
                onRequestShizuku = onRequestShizuku,
                onRefreshUsage = onRefreshUsage,
                onOpenGamePlaytime = onOpenGamePlaytime,
                onResetPackageUsage = onResetPackageUsage
            )
            1 -> ShellTerminalScreen(
                allApps = allApps,
                debuggableApps = debuggableApps,
                selectedPkg = selectedPkg,
                onSelectPkg = onSelectPkg,
                command = command,
                onCommandChanged = onCommandChanged,
                searchTerm = searchTerm,
                onSearchTermChanged = onSearchTermChanged,
                runInsideApp = runInsideApp,
                onRunInsideAppChanged = onRunInsideAppChanged,
                output = output,
                onOutputChanged = onOutputChanged,
                meta = meta,
                onMetaChanged = onMetaChanged,
                shizukuStatus = shizukuStatus,
                shellService = shellService,
                onRequestShizuku = onRequestShizuku,
                onLaunchPkg = onLaunchPkg,
                context = context
            )
            else -> AiAssistantScreen(
                viewModel = aiViewModel,
                activePkg = selectedPkg
            )
        }
    }
}

@Composable
private fun CreateAppMakerDialog(
    context: ComponentActivity,
    shellService: IModShellService?,
    onDismiss: () -> Unit,
    onBuiltApkReady: (File) -> Unit
) {
    var selectedPreset by remember { mutableStateOf(AppTemplatePreset.CUSTOM_IDEA) }
    var appName by remember { mutableStateOf(AppTemplatePreset.CUSTOM_IDEA.defaultAppName) }
    var packageName by remember { mutableStateOf("") }
    var featurePrompt by remember { mutableStateOf(AppTemplatePreset.CUSTOM_IDEA.defaultPrompt) }

    var savedCreds by remember { mutableStateOf(SelfBuildAppEngine.loadCredentials(context)) }
    var geminiKey by remember { mutableStateOf(savedCreds.geminiApiKey) }
    var selectedModelId by remember { mutableStateOf(savedCreds.geminiModelId) }
    var liveFetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var isFetchingModels by remember { mutableStateOf(false) }
    var ghToken by remember { mutableStateOf(savedCreds.githubToken) }
    var ghOwner by remember { mutableStateOf(savedCreds.githubOwner) }
    var ghRepo by remember { mutableStateOf(savedCreds.githubRepo) }
    var showCloudConfig by remember { mutableStateOf(false) }
    var updatePrompt by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    var generatedProject by remember { mutableStateOf<BuiltProjectResult?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    var pendingSaveZip by remember { mutableStateOf<File?>(null) }

    val saveZipToDownloadsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { destUri ->
        val srcFile = pendingSaveZip
        if (destUri != null && srcFile != null && srcFile.exists()) {
            runCatching {
                context.contentResolver.openOutputStream(destUri)?.use { out ->
                    srcFile.inputStream().use { input -> input.copyTo(out) }
                }
            }.onSuccess {
                Toast.makeText(context, "Saved ${srcFile.name} to your folder!", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "Save error: ${err.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun shareZipFile(file: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(sendIntent, "Save or Share ${file.name}"))
        }.onFailure { err ->
            Toast.makeText(context, "Share error: ${err.message}", Toast.LENGTH_SHORT).show()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = {
            Column {
                Text("PocketMod App Maker")
                Text(
                    text = "Build standalone Android APKs directly from your phone",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "1. Choose a Template or Custom Idea",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )

                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(AppTemplatePreset.entries, key = { it.id }) { preset ->
                        FilterChip(
                            selected = selectedPreset == preset,
                            onClick = {
                                selectedPreset = preset
                                appName = preset.defaultAppName
                                featurePrompt = preset.defaultPrompt
                                generatedProject = null
                            },
                            label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                Text(
                    text = selectedPreset.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = appName,
                    onValueChange = { appName = it },
                    label = { Text("App Name (shown on home screen)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = packageName,
                    onValueChange = { packageName = it },
                    label = { Text("Package Name (optional, e.g. com.me.myapp)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = featurePrompt,
                    onValueChange = { featurePrompt = it },
                    label = {
                        Text(
                            if (selectedPreset == AppTemplatePreset.WEB_WRAPPER) "Website URL (https://...)"
                            else "Describe what you want your app to do"
                        )
                    },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showCloudConfig = !showCloudConfig }
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "AI Model & GitHub Auto-Builder Keys",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Active model: $selectedModelId",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = if (showCloudConfig) "▼" else "▶",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = "Add your free Gemini API key for custom AI-coded apps, and/or GitHub token + repo to compile the APK automatically without leaving PocketMod.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (showCloudConfig) {
                            OutlinedTextField(
                                value = geminiKey,
                                onValueChange = { geminiKey = it },
                                label = { Text("Gemini API Key (AIza... optional)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Text(
                                text = "Choose Gemini Model:",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )

                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(GeminiModelOption.entries, key = { it.modelId }) { opt ->
                                    FilterChip(
                                        selected = selectedModelId == opt.modelId,
                                        onClick = { selectedModelId = opt.modelId },
                                        label = { Text("${opt.label} (${opt.badge})", style = MaterialTheme.typography.labelSmall) }
                                    )
                                }
                            }

                            GeminiModelOption.entries.firstOrNull { it.modelId == selectedModelId }?.let { matchedOpt ->
                                Text(
                                    text = matchedOpt.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            if (liveFetchedModels.isNotEmpty()) {
                                Text(
                                    text = "Live Models from Your API Key:",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(liveFetchedModels, key = { it }) { mId ->
                                        FilterChip(
                                            selected = selectedModelId == mId,
                                            onClick = { selectedModelId = mId },
                                            label = { Text(mId, style = MaterialTheme.typography.labelSmall) }
                                        )
                                    }
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedTextField(
                                    value = selectedModelId,
                                    onValueChange = { selectedModelId = it },
                                    label = { Text("Model ID (or pick above)") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                FilledTonalButton(
                                    enabled = geminiKey.isNotBlank() && !isFetchingModels,
                                    onClick = {
                                        isFetchingModels = true
                                        scope.launch {
                                            runCatching {
                                                SelfBuildAppEngine.fetchAvailableGeminiModels(geminiKey)
                                            }.onSuccess { fetched ->
                                                liveFetchedModels = fetched
                                                Toast.makeText(context, "Loaded ${fetched.size} live Gemini models!", Toast.LENGTH_SHORT).show()
                                            }.onFailure { err ->
                                                Toast.makeText(context, err.message ?: "Model list error", Toast.LENGTH_SHORT).show()
                                            }
                                            isFetchingModels = false
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(if (isFetchingModels) "..." else "Fetch Live", style = MaterialTheme.typography.labelSmall)
                                }
                            }

                            OutlinedTextField(
                                value = ghToken,
                                onValueChange = { ghToken = it },
                                label = { Text("GitHub Personal Access Token (repo + workflow)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(
                                    value = ghOwner,
                                    onValueChange = { ghOwner = it },
                                    label = { Text("GitHub Username") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = ghRepo,
                                    onValueChange = { ghRepo = it },
                                    label = { Text("Repo Name") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            FilledTonalButton(
                                onClick = {
                                    val updated = AppBuilderCredentials(
                                        geminiApiKey = geminiKey,
                                        geminiModelId = selectedModelId,
                                        githubToken = ghToken,
                                        githubOwner = ghOwner,
                                        githubRepo = ghRepo
                                    )
                                    SelfBuildAppEngine.saveCredentials(context, updated)
                                    savedCreds = updated
                                    Toast.makeText(context, "Saved App Maker keys & model ($selectedModelId)!", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Save Keys & Model Locally")
                            }
                        }
                    }
                }

                Button(
                    enabled = !isBusy && appName.isNotBlank(),
                    onClick = {
                        isBusy = true
                        errorText = null
                        statusText = "Generating Android project..."
                        val currentCreds = AppBuilderCredentials(geminiKey, selectedModelId, ghToken, ghOwner, ghRepo)
                        SelfBuildAppEngine.saveCredentials(context, currentCreds)
                        savedCreds = currentCreds

                        PocketModWorkManager.launchTrackedTask(
                            context = context,
                            title = "Generating ${appName.trim()}",
                            initialDetail = "Creating Kotlin + Jetpack Compose project...",
                            trackForCancel = false
                        ) { updateProgress ->
                            try {
                                val res = SelfBuildAppEngine.generateAndroidProjectZip(
                                    context = context,
                                    appNameInput = appName,
                                    packageInput = packageName,
                                    preset = selectedPreset,
                                    featureSpec = featurePrompt,
                                    geminiApiKey = geminiKey,
                                    geminiModelId = selectedModelId
                                ) { msg ->
                                    androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                                        statusText = msg
                                    }
                                    updateProgress(msg)
                                }
                                withContext(Dispatchers.Main) {
                                    generatedProject = res
                                    statusText = res.summary
                                    isBusy = false
                                }
                                res.summary
                            } catch (err: Throwable) {
                                val msg = err.message ?: "Generation failed"
                                withContext(Dispatchers.Main) {
                                    errorText = msg
                                    statusText = null
                                    isBusy = false
                                }
                                "Error: $msg"
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isBusy) "Working..." else "Step 2: Generate App Project")
                }

                generatedProject?.let { built ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Project Ready: ${built.zipFile.name}",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = "Package: ${built.packageName} • Export or build your APK directly below:",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            OutlinedTextField(
                                value = updatePrompt,
                                onValueChange = { updatePrompt = it },
                                label = { Text("Instruct updates to this app (AI edit)") },
                                placeholder = { Text("e.g., Add a neon glow slider, dark blue theme, or speed control...") },
                                minLines = 2,
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth()
                            )
                            FilledTonalButton(
                                enabled = !isBusy && updatePrompt.isNotBlank() && geminiKey.isNotBlank(),
                                onClick = {
                                    isBusy = true
                                    errorText = null
                                    statusText = "Updating ${built.appName} with $selectedModelId..."
                                    val instructionToRun = updatePrompt.trim()
                                    val currentCreds = AppBuilderCredentials(geminiKey, selectedModelId, ghToken, ghOwner, ghRepo)
                                    SelfBuildAppEngine.saveCredentials(context, currentCreds)
                                    savedCreds = currentCreds
                                    PocketModWorkManager.launchTrackedTask(
                                        context = context,
                                        title = "Updating ${built.appName}",
                                        initialDetail = "Applying instructions via $selectedModelId...",
                                        trackForCancel = false
                                    ) { updateProgress ->
                                        try {
                                            val updatedRes = SelfBuildAppEngine.updateExistingProjectZip(
                                                context = context,
                                                existingProject = built,
                                                updateInstruction = instructionToRun,
                                                geminiApiKey = geminiKey,
                                                geminiModelId = selectedModelId
                                            ) { msg ->
                                                androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                                                    statusText = msg
                                                }
                                                updateProgress(msg)
                                            }
                                            withContext(Dispatchers.Main) {
                                                generatedProject = updatedRes
                                                updatePrompt = ""
                                                statusText = updatedRes.summary
                                                isBusy = false
                                            }
                                            updatedRes.summary
                                        } catch (err: Throwable) {
                                            val msg = err.message ?: "App update failed"
                                            withContext(Dispatchers.Main) {
                                                errorText = msg
                                                statusText = null
                                                isBusy = false
                                            }
                                            "Update error: $msg"
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    if (geminiKey.isBlank()) "Add Gemini Key Above to Edit Apps"
                                    else "Apply Update with $selectedModelId"
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    enabled = !isBusy,
                                    onClick = {
                                        pendingSaveZip = built.zipFile
                                        saveZipToDownloadsLauncher.launch(built.zipFile.name)
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Save ZIP File", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    enabled = !isBusy,
                                    onClick = { shareZipFile(built.zipFile) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Share ZIP", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Button(
                                enabled = !isBusy && ghToken.isNotBlank() && ghOwner.isNotBlank() && ghRepo.isNotBlank(),
                                onClick = {
                                    isBusy = true
                                    errorText = null
                                    statusText = "Pushing to GitHub Actions..."
                                    val credsToUse = AppBuilderCredentials(geminiKey, selectedModelId, ghToken, ghOwner, ghRepo)
                                    PocketModWorkManager.launchTrackedTask(
                                        context = context,
                                        title = "Building ${built.appName} APK",
                                        initialDetail = "Pushing to GitHub & compiling APK...",
                                        trackForCancel = false
                                    ) { updateProgress ->
                                        try {
                                            val apkFile = SelfBuildAppEngine.pushAndBuildOnGitHub(
                                                context = context,
                                                projectZip = built.zipFile,
                                                creds = credsToUse
                                            ) { msg ->
                                                androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                                                    statusText = msg
                                                }
                                                updateProgress(msg)
                                            }
                                            withContext(Dispatchers.Main) {
                                                isBusy = false
                                                onBuiltApkReady(apkFile)
                                            }
                                            "Built ${apkFile.name}"
                                        } catch (err: Throwable) {
                                            val msg = err.message ?: "Cloud build failed"
                                            withContext(Dispatchers.Main) {
                                                errorText = msg
                                                statusText = null
                                                isBusy = false
                                            }
                                            "Build error: $msg"
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    if (ghToken.isNotBlank() && ghOwner.isNotBlank() && ghRepo.isNotBlank())
                                        "Step 3: Build & Install APK via GitHub"
                                    else
                                        "Add GitHub Keys Above to Auto-Build APK"
                                )
                            }
                        }
                    }
                }

                statusText?.let { st ->
                    Text(st, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
                errorText?.let { err ->
                    Text(err, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }

                if (isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !isBusy, onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun DownloadApkDialog(
    context: ComponentActivity,
    onDismiss: () -> Unit,
    onApkDownloaded: (File) -> Unit
) {
    var urlText by remember { mutableStateOf("") }
    var searchAppQuery by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var isDownloading by remember { mutableStateOf(false) }

    fun openBrowserUrl(targetUrl: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure { err ->
            Toast.makeText(context, "Could not open browser: ${err.message}", Toast.LENGTH_SHORT).show()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isDownloading) onDismiss() },
        title = {
            Column {
                Text("Download APK / XAPK")
                Text(
                    text = "Download directly into PocketMod's Mod Studio workspace",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "1. Paste a direct .apk, .apks, or .xapk download URL below and PocketMod will download it, merge any split APKs, and open it in Mod Studio.",
                    style = MaterialTheme.typography.bodySmall
                )

                OutlinedTextField(
                    value = urlText,
                    onValueChange = {
                        urlText = it
                        errorText = null
                    },
                    label = { Text("Direct .apk / .xapk URL (https://...)") },
                    singleLine = true,
                    trailingIcon = {
                        TextButton(
                            onClick = {
                                val clip = readFromClipboard(context)
                                if (!clip.isNullOrBlank()) {
                                    urlText = clip.trim()
                                    errorText = null
                                }
                            }
                        ) {
                            Text("Paste")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    enabled = urlText.isNotBlank() && !isDownloading,
                    onClick = {
                        isDownloading = true
                        errorText = null
                        statusText = "Starting download..."
                        PocketModWorkManager.launchTrackedTask(
                            context = context,
                            title = "Downloading APK",
                            initialDetail = "Connecting...",
                            trackForCancel = false
                        ) { updateProgress ->
                            try {
                                val file = BinaryPatcherEngine.downloadWorkingApkFromUrl(
                                    context = context,
                                    rawUrl = urlText
                                ) { msg ->
                                    androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                                        statusText = msg
                                    }
                                    updateProgress(msg)
                                }
                                withContext(Dispatchers.Main) {
                                    isDownloading = false
                                    onApkDownloaded(file)
                                }
                                "Downloaded ${file.name}"
                            } catch (err: Throwable) {
                                val msg = err.message ?: "Download failed"
                                withContext(Dispatchers.Main) {
                                    isDownloading = false
                                    errorText = msg
                                    statusText = null
                                }
                                "Download error: $msg"
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isDownloading) "Downloading in Background..." else "Download & Open in Mod Studio")
                }

                statusText?.let { st ->
                    Text(st, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
                errorText?.let { err ->
                    Text(err, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }

                if (isDownloading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                HorizontalDivider()

                Text(
                    text = "2. Search Trusted APK Repositories",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Search an app name below to open APKMirror, APKPure, or F-Droid, copy the direct download link (or download the file), and import it here.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = searchAppQuery,
                    onValueChange = { searchAppQuery = it },
                    label = { Text("App or game name to search") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val encodedQ = Uri.encode(searchAppQuery.trim())
                    FilledTonalButton(
                        onClick = {
                            val target = if (encodedQ.isEmpty()) "https://www.apkmirror.com/"
                            else "https://www.apkmirror.com/?post_type=app_release&searchtype=apk&s=$encodedQ"
                            openBrowserUrl(target)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("APKMirror", style = MaterialTheme.typography.labelSmall)
                    }
                    FilledTonalButton(
                        onClick = {
                            val target = if (encodedQ.isEmpty()) "https://apkpure.com/"
                            else "https://apkpure.com/search?q=$encodedQ"
                            openBrowserUrl(target)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("APKPure", style = MaterialTheme.typography.labelSmall)
                    }
                    FilledTonalButton(
                        onClick = {
                            val target = if (encodedQ.isEmpty()) "https://f-droid.org/packages/"
                            else "https://search.f-droid.org/?q=$encodedQ"
                            openBrowserUrl(target)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("F-Droid", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !isDownloading, onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun InfoSectionBox(
    title: String,
    body: String
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Int = 18,
    tintColor: Color = Color(0xFF1D1120),
    accentHighlight: Color = Color(0xFFFF7EB6),
    glassAlpha: Float = 0.72f,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius.dp)
    val rimBrush = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.36f * glassAlpha),
            accentHighlight.copy(alpha = 0.28f * glassAlpha),
            Color.White.copy(alpha = 0.08f)
        )
    )
    val bodyBrush = Brush.verticalGradient(
        colors = listOf(
            tintColor.copy(alpha = (0.78f * glassAlpha).coerceIn(0.32f, 0.90f)),
            Color(0xFF0B070E).copy(alpha = (0.88f * glassAlpha).coerceIn(0.45f, 0.95f))
        )
    )
    val clickableMod = if (onClick != null) modifier.clickable(onClick = onClick) else modifier
    Box(
        modifier = clickableMod
            .clip(shape)
            .background(bodyBrush)
            .border(BorderStroke(1.dp, rimBrush), shape)
    ) {
        Column(content = content)
    }
}

@Composable
private fun BadgePill(
    text: String,
    containerColor: Color,
    contentColor: Color
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = containerColor
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

private fun categoryBadgeColor(isGameplay: Boolean): Color {
    return if (isGameplay) Color(0xFFBE185D) else Color(0xFF5A4E68)
}

private fun riskBadgeColor(risk: RiskLevel): Color {
    return when (risk) {
        RiskLevel.LOW -> Color(0xFF246A46)
        RiskLevel.MEDIUM -> Color(0xFF8A6216)
        RiskLevel.HIGH -> Color(0xFF8C2D2D)
    }
}

private fun protectionBadgeColor(level: ProtectionLevel): Color {
    return when (level) {
        ProtectionLevel.NONE -> Color(0xFF246A46)
        ProtectionLevel.SCANNING -> Color(0xFF4F5D75)
        ProtectionLevel.PAIRIP_LICENSE -> Color(0xFF8A6216)
        ProtectionLevel.PAIRIP_NATIVE -> Color(0xFF8C2D2D)
    }
}


