package com.pocketmod.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

@Immutable
data class ShellRunMeta(
    val exitCode: Int? = null,
    val elapsedMs: Long = 0L,
    val lastCommand: String = "",
    val ranInsideApp: Boolean = false
)

@Immutable
private data class ShellPreset(
    val id: String,
    val label: String,
    val description: String,
    val autoRun: Boolean,
    val needsRunAs: Boolean,
    val buildCommand: (pkg: String, term: String) -> String
)

object ShellHistoryStore {
    private const val PREF_NAME = "pocketmod_shell_prefs"
    private const val KEY_HISTORY = "cmd_history_json"
    private const val MAX_ITEMS = 25

    fun load(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i)
                    if (item.isNotBlank()) add(item)
                }
            }
        }.getOrDefault(emptyList())
    }

    fun record(context: Context, command: String): List<String> {
        val clean = command.trim()
        if (clean.isEmpty()) return load(context)
        val updated = (listOf(clean) + load(context).filterNot { it == clean }).take(MAX_ITEMS)
        val arr = JSONArray()
        updated.forEach { arr.put(it) }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_HISTORY, arr.toString())
            .apply()
        return updated
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .remove(KEY_HISTORY)
            .apply()
    }
}

private fun escapeSingleQuotesForSh(raw: String): String {
    return raw.replace("'", "'\"'\"'")
}

private fun parseShellResult(raw: String): Pair<Int, String> {
    if (raw.startsWith("EXIT:")) {
        val nl = raw.indexOf('\n')
        if (nl > 5) {
            val code = raw.substring(5, nl).trim().toIntOrNull() ?: -1
            val body = raw.substring(nl + 1)
            return code to body
        }
    }
    return 0 to raw
}

private fun shellCopyText(context: Context, label: String, text: String, toast: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
}

