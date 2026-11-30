// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import dev.yunluo.zheguang.core.AppearanceScope
import dev.yunluo.zheguang.core.KeyAppearanceCodec
import dev.yunluo.zheguang.core.KeyboardBackgroundImage
import dev.yunluo.zheguang.core.KeyboardBackgrounds
import dev.yunluo.zheguang.core.KeyboardEffectConfig
import dev.yunluo.zheguang.core.KeyboardFonts
import dev.yunluo.zheguang.core.KeyboardLook
import dev.yunluo.zheguang.core.KeyboardMetricsCalculator
import dev.yunluo.zheguang.core.KeyboardThemeMode
import dev.yunluo.zheguang.core.ThemePackage
import dev.yunluo.zheguang.core.ToolbarIconCodec
import java.io.File

/**
 * 按配置导入主题：只把主题文件里被配置过的那几套写进设置，其余配置与全局配色不动。
 *
 * 整份都选中时仍然走 [ThemePresets.apply] 的老路子。
 */
internal object ThemeScopeImport {

    /** 主主题标记落在哪套配置上。 */
    private const val MAIN_SCOPE_KEY = "appearance_main_scope"

    /** 深浅色两套背景压暗各用各的键。 */
    private const val DARKEN_DARK_KEY = "keyboard_background_image_darken"
    private const val DARKEN_LIGHT_KEY = "keyboard_background_image_darken_light"

    /**
     * 这份主题会换到的配置。
     *
     * 主主题那一份会被没单独设过的配置继承，所以文件里带了主主题标记时八套都算在内（没单独设过的那些
     * 缩略图就是主主题的样子）；没有主主题标记的老文件只列它自己带了的配置，一个带后缀的键都没有就按八套算。
     */
    fun presentScopes(contents: ThemePackage.Contents): List<AppearanceScope> {
        if (mainScopeOf(contents) != null) return AppearanceScope.all
        val codes = scopedCodes(contents)
        if (codes.isEmpty()) return AppearanceScope.all
        return AppearanceScope.all.filter { it.code in codes || it.legacyCode in codes }.ifEmpty { AppearanceScope.all }
    }

    /** 这套配置在文件里有没有自己那份值，没有就是跟着主主题走。 */
    fun hasOwnValues(contents: ThemePackage.Contents, scope: AppearanceScope): Boolean {
        val codes = scopedCodes(contents)
        return scope.code in codes || scope.legacyCode in codes
    }

    /** 文件里出现过的配置后缀，形如 `qwerty-portrait-light` 或旧的 `qwerty-portrait`。 */
    private fun scopedCodes(contents: ThemePackage.Contents): Set<String> =
        contents.settings.keys.mapNotNull { key ->
            val at = key.lastIndexOf('@')
            if (at <= 0 || at == key.length - 1) null else key.substring(at + 1)
        }.toSet()

    /** 全部配置都选中时整份换上，否则只写选中的那几套。 */
    fun applySelection(context: Context, contents: ThemePackage.Contents, scopes: Collection<AppearanceScope>) {
        val picked = scopes.toSet()
        if (picked.isEmpty()) return
        if (picked.containsAll(presentScopes(contents))) {
            ThemePresets.apply(context, contents)
            return
        }
        applyScopes(context, contents, picked)
    }

    /** 只写选中的配置：素材落地，再把每套逐键解析后写成自己那份。 */
    fun applyScopes(context: Context, contents: ThemePackage.Contents, scopes: Set<AppearanceScope>) {
        if (scopes.isEmpty()) return
        // 换了主主题那一套之后，没选中的配置会跟着变；先把它们现在的样子钉成自己那份
        val main = mainScopeOf(contents)
        if (main != null && main in scopes) {
            AppearanceScope.all.filter { it !in scopes }.forEach { ZgSettings.freezeAppearanceScope(context, it) }
        }
        val resolved = scopes.associateWith { resolvedValues(contents, it) }
        val wanted = referencedAssets(resolved.values)
        contents.assets.forEach { asset ->
            if ((asset.kind to asset.name) !in wanted) return@forEach
            val file = File(ThemePresets.dirOf(context, asset.kind), asset.name)
            if (!file.isFile || file.length() != asset.bytes.size.toLong()) file.writeBytes(asset.bytes)
        }
        val editor = ZgSettings.sharedPreferences(context).edit()
        resolved.forEach { (scope, values) ->
            values.forEach { (key, raw) -> ThemePresets.decodeInto(editor, ZgSettingsKeys.scopedKey(key, scope), raw) }
        }
        editor.apply()
        KeyboardLookSkins.clearBackgroundImage()
    }

