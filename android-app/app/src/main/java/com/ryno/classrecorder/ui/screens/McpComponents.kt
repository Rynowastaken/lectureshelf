package com.ryno.classrecorder.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ryno.classrecorder.ui.MainUiState
import com.ryno.classrecorder.ui.components.AppSheet
import com.ryno.classrecorder.ui.components.CodeWell
import com.ryno.classrecorder.ui.components.DshIcons
import com.ryno.classrecorder.ui.components.DshSecondaryButton
import com.ryno.classrecorder.ui.components.GlassSurface
import com.ryno.classrecorder.ui.components.ListCardDivider
import com.ryno.classrecorder.ui.components.ListPageRow
import com.ryno.classrecorder.ui.components.OverviewCard
import com.ryno.classrecorder.ui.components.OverviewFooterRow
import com.ryno.classrecorder.ui.components.OverviewGlyph
import com.ryno.classrecorder.ui.components.SettingsIcon
import com.ryno.classrecorder.ui.components.SettingsSwitchTile
import com.ryno.classrecorder.ui.components.SheetGroup
import com.ryno.classrecorder.ui.components.StatusDot
import com.ryno.classrecorder.ui.components.dshSwitchColors
import com.ryno.classrecorder.ui.theme.AppShape
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.GlassTier
import com.ryno.classrecorder.ui.theme.StatusTone

/**
 * Shared MCP bind mode, endpoint, ADB forward, and Bearer token copy wells
 * used in both [SettingsScreen] and [McpServerSheet].
 */
