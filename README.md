# FreeClipFinder

[![CI](../../actions/workflows/ci.yml/badge.svg)](../../actions/workflows/ci.yml)

非官方的 HUAWEI FreeClip 2 查找客户端(Android / Kotlin / Jetpack Compose)。不依赖 HMS,独立实现云端查找与 BLE 配对协议。

> Unofficial, standalone find-my-earbuds client for HUAWEI FreeClip 2. Not affiliated with Huawei.

## 功能

- 登录华为账号(账号密码,会话加密存储)
- 设备列表 + 三部件电量(左耳 / 右耳 / 充电盒)
- 云端定位、响铃、停止响铃(定位结果可跳转系统地图,不内置地图 SDK)
- BLE + 云端配对(绑定 / 解绑)
- 近场 BLE 响铃(无需云端,使用配对派生的周期密钥加密)

## 协议

完整字节级协议规格见 [docs/SPEC.md](docs/SPEC.md),覆盖:

- 账号登录链路与会话 Cookie 管理
- 设备门户 API(列表、定位、响铃)
- find-network v1 API(配对登记、完成、解绑)
- ECIES 配对握手(C1–C5 全状态机)
- BLE 帧头、TLV 编码、多包分片重组
- 长期密钥链派生(LTK,15 分钟周期)

协议层运行在 JVM 上。测试覆盖密码学向量、Ktor MockEngine HTTP 请求契约和 CIO 本地 socket 通信。

## 构建

需要 JDK 21 与 Android SDK Platform 37。

```powershell
.\gradlew.bat build spotlessCheck
.\gradlew.bat :core:protocol:mockWalkthrough
```

Debug APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。调试构建使用 `-PfinderMockPort=18765` 可连接本地模拟服务。模拟器通过 `adb reverse tcp:18765 tcp:18765` 转发到主机。

## 模块

```text
build-logic/         Kotlin、Android、Compose、Hilt、测试约定
core/
  model/             纯 Kotlin 领域模型
  protocol/          门户、配对协议、密码学与 BLE 帧编解码
  network/           Ktor CIO、Cookie 与重定向处理
  ble/               扫描、GATT、配对控制与服务
  data/              仓库、共享会话、Room、DataStore 与加密存储
app/                 应用入口、Navigation 3、Hilt 装配
  src/main/.../ui/   Compose 界面
    login/           登录与账号选择
    devices/         设备列表、详情、定位与响铃
    bind/            扫描与绑定
    settings/        设置与会话管理
    components/      共用组件
    theme/           主题、颜色与字体
```

## 许可

项目以 [The Unlicense](LICENSE) 发布，贡献者将其作品献给公有领域。贡献说明见 [CONTRIBUTING.md](CONTRIBUTING.md)。

本项目为独立实现的非官方客户端，与华为无关。请仅用于自己的账号与设备。
