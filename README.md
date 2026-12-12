# FreeClip Finder

[![CI](../../actions/workflows/ci.yml/badge.svg)](../../actions/workflows/ci.yml)

在安卓手机上为自己的 HUAWEI FreeClip 2 启用离线查找、查看最近上报的位置，或在附近通过蓝牙让耳机响铃。应用使用 Kotlin 和 Jetpack Compose 编写，无需安装 HMS。

> 非官方客户端，与华为无关。Unofficial Android client for HUAWEI FreeClip 2. Not affiliated with Huawei.

## 安装

从 [GitHub Releases](https://github.com/Zxilly/FreeClipFinderAndroid/releases) 下载签名 APK。最低安装版本为 Android 7.0。

> [!IMPORTANT]
> **Android 14 及以上存在离线查找绑定限制。** 受低功耗蓝牙数据包大小（MTU）限制，即使系统蓝牙已连接，应用也可能无法完成首次绑定。重新进入配对模式不能解决这一限制。
>
> 若绑定失败，可尝试用自己的 Android 7–13 手机登录同一账号并完成绑定，再通过「设置 → 配对密钥迁移」在两台手机之间扫码迁移。二维码包含私钥，请勿分享。

[华为官方离线查找说明](https://consumer.huawei.com/cn/support/content/zh-cn15966494/)列出了支持的鸿蒙设备、耳机版本和账号地区。此项目为安卓提供第三方实现，能否配对和收到上报仍取决于账号、设备、固件与服务可用性。

## 开始使用

1. 登录自己的华为账号，开启蓝牙并允许应用查找附近设备。
2. 把两只耳机放回充电盒，保持开盖并靠近手机。在应用的绑定页选择自己的耳机，按提示完成离线查找绑定。
   - **耳机已连接**时，点「读取状态」继续，无需重新配对。也可以直接扫描附近的耳机。
   - **首次配对或找不到耳机**时，按住充电盒功能键约 2 秒，白灯闪烁时松手。在系统蓝牙中选择 FreeClip 2，连接后返回应用。详见[华为 FreeClip 系列配对说明](https://consumer.huawei.com/cn/support/content/zh-cn15991210/)。
3. 打开设备详情查看地图。回到前台和进入详情时都会尝试更新位置。上报时间表示设备被发现的时间，查询时间表示手机发起查找并收到结果的时间。没有新上报时仍可查看上次位置。
4. 走到附近后可以使用蓝牙响铃。开始前请先确认无人佩戴耳机。

设备页根据上报数据展示总电量或左右耳机、充电盒的分项电量。换机时可在设置中扫码迁移配对密钥。设备详情也提供解绑操作。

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

未签名的发布包位于 `app/build/outputs/apk/release/app-release-unsigned.apk`，发布版使用[项目签名流程](signing/README.md)。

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
