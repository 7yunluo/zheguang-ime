// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 主进程调用 :inference 推理进程的接口：加载模型与跑一次识别。
package dev.yunluo.zheguang.handwriting;

import android.os.ParcelFileDescriptor;

interface IHandwritingService {

    /** 加载模型；成功返回 true。 */
    boolean loadModel();

    /** 按指定引擎模式在后台异步预热所需模型（不阻塞调用方）。 */
    void warmupMode(String mode);

    /** 推理进程里现在有没有可用的模型会话。 */
    boolean isModelLoaded();

    /** 释放模型会话。 */
    void unloadModel();

    /**
     * 识别一段笔迹。
     *
     * xs / ys 是全部笔迹点的扁平坐标，counts 是每一笔的点数，mode 是引擎模式代号；
     * 返回交替的「字/词, 概率, 标记」字符串数组。
     */
    String[] recognize(in float[] xs, in float[] ys, in int[] counts, int topK, String mode);

    /**
     * 这一笔认出来是 [word]：把它的特征收成用户模板，下次相近的笔迹优先出这个字。
     * 只收单字，笔迹或字为空时什么也不做。
     */
    boolean learn(in float[] xs, in float[] ys, in int[] counts, String word);

    /** 删掉某个字的用户模板；[word] 为空表示全清。返回有没有改动。 */
    boolean forget(String word);

    /** 预热屏幕 OCR 所需的文本检测与识别模型。 */
    boolean warmupScreenOcr();

    /**
     * 识别一张屏幕截图里的全部文字行。
     *
     * imageFd 指向 `[int32 width, int32 height, RGBA_8888 pixels...]` 原始像素文件；
     * 返回每行 7 项展开的数组：[left, top, right, bottom, score, isVertical("1"/"0"), text, ...]。
     */
    String[] recognizeScreen(in ParcelFileDescriptor imageFd);
}
