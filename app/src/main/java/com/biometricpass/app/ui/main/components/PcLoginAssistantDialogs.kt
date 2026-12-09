package com.biometricpass.app.ui.main.components

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.biometricpass.app.R
import com.biometricpass.app.service.BluetoothHidKeyboardManager
import com.biometricpass.app.ui.icons.Bluetooth
import com.biometricpass.app.ui.icons.Computer
import com.biometricpass.app.ui.icons.ContentCopy
import com.biometricpass.app.ui.icons.Keyboard
import com.biometricpass.app.ui.main.MainActivity
import com.biometricpass.app.util.AutoLockGuard
import com.biometricpass.app.util.HidKeyMapper
import com.biometricpass.app.util.PasswordCharKind
import com.biometricpass.app.util.PasswordGenerator
import com.biometricpass.app.util.SensitiveClipboardHelper
import kotlinx.coroutines.launch

/**
 * Launches the Android system Share Sheet (`ACTION_SEND` `text/plain`) carrying ONLY [plainPassword]
 * (zero username or app/website title attached) for offline transfer tools such as Quick Share,
 * NearDrop (macOS), LocalSend, or KDE Connect.
 */
fun sharePlainPasswordToComputer(context: Context, plainPassword: String) {
    if (plainPassword.isEmpty()) return
    AutoLockGuard.expectExternalActivity()
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, plainPassword)
    }
    val chooser = Intent.createChooser(
        sendIntent,
        context.getString(R.string.pc_share_chooser_title)
    ).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            putExtra(
                Intent.EXTRA_EXCLUDE_COMPONENTS,
                arrayOf(ComponentName(context, MainActivity::class.java))
            )
        }
    }
    runCatching {
        context.startActivity(chooser)
    }.onFailure {
        AutoLockGuard.clearGrace()
        Toast.makeText(
            context,
            context.getString(R.string.pc_share_failed_toast),
            Toast.LENGTH_SHORT
        ).show()
    }
}

/**
 * Requests Bluetooth discoverability so a Mac or Windows computer can see this phone as a
 * Bluetooth Keyboard during initial pairing.
 */
fun requestBluetoothDiscoverableForPc(context: Context) {
    AutoLockGuard.expectExternalActivity()
    val discoverIntent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
        putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)
    }
    runCatching {
        context.startActivity(discoverIntent)
    }.onFailure {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }.onFailure {
            AutoLockGuard.clearGrace()
        }
    }
}

fun openSystemBluetoothSettings(context: Context) {
    AutoLockGuard.expectExternalActivity()
    runCatching {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    }.onFailure {
        AutoLockGuard.clearGrace()
    }
}

@Composable
private fun ObserveBluetoothAdapterState(context: Context) {
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                    BluetoothHidKeyboardManager.startHidProfile(context)
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }
}

