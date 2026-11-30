# engine-rime

librime 的 Kotlin 入口与 JNI 薄层。

## 使用

```kotlin
val engine = RimeEngine.createOrNull(context) ?: return   // 起不来就没有候选
```

`RimeEngine.createOrNull` 会懒加载 `libzheguang_rime.so`，把 `assets/rime` 复制到
私有目录并执行首次部署；任何一步失败都返回 null（不再回落纯 Kotlin 引擎）。

```kotlin
val rime = RimeEngine.createOrNull(context) ?: return
rime.deployMillis           // 首次部署耗时
rime.schemaList()           // [Schema(id, name)]
rime.selectSchema("zheguang_pinyin")
rime.setOption("ascii_mode", false)
rime.commitComposition()    // 提交当前组字并取回上屏文本
rime.close()
```

## JNI 接口

`RimeNative` 暴露 `setup`、`deploy`、`createSession`、`destroySession`、
`selectSchema`、`schemaList`、`processKey`、`getContext`、`getCommit`、
`setOption`、`commitComposition`、`clearComposition`、`selectCandidate`。

原生库名 `libzheguang_rime.so`，ABI 为 `arm64-v8a` 与 `x86_64`。

## 数据

`src/main/assets/rime/`：

- `default.yaml`：`schema_list` 只含 `zheguang_pinyin`
- `zheguang_pinyin.schema.yaml`：全拼方案
- `zheguang_pinyin.dict.yaml`：由 `dict/build_dict.py` 从 rime-ice 生成
- `opencc/`：emoji 词表（雾凇拼音，GPL-3.0）与简转繁词典（OpenCC 1.1.9，Apache-2.0）
- `predict.db`：联想的词对数据（`dict/build_predict.py` 生成，librime-predict 的格式）

首次启动执行完整部署，之后按时间戳增量检查。x86_64 模拟器实测首次部署约
100~120ms，不需要预生成 `build/` 产物。修改 `assets/rime` 后同步提升
`RimeAssets.VERSION`，否则旧版本解包目录不会刷新。

## 测试

```bash
ANDROID_SERIAL=emulator-5554 ./gradlew :engine-rime:connectedDebugAndroidTest
```

测试确认 `nihao` 的 Rime context 首个候选是 `你好`，并可通过
`commitComposition` 取得 `你好`。

联想相关：

```bash
./gradlew :engine-rime:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=dev.yunluo.zheguang.rimengine.RimePredictDiagTest
```

`RimePredictDiagTest` 上屏「中国」之后打印 `PREDICT[` 开头的联想候选，并验证
`setPredictionEnabled(false)` 能关掉。
