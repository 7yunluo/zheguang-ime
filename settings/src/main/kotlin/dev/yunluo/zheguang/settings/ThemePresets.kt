// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import dev.yunluo.zheguang.core.AppearanceScope
import dev.yunluo.zheguang.core.KeyboardOrientation
import dev.yunluo.zheguang.core.ThemePackage
import java.io.ByteArrayOutputStream
import java.io.File
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * 键盘主题预设：把外观与特效连同用到的素材打成一个 `.77ime` 文件，可以保存、套用、导入与导出。
 */
internal object ThemePresets {

    /** 预设目录每变一次加一，列表据此重读。 */
    var revision by mutableIntStateOf(0)
        private set

    /** 预设目录变了，通知列表重读。 */
    fun touch() {
        revision++
    }

    /** 老版本那一套全局外观键，套用主题时一并清掉，免得回落值盖掉新主题。 */
    private val LEGACY_APPEARANCE_KEYS: List<String> = ZgSettingsKeys.ALL_LEGACY_APPEARANCE_KEYS

    /** 主题文件里保存的设置键：全局配色，加上八套外观配置各自的键（特效也在里面）。 */
    val THEME_KEYS: List<String> = listOf(
        ZgSettingsKeys.THEME_MODE,
        ZgSettingsKeys.APPEARANCE_MAIN_SCOPE,
        ZgSettingsKeys.KEYBOARD_COLOR_SOURCE,
        ZgSettingsKeys.KEYBOARD_SEED_COLOR,
    ) + ZgSettingsKeys.ALL_SCOPED_APPEARANCE_KEYS + LEGACY_APPEARANCE_KEYS

    /** 一个已保存的预设。 */
    class Preset(val file: File, val name: String, val preview: ByteArray?)

    /** 预设存放目录。 */
    fun presetsDir(context: Context): File =
        File(ZgSettings.appearanceDir(context), PRESET_DIR_NAME).apply { if (!exists()) mkdirs() }

    /** 按当前设置打包，素材一起带上。 */
    fun capture(context: Context, name: String, preview: Bitmap?): ThemePackage.Contents {
        val prefs = ZgSettings.sharedPreferences(context)
        val all = prefs.all
        val settings = THEME_KEYS.mapNotNull { key -> all[key]?.let { value -> encode(value)?.let { key to it } } }.toMap()
        return ThemePackage.Contents(
            name = name.ifBlank { "未命名主题" },
            settings = settings,
            assets = referencedAssets(context),
            preview = preview?.let(::encodePreview),
        )
    }

    /** 换上一套主题：先把素材放进各自目录，再整批替换外观与特效设置。 */
    fun apply(context: Context, contents: ThemePackage.Contents) {
        contents.assets.forEach { asset ->
            val file = File(dirOf(context, asset.kind), asset.name)
            if (!file.isFile || file.length() != asset.bytes.size.toLong()) file.writeBytes(asset.bytes)
        }
        val editor = ZgSettings.sharedPreferences(context).edit()
        // 文件里没有的键回到默认值，免得留着上一套主题的残余
        THEME_KEYS.forEach { editor.remove(it) }
        contents.settings.forEach { (key, value) ->
            if (key in THEME_KEYS) decodeInto(editor, key, value)
        }
        editor.apply()
        KeyboardLookSkins.clearBackgroundImage()
    }

    /** 所有外观与特效回到默认，素材文件不动。 */
    fun resetToDefault(context: Context) {
        val editor = ZgSettings.sharedPreferences(context).edit()
        THEME_KEYS.forEach { editor.remove(it) }
        editor.apply()
        KeyboardLookSkins.clearBackgroundImage()
    }

    /** 已保存的预设，按保存时间从新到旧。 */
    fun list(context: Context): List<Preset> =
        presetsDir(context).listFiles { file -> file.extension == ThemePackage.EXTENSION }
            .orEmpty()
            .sortedByDescending { it.lastModified() }
            .mapNotNull { file ->
                runCatching {
                    val contents = file.inputStream().use { ThemePackage.read(it, includeAssets = false) }
                    Preset(file, contents.name, contents.preview)
                }.getOrNull()
            }

    /** 存成一个新预设；已有同名且设置完全一样的就换成新的这份（缩略图跟着刷新），只挪到最前面。 */
    fun save(context: Context, contents: ThemePackage.Contents): File {
        duplicateOf(context, contents)?.let { existing ->
            existing.outputStream().use { ThemePackage.write(it, contents) }
            existing.setLastModified(System.currentTimeMillis())
            touch()
            return existing
        }
        val file = File(presetsDir(context), "preset_${System.currentTimeMillis()}.${ThemePackage.EXTENSION}")
        file.outputStream().use { ThemePackage.write(it, contents) }
        touch()
        return file
    }

    /** 用新内容覆盖已保存的预设文件，并刷新修改时间。 */
    fun overwrite(target: File, contents: ThemePackage.Contents) {
        target.outputStream().use { ThemePackage.write(it, contents) }
        target.setLastModified(System.currentTimeMillis())
        touch()
    }

    /** 找一个名字和设置都相同的已存预设。 */
    private fun duplicateOf(context: Context, contents: ThemePackage.Contents): File? =
        presetsDir(context).listFiles { file -> file.extension == ThemePackage.EXTENSION }
            .orEmpty()
            .firstOrNull { file ->
                runCatching {
                    val existing = file.inputStream().use { ThemePackage.read(it, includeAssets = false) }
                    existing.name == contents.name && existing.settings == contents.settings
                }.getOrDefault(false)
            }

