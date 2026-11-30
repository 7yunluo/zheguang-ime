// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.yunluo.zheguang.core.RimeDictExport
import dev.yunluo.zheguang.core.RimeUserDbExport
import dev.yunluo.zheguang.core.DictionarySniffer
import dev.yunluo.zheguang.core.SogouCatalogParser
import dev.yunluo.zheguang.core.SogouCategoryGroup
import dev.yunluo.zheguang.core.SogouDictionary
import dev.yunluo.zheguang.core.SogouDictionaryPage
import dev.yunluo.zheguang.core.UserDictRepository
import dev.yunluo.zheguang.core.UserWordEntry
import dev.yunluo.zheguang.core.UserWords
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Download
import top.yukonga.miuix.kmp.icon.extended.File
import top.yukonga.miuix.kmp.icon.extended.Import
import top.yukonga.miuix.kmp.icon.extended.Notes
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.Share
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.util.Locale

private const val PAGE_SIZE = 50

/** 把文本写进系统文件选择器给的 uri；写失败返回 false。 */
private fun writeText(context: Context, uri: Uri, text: String): Boolean = runCatching {
    context.contentResolver.openOutputStream(uri)
        ?.bufferedWriter(Charsets.UTF_8)
        ?.use { it.write(text) }
        ?: error("无法写入所选文件")
}.isSuccess

/** 词库导出的三种格式。 */
private enum class ExportFormat(
    val fileName: String,
    val label: String,
    val summary: String,
) {
    TSV("user_words.txt", "晢珖词表", "词 · 拼音 · 次数，本 App 与词表类输入法能读"),
    RIME_DICT(RimeDictExport.FILE_NAME, "Rime 词库", "dict.yaml，给同文 / 小狼毫 / fcitx5-rime 当词库"),
    RIME_USERDB(RimeUserDbExport.FILE_NAME, "Rime 用户词典", "userdb 导出文本，给 Rime 的用户词典管理用"),
}

/** 按选中的格式把词条转成导出文本。 */
private fun exportText(format: ExportFormat, entries: List<UserWordEntry>): String = when (format) {
    ExportFormat.TSV -> UserWords.format(entries)
    ExportFormat.RIME_DICT -> RimeDictExport.build(entries)
    ExportFormat.RIME_USERDB -> RimeUserDbExport.build(entries)
}

/** 选导出格式的弹窗。 */
@Composable
private fun ExportFormatDialog(
    summary: String,
    onDismiss: () -> Unit,
    onPick: (ExportFormat) -> Unit,
) {
    CenteredDialog(
        show = true,
        title = "导出词库",
        summary = summary,
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            ExportFormat.entries.forEachIndexed { index, format ->
                if (index > 0) GroupDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(format) }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = format.label,
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = format.summary,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onBackgroundVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    SettingIcon(MiuixIcons.ChevronForward)
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(text = "取消", onClick = onDismiss)
            }
        }
    }
}

/** 导入词库的大小上限（字符数）。 */
private const val MAX_IMPORT_CHARS = 32 * 1024 * 1024

/** 导入压缩包的大小上限（字节数）。 */
private const val MAX_IMPORT_BYTES = 32 * 1024 * 1024