/**
 * Module A1: Large grouped & color-coded PC Typing Magnifier Dialog.
 * Splits long random passwords into 4-character blocks with interactive step highlighting so the
 * user never loses their place while typing on a physical PC/Mac keyboard.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PcTypingViewerDialog(
    title: String,
    username: String,
    password: String,
    isBluetoothKeyboardEnabled: Boolean,
    onSwitchToBluetoothType: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val isDark = isSystemInDarkTheme()
    val digitColor = if (isDark) Color(0xFF8AB4F8) else Color(0xFF1967D2)
    val symbolColor = if (isDark) Color(0xFFFFB74D) else Color(0xFFC25E00)
    val normalColor = MaterialTheme.colorScheme.onSurface

    val chunks = remember(password) { PasswordGenerator.splitIntoTypingChunks(password, chunkSize = 4) }
    val ambiguousChars = remember(password) { PasswordGenerator.detectAmbiguousChars(password) }
    var activeChunkIndex by remember(password) { mutableIntStateOf(0) }

    // Precompute 1-based character start..end offsets for each chunk badge
    val chunkRanges = remember(chunks) {
        var cursor = 1
        chunks.map { chunk ->
            val start = cursor
            val end = cursor + chunk.length - 1
            cursor = end + 1
            if (start == end) "$start" else "$start–$end"
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Computer, contentDescription = null) },
        title = {
            Text(
                text = stringResource(R.string.pc_magnifier_title, title),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                if (username.isNotBlank()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.field_username),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = username,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            IconButton(
                                onClick = {
                                    SensitiveClipboardHelper.copySensitive(
                                        context,
                                        context.getString(R.string.field_username),
                                        username
                                    )
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    Icons.Default.ContentCopy,
                                    contentDescription = stringResource(R.string.action_copy_username),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }

                Text(
                    text = stringResource(R.string.pc_magnifier_hint, password.length),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    chunks.forEachIndexed { index, chunk ->
                        val isActive = index == activeChunkIndex
                        val isDone = index < activeChunkIndex
                        Surface(
                            modifier = Modifier.clickable { activeChunkIndex = index },
                            shape = RoundedCornerShape(12.dp),
                            color = when {
                                isActive -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                isDone -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                            },
                            border = if (isActive) {
                                BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                            } else {
                                BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            }
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = if (isDone) "✓ ${chunkRanges[index]}" else chunkRanges[index],
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                val annotated = buildAnnotatedString {
                                    for (ch in chunk) {
                                        val alpha = if (isDone) 0.5f else 1f
                                        when (PasswordGenerator.classifyChar(ch)) {
                                            PasswordCharKind.UPPER -> withStyle(
                                                SpanStyle(
                                                    color = normalColor.copy(alpha = alpha),
                                                    fontWeight = FontWeight.ExtraBold,
                                                    textDecoration = TextDecoration.Underline
                                                )
                                            ) { append(ch) }
                                            PasswordCharKind.LOWER -> withStyle(
                                                SpanStyle(
                                                    color = normalColor.copy(alpha = alpha),
                                                    fontWeight = FontWeight.Medium
                                                )
                                            ) { append(ch) }
                                            PasswordCharKind.DIGIT -> withStyle(
                                                SpanStyle(
                                                    color = digitColor.copy(alpha = alpha),
                                                    fontWeight = FontWeight.Bold
                                                )
                                            ) { append(ch) }
                                            PasswordCharKind.SYMBOL -> withStyle(
                                                SpanStyle(
                                                    color = symbolColor.copy(alpha = alpha),
                                                    fontWeight = FontWeight.Bold
                                                )
                                            ) { append(ch) }
                                        }
                                    }
                                }
                                Text(
                                    text = annotated,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 22.sp,
                                    letterSpacing = 2.sp
                                )
                            }
                        }
                    }
                }

                if (chunks.size > 1) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { activeChunkIndex = (activeChunkIndex - 1).coerceAtLeast(0) },
                            enabled = activeChunkIndex > 0,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(vertical = 6.dp)
                        ) {
                            Text(stringResource(R.string.pc_magnifier_prev_chunk))
                        }
                        Button(
                            onClick = {
                                activeChunkIndex = (activeChunkIndex + 1).coerceAtMost(chunks.lastIndex)
                            },
                            enabled = activeChunkIndex < chunks.lastIndex,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(vertical = 6.dp)
                        ) {
                            Text(stringResource(R.string.pc_magnifier_next_chunk))
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.pc_magnifier_color_legend),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (ambiguousChars.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f)
                        ),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        val hints = ambiguousChars.joinToString("  •  ") { ch ->
                            when (ch) {
                                '0' -> context.getString(R.string.pc_ambiguous_zero)
                                'O' -> context.getString(R.string.pc_ambiguous_upper_o)
                                '1' -> context.getString(R.string.pc_ambiguous_one)
                                'l' -> context.getString(R.string.pc_ambiguous_lower_l)
                                'I' -> context.getString(R.string.pc_ambiguous_upper_i)
                                '|' -> context.getString(R.string.pc_ambiguous_pipe)
                                else -> "$ch"
                            }
                        }
                        Text(
                            text = hints,
                            modifier = Modifier.padding(10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }

                if (isBluetoothKeyboardEnabled) {
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = onSwitchToBluetoothType,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Keyboard, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.pc_action_bt_type))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}

/**
 * Module B1: Dialog offering the two zero-permission ways to send a single plain password to a
 * PC or Mac (Quick Share / LocalSend / NearDrop text share, or Cross-Device Clipboard sync).
 */
@Composable
fun PcSendPasswordDialog(
    title: String,
    password: String,
    onShowToolsHelp: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Share, contentDescription = null) },
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Text(
                    text = stringResource(R.string.pc_send_dialog_title),
                    modifier = Modifier.weight(1f, fill = false)
                )
                IconButton(onClick = onShowToolsHelp, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = stringResource(R.string.pc_tools_help_btn_desc),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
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
                Text(
                    text = stringResource(R.string.pc_send_dialog_subtitle, title),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Option 1: Quick Share / NearDrop / LocalSend / KDE Connect
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onDismiss()
                            sharePlainPasswordToComputer(context, password)
                        },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    )
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Share,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.pc_send_opt_share_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.pc_send_opt_share_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Option 2: Cross-Device Clipboard Sync (Windows Link to Windows)
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            SensitiveClipboardHelper.copyForCrossDeviceSync(
                                context = context,
                                label = context.getString(R.string.field_password),
                                secretText = password
                            )
                            onDismiss()
                        },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                    )
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.pc_send_opt_clipboard_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.pc_send_opt_clipboard_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                TextButton(
                    onClick = onShowToolsHelp,
                    modifier = Modifier.align(Alignment.Start)
                ) {
                    Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.pc_send_view_tools_link))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

