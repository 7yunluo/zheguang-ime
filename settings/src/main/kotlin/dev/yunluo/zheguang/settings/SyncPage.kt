// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dev.yunluo.zheguang.settings.sync.BackupInfo
import dev.yunluo.zheguang.settings.sync.SyncController
import dev.yunluo.zheguang.settings.sync.SyncEndpoints
import dev.yunluo.zheguang.settings.sync.SyncMode
import dev.yunluo.zheguang.settings.sync.SyncSecrets
import dev.yunluo.zheguang.settings.sync.SyncState
import dev.yunluo.zheguang.settings.sync.WebDavClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Backup
import top.yukonga.miuix.kmp.icon.extended.CloudFill
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 同步页：同步方式、WebDAV / 云端账号、立即同步、手动备份与恢复。
 *
 * 密码只经 [SyncSecrets] 加密存本机；页面状态不放进 SettingsUiState，避免敏感值参与重组。
 */
@Composable
internal fun SyncPage(
    onToast: (String) -> Unit,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val syncState by SyncController.state.collectAsState()
    var pendingLocalAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val localPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val action = pendingLocalAction
        pendingLocalAction = null
        if (granted) action?.invoke() else onToast("没有本地网络权限，访问不了局域网 WebDAV")
    }

    var mode by remember { mutableStateOf(SyncMode.of(ZgSettings.syncMode(context))) }
    var clipboardSyncEnabled by remember { mutableStateOf(ZgSettings.syncClipboardEnabled(context)) }
    var webdavUrl by remember { mutableStateOf(ZgSettings.syncWebDavUrl(context)) }
    var webdavUser by remember { mutableStateOf(ZgSettings.syncWebDavUser(context)) }
    var webdavPassword by remember {
        mutableStateOf(SyncSecrets.get(context, SyncSecrets.WEBDAV_PASSWORD).orEmpty())
    }
    var webdavPath by remember { mutableStateOf(ZgSettings.syncWebDavPath(context)) }
    var cloudUrl by remember {
        mutableStateOf(ZgSettings.syncCloudUrl(context).ifBlank { SyncEndpoints.CLOUD_BASE })
    }
    var cloudUser by remember { mutableStateOf(ZgSettings.syncCloudUser(context)) }
    var cloudPassword by remember {
        mutableStateOf(SyncSecrets.get(context, SyncSecrets.CLOUD_PASSWORD).orEmpty())
    }
    var loggedIn by remember { mutableStateOf(SyncController.cloudLoggedIn(context)) }
    var busy by remember { mutableStateOf(false) }
    var authProgress by remember { mutableStateOf<String?>(null) }
    var backups by remember { mutableStateOf<List<BackupInfo>>(emptyList()) }
    var backupWarning by remember { mutableStateOf<String?>(null) }
    var nameDialog by remember { mutableStateOf(false) }
    var restoreTarget by remember { mutableStateOf<BackupInfo?>(null) }
    var deleteTarget by remember { mutableStateOf<BackupInfo?>(null) }

    fun refreshBackups() {
        scope.launch {
            SyncController.listBackups(context)
                .onSuccess {
                    backups = it.backups
                    backupWarning = it.warning
                }
                .onFailure { onToast("读取备份失败：${it.message ?: "未知错误"}") }
        }
    }

    LaunchedEffect(mode) { refreshBackups() }

    fun saveWebDav() {
        ZgSettings.setSyncWebDavUrl(context, webdavUrl.trim())
        ZgSettings.setSyncWebDavUser(context, webdavUser.trim())
        ZgSettings.setSyncWebDavPath(context, webdavPath.trim())
        SyncSecrets.put(context, SyncSecrets.WEBDAV_PASSWORD, webdavPassword)
    }

    fun saveCloud() {
        val resolved = if (SyncEndpoints.HAS_FIXED_CLOUD) {
            SyncEndpoints.CLOUD_BASE
        } else {
            cloudUrl.trim().trimEnd('/')
        }
        ZgSettings.setSyncCloudUrl(context, resolved)
    }

    fun withLocalNetworkPermission(action: () -> Unit) {
        val targetUrl = when (mode) {
            SyncMode.WEBDAV -> webdavUrl
            SyncMode.CLOUD -> if (SyncEndpoints.HAS_FIXED_CLOUD) SyncEndpoints.CLOUD_BASE else cloudUrl
            SyncMode.OFF -> ""
        }
        val needsPermission = mode != SyncMode.OFF &&
            Build.VERSION.SDK_INT >= 36 &&
            WebDavClient.isLocalAddress(targetUrl) &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            pendingLocalAction = action
            localPermissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            action()
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsGroup(title = "同步方式") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SegmentedPills(
                    options = SyncMode.entries.map { it.label },
                    selectedIndex = SyncMode.entries.indexOf(mode),
                    onSelect = { index ->
                        mode = SyncMode.entries[index]
                        ZgSettings.setSyncMode(context, mode.id)
                        ZgSettings.setSyncLastResult(context, "")
                        ZgSettings.setSyncLastDevice(context, "")
                        ZgSettings.setSyncClipboardLastDevice(context, "")
                        ZgSettings.setSyncClipboardLastAt(context, 0L)
                        SyncController.resetState()
                    },
                    fill = true,
                    onCard = true,
                )
                Text(
                    text = "同步的是用户词库层与输入统计：手动词、学习词、导入的用户词库与每日输入统计。下载的整份词库不参与同步。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                )
            }
            GroupDivider()
            GlassSwitchPreference(
                title = "同步剪贴板",
                summary = lastClipboardSyncSummary(context).takeIf { it.isNotBlank() },
                checked = clipboardSyncEnabled,
                onCheckedChange = { enabled ->
                    clipboardSyncEnabled = enabled
                    ZgSettings.setSyncClipboardEnabled(context, enabled)
                    if (enabled && mode == SyncMode.WEBDAV) {
                        withLocalNetworkPermission { }
                    }
                },
                enabled = mode != SyncMode.OFF,
            )
        }

        if (mode == SyncMode.WEBDAV) {
            SettingsGroup(title = "WebDAV") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SyncField("服务器地址", webdavUrl, { webdavUrl = it }, "https://example.com/dav")
                    SyncField("用户名", webdavUser, { webdavUser = it }, "WebDAV 账号")
                    SyncPasswordField("密码", webdavPassword, { webdavPassword = it })
                    SyncField("路径", webdavPath, { webdavPath = it }, "例如 /zheguang（可留空）")
                    Text(
                        text = "局域网 HTTP 地址可以直接用；公网 WebDAV 必须走 HTTPS。密码会经 Android Keystore 加密后保存在本机。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            text = "保存",
                            enabled = !busy,
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = {
                                saveWebDav()
                                onToast("WebDAV 配置已保存")
                                withLocalNetworkPermission { }
                            },
                        )
                        TextButton(
                            text = if (busy) "测试中…" else "测试连接",
                            enabled = !busy,
                            onClick = {
                                saveWebDav()
                                withLocalNetworkPermission {
                                    busy = true
                                    scope.launch {
                                        SyncController.testWebDav(context)
                                            .onSuccess { onToast(it) }
                                            .onFailure { onToast("连接失败：${it.message ?: "未知错误"}") }
                                        busy = false
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }

        if (mode == SyncMode.CLOUD) {
            SettingsGroup(title = "云端账号") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BasicComponent(
                        title = "云端服务",
                        startAction = { SettingIcon(MiuixIcons.CloudFill) },
                        endActions = { ValueText(SyncEndpoints.CLOUD_BRAND) },
                    )
                    Text(
                        text = "数据端到端加密：词库同步包在本机用你的密码派生钥匙加密后上传，云端只保存密文，不保存密码或解密钥匙。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                    )
                    if (loggedIn) {
                        if (!SyncEndpoints.HAS_FIXED_CLOUD) {
                            Text(
                                text = "服务器地址：${cloudUrl.ifBlank { ZgSettings.syncCloudUrl(context) }}",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onBackgroundVariant,
                            )
                        }
                        Text(
                            text = "当前已登录：${ZgSettings.syncCloudUser(context)}",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.primary,
                        )
                        TextButton(
                            text = "退出登录",
                            enabled = !busy,
                            onClick = {
                                SyncController.logoutCloud(context)
                                loggedIn = false
                                cloudPassword = ""
                                onToast("已退出云端账号，已有备份不会被删除")
                            },
                        )
                    } else {
                        if (!SyncEndpoints.HAS_FIXED_CLOUD) {
                            SyncField("服务器地址", cloudUrl, { cloudUrl = it }, "https://sync.example.com")
                            Text(
                                text = "可自部署仓库中的 sync-server 后端；局域网 HTTP 地址可直接用，公网必须走 HTTPS。",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onBackgroundVariant,
                            )
                        }
                        SyncField("账号", cloudUser, { cloudUser = it }, "云端同步账号")
                        SyncPasswordField("密码", cloudPassword, { cloudPassword = it })
                        Text(
                            text = "密码同时用于派生备份加密钥匙：云端只存密文，忘记密码就没有人能帮你找回备份。密码至少 8 位。",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onBackgroundVariant,
                        )
                        val canAuth = !busy &&
                            (SyncEndpoints.HAS_FIXED_CLOUD || cloudUrl.isNotBlank()) &&
                            cloudUser.isNotBlank() &&
                            cloudPassword.isNotEmpty()
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                text = if (authProgress == "login") "正在登录…" else "登录",
                                enabled = canAuth,
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                                onClick = {
                                    saveCloud()
                                    withLocalNetworkPermission {
                                        authProgress = "login"
                                        busy = true
                                        scope.launch {
                                            SyncController.loginCloud(context, cloudUser, cloudPassword)
                                                .onSuccess {
                                                    loggedIn = true
                                                    onToast(it)
                                                    refreshBackups()
                                                }
                                                .onFailure { onToast("登录失败：${it.message ?: "未知错误"}") }
                                            authProgress = null
                                            busy = false
                                        }
                                    }
                                },
                            )
                            TextButton(
                                text = if (authProgress == "register") "正在注册…" else "注册",
                                enabled = canAuth,
                                onClick = {
                                    saveCloud()
                                    withLocalNetworkPermission {
                                        authProgress = "register"
                                        busy = true
                                        scope.launch {
                                            SyncController.registerCloud(context, cloudUser, cloudPassword)
                                                .onSuccess {
                                                    loggedIn = true
                                                    onToast(it)
                                                    refreshBackups()
                                                }
                                                .onFailure { onToast("注册失败：${it.message ?: "未知错误"}") }
                                            authProgress = null
                                            busy = false
                                        }
                                    }
                                },
                            )
                        }
                        Text(
                            text = when (authProgress) {
                                "login" -> "正在登录，请稍候…"
                                "register" -> "正在注册，请稍候…"
                                else -> "还没有登录云端账号"
                            },
                            style = MiuixTheme.textStyles.body2,
                            color = if (authProgress != null) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onBackgroundVariant,
                        )
                    }
                }
            }
        }

        if (mode != SyncMode.OFF) {
            SettingsGroup(title = "同步状态") {
                BasicComponent(
                    title = "上次同步",
                    summary = lastSyncDeviceSummary(context).takeIf { it.isNotBlank() },
                    startAction = { SettingIcon(MiuixIcons.Refresh) },
                    endActions = { ValueText(lastSyncText(context)) },
                )
                GroupDivider()
                ArrowPreference(
                    title = "立即同步",
                    summary = syncStateText(syncState, context).ifBlank { null },
                    startAction = { SettingIcon(MiuixIcons.Refresh) },
                    endActions = { ValueText(if (busy) "处理中" else "现在") },
                    onClick = {
                        if (!busy) {
                            withLocalNetworkPermission {
                                busy = true
                                scope.launch {
                                    SyncController.syncNow(context)
                                        .onSuccess { onToast(it) }
                                        .onFailure { onToast("同步失败：${it.message ?: "未知错误"}") }
                                    busy = false
                                    refreshBackups()
                                }
                            }
                        }
                    },
                )
            }
        }

        SettingsGroup(title = "词库备份") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Text(
                    text = "可以保存多份、自己命名的词库与输入统计备份。手动备份不依赖同步开关；配了 WebDAV 或云端时会同时上传一份。恢复时点下方任意一份右侧的「恢复」。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        text = "手动备份",
                        enabled = !busy,
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = {
                            if (mode != SyncMode.OFF) {
                                withLocalNetworkPermission { nameDialog = true }
                            } else {
                                nameDialog = true
                            }
                        },
                    )
                    TextButton(
                        text = "刷新列表",
                        enabled = !busy,
                        onClick = { refreshBackups() },
                    )
                }
                backupWarning?.let {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = it,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.error,
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                if (backups.isEmpty()) {
                    Text(
                        text = "还没有备份",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                    )
                } else {
                    backups.forEachIndexed { index, backup ->
                        if (index > 0) GroupDivider()
                        BackupRow(
                            backup = backup,
                            busy = busy,
                            onRestore = {
                                if (mode != SyncMode.OFF && backup.remote) {
                                    withLocalNetworkPermission { restoreTarget = backup }
                                } else {
                                    restoreTarget = backup
                                }
                            },
                            onDelete = {
                                if (mode != SyncMode.OFF && backup.remote) {
                                    withLocalNetworkPermission { deleteTarget = backup }
                                } else {
                                    deleteTarget = backup
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (nameDialog) {
        BackupNameDialog(
            initial = "词库备份 ${SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date())}",
            onDismiss = { nameDialog = false },
            onConfirm = { name ->
                nameDialog = false
                busy = true
                scope.launch {
                    SyncController.createBackup(context, name)
                        .onSuccess { outcome ->
                            outcome.warning?.let(onToast) ?: onToast("已备份「${outcome.backup.name}」")
                            refreshBackups()
                        }
                        .onFailure { onToast("备份失败：${it.message ?: "未知错误"}") }
                    busy = false
                }
            },
        )
    }

    restoreTarget?.let { backup ->
        CenteredDialog(
            show = true,
            title = "恢复这份备份？",
            summary = "${backup.name} · ${formatTime(backup.createdAt)}。恢复前会自动把当前词库与统计存一份。",
            onDismissRequest = { restoreTarget = null },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(text = "取消", onClick = { restoreTarget = null })
                TextButton(
                    text = "恢复",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        restoreTarget = null
                        busy = true
                        scope.launch {
                            SyncController.restoreBackup(context, backup)
                                .onSuccess {
                                    onToast(it)
                                    onChanged()
                                    refreshBackups()
                                }
                                .onFailure { onToast("恢复失败：${it.message ?: "未知错误"}") }
                            busy = false
                        }
                    },
                )
            }
        }
    }

    deleteTarget?.let { backup ->
        CenteredDialog(
            show = true,
            title = "删除这份备份？",
            summary = "${backup.name} · ${formatTime(backup.createdAt)}",
            onDismissRequest = { deleteTarget = null },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(text = "取消", onClick = { deleteTarget = null })
                TextButton(
                    text = "删除",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        deleteTarget = null
                        busy = true
                        scope.launch {
                            SyncController.deleteBackup(context, backup)
                                .onSuccess {
                                    onToast(it)
                                    refreshBackups()
                                }
                                .onFailure { onToast("删除失败：${it.message ?: "未知错误"}") }
                            busy = false
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun BackupRow(
    backup: BackupInfo,
    busy: Boolean,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = backup.name,
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp,
            )
            Text(
                text = "${formatTime(backup.createdAt)} · ${formatSize(backup.bytes)} · ${sourceText(backup)}",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
        }
        TextButton(
            text = "恢复",
            enabled = !busy,
            colors = ButtonDefaults.textButtonColorsPrimary(),
            onClick = onRestore,
        )
        Text(
            text = "删除",
            fontSize = 14.sp,
            color = MiuixTheme.colorScheme.error,
            modifier = Modifier
                .clickable(enabled = !busy, onClick = onDelete)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun SyncField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = placeholder.ifBlank { label },
        useLabelAsPlaceholder = true,
        singleLine = true,
    )
}

@Composable
private fun SyncPasswordField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = label,
        useLabelAsPlaceholder = true,
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
}

@Composable
private fun BackupNameDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    CenteredDialog(
        show = true,
        title = "新建词库备份",
        summary = "给这份备份起个名字，以后恢复时好认。",
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            TextField(
                value = value,
                onValueChange = { value = it.take(60) },
                modifier = Modifier.fillMaxWidth(),
                label = "备份名称",
                useLabelAsPlaceholder = true,
                singleLine = true,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(text = "取消", onClick = onDismiss)
                TextButton(
                    text = "备份",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { onConfirm(value.trim().ifBlank { "词库备份" }) },
                )
            }
        }
    }
}

private fun syncStateText(state: SyncState, context: android.content.Context): String = when (state) {
    SyncState.Idle -> ZgSettings.syncLastResult(context)
    SyncState.Syncing -> "正在同步…"
    is SyncState.Success -> state.message
    is SyncState.Failed -> "失败：${state.message}"
}

private fun lastSyncText(context: android.content.Context): String {
    val at = ZgSettings.syncLastAt(context)
    return if (at <= 0) "还没同步" else formatTime(at)
}

private fun lastSyncDeviceSummary(context: android.content.Context): String {
    val at = ZgSettings.syncLastAt(context)
    if (at <= 0) return ""
    val device = ZgSettings.syncLastDevice(context)
    return if (device.isBlank()) "" else "上次同步来自 $device"
}

private fun lastClipboardSyncSummary(context: android.content.Context): String {
    val device = ZgSettings.syncClipboardLastDevice(context)
    if (device.isBlank()) return ""
    val at = ZgSettings.syncClipboardLastAt(context)
    return if (at > 0) "上次剪贴板同步来自 $device · ${formatTime(at)}" else "上次剪贴板同步来自 $device"
}

private fun sourceText(backup: BackupInfo): String = when {
    backup.local && backup.remote -> "本机 + 远端"
    backup.local -> "本机"
    else -> "远端"
}

private fun formatTime(value: Long): String =
    if (value <= 0) "时间未知" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(value))

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
