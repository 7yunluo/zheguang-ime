# engine-native

librime 及依赖的 Android 交叉编译脚本与预编译静态库。

## 版本

| 组件 | 版本 | 许可证 |
|---|---|---|
| librime | 1.17.0 | BSD-3-Clause |
| glog | librime 子模块 | BSD-3-Clause |
| leveldb | librime 子模块 | BSD-3-Clause |
| marisa-trie | librime 子模块 | BSD-2-Clause / LGPL-2.1 |
| opencc | librime 子模块 | Apache-2.0 |
| yaml-cpp | librime 子模块 | MIT |
| Boost | 1.92.0（仅头文件） | BSL-1.0 |
| librime-octagram（插件） | master | BSD-3-Clause |
| librime-predict（插件） | 920bd41（插件） | BSD-3-Clause |

许可证原文保存在 `engine-native/licenses/`。

两个插件（语法模型 `librime-octagram`、联想 `librime-predict`）克隆到
`<librime>/plugins/` 下，librime 的 `plugins/CMakeLists.txt` 在编译期把它们并进来；
静态库不会自动拉插件成员，JNI 那一侧必须显式引用一次 `rime_require_module_grammar()`
与 `rime_require_module_predict()`，否则插件代码被链接器丢掉。

## 构建

```bash
./engine-native/build.sh                 # arm64-v8a + x86_64
./engine-native/build.sh arm64-v8a       # 只构建一个 ABI
```

依赖 NDK `28.2.13676358` 与 SDK CMake `3.22.1`，默认路径为
`~/Android/Sdk/ndk/28.2.13676358` 和 `~/Android/Sdk/cmake/3.22.1/bin/cmake`。
源码下载到 `engine-native/build/`，构建产物安装到 `engine-native/build/prefix/`。

脚本会把静态库去除调试符号后复制到：

```
prebuilt/arm64-v8a/lib/*.a
prebuilt/x86_64/lib/*.a
prebuilt/include/rime_api*.h
```

`:engine-rime` 直接链接这些静态库，不依赖 Gradle 构建期联网。

## 产物

两个 ABI 的 `libzheguang_rime.so` 由 `:engine-rime` 的 CMake 构建，
最终链接后的 .so 约 3.0 MB/ABI。静态库保留在 `prebuilt/`，供后续重链接使用。