/** 词库页：学习开关、用户词库、导入的用户词库与下载的词库都在这一页。 */
@Composable
internal fun DictionaryPage(
    model: SettingsModel,
    refresh: Int,
    onChanged: () -> Unit,
    onOpenUser: () -> Unit,
    onOpenBlocked: () -> Unit,
    onOpenDictionary: (UserDictRepository.Dictionary) -> Unit,
    onImport: () -> Unit,
    onDownload: () -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context) { UserDictStore.repository(context) }
    val scope = rememberCoroutineScope()
    var summary by remember { mutableStateOf(UserDictRepository.Summary()) }
    var dictionaries by remember { mutableStateOf<List<UserDictRepository.Dictionary>>(emptyList()) }
    var revision by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf<UserDictRepository.Dictionary?>(null) }
    var exporting by remember { mutableStateOf<UserDictRepository.Dictionary?>(null) }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    // [refresh] 变说明别处导入或下载过词库，重读一份；页面自己的增删改走 [revision]
    LaunchedEffect(revision, refresh) {
        withContext(Dispatchers.IO) {
            summary = repository.summary()
            dictionaries = repository.dictionaries()
        }
    }

    // 导入的用户词库算用户词库的一部分，卡片放在用户词库页；这里只剩下载与导入的词表
    val wordlists = dictionaries.filter { it.source != UserDictRepository.SOURCE_USER }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val target = exporting
        exporting = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) { repository.dictionaryText(target.id) }
            if (text.isBlank()) {
                toast("这个词库是空的")
                return@launch
            }
            val ok = withContext(Dispatchers.IO) { writeText(context, uri, text) }
            toast(if (ok) "已导出「${target.title}」" else "导出失败")
        }
    }

    @Composable
    fun itemCard(item: UserDictRepository.Dictionary) {
        DictionaryCard(
            dictionary = item,
            onOpen = { onOpenDictionary(item) },
            onToggle = { enabled ->
                scope.launch {
                    withContext(Dispatchers.IO) { repository.setDictionaryEnabled(item.id, enabled) }
                    revision++
                    onChanged()
                }
            },
            onExport = {
                exporting = item
                exportLauncher.launch("${item.title}.txt")
            },
            onDelete = { deleting = item },
        )
    }

    SettingsGroup(title = "学习") {
        GlassSwitchPreference(
            title = "学习输入",
            startAction = { SettingIcon(MiuixIcons.Notes) },
            checked = model.state.learnUserInput,
            onCheckedChange = model::setLearnUserInput,
        )
    }

    SettingsGroup(title = "用户词库") {
        ArrowPreference(
            title = "用户词库",
            summary = if (summary.userTotal > 0) buildString {
                append("共 ${summary.userTotal} 条")
                append(" · 手动 ${summary.manual}")
                append(" · 学习 ${summary.learned}")
                if (summary.importedWords > 0) append(" · 导入 ${summary.importedWords}")
            } else {
                "自己的词，可以添加、编辑与导出"
            },
            startAction = { SettingIcon(MiuixIcons.File) },
            onClick = onOpenUser,
        )
        GroupDivider()
        ArrowPreference(
            title = "已屏蔽词",
            summary = "长按删掉的词，在这里恢复",
            startAction = { SettingIcon(MiuixIcons.Delete) },
            onClick = onOpenBlocked,
        )
    }

    if (wordlists.isEmpty()) {
        SettingsGroup(title = "我的词库") {
            Text(
                text = "还没有下载或导入的词表。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    } else {
        SmallTitle(text = "我的词库")
        for (item in wordlists) itemCard(item)
    }

    SettingsGroup(title = "添加") {
        ArrowPreference(
            title = "导入词库",
            summary = "词表、搜狗 / 百度 / 讯飞等输入法的词库备份，自动识别格式",
            startAction = { SettingIcon(MiuixIcons.Import) },
            onClick = onImport,
        )
        GroupDivider()
        ArrowPreference(
            title = "下载常用词库",
            startAction = { SettingIcon(MiuixIcons.Download) },
            onClick = onDownload,
        )
    }

    deleting?.let { item ->
        ConfirmDialog(
            title = "删除「${item.title}」",
            summary = "这个词库的文件与词条会一起删掉，用户词库不受影响。",
            confirm = "删除",
            onDismiss = { deleting = null },
            onConfirm = {
                scope.launch {
                    withContext(Dispatchers.IO) { repository.removeDictionary(item.id) }
                    deleting = null
                    revision++
                    onChanged()
                }
            },
        )
    }
}

/** 用户词库管理：搜索、添加、编辑与删除自己的词；导入的用户词库也在这里看。 */
@Composable
internal fun DictionaryUserPage(
    onChanged: () -> Unit,
    onOpenDictionary: (UserDictRepository.Dictionary) -> Unit = {},
) {
    val context = LocalContext.current
    val repository = remember(context) { UserDictStore.repository(context) }
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<UserWordEntry>>(emptyList()) }
    var manualKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var learnedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var importedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var imports by remember { mutableStateOf<List<UserDictRepository.Dictionary>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<UserWordEntry?>(null) }
    var adding by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var clearingLearned by remember { mutableStateOf(false) }
    var rebuildingLearned by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf<UserDictRepository.Dictionary?>(null) }
    var deletingDictionary by remember { mutableStateOf<UserDictRepository.Dictionary?>(null) }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val target = exporting
        exporting = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) { repository.dictionaryText(target.id) }
            if (text.isBlank()) {
                toast("这个词库是空的")
                return@launch
            }
            val ok = withContext(Dispatchers.IO) { writeText(context, uri, text) }
            toast(if (ok) "已导出「${target.title}」" else "导出失败")
        }
    }

    // 导出整份用户词库；格式由弹窗里选
    var exportDialog by remember { mutableStateOf(false) }
    var exportFormat by remember { mutableStateOf(ExportFormat.TSV) }
    val exportUserLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val format = exportFormat
        scope.launch {
            val all = withContext(Dispatchers.IO) { repository.userEntries() }
            if (all.isEmpty()) {
                toast("用户词库是空的")
                return@launch
            }
            val text = withContext(Dispatchers.IO) { exportText(format, all) }
            val ok = withContext(Dispatchers.IO) { writeText(context, uri, text) }
            toast(if (ok) "已导出 ${all.size} 条 · ${format.label}" else "导出失败")
        }
    }

    LaunchedEffect(revision) {
        withContext(Dispatchers.IO) {
            entries = repository.userEntries()
            manualKeys = repository.baseEntries().map { "${it.word}\t${it.pinyin}" }.toSet()
            learnedKeys = repository.learnedEntries().map { "${it.word}\t${it.pinyin}" }.toSet()
            importedKeys = repository.importedEntries().map { "${it.word}\t${it.pinyin}" }.toSet()
            imports = repository.importedDictionaries()
        }
    }

    // 搜索在后台线程过滤并防抖，词库大时不会卡住每一下输入
    var filtered by remember { mutableStateOf(entries) }
    LaunchedEffect(entries, query) {
        if (query.isBlank()) {
            filtered = entries
            return@LaunchedEffect
        }
        delay(150L)
        val text = query.trim().lowercase().replace(" ", "")
        filtered = withContext(Dispatchers.Default) {
            entries.filter {
                it.word.lowercase().contains(text) ||
                    it.pinyin.replace(" ", "").contains(text)
            }
        }
    }
    val pageCount = ((filtered.size + PAGE_SIZE - 1) / PAGE_SIZE).coerceAtLeast(1)
    val currentPage = page.coerceIn(0, pageCount - 1)
    val shown = filtered.drop(currentPage * PAGE_SIZE).take(PAGE_SIZE)

    SearchField(
        value = query,
        placeholder = "搜索词或拼音",
        onValueChange = {
            query = it
            page = 0
        },
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = buildString {
                append("共 ${entries.size} 条")
                append(" · 手动 ${manualKeys.size}")
                append(" · 学习 ${learnedKeys.size}")
                if (importedKeys.isNotEmpty()) append(" · 导入 ${importedKeys.size}")
            },
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            modifier = Modifier.weight(1f),
        )
        ActionText("添加词条") { adding = true }
    }

    SettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Column {
            if (shown.isEmpty()) {
                Text(
                    text = "没有匹配的词条",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                shown.forEachIndexed { index, entry ->
                    val key = "${entry.word}\t${entry.pinyin}"
                    val imported = key in importedKeys
                    EntryRow(
                        entry = entry,
                        origin = when {
                            key in manualKeys -> "手动"
                            key in learnedKeys -> "学习"
                            imported -> "导入"
                            else -> ""
                        },
                        // 导入的词也能点开改，保存时写回它所在的那份词库
                        onEdit = { editing = entry },
                        onDelete = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    if (imported) {
                                        repository.deleteWordEverywhere(entry.word)
                                    } else {
                                        repository.delete(entry.word, entry.pinyin)
                                    }
                                }
                                revision++
                                onChanged()
                            }
                        },
                    )
                    if (index != shown.lastIndex) GroupDivider()
                }
            }
        }
    }

    if (filtered.size > PAGE_SIZE) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActionText("上一页") { if (currentPage > 0) page = currentPage - 1 }
            Text(
                text = "第 ${currentPage + 1} / $pageCount 页",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
                modifier = Modifier.weight(1f),
            )
            ActionText("下一页") { if (currentPage < pageCount - 1) page = currentPage + 1 }
        }
    }

    if (imports.isNotEmpty()) {
        SmallTitle(text = "导入的词库")
        for (item in imports) {
            DictionaryCard(
                dictionary = item,
                onOpen = { onOpenDictionary(item) },
                onToggle = { enabled ->
                    scope.launch {
                        withContext(Dispatchers.IO) { repository.setDictionaryEnabled(item.id, enabled) }
                        revision++
                        onChanged()
                    }
                },
                onExport = {
                    exporting = item
                    exportLauncher.launch("${item.title}.txt")
                },
                onDelete = { deletingDictionary = item },
            )
        }
    }

    SettingsGroup(title = "维护") {
        ArrowPreference(
            title = "导出词库",
            startAction = { SettingIcon(MiuixIcons.Share) },
            onClick = { exportDialog = true },
        )
        GroupDivider()
        ArrowPreference(
            title = "重建学习词库",
            startAction = { SettingIcon(MiuixIcons.Refresh) },
            onClick = { rebuildingLearned = true },
        )
        GroupDivider()
        ArrowPreference(
            title = "清空手动词库",
            startAction = { SettingIcon(MiuixIcons.Delete) },
            onClick = { clearing = true },
        )
        GroupDivider()
        ArrowPreference(
            title = "清空学过的词",
            startAction = { SettingIcon(MiuixIcons.Delete) },
            onClick = { clearingLearned = true },
        )
    }

    if (adding) {
        WordEditorDialog(
            title = "添加词条",
            initial = null,
            onDismiss = { adding = false },
            onSave = { word, pinyin, count ->
                scope.launch {
                    withContext(Dispatchers.IO) { repository.add(word, pinyin, count) }
                    adding = false
                    revision++
                    onChanged()
                }
            },
        )
    }

    editing?.let { entry ->
        val imported = "${entry.word}\t${entry.pinyin}" in importedKeys
        WordEditorDialog(
            title = "编辑词条",
            initial = entry,
            summary = if (imported) {
                "导入词库里的词，改完写回它所在的那份词库。"
            } else {
                "拼音按音节用空格分隔，词频决定候选顺序。"
            },
            onDismiss = { editing = null },
            onSave = { word, pinyin, count ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        if (imported) {
                            repository.updateImportedEntry(
                                entry.word,
                                entry.pinyin,
                                word,
                                pinyin,
                                count,
                            )
                        } else {
                            repository.update(entry.word, entry.pinyin, word, pinyin, count)
                        }
                    }
                    editing = null
                    revision++
                    onChanged()
                }
            },
        )
    }

    if (exportDialog) {
        ExportFormatDialog(
            summary = "选一种格式，导出整份用户词库（手动词、学习词与导入的词）。",
            onDismiss = { exportDialog = false },
            onPick = { format ->
                exportDialog = false
                exportFormat = format
                exportUserLauncher.launch(format.fileName)
            },
        )
    }

    if (clearing) {
        ConfirmDialog(
            title = "清空手动词库",
            summary = "手动添加的词会全部删除，学习词、导入的词库与整份词库保留。",
            confirm = "清空",
            onDismiss = { clearing = false },
            onConfirm = {
                scope.launch {
                    withContext(Dispatchers.IO) { repository.clearBase() }
                    clearing = false
                    revision++
                    onChanged()
                }
            },
        )
    }

    if (rebuildingLearned) {
        ConfirmDialog(
            title = "重建学习词库",
            summary = "学习词会先备份成词表，再清掉 rime 侧的学习词库并整份重推；学习词本身一条不少。",
            confirm = "重建",
            onDismiss = { rebuildingLearned = false },
            onConfirm = {
                scope.launch {
                    val backup = withContext(Dispatchers.IO) { repository.rebuildLearned() }
                    rebuildingLearned = false
                    revision++
                    onChanged()
                    toast(if (backup == null) "已重建学习词库" else "已重建，学习词备份为「${backup.name}」")
                }
            },
        )
    }

    if (clearingLearned) {
        ConfirmDialog(
            title = "清空学过的词",
            summary = "自动记下的词条与 rime 的选词记录会全部删除，停用「学习输入」后不会再增长。",
            confirm = "清空",
            onDismiss = { clearingLearned = false },
            onConfirm = {
                scope.launch {
                    withContext(Dispatchers.IO) { repository.clearLearned() }
                    clearingLearned = false
                    revision++
                    onChanged()
                }
            },
        )
    }

    deletingDictionary?.let { item ->
        ConfirmDialog(
            title = "删除「${item.title}」",
            summary = "这份导入词库的文件与词条会一起删掉，手动添加与学习的词不受影响。",
            confirm = "删除",
            onDismiss = { deletingDictionary = null },
            onConfirm = {
                scope.launch {
                    withContext(Dispatchers.IO) { repository.removeDictionary(item.id) }
                    deletingDictionary = null
                    revision++
                    onChanged()
                }
            },
        )
    }
}

