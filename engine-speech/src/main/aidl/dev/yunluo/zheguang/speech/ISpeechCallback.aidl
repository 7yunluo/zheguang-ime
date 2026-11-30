package dev.yunluo.zheguang.speech;

interface ISpeechCallback {
    void onPartial(long sessionId, String text);
    void onSegmentFinal(long sessionId, String text);
    void onFinal(long sessionId, String text);
    void onError(long sessionId, String message);
}
