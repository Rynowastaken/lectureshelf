package com.ryno.classrecorder.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ryno.classrecorder.ui.MainUiState
import com.ryno.classrecorder.ui.components.AppSheet
import com.ryno.classrecorder.ui.components.CodeWell
import com.ryno.classrecorder.ui.components.DshIcons
import com.ryno.classrecorder.ui.components.ListCardDivider
import com.ryno.classrecorder.ui.components.ListPageRow
import com.ryno.classrecorder.ui.components.OverviewCard
import com.ryno.classrecorder.ui.components.OverviewFooterRow
import com.ryno.classrecorder.ui.components.OverviewGlyph
import com.ryno.classrecorder.ui.components.SheetGroup
import com.ryno.classrecorder.ui.components.dshSwitchColors
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.StatusTone

/**
 * Shared MCP LAN endpoint and ADB forward copy wells
 * used in both [SettingsScreen] and [McpServerSheet].
 */
@Composable
fun McpEndpointsBlock(
    lanIp: String,
    port: Int,
    onCopied: (String) -> Unit,
    modifier: Modifier = Modifier,
    canCopy: () -> Boolean = { true }
) {
    val context = LocalContext.current
    val endpointUrl = "http://$lanIp:$port/mcp"
    val adbCmd = "adb forward tcp:$port tcp:$port"

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CodeWell(
            label = "Connection address",
            text = endpointUrl,
            onCopy = {
                if (canCopy()) {
                    UiFormatters.copyToClipboard(context, "Connection address", endpointUrl)
                    onCopied("Connection address copied")
                }
            }
        )

        CodeWell(
            label = "Connect over USB (ADB)",
            text = adbCmd,
            onCopy = {
                if (canCopy()) {
                    UiFormatters.copyToClipboard(context, "USB forwarding command", adbCmd)
                    onCopied("USB command copied")
                }
            }
        )
    }
}

/**
 * Shared Mist Glass MCP Server inspector & toggle sheet used from Recorder and Recordings.
 */
@Composable
fun McpServerSheet(
    ui: MainUiState,
    onDismiss: () -> Unit,
    onToggleMcp: () -> Unit,
    onCopied: (String) -> Unit
) {
    val running = ui.mcpStatus.running
    val port = ui.mcpStatus.port
    val activeUrl = "http://${ui.lanIp}:$port/mcp"

    AppSheet(
        onDismiss = onDismiss,
        title = "AI assistants"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AppSpace.sheetGutter),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OverviewCard(
                    leading = {
                        OverviewGlyph(
                            icon = DshIcons.Hub,
                            tintSlot = 0
                        )
                    },
                    title = if (running) "Connection on" else "Connection off",
                    subtitle = "When enabled, apps on this Wi-Fi can read your timetable and recordings, read and write notes, and control recording.",
                    trailing = {
                        Switch(
                            checked = running,
                            onCheckedChange = { onToggleMcp() },
                            colors = dshSwitchColors(),
                            modifier = Modifier.semantics {
                                contentDescription = "Allow AI assistants"
                            }
                        )
                    },
                    footer = {
                        OverviewFooterRow(
                            tone = if (running) StatusTone.Ok else StatusTone.Idle,
                            text = if (running) activeUrl else "Local network · port $port"
                        )
                    }
                )

                McpEndpointsBlock(
                    lanIp = ui.lanIp,
                    port = port,
                    onCopied = onCopied
                )
            }

            if (ui.mcpStatus.recentCalls.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                SheetGroup(title = "Recent assistant activity") {
                    val recent = ui.mcpStatus.recentCalls.takeLast(5).asReversed()
                    recent.forEachIndexed { idx, call ->
                        if (idx > 0) ListCardDivider(startIndent = 60.dp)
                        ListPageRow(
                            title = call,
                            titleStyle = ClassRecorderTheme.mono.monoSmall,
                            icon = DshIcons.Terminal
                        )
                    }
                }
            }
        }
    }
}