/** 在线词库下载。 */
@Composable
internal fun DictionaryDownloadPage(
    onChanged: () -> Unit,
    onOpenSogou: () -> Unit = {},
    onOpenGrammarModel: () -> Unit = {},
) {
    val context = LocalContext.current
    val repository = remember(context) { UserDictStore.repository(context) }
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf<List<UserDictRepository.Dictionary>>(emptyList()) }
    var revision by remember { mutableIntStateOf(0) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var deleting by remember { mutableStateOf<DownloadableDictionary?>(null) }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(revision) {
        withContext(Dispatchers.IO) { installed = repository.dictionaries() }
    }

    Text(
        text = "随包推荐的常用词库，均可免费使用。每份词库单独安装、可停用或删除。更多分类见「搜狗词库」。",
        style = MiuixTheme.textStyles.body2,
        color = MiuixTheme.colorScheme.onBackgroundVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )

    for (dict in DictionaryCatalog.all) {
        val existing = installed.firstOrNull { it.id == dict.id }
        DownloadCard(
            dict = dict,
            installed = existing,
            busy = busyId == dict.id,
            progress = if (busyId == dict.id) progress else 0f,
            onInstall = {
                if (busyId != null) return@DownloadCard
                busyId = dict.id
                progress = 0f
                scope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) {
                            val text = DictionaryDownloader.download(dict) { value -> progress = value }
                            repository.installDictionary(
                                UserDictRepository.DictionaryMeta(
                                    id = dict.id,
                                    title = dict.title,
                                    summary = dict.summary,
                                    license = dict.license,
                                    source = UserDictRepository.SOURCE_DOWNLOAD,
                                ),
                                text,
                            )
                        }
                    }
                    busyId = null
                    result.onSuccess {
                        revision++
                        onChanged()
                        toast("已安装「${dict.title}」")
                    }.onFailure {
                        toast(it.message ?: "下载失败")
                    }
                }
            },
            onToggle = { enabled ->
                scope.launch {
                    withContext(Dispatchers.IO) { repository.setDictionaryEnabled(dict.id, enabled) }
                    revision++
                    onChanged()
                }
            },
            onDelete = { deleting = dict },
        )
    }

    SettingsGroup(title = "更多") {
        ArrowPreference(
            title = "搜狗词库",
            startAction = { SettingIcon(MiuixIcons.Download) },
            onClick = onOpenSogou,
        )
        GroupDivider()
        ArrowPreference(
            title = "语言模型",
            summary = "可选下载万象 LTS 大模型，提升长句与九键整句预测",
            startAction = { SettingIcon(MiuixIcons.Download) },
            onClick = onOpenGrammarModel,
        )
    }

    deleting?.let { dict ->
        ConfirmDialog(
            title = "删除「${dict.title}」",
            summary = "该词库会从我的词库里移除，用户词库不受影响。",
            confirm = "删除",
            onDismiss = { deleting = null },
            onConfirm = {
                scope.launch {
                    withContext(Dispatchers.IO) { repository.removeDictionary(dict.id) }
                    deleting = null
                    revision++
                    onChanged()
                }
            },
        )
    }
}