    /**
     * 这套配置在主题文件里的最终值，返回带类型前缀的原样字符串。
     *
     * 依次回落到本配置、主主题、旧布局+朝向、旧朝向后缀与无后缀旧键；文件里一个都没有的键不返回。
     */
    fun resolvedValues(contents: ThemePackage.Contents, scope: AppearanceScope): Map<String, String> {
        val main = mainScopeOf(contents)
        val result = LinkedHashMap<String, String>()
        ZgSettingsKeys.SCOPED_APPEARANCE_KEYS.forEach { key ->
            val name = listOfNotNull(
                ZgSettingsKeys.scopedKey(key, scope),
                main?.takeIf { it != scope }?.let { ZgSettingsKeys.scopedKey(key, it) },
                ZgSettingsKeys.legacyScopedKey(key, scope),
                if (key in ZgSettingsKeys.BACKGROUND_KEYS) {
                    ZgSettingsKeys.backgroundKey(key, scope.orientation)
                } else {
                    null
                },
                key,
            ).firstOrNull { it in contents.settings }
            if (name != null) result[key] = contents.settings.getValue(name)
        }
        return result
    }

    /** 这套配置在这份主题文件里的外观，画缩略图用。 */
    fun lookOf(contents: ThemePackage.Contents, scope: AppearanceScope): PreviewLook {
        val values = resolvedValues(contents, scope)
        val dark = scope.mode == KeyboardThemeMode.DARK
        val cornerRadius = floatAt(values, ZgSettingsKeys.KEY_CORNER_RADIUS, ZgSettings.DEFAULT_KEY_CORNER_RADIUS)
        val background = KeyboardBackgroundImage(
            fileName = textAt(values, ZgSettingsKeys.KEY_BACKGROUND_IMAGE, ""),
            scale = floatAt(values, ZgSettingsKeys.KEY_BACKGROUND_IMAGE_SCALE, 1f).coerceAtLeast(1f),
            offsetX = floatAt(values, ZgSettingsKeys.KEY_BACKGROUND_IMAGE_OFFSET_X, 0f),
            offsetY = floatAt(values, ZgSettingsKeys.KEY_BACKGROUND_IMAGE_OFFSET_Y, 0f),
            alpha = floatAt(values, ZgSettingsKeys.KEY_BACKGROUND_IMAGE_ALPHA, 1f).coerceIn(0f, 1f),
            darken = floatAt(values, if (dark) DARKEN_DARK_KEY else DARKEN_LIGHT_KEY, if (dark) 0.35f else 0f),
            blur = floatAt(values, ZgSettingsKeys.KEY_BACKGROUND_IMAGE_BLUR, 0f).coerceIn(0f, 1f),
        )
        val look = KeyboardLook(
            backgrounds = KeyboardBackgrounds().with(scope.orientation, background),
            keyFillColor = intAt(values, ZgSettingsKeys.KEY_FILL_COLOR, 0),
            keyFillAlpha = floatAt(values, ZgSettingsKeys.KEY_FILL_ALPHA, ZgSettings.DEFAULT_KEY_FILL_ALPHA),
            keyBorderColor = intAt(values, ZgSettingsKeys.KEY_BORDER_COLOR, 0),
            keyBorderAlpha = floatAt(values, ZgSettingsKeys.KEY_BORDER_ALPHA, 1f),
            keyBorderWidthDp = floatAt(values, ZgSettingsKeys.KEY_BORDER_WIDTH_DP, 1f),
            keyShadowEnabled = boolAt(values, ZgSettingsKeys.KEY_SHADOW_ENABLED, true),
            keyAppearances = values[ZgSettingsKeys.KEY_APPEARANCES]
                ?.let(::textOf)
                ?.let(KeyAppearanceCodec::decode)
                .orEmpty(),
            fontFamily = textAt(values, ZgSettingsKeys.KEYBOARD_FONT_FAMILY, KeyboardFonts.DEFAULT),
            fontFile = textAt(values, ZgSettingsKeys.KEYBOARD_FONT_FILE, ""),
            fontScale = floatAt(values, ZgSettingsKeys.KEYBOARD_FONT_SCALE, 1f),
            candidatePillAlpha = floatAt(
                values,
                ZgSettingsKeys.CANDIDATE_PILL_ALPHA,
                ZgSettings.DEFAULT_CANDIDATE_PILL_ALPHA,
            ),
            candidatePillColor = intAt(values, ZgSettingsKeys.CANDIDATE_PILL_COLOR, 0),
            candidateTextScale = floatAt(values, ZgSettingsKeys.CANDIDATE_TEXT_SCALE, 1f),
            fontColor = intAt(values, ZgSettingsKeys.KEYBOARD_FONT_COLOR, 0),
            toolbarBgColor = intAt(values, ZgSettingsKeys.TOOLBAR_BG_COLOR, 0),
            toolbarBgAlpha = floatAt(values, ZgSettingsKeys.TOOLBAR_BG_ALPHA, 1f).coerceIn(0f, 1f),
            toolbarBgImage = textAt(values, ZgSettingsKeys.TOOLBAR_BG_IMAGE, ""),
            toolbarBgImageAlpha = floatAt(values, ZgSettingsKeys.TOOLBAR_BG_IMAGE_ALPHA, 1f).coerceIn(0f, 1f),
            toolbarBgImageScale = floatAt(values, ZgSettingsKeys.TOOLBAR_BG_IMAGE_SCALE, 1f).coerceIn(
                ZgSettings.MIN_BACKGROUND_IMAGE_SCALE,
                ZgSettings.MAX_BACKGROUND_IMAGE_SCALE,
            ),
            toolbarBgImageOffsetX = floatAt(values, ZgSettingsKeys.TOOLBAR_BG_IMAGE_OFFSET_X, 0f).coerceIn(
                -ZgSettings.MAX_TOOLBAR_BG_IMAGE_OFFSET,
                ZgSettings.MAX_TOOLBAR_BG_IMAGE_OFFSET,
            ),
            toolbarBgImageOffsetY = floatAt(values, ZgSettingsKeys.TOOLBAR_BG_IMAGE_OFFSET_Y, 0f).coerceIn(
                -ZgSettings.MAX_TOOLBAR_BG_IMAGE_OFFSET,
                ZgSettings.MAX_TOOLBAR_BG_IMAGE_OFFSET,
            ),
            toolbarIconCornerRatio = floatAt(values, ZgSettingsKeys.TOOLBAR_ICON_CORNER_RATIO, 1f).coerceIn(0f, 1f),
            toolbarIconScale = floatAt(values, ZgSettingsKeys.TOOLBAR_ICON_SCALE, 1f).coerceIn(
                ZgSettings.MIN_TOOLBAR_ICON_SCALE,
                ZgSettings.MAX_TOOLBAR_ICON_SCALE,
            ),
            toolbarIconBorderColor = intAt(values, ZgSettingsKeys.TOOLBAR_ICON_BORDER_COLOR, 0),
            toolbarIconBorderWidthDp = floatAt(values, ZgSettingsKeys.TOOLBAR_ICON_BORDER_WIDTH_DP, 1f)
                .coerceIn(0f, ZgSettings.MAX_TOOLBAR_ICON_BORDER_WIDTH_DP),
            toolbarIcons = values[ZgSettingsKeys.TOOLBAR_ICONS]
                ?.let(::textOf)
                ?.let(ToolbarIconCodec::decode)
                .orEmpty(),
        )
        return PreviewLook(
            look = look,
            boardAlpha = floatAt(values, ZgSettingsKeys.KEYBOARD_ALPHA, ZgSettings.DEFAULT_KEYBOARD_ALPHA),
            cornerRadiusDp = cornerRadius,
            boardCornerRadiusDp = floatAt(values, ZgSettingsKeys.KEYBOARD_CORNER_RADIUS, cornerRadius),
            keyGapDp = floatAt(values, ZgSettingsKeys.KEY_GAP_DP, KeyboardMetricsCalculator.DEFAULT_KEY_GAP_DP),
        )
    }

