# APK 构建工具

| 文件 | 用途 |
| --- | --- |
| `build_support/build_native.py` | 从当前源码编译外壳原生运行器（process_runner / terminal_runner） |

主 APK 通过 Gradle 构建：

```bash
./gradlew :app:assembleBootstrapDebug
```

需要 JDK 17 + Android SDK 35。