    /** 读一个预设文件。 */
    fun read(file: File): ThemePackage.Contents = file.inputStream().use { ThemePackage.read(it) }

    /** 从外部读一个主题文件，校验不过就抛 [dev.yunluo.zheguang.core.ThemePackageException]。 */
    fun readFrom(context: Context, uri: Uri): ThemePackage.Contents =
        context.contentResolver.openInputStream(uri)?.use { ThemePackage.read(it) }
            ?: throw dev.yunluo.zheguang.core.ThemePackageException("打不开这个文件")

    /** 把主题写到外部文件。 */
    fun exportTo(context: Context, uri: Uri, contents: ThemePackage.Contents) {
        context.contentResolver.openOutputStream(uri, "wt")?.use { ThemePackage.write(it, contents) }
            ?: throw dev.yunluo.zheguang.core.ThemePackageException("写不进这个位置")
    }

    /** 导出时建议的文件名。 */
    fun fileNameOf(name: String): String {
        val base = name.trim().replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").ifEmpty { "晢珖主题" }
        return "$base.${ThemePackage.EXTENSION}"
    }

    /** 当前设置里用到的素材文件。 */
    private fun referencedAssets(context: Context): List<ThemePackage.Asset> {
        val assets = ArrayList<ThemePackage.Asset>()
        fun add(kind: ThemePackage.AssetKind, name: String) {
            if (name.isEmpty() || !ThemePackage.isSafeName(name)) return
            if (assets.any { it.kind == kind && it.name == name }) return
            val file = File(dirOf(context, kind), name)
            if (file.isFile) assets += ThemePackage.Asset(kind, name, file.readBytes())
        }
        // 八套配置的素材都带上，换主题时哪一套都不缺图
        AppearanceScope.all.forEach { scope ->
            KeyboardOrientation.entries.forEach { orientation ->
                val background = ZgSettings.keyboardBackgroundImage(context, scope.copy(orientation = orientation))
                add(ThemePackage.AssetKind.BACKGROUND, background.fileName)
            }
            add(ThemePackage.AssetKind.BACKGROUND, ZgSettings.toolbarBgImage(context, scope))
            add(ThemePackage.AssetKind.FONT, ZgSettings.keyboardFontFile(context, scope))
            ZgSettings.keyAppearances(context, scope).values.map { it.stickerFile }.distinct()
                .forEach { add(ThemePackage.AssetKind.KEY_STICKER, it) }
            ZgSettings.toolbarIcons(context, scope).values.distinct()
                .forEach { add(ThemePackage.AssetKind.KEY_STICKER, it) }
        }
        // 贴图池可能按配置各存一份，八套里用到的自选图片都带上
        AppearanceScope.all.flatMap { scope -> ZgSettings.keyStickerImageNames(context, scope) }
            .distinct()
            .forEach { add(ThemePackage.AssetKind.EFFECT_STICKER, it) }
        return assets
    }

    /** 每类素材的存放目录。 */
    internal fun dirOf(context: Context, kind: ThemePackage.AssetKind): File = when (kind) {
        ThemePackage.AssetKind.BACKGROUND -> ZgSettings.keyBackgroundImageDir(context)
        ThemePackage.AssetKind.KEY_STICKER -> ZgSettings.keyStickerImageDir(context)
        ThemePackage.AssetKind.FONT -> ZgSettings.fontDir(context)
        ThemePackage.AssetKind.EFFECT_STICKER -> ZgSettings.stickerDir(context).apply { if (!exists()) mkdirs() }
    }

    /** 设置值带上类型前缀写进清单。 */
    private fun encode(value: Any): String? = when (value) {
        is String -> "s:$value"
        is Boolean -> "b:$value"
        is Int -> "i:$value"
        is Long -> "l:$value"
        is Float -> "f:$value"
        is Set<*> -> "set:" + value.filterIsInstance<String>().joinToString(SET_SEPARATOR)
        else -> null
    }

    /** 按类型前缀写回设置，认不出的值跳过。 */
    internal fun decodeInto(editor: android.content.SharedPreferences.Editor, key: String, value: String) {
        val type = value.substringBefore(':')
        val raw = value.substringAfter(':', "")
        when (type) {
            "s" -> editor.putString(key, raw)
            "b" -> raw.toBooleanStrictOrNull()?.let { editor.putBoolean(key, it) }
            "i" -> raw.toIntOrNull()?.let { editor.putInt(key, it) }
            "l" -> raw.toLongOrNull()?.let { editor.putLong(key, it) }
            "f" -> raw.toFloatOrNull()?.let { editor.putFloat(key, it) }
            "set" -> editor.putStringSet(key, raw.split(SET_SEPARATOR).filter { it.isNotEmpty() }.toSet())
        }
    }

    /** 预览图缩到长边 [PREVIEW_MAX_PX] 存成 PNG。 */
    internal fun encodePreview(bitmap: Bitmap): ByteArray {
        val longest = maxOf(bitmap.width, bitmap.height).coerceAtLeast(1)
        val scaled = if (longest > PREVIEW_MAX_PX) {
            val ratio = PREVIEW_MAX_PX.toFloat() / longest
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * ratio).toInt().coerceAtLeast(1),
                (bitmap.height * ratio).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        return ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private const val PRESET_DIR_NAME = "presets"
    private const val SET_SEPARATOR = "\u001F"
    private const val PREVIEW_MAX_PX = 640
}