/** 导入结果：整份词表存成词库，rime userdb 存成一份用户词库。 */
internal sealed interface DictionaryImport {

    val dictionary: UserDictRepository.Dictionary

    /** 存成一份可启停的词库。 */
    data class Installed(override val dictionary: UserDictRepository.Dictionary) : DictionaryImport

    /** 存成一份用户词库，候选置顶优先于下载的词库。 */
    data class UserWords(override val dictionary: UserDictRepository.Dictionary) : DictionaryImport
}

/**
 * 导入一个文件。
 *
 * rime userdb（导出文本、tar 备份包、tar.zst 备份包）每份存成单独的用户词库；其余交给
 * [DictionarySniffer] 认格式：词表与各输入法的用户词库备份并进用户词库，分类词库存成一份词库。
 */
internal fun importDictionary(
    context: Context,
    uri: Uri,
): DictionaryImport {
    val repository = UserDictStore.repository(context)
    // 有的文件选择器不给 DISPLAY_NAME，退回路径最后一段
    val name = displayName(context, uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "导入词库"
    val userWords = UserDbImport.read(context, uri)
    if (userWords != null) {
        val title = userDbTitle(name)
        val dictionary = repository.importUserWords(
            UserDictRepository.DictionaryMeta(
                id = importDictionaryId(title, prefix = "user"),
                title = title,
                summary = "从 rime userdb 导入",
                license = "本地文件",
            ),
            userWords,
        )
        return DictionaryImport.UserWords(dictionary)
    }
    val bytes = context.contentResolver.openInputStream(uri)?.use { readLimitedBytes(it) }
        ?: error("无法读取所选文件")
    val file = DictionarySniffer.sniff(bytes, name) ?: error("无法识别这份词库的格式")
    val title = name.substringBeforeLast('.').ifEmpty { file.format }
    if (file.asUserWords) {
        val dictionary = repository.importUserWords(
            UserDictRepository.DictionaryMeta(
                id = importDictionaryId(title, prefix = "user"),
                title = title,
                summary = "从${file.format}导入",
                license = "本地文件",
            ),
            file.entries,
        )
        return DictionaryImport.UserWords(dictionary)
    }
    val dictionary = repository.installEntries(
        UserDictRepository.DictionaryMeta(
            id = importDictionaryId(title),
            title = title,
            summary = if (file.format == "词表") "从文件导入" else file.format,
            license = "本地文件",
            source = UserDictRepository.SOURCE_IMPORT,
        ),
        file.entries,
    )
    return DictionaryImport.Installed(dictionary)
}


/** 流式读完整段文本，超过上限立即报错，不把整份文件读进内存。 */
internal fun readLimited(reader: Reader): String {
    val builder = StringBuilder()
    val buffer = CharArray(8 * 1024)
    while (true) {
        val count = reader.read(buffer)
        if (count < 0) break
        if (builder.length + count > MAX_IMPORT_CHARS) error("词库文件过大")
        builder.append(buffer, 0, count)
    }
    return builder.toString()
}

/** 流式读完整段字节，超过上限立即报错。 */
private fun readLimitedBytes(input: InputStream): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (output.size() + count > MAX_IMPORT_BYTES) error("词库文件过大")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

/** userdb 文件名去掉格式后缀，当用户词库的标题。 */
private fun userDbTitle(name: String): String {
    val suffixes = listOf(".tar.zst", ".userdb.txt", ".userdb", ".tar", ".zst", ".txt")
    var title = name
    while (true) {
        val matched = suffixes.firstOrNull { title.endsWith(it, ignoreCase = true) } ?: break
        if (title.length <= matched.length) break
        title = title.dropLast(matched.length)
    }
    return title.ifEmpty { "导入的用户词库" }
}

/** 导入词库的 id：按标题生成，同一个文件重新导入就是更新。 */
private fun importDictionaryId(title: String, prefix: String = "import"): String {
    val slug = buildString {
        for (char in title.lowercase()) {
            when {
                char in 'a'..'z' || char in '0'..'9' -> append(char)
                char in '一'..'鿿' -> append(char)
                else -> if (isEmpty() || last() != '-') append('-')
            }
        }
    }.trim('-')
    return "$prefix-" + slug.ifEmpty { "dict" }
}

/** 词库来源的中文名。 */
private fun sourceLabel(source: String): String = when (source) {
    UserDictRepository.SOURCE_USER -> "userdb 导入"
    UserDictRepository.SOURCE_IMPORT -> "导入"
    else -> "下载"
}

private fun displayName(context: Context, uri: Uri): String? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()

@Composable
private fun EntryRow(
    entry: UserWordEntry,
    origin: String,
    onEdit: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onEdit == null) Modifier else Modifier.clickable(onClick = onEdit))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.word,
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = entry.pinyin + if (origin.isEmpty()) "" else " · $origin",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
            )
        }
        Text(
            text = formatCount(entry.count),
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
        Spacer(modifier = Modifier.width(12.dp))
        ActionText("删除", color = MiuixTheme.colorScheme.error, onClick = onDelete)
    }
}

