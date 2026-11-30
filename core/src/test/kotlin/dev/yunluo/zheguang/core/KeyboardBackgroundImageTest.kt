// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals

class KeyboardBackgroundImageTest {

    @Test
    fun `竖长图按 cover 裁切后键盘面对应图中段`() {
        val region = KeyboardBackgroundImage().visibleRegion(
            imageWidth = 1080f,
            imageHeight = 2400f,
            faceWidth = 1080f,
            faceHeight = 900f,
            left = 0f,
            top = 0f,
            right = 1080f,
            bottom = 900f,
        )
        assertEquals(0f, region[0], 0.001f)
        assertEquals(0.3125f, region[1], 0.001f)
        assertEquals(1f, region[2], 0.001f)
        assertEquals(0.6875f, region[3], 0.001f)
    }

    @Test
    fun `顶部那一条只取图片靠上的一段`() {
        val region = KeyboardBackgroundImage().visibleRegion(
            imageWidth = 1080f,
            imageHeight = 2400f,
            faceWidth = 1080f,
            faceHeight = 900f,
            left = 0f,
            top = 0f,
            right = 1080f,
            bottom = 144f,
        )
        assertEquals(0.3125f, region[1], 0.001f)
        assertEquals(0.3725f, region[3], 0.001f)
    }

    @Test
    fun `偏移会把取样区域往图片另一侧挪`() {
        val up = KeyboardBackgroundImage(offsetY = -0.5f).visibleRegion(
            imageWidth = 1080f,
            imageHeight = 2400f,
            faceWidth = 1080f,
            faceHeight = 900f,
            left = 0f,
            top = 0f,
            right = 1080f,
            bottom = 900f,
        )
        val down = KeyboardBackgroundImage(offsetY = 0.5f).visibleRegion(
            imageWidth = 1080f,
            imageHeight = 2400f,
            faceWidth = 1080f,
            faceHeight = 900f,
            left = 0f,
            top = 0f,
            right = 1080f,
            bottom = 900f,
        )
        assertEquals(0.5f, up[1], 0.001f)
        assertEquals(0.125f, down[1], 0.001f)
    }

    @Test
    fun `没有尺寸时退回整张图`() {
        val region = KeyboardBackgroundImage().visibleRegion(
            imageWidth = 0f,
            imageHeight = 0f,
            faceWidth = 1080f,
            faceHeight = 900f,
            left = 0f,
            top = 0f,
            right = 1080f,
            bottom = 900f,
        )
        assertEquals(0f, region[0], 0.001f)
        assertEquals(1f, region[3], 0.001f)
    }

    @Test
    fun `模糊半径按图片宽度取比例`() {
        assertEquals(0f, KeyboardBackgroundImage().blurRadiusPx(2000f), 0.001f)
        assertEquals(60f, KeyboardBackgroundImage(blur = 0.5f).blurRadiusPx(2000f), 0.001f)
        // 超出范围收在 0..1 里
        assertEquals(120f, KeyboardBackgroundImage(blur = 3f).blurRadiusPx(2000f), 0.001f)
    }
}