@Composable
fun McpEndpointsBlock(
    lanIp: String,
    port: Int,
    onCopied: (String) -> Unit,
    modifier: Modifier = Modifier,
    authToken: String = "",
    allowLan: Boolean = false,
    onSetAllowLan: (Boolean) -> Unit = {},
    onRotateToken: () -> Unit = {}
) {
    val context = LocalContext.current
    val dsh = ClassRecorderTheme.dshColors
    val isDark = ClassRecorderTheme.surfaces.darkTheme
    val warnFg = if (isDark) dsh.onWarningContainer else dsh.warning

    val bindModeLabel = if (allowLan) "LAN (0.0.0.0)" else "Localhost only (127.0.0.1)"
    val endpointUrl = if (allowLan) "http://$lanIp:$port/mcp" else "http://127.0.0.1:$port/mcp"
    val endpointLabel = if (allowLan) "LAN endpoint · $bindModeLabel" else "Localhost endpoint · $bindModeLabel"
    val adbCmd = "adb forward tcp:$port tcp:$port"

    var revealToken by rememberSaveable { mutableStateOf(false) }
    val maskedToken = remember(authToken) {
        when {
            authToken.isBlank() -> ""
            authToken.length <= 8 -> "•".repeat(authToken.length.coerceAtLeast(8))
            else -> "${authToken.take(4)}${"•".repeat(12)}${authToken.takeLast(4)}"
        }
    }
    val displayToken = if (revealToken) authToken else maskedToken
    val authHeader = "Authorization: Bearer $authToken"
    val displayHeader = if (authToken.isBlank()) {
        "Authorization: Bearer <unavailable>"
    } else {
        "Authorization: Bearer $displayToken"
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            tier = GlassTier.Card,
            shape = AppShape.radiusMd,
            contentPadding = PaddingValues(vertical = 2.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                SettingsSwitchTile(
                    title = "Allow LAN connections",
                    subtitle = "Bind mode: $bindModeLabel",
                    checked = allowLan,
                    onCheckedChange = onSetAllowLan,
                    leading = {
                        SettingsIcon(
                            icon = DshIcons.Hub,
                            tintSlot = if (allowLan) 4 else 0
                        )
                    }
                )
                if (allowLan) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusDot(tone = StatusTone.Warn, size = 6.dp)
                        Text(
                            text = "Exposes the MCP server on your local network. Use only on trusted Wi-Fi or VPN.",
                            style = MaterialTheme.typography.bodySmall,
                            color = warnFg,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        CodeWell(
            label = endpointLabel,
            text = endpointUrl,
            onCopy = {
                UiFormatters.copyToClipboard(context, "MCP endpoint URL", endpointUrl)
                onCopied(if (allowLan) "Copied LAN endpoint" else "Copied localhost endpoint")
            }
        )

        CodeWell(
            label = "USB / ADB tunnel",
            text = adbCmd,
            onCopy = {
                UiFormatters.copyToClipboard(context, "ADB forward command", adbCmd)
                onCopied("Copied ADB command")
            }
        )

        CodeWell(
            label = "Bearer token",
            text = if (authToken.isBlank()) "Token unavailable" else displayToken,
            onCopy = if (authToken.isNotBlank()) {
                {
                    UiFormatters.copyToClipboard(context, "MCP Bearer token", authToken)
                    onCopied("Copied Bearer token")
                }
            } else null
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DshSecondaryButton(
                label = if (revealToken) "Hide token" else "Show token",
                enabled = authToken.isNotBlank(),
                onClick = { revealToken = !revealToken },
                modifier = Modifier.weight(1f)
            )
            DshSecondaryButton(
                label = "Copy token",
                icon = DshIcons.ContentCopy,
                enabled = authToken.isNotBlank(),
                onClick = {
                    UiFormatters.copyToClipboard(context, "MCP Bearer token", authToken)
                    onCopied("Copied Bearer token")
                },
                modifier = Modifier.weight(1f)
            )
        }

        DshSecondaryButton(
            label = "Rotate token",
            icon = DshIcons.Refresh,
            onClick = {
                revealToken = false
                onRotateToken()
            },
            modifier = Modifier.fillMaxWidth()
        )

        CodeWell(
            label = "Authorization header",
            text = displayHeader,
            onCopy = if (authToken.isNotBlank()) {
                {
                    UiFormatters.copyToClipboard(context, "MCP Authorization header", authHeader)
                    onCopied("Copied Authorization header")
                }
            } else null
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
    onCopied: (String) -> Unit,
    authToken: String = ui.mcpAuthToken,
    allowLan: Boolean = ui.mcpAllowLan,
    onSetAllowLan: (Boolean) -> Unit = {},
    onRotateToken: () -> Unit = {}
) {
    val running = ui.mcpStatus.running
    val port = ui.mcpStatus.port
    val bindModeLabel = if (allowLan) "LAN (0.0.0.0)" else "Localhost only (127.0.0.1)"
    val activeUrl = if (allowLan) "http://${ui.lanIp}:$port/mcp" else "http://127.0.0.1:$port/mcp"

    AppSheet(
        onDismiss = onDismiss,
        title = "On-device MCP server"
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
                    title = if (running) "Server active" else "Server stopped",
                    subtitle = if (running) {
                        "Listening on port $port · $bindModeLabel"
                    } else {
                        "Enable so local or LAN agents can connect"
                    },
                    trailing = {
                        Switch(
                            checked = running,
                            onCheckedChange = { onToggleMcp() },
                            colors = dshSwitchColors(),
                            modifier = Modifier.semantics {
                                contentDescription = "Toggle on-device MCP server"
                            }
                        )
                    },
                    footer = {
                        OverviewFooterRow(
                            tone = if (running) StatusTone.Ok else StatusTone.Idle,
                            text = if (running) activeUrl else "Port $port · $bindModeLabel"
                        )
                    }
                )

                McpEndpointsBlock(
                    lanIp = ui.lanIp,
                    port = port,
                    onCopied = onCopied,
                    authToken = authToken,
                    allowLan = allowLan,
                    onSetAllowLan = onSetAllowLan,
                    onRotateToken = onRotateToken
                )
            }

            if (ui.mcpStatus.recentCalls.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                SheetGroup(title = "Recent agent calls") {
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