    /**
     * 按给定尺寸画这套配置的缩略图。
     *
     * @param cache 同一批缩略图之间共用的位图缓存，背景图与贴图只解一次
     */
    fun thumbnail(
        context: Context,
        contents: ThemePackage.Contents,
        scope: AppearanceScope,
        widthPx: Int,
        heightPx: Int,
        cache: MutableMap<String, Bitmap?>,
    ): Bitmap? {
        val preview = lookOf(contents, scope)
        val dark = scope.mode == KeyboardThemeMode.DARK
        val source = contents.settings[ZgSettingsKeys.KEYBOARD_COLOR_SOURCE]
            ?.let(::textOf)
            ?: ZgSettings.keyboardColorSource(context)
        val seed = contents.settings[ZgSettingsKeys.KEYBOARD_SEED_COLOR]
            ?.let(::intOf)
            ?: ZgSettings.keyboardSeedColor(context)
        val skin = KeyboardLookSkins.skin(
            context = context,
            dark = dark,
            backgroundImage = assetDrawable(
                context,
                contents,
                ThemePackage.AssetKind.BACKGROUND,
                preview.look.backgrounds[scope.orientation].fileName,
                widthPx,
                cache,
            ),
            look = preview.look,
            boardAlpha = preview.boardAlpha,
            cornerRadiusDp = preview.cornerRadiusDp,
            boardCornerRadiusDp = preview.boardCornerRadiusDp,
            orientation = scope.orientation,
            tokens = KeyboardPalettes.tokensOf(source, seed, dark),
            toolbarBackgroundImage = assetDrawable(
                context,
                contents,
                ThemePackage.AssetKind.BACKGROUND,
                preview.look.toolbarBgImage,
                widthPx,
                cache,
            ),
        )
        return renderPreviewThumbnail(
            context = context,
            spec = previewLayoutSpec(context, scope.layout, showToolbar = true),
            skin = skin,
            effectConfig = KeyboardEffectConfig(),
            widthPx = widthPx,
            heightPx = heightPx,
            stickerProvider = { name ->
                assetDrawable(context, contents, ThemePackage.AssetKind.KEY_STICKER, name, widthPx, cache)
                    ?: KeyboardLookSkins.sticker(context, name)
            },
            punctMarks = emptyList(),
            keyGapDp = preview.keyGapDp,
        )
    }