/**
 * Module B2: The `(i)` helper dialog right next to the "Send Password" button explaining which
 * open-source / built-in companion tools to install on macOS and Windows.
 */
@Composable
fun PcOpenSourceToolsHelpDialog(
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Info, contentDescription = null) },
        title = { Text(stringResource(R.string.pc_tools_help_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = stringResource(R.string.pc_tools_mac_header),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.pc_tools_mac_body),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = stringResource(R.string.pc_tools_win_header),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.pc_tools_win_body),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.pc_tools_security_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text(stringResource(R.string.action_got_it))
            }
        }
    )
}

/**
 * Module C1: Step-by-step Bluetooth HID Keyboard Pairing & Connection Guide shown from
 * Settings -> Advanced Settings (and accessible whenever connecting to a computer).
 */
@Composable
fun BluetoothPairingGuideDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hidState by BluetoothHidKeyboardManager.state.collectAsState()

    ObserveBluetoothAdapterState(context)
    LaunchedEffect(Unit) {
        BluetoothHidKeyboardManager.startHidProfile(context)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Bluetooth, contentDescription = null) },
        title = { Text(stringResource(R.string.bt_guide_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Live Connection Status Card
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (hidState.isConnectedToHost) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (hidState.isConnectedToHost) {
                                Icons.Default.CheckCircle
                            } else {
                                Icons.Default.Bluetooth
                            },
                            contentDescription = null,
                            tint = if (hidState.isConnectedToHost) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    !hidState.isSupported ->
                                        stringResource(R.string.bt_status_unsupported)
                                    !hidState.isBluetoothEnabled ->
                                        stringResource(R.string.bt_status_bt_off)
                                    hidState.isConnectedToHost ->
                                        stringResource(
                                            R.string.bt_status_connected_to,
                                            hidState.connectedHostName.orEmpty()
                                        )
                                    hidState.isHidRegistered ->
                                        stringResource(R.string.bt_status_standby)
                                    else ->
                                        stringResource(R.string.bt_status_initializing)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (hidState.isSupported && !hidState.isBluetoothEnabled) {
                            TextButton(onClick = { openSystemBluetoothSettings(context) }) {
                                Text(stringResource(R.string.settings_action_enable))
                            }
                        }
                    }
                }

                // Step-by-step instructions
                Text(
                    text = stringResource(R.string.bt_guide_steps_body),
                    style = MaterialTheme.typography.bodySmall
                )

                Button(
                    onClick = {
                        BluetoothHidKeyboardManager.startHidProfile(context)
                        requestBluetoothDiscoverableForPc(context)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Bluetooth, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.bt_guide_btn_discoverable))
                }

                if (hidState.isConnectedToHost) {
                    Text(
                        text = stringResource(R.string.bt_mac_identify_section_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val res = BluetoothHidKeyboardManager.sendMacKeyboardIdentifyKey(
                                        context = context,
                                        isRightShiftLeftSlash = false
                                    )
                                    val msg = if (res.isSuccess) {
                                        context.getString(R.string.bt_mac_identify_z_sent_toast)
                                    } else {
                                        context.getString(R.string.bt_type_failed_toast)
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = !hidState.isTyping,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.bt_guide_btn_mac_left_z),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val res = BluetoothHidKeyboardManager.sendMacKeyboardIdentifyKey(
                                        context = context,
                                        isRightShiftLeftSlash = true
                                    )
                                    val msg = if (res.isSuccess) {
                                        context.getString(R.string.bt_mac_identify_slash_sent_toast)
                                    } else {
                                        context.getString(R.string.bt_type_failed_toast)
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = !hidState.isTyping,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.bt_guide_btn_mac_right_slash),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (hidState.pairedHosts.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        text = stringResource(R.string.bt_paired_hosts_header),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    hidState.pairedHosts.forEach { host ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Computer,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = if (host.isConnected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = host.name,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (host.isConnected) {
                                TextButton(
                                    onClick = { BluetoothHidKeyboardManager.disconnectCurrentHost(context) }
                                ) {
                                    Text(stringResource(R.string.bt_action_disconnect))
                                }
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        BluetoothHidKeyboardManager.connectToHost(context, host.address)
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Text(stringResource(R.string.bt_action_connect))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_done))
            }
        }
    )
}

/**
 * Module C2: Dialog for typing the selected credential's password (and optional username) directly
 * into a paired Mac or Windows computer via Bluetooth HID Keyboard emulation.
 */
@Composable
fun BluetoothTypeToPcDialog(
    title: String,
    username: String,
    password: String,
    onOpenPairingGuide: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hidState by BluetoothHidKeyboardManager.state.collectAsState()
    var appendEnter by remember { mutableStateOf(false) }

    val unsupportedPwdChars = remember(password) { HidKeyMapper.findUnsupportedChars(password) }
    val canTypeUsername = remember(username) {
        username.isNotBlank() && HidKeyMapper.findUnsupportedChars(username).isEmpty()
    }

    ObserveBluetoothAdapterState(context)
    LaunchedEffect(Unit) {
        BluetoothHidKeyboardManager.startHidProfile(context)
    }

    AlertDialog(
        onDismissRequest = { if (!hidState.isTyping) onDismiss() },
        icon = { Icon(Icons.Default.Keyboard, contentDescription = null) },
        title = {
            Text(
                text = stringResource(R.string.bt_type_dialog_title, title),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Connection status
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (hidState.isConnectedToHost) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.tertiaryContainer
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (hidState.isConnectedToHost) {
                                Icons.Default.CheckCircle
                            } else {
                                Icons.Default.Warning
                            },
                            contentDescription = null,
                            tint = if (hidState.isConnectedToHost) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = when {
                                !hidState.isSupported ->
                                    stringResource(R.string.bt_status_unsupported)
                                !hidState.isBluetoothEnabled ->
                                    stringResource(R.string.bt_status_bt_off)
                                hidState.isConnectedToHost ->
                                    stringResource(
                                        R.string.bt_status_connected_to,
                                        hidState.connectedHostName.orEmpty()
                                    )
                                else ->
                                    stringResource(R.string.bt_type_not_connected_hint)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        if (hidState.isSupported && !hidState.isBluetoothEnabled) {
                            TextButton(onClick = { openSystemBluetoothSettings(context) }) {
                                Text(stringResource(R.string.settings_action_enable))
                            }
                        }
                    }
                }

                if (!hidState.isConnectedToHost) {
                    if (hidState.pairedHosts.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.bt_paired_hosts_header),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        hidState.pairedHosts.take(4).forEach { host ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = host.name,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                OutlinedButton(
                                    onClick = {
                                        BluetoothHidKeyboardManager.connectToHost(context, host.address)
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Text(stringResource(R.string.bt_action_connect))
                                }
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = onOpenPairingGuide,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Bluetooth, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.bt_open_pairing_guide_btn))
                    }
                }

                if (unsupportedPwdChars.isNotEmpty()) {
                    val formattedUnsupported = remember(unsupportedPwdChars) {
                        unsupportedPwdChars.joinToString(" ") { ch ->
                            if (ch.isISOControl() || ch.isWhitespace()) {
                                "U+%04X".format(ch.code)
                            } else {
                                ch.toString()
                            }
                        }
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.bt_type_unsupported_chars_msg,
                                formattedUnsupported
                            ),
                            modifier = Modifier.padding(10.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.bt_type_cursor_reminder),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { appendEnter = !appendEnter },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = appendEnter,
                            onCheckedChange = { appendEnter = it }
                        )
                        Text(
                            text = stringResource(R.string.bt_type_append_enter_label),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    if (canTypeUsername && hidState.isConnectedToHost) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val res = BluetoothHidKeyboardManager.typeTextToConnectedHost(
                                        context = context,
                                        text = username,
                                        appendEnter = false
                                    )
                                    val msg = if (res.isSuccess) {
                                        context.getString(R.string.bt_typed_username_toast)
                                    } else {
                                        context.getString(R.string.bt_type_failed_toast)
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = !hidState.isTyping,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.bt_type_username_btn))
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !hidState.isTyping,
                    modifier = Modifier.weight(0.38f)
                ) {
                    Text(stringResource(R.string.action_cancel), maxLines = 1)
                }
                Button(
                    onClick = {
                        val hostLabel = hidState.connectedHostName.orEmpty()
                        scope.launch {
                            val res = BluetoothHidKeyboardManager.typeTextToConnectedHost(
                                context = context,
                                text = password,
                                appendEnter = appendEnter
                            )
                            if (res.isSuccess) {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.bt_typed_password_toast, hostLabel),
                                    Toast.LENGTH_SHORT
                                ).show()
                                onDismiss()
                            } else {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.bt_type_failed_toast),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    enabled = hidState.isConnectedToHost && unsupportedPwdChars.isEmpty() && !hidState.isTyping,
                    modifier = Modifier.weight(0.62f)
                ) {
                    if (hidState.isTyping) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(6.dp))
                    } else {
                        Icon(Icons.Default.Keyboard, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = if (hidState.isTyping) {
                            stringResource(R.string.bt_typing_in_progress)
                        } else {
                            stringResource(R.string.bt_type_password_now_btn)
                        },
                        maxLines = 1
                    )
                }
            }
        }
    )
}
