// SPDX-FileCopyrightText: 2026 7yunluo
// SPDX-License-Identifier: GPL-3.0-or-later

// 主进程调用 :inference 推理进程的「猜你想打」接口。
package dev.yunluo.zheguang.handwriting;

interface ISentenceGuessService {

    /** 异步或同步预热端侧纠错模型；可用返回 true。 */
    boolean warmup();

    boolean warmupRanking();
    float[] rank(String context, in String[] words);

    /** 使用随包因果语言模型（lm_step.ort）对定稿语音文本执行同音/近音纠错。 */
    String correctVoiceText(String text, in String[] protectedWords, in String[] personalPairs);

    /** 当前推理进程里模型会话是否已就绪。 */
    boolean isModelLoaded();

    /** 释放模型与词表内存（例如用户关闭开关或删除模型后调用）。 */
    void unloadModel();

    /**
     * 对当前首选整句执行端侧 ONNX 语义纠错 + 按键距离联合打分。
     *
     * 无更优猜测或模型未就绪时返回空串。
     */
    String guess(
        String candidate,
        String rawInput,
        String reading,
        String precedingContext,
        String inputKind,
        String doublePinyinScheme,
        boolean traditional,
        String encodedNeighbors,
        in String[] protectedWords
    );
}