    /** 这套主题的预览图：按它的主主题那套配置现画一张。 */
    fun previewBitmap(
        context: Context,
        contents: ThemePackage.Contents,
        widthPx: Int = PRESET_THUMB_PX,
    ): Bitmap? = thumbnail(
        context = context,
        contents = contents,
        scope = previewScope(context, contents),
        widthPx = widthPx,
        heightPx = (widthPx / PRESET_THUMB_RATIO).toInt().coerceAtLeast(1),
        cache = HashMap(),
    )

    /** 文件里没带预览图就现画一张补上，免得预设列表里是一张空白卡。 */
    fun withPreview(context: Context, contents: ThemePackage.Contents): ThemePackage.Contents {
        if (contents.preview != null) return contents
        val bitmap = previewBitmap(context, contents) ?: return contents
        return ThemePackage.Contents(contents.name, contents.settings, contents.assets, ThemePresets.encodePreview(bitmap))
    }

    /** 预览用哪一套：文件里的主主题，没有就它列出来的第一套。 */
    private fun previewScope(context: Context, contents: ThemePackage.Contents): AppearanceScope =
        mainScopeOf(contents) ?: presentScopes(contents).firstOrNull() ?: ZgSettings.appearanceScope(context)

    /** 主主题标记指向的那套配置。 */
    private fun mainScopeOf(contents: ThemePackage.Contents): AppearanceScope? =
        contents.settings[MAIN_SCOPE_KEY]?.let(::textOf)?.let(AppearanceScope::fromCode)

