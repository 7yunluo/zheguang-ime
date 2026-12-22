package dev.yunluo.zheguang.speech;

import dev.yunluo.zheguang.speech.ISpeechCallback;

interface ISpeechService {
    boolean prepare(String modeCode, String modelRootDir, String hotwordsPath, boolean denoiseEnabled, String punctuationMode);
    boolean startSession(long sessionId, String modeCode, String modelRootDir, String languageHint, String hotwordsPath, boolean denoiseEnabled, String punctuationMode, ISpeechCallback callback);
    void feedAudio(long sessionId, in byte[] pcm);

    /** 结束这一轮录音；返回假表示这一轮已经不在，调用方自己收尾。 */
    boolean finishSession(long sessionId);
    void cancelSession(long sessionId);
    void releaseEngine();
}