/** 一份词库的详情：搜索、分页看词条，单条可以改或删。 */
@Composable
internal fun DictionaryDetailPage(
    dictionary: UserDictRepository.Dictionary?,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val repository = remember(context) { UserDictStore.repository(context) }
    val scope = rememberCoroutineScope()
    val dictionaryId = dictionary?.id
    var current by remember(dictionaryId) { mutableStateOf(dictionary) }
    var entries by remember(dictionaryId) { mutableStateOf<List<UserWordEntry>>(emptyList()) }
    var query by remember(dictionaryId) { mutableStateOf("") }
    var page by remember(dictionaryId) { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<UserWordEntry?>(null) }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    // 导出这份词库；格式由弹窗里选
    var exportDialog by remember { mutableStateOf(false) }
    var exportFormat by remember { mutableStateOf(ExportFormat.TSV) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val id = dictionaryId ?: return@rememberLauncherForActivityResult
        val format = exportFormat
        scope.launch {
            val all = withContext(Dispatchers.IO) { repository.dictionaryEntries(id) }
            if (all.isEmpty()) {
                toast("这个词库是空的")
                return@launch
            }
            val text = withContext(Dispatchers.IO) { exportText(format, all) }
            val ok = withContext(Dispatchers.IO) { writeText(context, uri, text) }
            toast(if (ok) "已导出 ${all.size} 条 · ${format.label}" else "导出失败")
        }
    }

    val detail = current
    if (dictionaryId == null || detail == null) {
        SettingsGroup(title = "词库") {
            Text(
                text = "这个词库已经不在了。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
        return
    }

    // 启用状态与字节数都从仓库重读，详情页不跟着传入的快照变旧
    LaunchedEffect(dictionaryId, revision) {
        withContext(Dispatchers.IO) {
            entries = repository.dictionaryEntries(dictionaryId)
            current = repository.dictionaries().firstOrNull { it.id == dictionaryId }
        }
    }

    // 搜索在后台线程过滤并防抖，几十万条的词库也不会卡住每一下输入
    var filtered by remember(dictionaryId) { mutableStateOf(entries) }
    LaunchedEffect(entries, query) {
        if (query.isBlank()) {
            filtered = entries
            return@LaunchedEffect
        }
        delay(150L)
        val text = query.trim().lowercase().replace(" ", "")
        filtered = withContext(Dispatchers.Default) {
            entries.filter {
                it.word.lowercase().contains(text) ||
                    it.pinyin.replace(" ", "").contains(text)
            }
        }
    }
    val pageCount = ((filtered.size + PAGE_SIZE - 1) / PAGE_SIZE).coerceAtLeast(1)
    val currentPage = page.coerceIn(0, pageCount - 1)
    val shown = filtered.drop(currentPage * PAGE_SIZE).take(PAGE_SIZE)

    SearchField(
        value = query,
        placeholder = "搜索词或拼音",
        onValueChange = {
            query = it
            page = 0
        },
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${sourceLabel(detail.source)} · 共 ${entries.size} 条 · ${formatBytes(detail.bytes)}",
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
            modifier = Modifier.weight(1f),
        )
        GlassSwitch(
            checked = detail.enabled,
            onCheckedChange = { enabled ->
                scope.launch {
                    withContext(Dispatchers.IO) { repository.setDictionaryEnabled(detail.id, enabled) }
                    current = detail.copy(enabled = enabled)
                    onChanged()
                }
            },
        )
    }

    SettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Column {
            if (shown.isEmpty()) {
                Text(
                    text = if (entries.isEmpty()) "这个词库是空的" else "没有匹配的词条",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                shown.forEachIndexed { index, entry ->
                    EntryRow(
                        entry = entry,
                        origin = "",
                        onEdit = { editing = entry },
                        onDelete = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    repository.removeDictionaryEntry(detail.id, entry.word, entry.pinyin)
                                }
                                revision++
                                onChanged()
                            }
                        },
                    )
                    if (index != shown.lastIndex) GroupDivider()
                }
            }
        }
    }

    if (filtered.size > PAGE_SIZE) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActionText("上一页") { if (currentPage > 0) page = currentPage - 1 }
            Text(
                text = "第 ${currentPage + 1} / $pageCount 页",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
                modifier = Modifier.weight(1f),
            )
            ActionText("下一页") { if (currentPage < pageCount - 1) page = currentPage + 1 }
        }
    }

    SettingsGroup(title = "导出") {
        ArrowPreference(
            title = "导出词库",
            startAction = { SettingIcon(MiuixIcons.Share) },
            onClick = { exportDialog = true },
        )
    }

    if (exportDialog) {
        ExportFormatDialog(
            summary = "选一种格式，导出这份词库。",
            onDismiss = { exportDialog = false },
            onPick = { format ->
                exportDialog = false
                exportFormat = format
                exportLauncher.launch(format.fileName)
            },
        )
    }

    editing?.let { entry ->
        WordEditorDialog(
            title = "编辑词条",
            initial = entry,
            onDismiss = { editing = null },
            onSave = { word, pinyin, count ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        repository.updateDictionaryEntry(
                            detail.id,
                            entry.word,
                            entry.pinyin,
                            word,
                            pinyin,
                            count,
                        )
                    }
                    editing = null
                    revision++
                    onChanged()
                }
            },
        )
    }
}