private fun shellPasteText(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

@Composable
fun ShellTerminalScreen(
    allApps: List<InstalledApp>,
    debuggableApps: List<InstalledApp>,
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
    onLaunchPkg: (String) -> Unit,
    context: Context
) {
    var isRunning by remember { mutableStateOf(false) }
    var outputFilter by remember { mutableStateOf("") }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showAppPickerDialog by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(ShellHistoryStore.load(context)) }
    val scope = rememberCoroutineScope()

    val selectedApp = remember(allApps, selectedPkg) {
        allApps.firstOrNull { it.packageName == selectedPkg }
    }
    val activePkg = selectedApp?.packageName ?: selectedPkg.orEmpty()
    val canRunAs = selectedApp?.isDebuggable == true

    // If user switches to a non-debuggable app, automatically flip back to UID 2000 Shell mode
    LaunchedEffect(selectedPkg, canRunAs) {
        if (runInsideApp && !canRunAs) {
            onRunInsideAppChanged(false)
        }
    }

    val executeCommand: (String, Boolean) -> Unit = { cmdToRun, insideApp ->
        val svc = shellService
        val cleanCmd = cmdToRun.trim()
        if (svc == null) {
            onOutputChanged("Shizuku is not connected. Tap Connect first.")
        } else if (cleanCmd.isNotEmpty()) {
            val useRunAsPkg = if (insideApp && activePkg.isNotEmpty()) activePkg else ""
            history = ShellHistoryStore.record(context, cleanCmd)
            scope.launch {
                isRunning = true
                onOutputChanged("Running${if (useRunAsPkg.isNotEmpty()) " inside $useRunAsPkg" else " as shell (UID 2000)"}...\n$ $cleanCmd")
                val startMs = SystemClock.elapsedRealtime()
                val raw = withContext(Dispatchers.IO) {
                    runCatching {
                        svc.execShellCommand(cleanCmd, useRunAsPkg, 30)
                    }.getOrElse { err ->
                        "EXIT:-1\nException: ${err.message}"
                    }
                }
                val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                val (code, body) = parseShellResult(raw)
                onMetaChanged(
                    ShellRunMeta(
                        exitCode = code,
                        elapsedMs = elapsed,
                        lastCommand = cleanCmd,
                        ranInsideApp = useRunAsPkg.isNotEmpty()
                    )
                )
                onOutputChanged(body.ifBlank { "(Command completed with no output — exit $code)" })
                isRunning = false
            }
        }
    }

    // 1-tap aShell value-hunting presets (inspired by Block Blast / Unity / offline game modding)
    val presets = remember {
        listOf(
            ShellPreset(
                id = "grep_val",
                label = "Find Value",
                description = "Searches internal shared_prefs, files, databases AND /sdcard/Android/data for your Value/Keyword.",
                autoRun = true,
                needsRunAs = false,
                buildCommand = { pkg, term ->
                    val q = escapeSingleQuotesForSh(term.ifBlank { "score" })
                    if (pkg.isBlank()) {
                        "echo 'Select an app above first, then enter a number or keyword to search.'"
                    } else {
                        "echo '=== INTERNAL (/data/data/$pkg) ==='; " +
                            "run-as $pkg sh -c 'grep -rni \"$q\" shared_prefs files databases 2>/dev/null | head -n 120'; " +
                            "echo ''; echo '=== EXTERNAL (/sdcard/Android/data/$pkg/files) ==='; " +
                            "grep -rni '$q' /sdcard/Android/data/$pkg/files 2>/dev/null | head -n 80"
                    }
                }
            ),
            ShellPreset(
                id = "recent_files",
                label = "Changed Files",
                description = "Lists files modified in the last 5 minutes and newest-first files — play 1 move, tap this, see which save file changed!",
                autoRun = true,
                needsRunAs = false,
                buildCommand = { pkg, _ ->
                    if (pkg.isBlank()) {
                        "echo 'Select an app above first.'"
                    } else {
                        "echo '=== MODIFIED IN LAST 5 MIN (INTERNAL) ==='; " +
                            "run-as $pkg sh -c 'find shared_prefs files databases -maxdepth 4 -type f -mmin -5 2>/dev/null'; " +
                            "echo ''; echo '=== NEWEST INTERNAL FILES ==='; " +
                            "run-as $pkg sh -c 'ls -lt shared_prefs files databases 2>/dev/null | head -n 60'; " +
                            "echo ''; echo '=== NEWEST EXTERNAL FILES ==='; " +
                            "ls -lt /sdcard/Android/data/$pkg/files 2>/dev/null | head -n 40"
                    }
                }
            ),
            ShellPreset(
                id = "list_all",
                label = "List Saves",
                description = "Lists all files and byte sizes inside internal data and external Android/data.",
                autoRun = true,
                needsRunAs = false,
                buildCommand = { pkg, _ ->
                    if (pkg.isBlank()) {
                        "pm list packages -3 | sort"
                    } else {
                        "echo '=== INTERNAL FILES ($pkg) ==='; " +
                            "run-as $pkg sh -c 'find shared_prefs files databases -maxdepth 4 -type f -exec ls -la {} + 2>/dev/null | head -n 120'; " +
                            "echo ''; echo '=== EXTERNAL FILES (/sdcard/Android/data/$pkg/files) ==='; " +
                            "find /sdcard/Android/data/$pkg/files -maxdepth 4 -type f -exec ls -la {} + 2>/dev/null | head -n 80"
                    }
                }
            ),
            ShellPreset(
                id = "dump_xml",
                label = "Dump XMLs",
                description = "Prints non-SDK shared_prefs XML files so you can inspect every raw key & value.",
                autoRun = true,
                needsRunAs = false,
                buildCommand = { pkg, term ->
                    if (pkg.isBlank()) {
                        "echo 'Select a debuggable app above first.'"
                    } else if (term.isNotBlank()) {
                        val q = escapeSingleQuotesForSh(term)
                        "run-as $pkg sh -c 'for f in shared_prefs/*.xml; do " +
                            "case \"\$f\" in *google*|*firebase*|*admob*|*applovin*|*ironsource*|*vungle*|*mbridge*|*pangle*|*facebook*) continue;; esac; " +
                            "grep -ni \"$q\" \"\$f\" 2>/dev/null | sed \"s|^|\$f: |\"; done'"
                    } else {
                        "run-as $pkg sh -c 'for f in shared_prefs/*.xml; do " +
                            "case \"\$f\" in *google*|*firebase*|*admob*|*applovin*|*ironsource*|*vungle*|*mbridge*|*pangle*|*facebook*) continue;; esac; " +
                            "echo \"--- \$f ---\"; cat \"\$f\"; echo \"\"; done'"
                    }
                }
            ),
            ShellPreset(
                id = "binary_strings",
                label = "Binary Strings",
                description = "Extracts readable strings from .dat/.sav/.db/.bin save files and filters by your Value/Keyword.",
                autoRun = true,
                needsRunAs = false,
                buildCommand = { pkg, term ->
                    val q = escapeSingleQuotesForSh(term.ifBlank { "level" })
                    if (pkg.isBlank()) {
                        "echo 'Select an app above first.'"
                    } else {
                        "run-as $pkg sh -c 'for f in \$(find files databases -maxdepth 4 -type f 2>/dev/null); do " +
                            "res=\$(tr -cd \"[:print:]\\n\" < \"\$f\" 2>/dev/null | grep -i \"$q\" | head -n 15); " +
                            "if [ -n \"\$res\" ]; then echo \"=== \$f ===\"; echo \"\$res\"; fi; done'"
                    }
                }
            ),
            ShellPreset(
                id = "check_dbs",
                label = "SQLite DBs",
                description = "Lists SQLite databases and tables/strings inside them.",
                autoRun = true,
                needsRunAs = false,
                buildCommand = { pkg, _ ->
                    if (pkg.isBlank()) {
                        "echo 'Select an app above first.'"
                    } else {
                        "run-as $pkg sh -c 'ls -la databases 2>/dev/null; " +
                            "for db in databases/*.db databases/*.sqlite databases/*.sqlite3 files/*.db; do " +
                            "[ -f \"\$db\" ] || continue; echo \"=== \$db ===\"; " +
                            "if command -v sqlite3 >/dev/null 2>&1; then sqlite3 \"\$db\" \".tables\"; " +
                            "else tr -cd \"[:print:]\\n\" < \"\$db\" | grep -E \"CREATE TABLE\" | head -n 30; fi; done'"
                    }
                }
            ),
            ShellPreset(
                id = "ext_data",
                label = "Android/data",
                description = "Inspects /sdcard/Android/data/<pkg>/files directly as UID 2000 (works even without debuggable patching!).",
                autoRun = true,
                needsRunAs = false,
                buildCommand = { pkg, term ->
                    if (pkg.isBlank()) {
                        "ls -la /sdcard/Android/data | head -n 60"
                    } else if (term.isNotBlank()) {
                        val q = escapeSingleQuotesForSh(term)
                        "grep -rni '$q' /sdcard/Android/data/$pkg/files 2>/dev/null | head -n 100"
                    } else {
                        "find /sdcard/Android/data/$pkg/files -maxdepth 4 -type f -exec ls -la {} + 2>/dev/null | head -n 100"
                    }
                }
            ),
            ShellPreset(
                id = "sed_template",
                label = "sed Replace",
                description = "Pre-fills a force-stop + sed replace template in the command box for you to customize before running.",
                autoRun = false,
                needsRunAs = false,
                buildCommand = { pkg, term ->
                    val oldVal = term.ifBlank { "OLD_VALUE" }
                    val target = pkg.ifBlank { "com.example.game" }
                    "am force-stop $target && run-as $target sh -c 'sed -i \"s/$oldVal/NEW_VALUE/g\" shared_prefs/FILE.xml && grep \"$oldVal\\|NEW_VALUE\" shared_prefs/FILE.xml'"
                }
            )
        )
    }

    val displayedOutput = remember(output, outputFilter) {
        val needle = outputFilter.trim()
        if (needle.isEmpty()) {
            output
        } else {
            val matched = output.lineSequence()
                .filter { it.contains(needle, ignoreCase = true) }
                .toList()
            if (matched.isEmpty()) {
                "(No output lines match \"$needle\")"
            } else {
                matched.joinToString("\n")
            }
        }
    }

    val outputLineCount = remember(displayedOutput) {
        if (displayedOutput.isEmpty()) 0 else displayedOutput.count { it == '\n' } + 1
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Shizuku status + quick Target App actions
        Card(Modifier.fillMaxWidth()) {
            Row(
                Modifier.padding(14.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = if (shellService != null) "aShell Ready (UID 2000)" else shizukuStatus,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (selectedApp != null) {
                            selectedApp.label
                        } else {
                            "No target app selected"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (shellService == null) {
                    Button(
                        onClick = onRequestShizuku,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("Connect") }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(
                            onClick = { showHelpDialog = true },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Guide")
                        }
                        if (activePkg.isNotEmpty()) {
                            FilledTonalButton(
                                onClick = { onLaunchPkg(activePkg) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Launch", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }

        // 2. Target App Selector chips (debuggable games + "Any App..." picker)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            item(key = "pick_any_app") {
                AssistChip(
                    onClick = { showAppPickerDialog = true },
                    label = { Text("Pick App") },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            items(debuggableApps, key = { it.packageName }) { app ->
                FilterChip(
                    selected = selectedPkg == app.packageName,
                    onClick = { onSelectPkg(app.packageName) },
                    label = { Text(app.label) }
                )
            }
        }

        // 3. Mode Toggle (Raw Shell UID 2000 vs Inside App run-as) + Value/Keyword finder box
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            item(key = "mode_shell") {
                FilterChip(
                    selected = !runInsideApp,
                    onClick = { onRunInsideAppChanged(false) },
                    label = { Text("Shell") },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            item(key = "mode_run_as") {
                FilterChip(
                    selected = runInsideApp,
                    enabled = canRunAs,
                    onClick = { if (canRunAs) onRunInsideAppChanged(true) },
                    label = {
                        Text(if (canRunAs) "Inside App" else "run-as (locked)")
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            if (activePkg.isNotEmpty() && shellService != null) {
                item(key = "force_stop") {
                    AssistChip(
                        onClick = {
                            executeCommand("am force-stop $activePkg && echo 'Force-stopped $activePkg'", false)
                        },
                        label = { Text("Force Stop") },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }

        OutlinedTextField(
            value = searchTerm,
            onValueChange = onSearchTermChanged,
            label = { Text("Find value or keyword") },
            placeholder = { Text("e.g. 4200, coins, level") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        // 4. 1-Tap aShell Presets row
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(presets, key = { it.id }) { preset ->
                FilledTonalButton(
                    enabled = shellService != null && !isRunning,
                    onClick = {
                        val built = preset.buildCommand(activePkg, searchTerm.trim())
                        onRunInsideAppChanged(false)
                        onCommandChanged(built)
                        if (preset.autoRun) {
                            executeCommand(built, false)
                        } else {
                            Toast.makeText(context, "Template loaded — edit NEW_VALUE / FILE then tap Run", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(preset.label, style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        // 5. Raw Command Input (accepts any aShell / adb shell command)
        OutlinedTextField(
            value = command,
            onValueChange = onCommandChanged,
            label = {
                Text(
                    if (runInsideApp && activePkg.isNotEmpty()) {
                        "Command inside app"
                    } else {
                        "Shell command"
                    }
                )
            },
            placeholder = { Text("e.g. run-as <pkg> ls shared_prefs") },
            minLines = 2,
            maxLines = 4,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
            modifier = Modifier.fillMaxWidth()
        )

        // 6. Run / Stop + Clipboard + History toolbar
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            item(key = "run_or_stop") {
                if (isRunning) {
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C)),
                        modifier = Modifier.heightIn(min = 48.dp),
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                runCatching { shellService?.cancelActiveShell() }
                            }
                        }
                    ) {
                        Text("Stop")
                    }
                } else {
                    Button(
                        enabled = shellService != null && command.isNotBlank(),
                        modifier = Modifier.heightIn(min = 48.dp),
                        onClick = { executeCommand(command, runInsideApp) }
                    ) {
                        Text("Run")
                    }
                }
            }
            item(key = "paste_cmd") {
                AssistChip(
                    onClick = {
                        val clip = shellPasteText(context)
                        if (!clip.isNullOrBlank()) {
                            onCommandChanged(clip.trim())
                            Toast.makeText(context, "Pasted command", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                        }
                    },
                    label = { Text("Paste") },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            item(key = "copy_cmd") {
                AssistChip(
                    enabled = command.isNotBlank(),
                    onClick = { shellCopyText(context, "Shell Command", command, "Copied command") },
                    label = { Text("Copy Cmd") },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            item(key = "copy_out") {
                AssistChip(
                    enabled = displayedOutput.isNotBlank(),
                    onClick = { shellCopyText(context, "Shell Output", displayedOutput, "Copied output") },
                    label = { Text("Copy Out") },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            item(key = "history_btn") {
                AssistChip(
                    enabled = history.isNotEmpty(),
                    onClick = { showHistoryDialog = true },
                    label = { Text("History (${history.size})") },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            item(key = "clear_out") {
                AssistChip(
                    onClick = {
                        onOutputChanged("")
                        outputFilter = ""
                        onMetaChanged(ShellRunMeta())
                    },
                    label = { Text("Clear") },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        // 7. Terminal status header + live output filter
        if (output.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (meta.exitCode != null) {
                    val ok = meta.exitCode == 0
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (ok) Color(0xFF166534) else Color(0xFF991B1B)
                    ) {
                        Text(
                            text = "Exit ${meta.exitCode} • ${meta.elapsedMs}ms • ${outputLineCount}L",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                OutlinedTextField(
                    value = outputFilter,
                    onValueChange = { outputFilter = it },
                    placeholder = { Text("Filter output lines...", fontSize = 12.sp) },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 12.sp),
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 8. Scrollable Selectable Monospace Terminal Output
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xFF0B101B),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            val vScroll = rememberScrollState()
            val hScroll = rememberScrollState()
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(vScroll)
                    .horizontalScroll(hScroll)
                    .padding(10.dp)
            ) {
                SelectionContainer {
                    Text(
                        text = displayedOutput.ifEmpty {
                            "PocketMod aShell Terminal (Shizuku UID 2000)\n\n" +
                                "• Pick a game above, type a number or keyword (like your score or coins), and tap 'Find Value' or 'Changed Files'.\n" +
                                "• Or type/paste any ADB shell command (leading 'adb shell' is stripped automatically) and tap Run.\n" +
                                "• Toggle 'Inside App (run-as)' to run commands directly inside a patched game's private data folder."
                        },
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp
                        ),
                        color = if (displayedOutput.isEmpty()) Color(0xFF94A3B8) else Color(0xFFE2E8F0)
                    )
                }
            }
        }
    }

    // Command History Dialog
    if (showHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showHistoryDialog = false },
            title = { Text("Command History") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(history, key = { it }) { item ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onCommandChanged(item)
                                        showHistoryDialog = false
                                    }
                            ) {
                                Text(
                                    text = item,
                                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.5.sp),
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showHistoryDialog = false }) { Text("Close") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        ShellHistoryStore.clear(context)
                        history = emptyList()
                        showHistoryDialog = false
                    }
                ) {
                    Text("Clear History")
                }
            }
        )
    }

    // All-Apps Picker Dialog (for targeting any app including non-debuggable apps in /sdcard/Android/data)
    if (showAppPickerDialog) {
        var appQuery by remember { mutableStateOf("") }
        val filteredApps = remember(allApps, appQuery) {
            val base = if (appQuery.isBlank()) allApps else allApps.filter {
                it.label.contains(appQuery, ignoreCase = true) ||
                    it.packageName.contains(appQuery, ignoreCase = true)
            }
            base.sortedWith(
                compareByDescending<InstalledApp> { it.isDebuggable }
                    .thenByDescending { it.isGame }
                    .thenBy { it.label.lowercase() }
            )
        }
        AlertDialog(
            onDismissRequest = { showAppPickerDialog = false },
            title = { Text("Pick Target App for Shell") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = appQuery,
                        onValueChange = { appQuery = it },
                        label = { Text("Search installed apps") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (app.packageName == selectedPkg) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSelectPkg(app.packageName)
                                        showAppPickerDialog = false
                                    }
                            ) {
                                Column(Modifier.padding(10.dp)) {
                                    Text(
                                        text = app.label + if (app.isDebuggable) " • DEBUGGABLE" else "",
                                        fontWeight = FontWeight.SemiBold,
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
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAppPickerDialog = false }) { Text("Close") }
            }
        )
    }

    // Quick Value-Hunting Guide Dialog
    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text("aShell Value-Hunting Guide") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "How to find hidden game values fast (Block Blast / offline games workflow):",
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "1. Play 1 move or earn a specific score/coin count (e.g., 1450), then tap 'Force Stop' so the game flushes memory to disk.\n\n" +
                            "2. Type `1450` in the Value box and tap 'Find Value' — this greps both internal `/data/data/<pkg>` and external `/sdcard/Android/data/<pkg>/files`.\n\n" +
                            "3. If nothing shows up (encoded/binary save), tap 'Changed Files' right after playing 1 move to see which exact file was just modified.\n\n" +
                            "4. Tap 'Binary Strings' or 'SQLite DBs' to inspect readable keys inside `.dat`/`.sav`/`.db` files.\n\n" +
                            "5. Once you know the file & key, edit it in Tab 2 (Saves), or use 'sed Replace' / custom shell commands right here, then tap 'Launch'.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) { Text("Got it") }
            }
        )
    }
}
