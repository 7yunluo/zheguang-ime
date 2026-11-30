// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import dev.yunluo.zheguang.core.AppearanceScope
import dev.yunluo.zheguang.core.ThemePackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 从别的应用打开或分享过来的 `.77ime` 主题文件：先校验，再挑要换上哪几套配置。
 */
class ThemeImportActivity : ComponentActivity() {

    /** 校验通过的主题包，非空时弹挑配置的浮窗。 */
    private var pending by mutableStateOf<ThemePackage.Contents?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = sourceUri(intent)
        if (uri == null) {
            finish()
            return
        }
        setContent {
            val contents = pending
            ThemeDialogTheme(dark = uiDark()) {
                if (contents != null) {
                    ThemeScopesDialog(
                        contents = contents,
                        extraLabel = "只存进预设",
                        onDismiss = { finish() },
                        onExtra = { finishImport(contents, scopes = null) },
                        onConfirm = { scopes -> finishImport(contents, scopes) },
                    )
                }
            }
        }
        lifecycleScope.launch {
            val contents = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openInputStream(uri)?.use { ThemePackage.read(it) }
                }.onFailure { Log.w(TAG, "读取主题文件失败：$uri", it) }.getOrNull()
            }
            if (contents == null) {
                toast("这不是晢珖主题文件")
                finish()
                return@launch
            }
            pending = contents
        }
    }

    /**
     * 存进预设，按选中的几套配置换上，然后打开外观页。
     *
     * @param scopes 为空表示只存进预设、不动当前外观
     */
    private fun finishImport(contents: ThemePackage.Contents, scopes: List<AppearanceScope>?) {
        pending = null
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    ThemePresets.save(this@ThemeImportActivity, ThemeScopeImport.withPreview(this@ThemeImportActivity, contents))
                    scopes?.let { ThemeScopeImport.applySelection(this@ThemeImportActivity, contents, it) }
                }.isSuccess
            }
            toast(
                when {
                    !ok -> "导入失败了"
                    scopes == null -> "已存进预设「${contents.name}」"
                    else -> "已换上「${contents.name}」的 ${scopes.size} 套配置"
                },
            )
            if (ok) {
                startActivity(
                    Intent(this@ThemeImportActivity, SettingsActivity::class.java)
                        .putExtra(SettingsIntents.EXTRA_OPEN_APPEARANCE, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
            }
            finish()
        }
    }

    /** 打开方式给的是 data，分享给的是 EXTRA_STREAM。 */
    private fun sourceUri(intent: Intent?): Uri? {
        if (intent == null) return null
        intent.data?.let { return it }
        if (intent.action != Intent.ACTION_SEND) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }

    /** 浮窗跟随设置页的深浅色。 */
    private fun uiDark(): Boolean = when (ZgSettings.themeMode(this)) {
        ZgSettings.THEME_DARK -> true
        ZgSettings.THEME_LIGHT -> false
        else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    private fun toast(text: String) {
        Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val TAG = "ThemeImport"
    }
}
