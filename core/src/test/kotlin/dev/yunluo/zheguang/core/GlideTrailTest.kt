// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.yunluo.zheguang.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GlideTrailTest {

    private fun qwertyMetrics(): KeyboardMetrics =
        KeyboardMetricsCalculator.compute(
            layout = KeyboardLayouts.qwerty(showToolbar = false),
            widthPx = 1080,
            heightPx = 840,
            density = 3f,
            posture = DevicePosture.COMPACT,
        )

    private fun nineMetrics(): KeyboardMetrics =
        KeyboardMetricsCalculator.compute(
            layout = KeyboardLayouts.nineKey(showToolbar = false),
            widthPx = 1080,
            heightPx = 840,
            density = 3f,
            posture = DevicePosture.COMPACT,
        )

    private fun traceThroughKeys(keys: List<GlideKey>, chars: String, stepsPerSeg: Int = 8): List<GlidePoint> {
        val byChar = keys.associateBy { it.code }
        val waypoints = chars.map { byChar.getValue(it) }
        val points = ArrayList<GlidePoint>()
        var time = 100L
        for (i in 0 until waypoints.lastIndex) {
            val a = waypoints[i]
            val b = waypoints[i + 1]
            for (s in 0 until stepsPerSeg) {
                val t = s.toFloat() / stepsPerSeg
                points.add(
                    GlidePoint(
                        x = a.centerX + (b.centerX - a.centerX) * t,
                        y = a.centerY + (b.centerY - a.centerY) * t,
                        timeMs = time,
                    ),
                )
                time += 12L
            }
        }
        val last = waypoints.last()
        points.add(GlidePoint(last.centerX, last.centerY, time))
        return points
    }

    @Test
    fun `extracts 26 letter keys from qwerty and 8 digit keys from nineKey`() {
        val letters = GlideTrail.letterKeys(qwertyMetrics())
        assertEquals(('a'..'z').toSet(), letters.map { it.code }.toSet())

        val digits = GlideTrail.nineKeys(nineMetrics())
        assertEquals(('2'..'9').toSet(), digits.map { it.code }.toSet())
    }

    @Test
    fun `rejects tiny tap jitter shorter than glide threshold`() {
        val keys = GlideTrail.letterKeys(qwertyMetrics())
        val aKey = keys.first { it.code == 'a' }
        val tapPoints = listOf(
            GlidePoint(aKey.centerX, aKey.centerY, 100L),
            GlidePoint(aKey.centerX + 3f, aKey.centerY + 2f, 120L),
        )
        assertNull(GlideTrail.analyze(tapPoints, keys))
    }

    @Test
    fun `detects start, corner, pass-through and end anchors on qwerty`() {
        val keys = GlideTrail.letterKeys(qwertyMetrics())
        // the: t -> h -> e (h is a sharp corner between t and e)
        val raw = traceThroughKeys(keys, "the")
        val analyzed = GlideTrail.analyze(raw, keys)
        assertNotNull(analyzed)
        assertEquals('t', analyzed.anchors.first().primaryKey)
        assertEquals('e', analyzed.anchors.last().primaryKey)
        assertTrue(analyzed.anchors.first().corner)
        assertTrue(analyzed.anchors.last().corner)
        val hAnchor = analyzed.anchors.firstOrNull { it.primaryKey == 'h' }
        assertNotNull(hAnchor)
        assertTrue(hAnchor.corner, "h 在 t->h->e 折返处应被识别为拐点")
    }

    @Test
    fun `polylineError ranks matching word trajectory much lower than unrelated word`() {
        val keys = GlideTrail.letterKeys(qwertyMetrics())
        val byChar = keys.associateBy { it.code }
        val raw = traceThroughKeys(keys, "hello")
        val analyzed = GlideTrail.analyze(raw, keys)
        assertNotNull(analyzed)

        val helloCenters = "hello".map { byChar.getValue(it).let { k -> k.centerX to k.centerY } }
        val worldCenters = "world".map { byChar.getValue(it).let { k -> k.centerX to k.centerY } }

        val helloErr = GlideTrail.polylineError(analyzed, helloCenters)
        val worldErr = GlideTrail.polylineError(analyzed, worldCenters)
        assertTrue(helloErr < 0.25f, "匹配轨迹误差应很小: $helloErr")
        assertTrue(helloErr * 3f < worldErr, "helloErr=$helloErr 应远小于 worldErr=$worldErr")
    }

    @Test
    fun `isGlideKey distinguishes letters and nineKey digits`() {
        val letterSpec = KeySpec(KeyAction.TEXT, "A", "a")
        val digitSpec = KeySpec(KeyAction.TEXT, "ABC", "2")
        val numpadSpec = KeySpec(KeyAction.DIGIT, "2", "2")
        assertTrue(GlideTrail.isGlideKey(letterSpec, nineKey = false))
        assertFalse(GlideTrail.isGlideKey(letterSpec, nineKey = true))
        assertTrue(GlideTrail.isGlideKey(digitSpec, nineKey = true))
        assertFalse(GlideTrail.isGlideKey(digitSpec, nineKey = false))
        assertFalse(GlideTrail.isGlideKey(numpadSpec, nineKey = true))
    }
}
