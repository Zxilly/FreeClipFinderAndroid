# FreeClipFinder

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

协议层是纯 JVM 模块(`protocol/`),26 项单元测试覆盖全部密码学向量与 MockWebServer 端到端流程。

## 构建

需要 JDK 21 与 Android SDK(compileSdk 37)。

```
.\gradlew.bat assembleDebug   # 产物: app/build/outputs/apk/debug/app-debug.apk
.\gradlew.bat test            # 全部单元测试
```

## 结构

```
app/        Android 端: Compose UI、Hilt、Room/DataStore(加密)、GATT 客户端
protocol/   纯 JVM 协议实现: 登录、门户、find-network v1、配对密码学、BLE 帧编解码
```

## 声明

本项目为独立实现的非官方客户端,与华为无关。请仅对你自己的账号与设备使用;协议细节如有出入,以官方应用行为为准。