/** 我的词库里的一份词库，点进去看词条。 */
@Composable
private fun DictionaryCard(
    dictionary: UserDictRepository.Dictionary,
    onOpen: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val source = sourceLabel(dictionary.source)
    SettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clickable(onClick = onOpen),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = dictionary.title,
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "$source · ${formatCount(dictionary.count)} 词 · ${formatBytes(dictionary.bytes)}",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                    )
                }
                GlassSwitch(checked = dictionary.enabled, onCheckedChange = onToggle)
            }
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                ActionText("导出") { onExport() }
                Spacer(modifier = Modifier.width(12.dp))
                ActionText("删除", color = MiuixTheme.colorScheme.error) { onDelete() }
            }
        }
    }
}

@Composable
private fun DownloadCard(
    dict: DownloadableDictionary,
    installed: UserDictRepository.Dictionary?,
    busy: Boolean,
    progress: Float,
    onInstall: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    detail: String? = null,
    onCardClick: (() -> Unit)? = null,
) {
    SettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .then(if (onCardClick != null) Modifier.clickable { onCardClick() } else Modifier),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = dict.title,
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = dict.summary,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                    )
                    Text(
                        text = detail ?: "${formatCount(dict.approxCount)} 词 · ${formatBytes(dict.approxBytes)} · ${dict.license}",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                    )
                }
                if (installed != null) {
                    GlassSwitch(checked = installed.enabled, onCheckedChange = onToggle)
                } else if (!busy) {
                    ActionText("下载") { onInstall() }
                }
            }
            when {
                busy -> {
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(progress = progress, modifier = Modifier.fillMaxWidth())
                }

                installed != null -> {
                    Text(
                        text = "已安装 ${formatCount(installed.count)} 词 · ${formatBytes(installed.bytes)}",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                    )
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        ActionText("重新下载") { onInstall() }
                        Spacer(modifier = Modifier.width(12.dp))
                        ActionText("删除", color = MiuixTheme.colorScheme.error) { onDelete() }
                    }
                }
            }
        }
    }
}

/** 词库页的搜索框：和设置页搜索共用同一套玻璃胶囊、灰色提示与按下缩放。 */
@Composable
private fun SearchField(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
) {
    GlassSearchField(
        query = value,
        onQueryChange = onValueChange,
        label = placeholder,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

@Composable
private fun WordEditorDialog(
    title: String,
    initial: UserWordEntry?,
    summary: String = "拼音按音节用空格分隔，词频决定候选顺序。",
    onDismiss: () -> Unit,
    onSave: (String, String, Int) -> Unit,
) {
    var word by remember { mutableStateOf(initial?.word.orEmpty()) }
    var pinyin by remember { mutableStateOf(initial?.pinyin.orEmpty()) }
    var count by remember { mutableStateOf((initial?.count ?: 1).toString()) }

    CenteredDialog(
        show = true,
        title = title,
        summary = summary,
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            EditorField("词", word, { word = it })
            Spacer(modifier = Modifier.height(8.dp))
            EditorField("拼音", pinyin, { pinyin = it })
            Spacer(modifier = Modifier.height(8.dp))
            EditorField("词频", count, { count = it })
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(text = "取消", onClick = onDismiss)
                TextButton(
                    text = "保存",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        val value = count.trim().toIntOrNull() ?: 1
                        onSave(word.trim(), pinyin.trim(), value.coerceIn(1, UserWords.MAX_COUNT))
                    },
                )
            }
        }
    }
}

