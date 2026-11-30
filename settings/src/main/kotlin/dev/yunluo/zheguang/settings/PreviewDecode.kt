// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.settings

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** 预览图解码后的最长边。 */
private const val PREVIEW_MAX_PX = 1024

/**
 * 解码主题包里的预览图。
 *
 * 先只读尺寸再按最长边降采样，避免声明超大尺寸的图把位图内存吃满。
 */
internal fun decodePreviewBitmap(bytes: ByteArray, maxPx: Int = PREVIEW_MAX_PX): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width <= 0 || height <= 0) return null
    var sample = 1
    while (width / sample > maxPx || height / sample > maxPx) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}
