package com.pocketmod.app

import android.os.SystemClock
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ShellTerminalScreen(
    selectedPkg: String?,
    shellService: IModShellService?,
    onRequestShizuku: () -> Unit
) {
    var command by remember { mutableStateOf("id && ls -la /sdcard/Android/data") }
    var searchTerm by remember { mutableStateOf("") }
    var outputFilter by remember { mutableStateOf("") }
    var wrapLines by remember { mutableStateOf(true) }
    var output by remember { mutableStateOf("") }
    var lastMeta by remember { mutableStateOf("") }
    var isRunning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val displayedOutput = remember(output, outputFilter) {
        val q = outputFilter.trim()
        if (q.isEmpty()) output
        else output.lineSequence().filter { it.contains(q, ignoreCase = true) }.joinToString("\n")
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (shellService != null) "Shizuku Shell Ready" else "Shizuku Disconnected",
                fontWeight = FontWeight.SemiBold
            )
            if (shellService == null) {
                Button(onClick = onRequestShizuku) { Text("Connect") }
            }
        }

        OutlinedTextField(
            value = searchTerm,
            onValueChange = { searchTerm = it },
            label = { Text("Value / keyword filter") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = command,
            onValueChange = { command = it },
            label = { Text("Shell command") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Button(
            enabled = shellService != null && !isRunning,
            onClick = {
                val svc = shellService ?: return@Button
                val pkg = if (selectedPkg.isNullOrBlank()) "" else selectedPkg
                scope.launch {
                    isRunning = true
                    val start = SystemClock.elapsedRealtime()
                    val res = withContext(Dispatchers.IO) {
                        runCatching { svc.execShellCommand(command, pkg, 30) }
                            .getOrElse { "EXIT:-1\n${it.message}" }
                    }
                    val elapsed = SystemClock.elapsedRealtime() - start
                    output = res
                    lastMeta = "${elapsed}ms"
                    isRunning = false
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (isRunning) "Running..." else "Run")
        }

        if (output.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = outputFilter,
                    onValueChange = { outputFilter = it },
                    placeholder = { Text("Filter output lines...", fontSize = 12.sp) },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 12.sp),
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = wrapLines,
                    onClick = { wrapLines = !wrapLines },
                    label = { Text("Wrap") }
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xFF0B101B),
            modifier = Modifier.fillMaxWidth().weight(1f)
        ) {
            val vScroll = rememberScrollState()
            val hScroll = rememberScrollState()
            val boxModifier = if (wrapLines) {
                Modifier.fillMaxSize().verticalScroll(vScroll).padding(10.dp)
            } else {
                Modifier.fillMaxSize().verticalScroll(vScroll).horizontalScroll(hScroll).padding(10.dp)
            }
            Box(modifier = boxModifier) {
                SelectionContainer {
                    Text(
                        text = displayedOutput.ifEmpty { "Ready. $lastMeta" },
                        softWrap = wrapLines,
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = Color(0xFFE2E8F0)
                        )
                    )
                }
            }
        }
    }
}