@Composable
private fun EditorField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
) {
    Text(
        text = label,
        style = MiuixTheme.textStyles.body2,
        color = MiuixTheme.colorScheme.onBackgroundVariant,
    )
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = TextStyle(fontSize = 16.sp, color = MiuixTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .background(MiuixTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

@Composable
internal fun ConfirmDialog(
    title: String,
    summary: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    CenteredDialog(
        show = true,
        title = title,
        summary = summary,
        onDismissRequest = onDismiss,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(text = "取消", onClick = onDismiss)
            TextButton(
                text = confirm,
                colors = ButtonDefaults.textButtonColorsPrimary(),
                onClick = onConfirm,
            )
        }
    }
}

@Composable
private fun ActionText(
    text: String,
    color: androidx.compose.ui.graphics.Color = MiuixTheme.colorScheme.primary,
    onClick: () -> Unit,
) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.body2,
        color = color,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
    )
}

private fun formatCount(value: Int): String = String.format(Locale.CHINA, "%,d", value)

private fun formatBytes(value: Long): String = when {
    value >= 1024 * 1024 -> String.format(Locale.CHINA, "%.1f MB", value / 1024f / 1024f)
    value >= 1024 -> String.format(Locale.CHINA, "%.0f KB", value / 1024f)
    else -> "$value B"
}

