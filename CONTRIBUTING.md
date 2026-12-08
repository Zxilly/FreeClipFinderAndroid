# 贡献指南

准备 JDK 21 和 Android SDK Platform 37。在仓库根目录运行以下命令。

```powershell
.\gradlew.bat build spotlessCheck
.\gradlew.bat test
.\gradlew.bat spotlessApply
```

在 Linux 或 macOS 上运行 `bash ./gradlew "-Dorg.gradle.java.home=$JAVA_HOME" build spotlessCheck`，并为单独的测试或格式化任务使用同一 JDK 参数。

改动协议实现时，请保留独立的字节夹具，并更新涉及的断言。提交前确认测试与格式检查通过。