    /** 这批配置引用到的素材。 */
    private fun referencedAssets(values: Collection<Map<String, String>>): Set<Pair<ThemePackage.AssetKind, String>> {
        val result = HashSet<Pair<ThemePackage.AssetKind, String>>()
        values.forEach { map ->
            textAt(map, ZgSettingsKeys.KEY_BACKGROUND_IMAGE, "").takeIf { it.isNotEmpty() }?.let {
                result += ThemePackage.AssetKind.BACKGROUND to it
            }
            textAt(map, ZgSettingsKeys.TOOLBAR_BG_IMAGE, "").takeIf { it.isNotEmpty() }?.let {
                result += ThemePackage.AssetKind.BACKGROUND to it
            }
            textAt(map, ZgSettingsKeys.KEYBOARD_FONT_FILE, "").takeIf { it.isNotEmpty() }?.let {
                result += ThemePackage.AssetKind.FONT to it
            }
            textAt(map, ZgSettingsKeys.KEY_STICKER_IMAGES, "").split('\n').filter { it.isNotEmpty() }.forEach {
                result += ThemePackage.AssetKind.EFFECT_STICKER to it
            }
            map[ZgSettingsKeys.KEY_APPEARANCES]?.let(::textOf)?.let(KeyAppearanceCodec::decode)?.values?.forEach {
                if (it.stickerFile.isNotEmpty()) result += ThemePackage.AssetKind.KEY_STICKER to it.stickerFile
            }
            map[ZgSettingsKeys.TOOLBAR_ICONS]?.let(::textOf)?.let(ToolbarIconCodec::decode)?.values?.forEach {
                if (it.isNotEmpty()) result += ThemePackage.AssetKind.KEY_STICKER to it
            }
        }
        return result
    }

    /**
     * 主题包里的素材解成图，同一个文件在一批缩略图里只解一次。
     *
     * @param targetPx 解码后的长边上限，按缩略图尺寸采样，别把整张原图解进内存
     */
    private fun assetDrawable(
        context: Context,
        contents: ThemePackage.Contents,
        kind: ThemePackage.AssetKind,
        name: String,
        targetPx: Int,
        cache: MutableMap<String, Bitmap?>,
    ): Drawable? {
        if (name.isEmpty()) return null
        val key = "${kind.folder}/$name@$targetPx"
        val bitmap = if (cache.containsKey(key)) {
            cache[key]
        } else {
            val bytes = contents.assets.firstOrNull { it.kind == kind && it.name == name }?.bytes
            val decoded = bytes?.let { decodeSampled(it, targetPx) }
            cache[key] = decoded
            decoded
        }
        return bitmap?.let { BitmapDrawable(context.resources, it) }
    }

    /** 按长边上限采样解码。 */
    private fun decodeSampled(bytes: ByteArray, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= targetPx.coerceAtLeast(1)) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }.getOrNull()
    }

    private fun textAt(values: Map<String, String>, key: String, fallback: String): String =
        values[key]?.let(::textOf) ?: fallback

    private fun floatAt(values: Map<String, String>, key: String, fallback: Float): Float =
        values[key]?.let(::floatOf) ?: fallback

    private fun intAt(values: Map<String, String>, key: String, fallback: Int): Int =
        values[key]?.let(::intOf) ?: fallback

    private fun boolAt(values: Map<String, String>, key: String, fallback: Boolean): Boolean =
        values[key]?.let(::boolOf) ?: fallback

    private fun textOf(raw: String): String? = when (raw.substringBefore(':')) {
        "s", "set" -> raw.substringAfter(':')
        else -> null
    }

    private fun floatOf(raw: String): Float? =
        if (raw.substringBefore(':') == "f") raw.substringAfter(':').toFloatOrNull() else null

    private fun intOf(raw: String): Int? =
        if (raw.substringBefore(':') in setOf("i", "l")) raw.substringAfter(':').toIntOrNull() else null

    private fun boolOf(raw: String): Boolean? =
        if (raw.substringBefore(':') == "b") raw.substringAfter(':').toBooleanStrictOrNull() else null
}