/** 搜狗词库站：按分类展开，点一份就是下载、解析、装进「我的词库」。 */
@Composable
internal fun SogouDictionaryPage(onChanged: () -> Unit) {
    val context = LocalContext.current
    val repository = remember(context) { UserDictStore.repository(context) }
    val scope = rememberCoroutineScope()

    var groups by remember { mutableStateOf<List<SogouCategoryGroup>?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var expanded by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var loaded by remember { mutableStateOf<Map<Int, SogouDictionaryPage>>(emptyMap()) }
    var currentPage by remember { mutableStateOf<Map<Int, Int>>(emptyMap()) }
    var loading by remember { mutableStateOf<Int?>(null) }
    var installed by remember { mutableStateOf<List<UserDictRepository.Dictionary>>(emptyList()) }
    var revision by remember { mutableIntStateOf(0) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var deleting by remember { mutableStateOf<DownloadableDictionary?>(null) }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun load(categoryId: Int, page: Int) {
        if (loading != null) return
        loading = categoryId
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { SogouCatalogClient.dictionaries(categoryId, page) }
            }
            loading = null
            result.onSuccess {
                loaded = loaded + (categoryId to it)
                currentPage = currentPage + (categoryId to page)
            }.onFailure { toast(it.message ?: "分类加载失败") }
        }
    }

    LaunchedEffect(reload) {
        failed = null
        groups = null
        runCatching { withContext(Dispatchers.IO) { SogouCatalogClient.groups(refresh = true) } }
            .onSuccess { groups = it }
            .onFailure { failed = it.message ?: "无法访问搜狗词库" }
    }
    LaunchedEffect(revision) {
        installed = withContext(Dispatchers.IO) { repository.dictionaries() }
    }

    Text(
        text = "词库来自搜狗词库站（pinyin.sogou.com/dict），由网友上传；分类与词库列表实时抓取，下载后单独安装。",
        style = MiuixTheme.textStyles.body2,
        color = MiuixTheme.colorScheme.onBackgroundVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
    val list = groups
    when {
        failed != null -> {
            Text(
                text = "抓取失败：$failed",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
                modifier = Modifier.padding(16.dp),
            )
            Row(modifier = Modifier.padding(horizontal = 16.dp)) {
                ActionText("重试") { reload++ }
            }
        }

        list == null -> {
            Text(
                text = "正在读取分类…",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onBackgroundVariant,
                modifier = Modifier.padding(16.dp),
            )
        }

        else -> {
            for (group in list) {
                SettingsGroup(title = group.name) {
                    for (category in group.items) {
                        val open = category.id in expanded
                        val page = loaded[category.id]
                        ArrowPreference(
                            title = category.name,
                            summary = when {
                                loading == category.id -> "读取中…"
                                open && page != null ->
                                    "${page.items.size} 份 · 第 ${currentPage[category.id] ?: 1}/${page.pages} 页"
                                else -> "展开查看词库"
                            },
                            onClick = {
                                expanded = if (open) expanded - category.id else expanded + category.id
                                if (!open && page == null) load(category.id, 1)
                            },
                        )
                        if (open && page != null) {
                            for (item in page.items) {
                                val wrapper = sogouDescriptor(item)
                                val existing = installed.firstOrNull { it.id == wrapper.id }
                                DownloadCard(
                                    dict = wrapper,
                                    installed = existing,
                                    busy = busyId == wrapper.id,
                                    progress = if (busyId == wrapper.id) progress else 0f,
                                    detail = "下载 ${formatCount(item.downloads)} 次 · ${item.updated} · 搜狗网友词库",
                                    onInstall = {
                                        if (busyId != null) return@DownloadCard
                                        busyId = wrapper.id
                                        progress = 0f
                                        scope.launch {
                                            val result = runCatching {
                                                withContext(Dispatchers.IO) {
                                                    val scel = SogouCatalogClient.download(item) { value ->
                                                        progress = value
                                                    }
                                                    repository.installDictionary(
                                                        UserDictRepository.DictionaryMeta(
                                                            id = wrapper.id,
                                                            title = wrapper.title,
                                                            summary = wrapper.summary,
                                                            license = wrapper.license,
                                                            source = UserDictRepository.SOURCE_DOWNLOAD,
                                                        ),
                                                        scel.toDictionaryText(),
                                                    )
                                                }
                                            }
                                            busyId = null
                                            result.onSuccess { dictionary ->
                                                android.util.Log.i("ZgSogou", "installed ${item.name} words=${dictionary.count}")
                                                revision++
                                                onChanged()
                                                toast("已安装「${item.name}」")
                                            }.onFailure { error ->
                                                android.util.Log.w("ZgSogou", "install failed: ${item.name}", error)
                                                toast(error.message ?: "下载失败")
                                            }
                                        }
                                    },
                                    onToggle = { enabled ->
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                repository.setDictionaryEnabled(wrapper.id, enabled)
                                            }
                                            revision++
                                            onChanged()
                                        }
                                    },
                                    onDelete = { deleting = wrapper },
                                    onCardClick = if (existing == null) {
                                        {
                                            if (busyId == null) {
                                                busyId = wrapper.id
                                                progress = 0f
                                                scope.launch {
                                                    val result = runCatching {
                                                        withContext(Dispatchers.IO) {
                                                            val scel = SogouCatalogClient.download(item) { value ->
                                                                progress = value
                                                            }
                                                            repository.installDictionary(
                                                                UserDictRepository.DictionaryMeta(
                                                                    id = wrapper.id,
                                                                    title = wrapper.title,
                                                                    summary = wrapper.summary,
                                                                    license = wrapper.license,
                                                                    source = UserDictRepository.SOURCE_DOWNLOAD,
                                                                ),
                                                                scel.toDictionaryText(),
                                                            )
                                                        }
                                                    }
                                                    busyId = null
                                                    result.onSuccess { dictionary ->
                                                        android.util.Log.i("ZgSogou", "installed ${item.name} words=${dictionary.count}")
                                                        revision++
                                                        onChanged()
                                                        toast("已安装「${item.name}」")
                                                    }.onFailure { error ->
                                                        android.util.Log.w("ZgSogou", "install failed: ${item.name}", error)
                                                        toast(error.message ?: "下载失败")
                                                    }
                                                }
                                            }
                                        }
                                    } else null,
                                )
                            }
                            if (page.pages > 1 && page.items.isNotEmpty()) {
                                val number = currentPage[category.id] ?: 1
                                Row(modifier = Modifier.padding(16.dp)) {
                                    ActionText("上一页") {
                                        load(category.id, if (number <= 1) page.pages else number - 1)
                                    }
                                    Spacer(modifier = Modifier.width(16.dp))
                                    ActionText("下一页") {
                                        load(category.id, if (number >= page.pages) 1 else number + 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    deleting?.let { dict ->
        ConfirmDialog(
            title = "删除「${dict.title}」",
            summary = "该词库会从我的词库里移除，用户词库不受影响。",
            confirm = "删除",
            onDismiss = { deleting = null },
            onConfirm = {
                scope.launch {
                    withContext(Dispatchers.IO) { repository.removeDictionary(dict.id) }
                    deleting = null
                    revision++
                    onChanged()
                }
            },
        )
    }
}

/** 把搜狗词库包装成下载卡片用的描述。 */
private fun sogouDescriptor(item: SogouDictionary): DownloadableDictionary = DownloadableDictionary(
    id = "sogou-${item.id}",
    title = item.name,
    summary = item.sample.take(60).ifBlank { "搜狗网友词库" },
    license = "搜狗网友词库",
    urls = listOf(SogouCatalogParser.downloadUrl(item.id, item.name)),
    approxCount = 0,
    approxBytes = 0,
)

/** 已屏蔽词：长按删掉的词都在这里，可以逐条恢复或整份清空。 */
@Composable
internal fun BlockedWordsPage() {
    val context = LocalContext.current
    var words by remember { mutableStateOf(ZgSettings.blockedWords(context).toList()) }
    var clearing by remember { mutableStateOf(false) }

    fun reload() {
        words = ZgSettings.blockedWords(context).toList()
    }

    SettingsGroup(title = "已屏蔽词", hint = if (words.isEmpty()) null else "${words.size} 条") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            if (words.isEmpty()) {
                Text(
                    text = "还没有屏蔽任何词。候选栏里长按一个词就能把它删掉。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 18.dp),
                )
            }
            words.forEach { word ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = word,
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    ActionText("恢复") {
                        ZgSettings.removeBlockedWord(context, word)
                        reload()
                    }
                }
            }
        }
    }

    if (words.isNotEmpty()) {
        SettingsGroup(title = "维护") {
            ArrowPreference(
                title = "全部恢复",
                summary = "清空这份名单，屏蔽过的词都回到候选栏",
                startAction = { SettingIcon(MiuixIcons.Refresh) },
                onClick = { clearing = true },
            )
        }
    }

    if (clearing) {
        ConfirmDialog(
            title = "恢复全部屏蔽词",
            summary = "名单会清空，这些词重新出现在候选栏。",
            confirm = "恢复",
            onDismiss = { clearing = false },
            onConfirm = {
                ZgSettings.clearBlockedWords(context)
                clearing = false
                reload()
            },
        )
    }
}
