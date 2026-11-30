// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.yunluo.zheguang.core.AppearanceScope
import dev.yunluo.zheguang.core.ThemePackage
import kotlinx.coroutines.yield
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.HashMap

/** 缩略图按预设卡片那套尺寸画，跟「当前主题」那张一样铺满卡片。 */
private const val SCOPE_THUMB_PX = PRESET_THUMB_PX

/** 缩略图网格最多多高，超出的部分滚。 */
private val SCOPE_GRID_MAX_HEIGHT = 320.dp

/** 网格里两张卡之间的间距。 */
private val SCOPE_CARD_GAP = 8.dp

/**
 * 导入主题时挑配置：列出主题文件里被配置过的每一套，带缩略图，勾哪几套就只换上哪几套。
 *
 * @param contents 已经读进内存的主题包，缩略图按它里面的设置现画
 * @param extraLabel 第三个动作的文案，为空时不显示
 * @param onConfirm 选中的配置，全部选中时等价于整份换上
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemeScopesDialog(
    contents: ThemePackage.Contents,
    extraLabel: String? = null,
    confirmLabel: String = "导入选中",
    onDismiss: () -> Unit,
    onExtra: (() -> Unit)? = null,
    onConfirm: (List<AppearanceScope>) -> Unit,
) {
    val context = LocalContext.current
    val scopes = remember(contents) { ThemeScopeImport.presentScopes(contents) }
    // 文件里没单独设过的那几套，缩略图就是主主题的样子
    val inherited = remember(contents) {
        scopes.filterNot { ThemeScopeImport.hasOwnValues(contents, it) }.map { it.code }.toSet()
    }
    var picked by remember(contents) { mutableStateOf(scopes.map { it.code }.toSet()) }
    val chosen = scopes.filter { it.code in picked }
    val thumbnailCache = remember(contents) { HashMap<String, Bitmap?>() }
    val thumbHeightPx = (SCOPE_THUMB_PX / PRESET_THUMB_RATIO).toInt().coerceAtLeast(1)
    val thumbnails by produceState<Map<String, ImageBitmap?>>(emptyMap(), contents) {
        scopes.forEach { scope ->
            // 一张一张画，画好一张先亮一张，别把整段合成卡住
            yield()
            val image = runCatching {
                // 按预设卡片那套尺寸画（键高不会被最小行高顶到），再缩一半显示，省内存
                val full = ThemeScopeImport.thumbnail(context, contents, scope, SCOPE_THUMB_PX, thumbHeightPx, thumbnailCache)
                full?.let { Bitmap.createScaledBitmap(it, it.width / 2, it.height / 2, true) }
                    ?: full
            }.getOrNull()?.asImageBitmap()
            value = value + (scope.code to image)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        SettingsCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "「${contents.name}」",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "这个主题会换到 ${scopes.size} 套配置，勾哪几套就只换上哪几套；标着「跟随主主题」的是照主主题那份来，没勾中的配置保持现在的样子",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "已选 ${chosen.size} / ${scopes.size}",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onBackgroundVariant,
                    )
                    Text(
                        text = if (chosen.size == scopes.size) "全不选" else "全选",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                picked = if (chosen.size == scopes.size) {
                                    emptySet()
                                } else {
                                    scopes.map { it.code }.toSet()
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = SCOPE_GRID_MAX_HEIGHT)
                        .verticalScroll(rememberScrollState()),
                ) {
                    // 两列卡片：宽度留出两侧间距，免得取整后一行放不下两张
                    val cardWidth = ((maxWidth - SCOPE_CARD_GAP * 2) / 2).coerceAtLeast(96.dp)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(SCOPE_CARD_GAP),
                        verticalArrangement = Arrangement.spacedBy(SCOPE_CARD_GAP),
                    ) {
                        scopes.forEach { scope ->
                            ScopePickCard(
                                scope = scope,
                                image = thumbnails[scope.code],
                                picked = scope.code in picked,
                                inherited = scope.code in inherited,
                                width = cardWidth,
                                onClick = {
                                    picked = if (scope.code in picked) {
                                        picked - scope.code
                                    } else {
                                        picked + scope.code
                                    }
                                },
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(text = "取消", onClick = onDismiss)
                    if (extraLabel != null && onExtra != null) {
                        TextButton(text = extraLabel, onClick = onExtra)
                    }
                    TextButton(
                        text = confirmLabel,
                        enabled = chosen.isNotEmpty(),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = { onConfirm(chosen) },
                    )
                }
            }
        }
    }
}

/** 设置页那套配色包一层，透明 Activity 里弹出的浮窗用。 */
@Composable
internal fun ThemeDialogTheme(dark: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val source = ZgSettings.keyboardColorSource(context)
    val seed = if (source == ZgSettings.COLOR_SOURCE_CUSTOM) {
        ZgSettings.keyboardSeedColor(context)
    } else {
        remember(source, dark) { KeyboardPalettes.systemSeed(context) }
    }
    val colors = remember(source, seed, dark) { settingsColors(settingsScheme(source, seed, dark)) }
    MiuixTheme(colors = colors) { content() }
}

/** 一张配置卡：缩略图加配置名，点一下换选中。 */@Composable
private fun ScopePickCard(
    scope: AppearanceScope,
    image: ImageBitmap?,
    picked: Boolean,
    inherited: Boolean,
    width: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .width(width)
            .clip(shape)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(PRESET_THUMB_RATIO)
                .clip(shape)
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .border(
                    width = if (picked) 2.5.dp else 1.dp,
                    color = if (picked) primary else MiuixTheme.colorScheme.outline,
                    shape = shape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(shape),
                )
            } else {
                Text(text = "Aa", fontSize = 18.sp, color = MiuixTheme.colorScheme.onBackgroundVariant)
            }
            if (picked) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "✓",
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
        Text(
            text = scope.label,
            fontSize = 12.sp,
            maxLines = 1,
            color = if (picked) primary else MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 6.dp, bottom = if (inherited) 0.dp else 2.dp),
        )
        if (inherited) {
            Text(
                text = "跟随主主题",
                fontSize = 10.sp,
                color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
    }
}
