package com.pocketmod.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

data class GuideStep(
    val title: String,
    val detail: String,
    val command: String? = null,
    val verification: String? = null
)

data class GuideSection(
    val id: String,
    val title: String,
    val summary: String,
    val steps: List<GuideStep>
)

private val defaultGuideSections = listOf(
    GuideSection(
        id = "shell_setup",
        title = "1. Shizuku & ADB Shell Setup",
        summary = "Start the shell service so PocketMod can read/write accessible save paths.",
        steps = listOf(
            GuideStep(
                title = "Connect over ADB (MuMu or PC)",
                detail = "Make sure USB Debugging (phone) or Local Connection (MuMu) is enabled, then connect:",
                command = "adb connect 127.0.0.1:16384\nadb -s 127.0.0.1:16384 get-state",
                verification = "Output should print: device"
            ),
            GuideStep(
                title = "Start Shizuku via ADB",
                detail = "If libshizuku.so isn't extracted under /data/app/, extract it to /data/local/tmp and run it:",
                command = """APK=$(pm path moe.shizuku.privileged.api | head -n1 | cut -d: -f2); unzip -o -j "${'}$'APK" 'lib/x86_64/libshizuku.so' -d /data/local/tmp && chmod 755 /data/local/tmp/libshizuku.so && /data/local/tmp/libshizuku.so""",
                verification = "Output ends with: shizuku_starter exit with 0. Open Shizuku and confirm it shows 'Running via ADB'."
            ),
            GuideStep(
                title = "Check your actual privilege level",
                detail = "ADB-mode Shizuku runs as uid=2000 (shell), NOT root (uid=0). Private /data/data paths require root or a debuggable app.",
                command = "id\nsu -c id",
                verification = "uid=2000(shell) = ADB shell only. uid=0(root) = full root access."
            ),
            GuideStep(
                title = "Authorize PocketMod",
                detail = "Open Shizuku -> Authorized applications -> toggle PocketMod ON.",
                verification = "PocketMod no longer displays a disconnected/unauthorized banner."
            )
        )
    ),
    GuideSection(
        id = "sqlite_editing",
        title = "2. SQLite Database Editing",
        summary = "Safely inspect, back up, edit, and verify .db / .sqlite game saves via shell.",
        steps = listOf(
            GuideStep(
                title = "Force-stop the game FIRST",
                detail = "Games keep SQLite connections open in memory. Editing while running can corrupt the DB or overwrite your changes.",
                command = "am force-stop <package.name>",
                verification = "Game is completely closed from Recents."
            ),
            GuideStep(
                title = "Locate the database and WAL files",
                detail = "SQLite often creates -wal and -shm companion files. Always check for all three:",
                command = "ls -la /data/data/<package.name>/databases/",
                verification = "Note the exact .db filename and whether .db-wal / .db-shm exist."
            ),
            GuideStep(
                title = "Make a backup before touching anything",
                detail = "Copy the database (and any -wal/-shm files) to a safe backup path:",
                command = "cp /data/data/<package.name>/databases/save.db /data/local/tmp/save.db.bak",
                verification = "Confirm save.db.bak exists and matches the original file size."
            ),
            GuideStep(
                title = "List tables and inspect the schema",
                detail = "Open the database with sqlite3 and list tables so you don't guess column names:",
                command = "sqlite3 /data/data/<package.name>/databases/save.db \".tables\"\nsqlite3 /data/data/<package.name>/databases/save.db \".schema <table_name>\"",
                verification = "You see the exact table and column names before running any UPDATE."
            ),
            GuideStep(
                title = "Read the current value",
                detail = "Query the row you want to edit and note its exact key/ID:",
                command = "sqlite3 /data/data/<package.name>/databases/save.db \"SELECT * FROM <table_name> LIMIT 10;\"",
                verification = "Confirm the row matches the value you see inside the game."
            ),
            GuideStep(
                title = "Run a targeted UPDATE (never omit WHERE)",
                detail = "Update only the specific row/key, then immediately verify with SELECT:",
                command = "sqlite3 /data/data/<package.name>/databases/save.db \"UPDATE <table_name> SET <col>=<new_val> WHERE <key_col>='<key>';\"\nsqlite3 /data/data/<package.name>/databases/save.db \"SELECT <key_col>, <col> FROM <table_name> WHERE <key_col>='<key>';\"",
                verification = "SELECT prints your new value with no syntax/constraint errors."
            ),
            GuideStep(
                title = "Check integrity & WAL checkpoint",
                detail = "If the game uses WAL mode, flush pending writes into the main .db file and verify integrity:",
                command = "sqlite3 /data/data/<package.name>/databases/save.db \"PRAGMA wal_checkpoint(FULL); PRAGMA integrity_check;\"",
                verification = "integrity_check prints: ok"
            ),
            GuideStep(
                title = "Fix file ownership/permissions if copied back",
                detail = "If you edited a copy in /data/local/tmp and pushed it back, restore the app's UID/GID so the game doesn't crash on launch.",
                command = "stat -c '%u:%g' /data/data/<package.name>/databases/\nchown <uid>:<gid> /data/data/<package.name>/databases/save.db\nchmod 660 /data/data/<package.name>/databases/save.db",
                verification = "Game launches cleanly and shows the updated value."
            )
        )
    ),
    GuideSection(
        id = "xml_json",
        title = "3. SharedPreferences XML & URL-Encoded JSON",
        summary = "Safe rules for PlayerPrefs XML, Base64, and URL-encoded JSON arrays.",
        steps = listOf(
            GuideStep(
                title = "Keep JSON brackets & commas valid",
                detail = "When appending to a URL-encoded JSON array, delete the trailing %5D (']'), keep the %7D ('}') before it, insert %2C (',') plus your new object, and end with %5D.",
                verification = "Decoded preview parses cleanly with zero syntax errors."
            ),
            GuideStep(
                title = "Test small jumps first",
                detail = "Instead of jumping straight to Level 3000, add 5-10 entries first (e.g., 300-305) to confirm the game's stage loader accepts them without crashing.",
                verification = "Game boots past the splash screen and keeps the new progress."
            ),
            GuideStep(
                title = "Restore backup immediately on crash",
                detail = "If the game hangs or resets after Save & Launch, restore PocketMod's automatic backup, force-stop the game, and re-check formatting.",
                verification = "Game boots normally with your previous save intact."
            )
        )
    )
)

@Composable
fun PocketModGuideScreen(
    modifier: Modifier = Modifier,
    sections: List<GuideSection> = defaultGuideSections
) {
    var expandedId by remember { mutableStateOf(sections.firstOrNull()?.id) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "PocketMod Guide",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Step-by-step commands for Shizuku shell, SQLite saves, and XML/JSON editing.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        items(sections, key = { it.id }) { section ->
            val isExpanded = expandedId == section.id
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandedId = if (isExpanded) null else section.id }
                        .padding(16.dp)
                ) {
                    Text(
                        text = section.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = section.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    AnimatedVisibility(visible = isExpanded) {
                        Column(
                            modifier = Modifier.padding(top = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            section.steps.forEachIndexed { index, step ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = "${index + 1}. ${step.title}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = step.detail,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    if (!step.command.isNullOrBlank()) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceVariant,
                                            shape = MaterialTheme.shapes.small,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text(
                                                text = step.command,
                                                fontFamily = FontFamily.Monospace,
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.padding(10.dp)
                                            )
                                        }
                                    }
                                    if (!step.verification.isNullOrBlank()) {
                                        Text(
                                            text = "Verify: ${step.verification}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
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

