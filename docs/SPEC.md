# FreeClip Finder — 完整实现规格书 (v1.0)

> 本文档是唯一实现依据。所有协议常量、报文格式、密码学参数均为最终规格,实现时**不得改动**。
> 应用定位:个人自用工具,面向**用户自己的华为账号与自己持有的 FreeClip 2 耳机**,复刻华为云「查找设备」网页门户(cloud.huawei.com/webFindPhone.html)在浏览器中使用的同一组 HTTP 接口,以及华为配件"查找网络"配对协议的客户端侧。同类接口已有公开开源实现(Home Assistant 集成 `hotkong/ha-huawei-find-device`,生产在用),本应用是其 Android 原生等价物,外加配件配对能力。

---

## 1. 功能范围(全部必做)

| # | 功能 | 通道 |
|---|------|------|
| F1 | 华为账号登录(账号密码免浏览器登录 / 手动粘贴 Cookie 双模式) | 云端 A/B |
| F2 | 设备列表(自有+家人共享+防丢页),设备详情:型号/固件/序列号/电量(耳机按 充电盒/左耳/右耳 三部件) | 云端 A |
| F3 | 查找:云端定位(发起+轮询+坐标解析+坐标系换算),远程响铃 / 停止响铃 | 云端 A |
| F4 | 绑定 FreeClip 2:BLE 扫描→GATT 连接→配对握手(C0→C1→C2/C3→C4/C5→End)→云端登记 | BLE + 云端 C |
| F5 | 解绑:云端解绑 + 本地配对密钥清除 | 云端 C |
| F6 | 近场响铃:已配对耳机在 BLE 可达时本地下发 响铃/停止响铃 命令 | BLE |

不做:多账号管理、地图 SDK 内嵌(定位卡片用坐标 + geo: intent 跳外部地图)、锁定/擦除、OTA。

## 2. 技术栈(已由工程底座锁定,新依赖一律用最新稳定版)

- 底座(勿降级):AGP 9.0.1 / Kotlin 2.3.20 / Compose BOM 2026.03.01 / Navigation3 / minSdk 24 / compileSdk & targetSdk 37 / JVM 17
- 新增依赖(选当前最新稳定):Retrofit + OkHttp(`com.squareup.retrofit2:retrofit`、`okhttp`)+ ` retrofit2-kotlinx-serialization-converter`(或等价官方转换器)、`org.jetbrains.kotlinx:kotlinx-serialization-json`、`androidx.room:room-runtime/ktx` + KSP、`androidx.datastore:datastore-preferences`、`androidx.security:security-crypto`(凭据加密存储)、Hilt(`com.google.dagger:hilt-android`)+ KSP、`org.bouncycastle:bcprov-jdk18on`(X25519 / secp224r1 / HKDF / ECDSA)
- 网络 JSON 一律 `kotlinx.serialization`,字段名用 `@SerialName` 显式声明
- 所有协议字节处理:小端除特别标注外,十六进制字符串一律小写

## 3. 云端 A — 查找门户 API(已验证的接口规格)

**BASE**: `https://cloud.huawei.com`

| 端点 | 方法 | 请求体(JSON) |
|---|---|---|
| `/findDevice/getMobileDeviceList` | POST | `{"traceId":"<T>","tabLocation":2,"portalType":0,"deviceType":0}`;`tabLocation:1` 为防丢件(Tag)页,同样调用 |
| `/findDevice/getShareGrantInfo` | POST | `{"traceId":"<T>"}` → `shareGrantInfoList[]`(家人共享) |
| `/findDevice/locate` | POST | `{"deviceType":<int>,"deviceId":"<id>","perDeviceType":"<str>","cptList":"","traceId":"<T>"}`;共享设备加 `"senderUserId":"<uid>","relationType":2` |
| `/findDevice/queryLocateResult` | POST | `{"traceId":"<T>","deviceId":"<id>","deviceType":<int>,"perDeviceType":"<str>","sequence":<n>,"presetDevice":false}`;`sequence` 从 0 递增 |
| `/findDevice/portalBellReq` | POST | 同响铃:`{"traceId":"<T>","deviceId":"<id>","deviceType":<int>,"perDeviceType":"<str>","cptList":""}` |
| `/findDevice/portalStopBellReq` | POST | 同上 |
| `/heartbeatCheck` | GET | query `checkType=1&traceId=<T>` |

**traceId `<T>` 格式**:`01100_02_{unix秒}_{8位以内随机数,不足补零}`(模块号固定 `01100`)。

**通用请求头**:
```
Accept: application/json, text/plain, */*
X-Requested-With: XMLHttpRequest
Origin: https://cloud.huawei.com
Referer: https://cloud.huawei.com/webFindPhone.html
User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36
Content-Type: application/json;charset=UTF-8   (仅带 body 的 POST)
CSRFToken: <取自 Cookie>
userId: <取自 Cookie USER_ID>
x-hw-framework-type: web
x-hw-need-location: 1
x-hw-trace-id: <T>
```
响铃/停止响铃两个端点**额外**头:`x-hw-framework-type: 0`、`x-hw-model: noh-an00`。

**会话 Cookie**:必须含 会话ID(`JSESSIONID` 或 `hwwafsesid`)+ `CSRFToken`(或 `hicloud_csrf`/`csrf_token`)+ `USER_ID`。服务器会轮换 Set-Cookie,**每次响应后必须吸收 Set-Cookie 回写**(含删除:`name=` + `Max-Age=0`/1970 过期)。会话约 7 天有效。

**响应语义**:
- JSON 根含 `code`(int):`0` 成功;`990` = 会话失效(须引导重新登录);`1` = 定位进行中(query 轮询时);其余为错误,`info` 为错误文本
- `locate` 后轮询 `queryLocateResult`,间隔 2s,总超时 30s;`code∈{0,1}` 时解析,`sequence+1` 继续
- 响应字段可能是"JSON 字符串"而非对象(`locateInfo`、`cptLocateInfoList[].batteryStatus` 等),解析时须二次反序列化
- `exeResult == "900"`:云端回放缓存结果(设备离线),标记"过期"

**设备列表条目字段**(getMobileDeviceList → `deviceList[]`):
`deviceId, deviceName, deviceAliasName, model, deviceTypeName, deviceCategory, romVersion, appVersion, deviceSn, deviceType, perDeviceType, capability[], locateResult`
- 耳机类:`perDeviceType == "1"` → 多部件设备
- `capability` 含 `"bell"` 才显示响铃按钮(手机无远程停止响铃,耳机/手表/Tag 有)

**定位结果解析**(优先级自上而下):
1. `locateInfo.latitude_WGS/longitude_WGS`(手机,WGS-84)
2. `locateInfo.coordinateInfo{latitude,longitude,sysType}`:`sysType "1"=WGS-84;"2"=BD-09;其他=GCJ-02`
3. `cptLocateInfoList[].coordinateInfoList[]{latitude,longitude,sysType,accuracy,time}`(手表/耳机;time 为毫秒时间戳)
4. `locateInfo.latitude/longitude`(BD-09,需换算)

**部件命名**:`cptLocateInfoList[].cptList`:`"0"`=充电盒 `"1"`=左耳 `"2"`=右耳;每部件电量 `batteryStatus{percentage, isCharging("1"=充电)}`,`connectType`;手机另有 `locateInfo.battery, isLockScreen, networkInfo{name, type("0"=WiFi/"1"=移动), signal}`。

**坐标系换算**(必须实现,纯函数,便于单测):
- GCJ-02↔WGS-84:标准偏移算法(`transformLat/transformLng`,常量 a=6378245.0, ee=0.00669342162296594323,范围判定 73.66<lng<135.05 且 3.86<lat<53.55)
- BD-09→GCJ-02:`x=bdLng-0.0065, y=bdLat-0.006; z=sqrt(x²+y²)-0.00002sin(y·xPI); θ=atan2(y,x)-0.000003cos(x·xPI); gcj=(z·cosθ, z·sinθ)`,xPI=π·3000/180
- UI 显示 WGS-84;"用地图打开"intent 用 GCJ-02(高德)并另提供复制原始坐标按钮

**响铃行为**:同一设备 30s 冷却;失败 3s 后重试一次;远程停止不占冷却。

## 4. 云端 B — 账号登录(免浏览器,产出云端 A 的 Cookie)

**常量**:
```
CAS_BASE      = https://id1.cloud.huawei.com
CAS_LOGIN     = {CAS_BASE}/CAS/portal/login.html
CAS_AJAX      = {CAS_BASE}/CAS/IDM_W/ajaxHandler/{action}
CAS_CVERSION = UP_CAS_6.26.2.100      (会被 getBaseSwitchInfo 的 cookieVersion 覆盖)
PORTAL_LOGIN  = https://cloud.huawei.com:443/others/login.action
PORTAL_SCOPE  = https://www.huawei.com/auth/account/pwdlowlogin
OAUTH_BASE    = https://oauth-login.cloud.huawei.com
OAUTH_LOGIN1  = https://oauth-login1.cloud.huawei.com
OAUTH_REDIRECT= https://cloud.huawei.com:443/homeTransit
CLIENT_ID = 4805300   LOGIN_CHANNEL = 1000002   REQ_CLIENT_TYPE = 1   SITE_ID = 1
OAUTH_SCOPE = openid   (仅此 scope;扩大 scope 会被拒 1101)
UA = Chrome/157 桌面 UA
```
ajax 请求统一:POST,query `reflushCode=<0-1随机17位小数>&cVersion=<版本>`,body `application/x-www-form-urlencoded`,头含 `X-Requested-With: XMLHttpRequest, Origin: {CAS_BASE}, Referer: {CAS_LOGIN}`;基础参数 `reqClientType=1&loginChannel=1000002&clientID=4805300&lang=zh-cn&languageCode=zh-cn`。

**流程**:
1. `GET {CAS_LOGIN}` 打底会话
2. `ajax common/getBaseSwitchInfo` → `cookieVersion` 更新 cversion
3. `ajax login/getPageInfo {pageName:"login"}` → `pageToken, pageTokenKey`
4. `ajax dev {fp:<指纹>, reqClientType:"7", loginChannel:"7000000", pageToken, pageTokenKey}` → `sid` = **deviceId(84位hex)**,持久化
5. `ajax chkRisk {userAccount, operType:"0", lowLogin:"", service:PORTAL_LOGIN, scope:PORTAL_SCOPE}`
6. `ajax chkRisk {userAccount:<0086前缀形式>, operType:"12", lowLogin:"", scope, service, registerCountry:"CN"}` → `siteInfoList[].loginID`, `siteID`;多账号时 UI 让用户选择,然后 `chkRisk {operType:"13", anonymousLoginID:<选中>, registerCountry:"CN", ...}`
7. `ajax remoteLogin {pageToken, pageTokenKey, loginUrl:PORTAL_LOGIN, service:PORTAL_LOGIN, scenesType:"0", scope:PORTAL_SCOPE, quickAuth:"false", isThirdBind:"0", lowLogin:"false", userAccount, password, siteID}` → `callbackURL`(携带 CAS ticket)
8. `GET callbackURL`(浏览器导航头,跟随重定向)
9. **OAuth 授权补全**(不做则门户会话是匿名的):
   a. `POST {OAUTH_BASE}/oauth2/ajax/getLoginWay` body=`{response_type:"code", client_id:4805300, redirect_uri:OAUTH_REDIRECT, access_type:"offline", scope:"openid", lang:"zh-cn"}` + 头 `interfaceVersion:v3, fromLoginAuth:false, Referer:{OAUTH_BASE}/oauth2/v3/authorize?...` → JSON `signatureInfo` + `loginInteractInfo.cas.casLoginRedirectUrl`
   b. `GET casLoginRedirectUrl`(XHR 头,跟随重定向)→ 最终 URL 取 `ticket`;若无 ticket → 走 `_authorize_oauth_service`(对 loginAuth 桥接页重复步骤 4-7,service 换成 OAuth 回调,clientType 用页面带的 `reqClientType`/`loginChannel`,默认 90/90000300)
   c. `POST {OAUTH_LOGIN1}/oauth2/ajax/login` body=`{...signatureInfo, ticket, siteID:"1", countryCode:"CN"}` + query `reflushCode&display=page` → JSON `code`(完整 homeTransit URL 或裸授权码;裸码包装为 `{OAUTH_REDIRECT}?code=<码>`)
   d. `GET` 该 URL(导航头)落地 `cloud.huawei.com`
10. `GET https://cloud.huawei.com/home`(导航头)→ 补齐 `userId/isLogin/loginSecLevel/CSRFToken`
11. 校验 Cookie 必含 `token, loginID, siteID, CSRFToken`,否则报"登录未落地"

**设备指纹 fp(算法精确实现)**:
1. 属性表(键排序后 `k=v&k=v` 拼接):
```
bsh=638 bsw=1019 devs= ep=7b6062d2768e1cbe43f28edb797d0ca1a9b6d542 epl=5
epls=P226c8e06e8f3f3c3beed6ed1145927cef5965aaa%2CC7f67204e925623e4820fe0d288daaad7e4c37ae8%2CMad70024da17c63a482b1b58e65af7b1645519302%2CW22100365de750cfb19746f29f705e03c3e5cd4ee
ips= nacn=Mozilla nan=Netscape nce=true nlg=zh-CN npf=Win32 sah=720 saw=1366 sh=768 sw=1366
canvas=<40位hex随机> fonts=<40位hex随机> webgl=<40位hex随机>
localStorage=<deviceId,84位hex;新设备省略此键>
ett=<当前毫秒> etz=<分钟,东八区为-480>
```
2. `text = body + "&cs=" + SHA1(body)`
3. XOR 链:`byte[i] = ord(text[i]) ^ ((state-1) & 0xFF)`,state 初值 211,之后 state=上一次输出 byte
4. Base64(**保留 padding**,网关拒绝去掉 padding 的值)
5. `sid` 长度校验:84 位 hex;无效则视为新设备重注册一次

**测试向量**(`ett=1700000000000, etz=-480, canvas="a"*40, fonts="b"*40, webgl="c"*40, localStorage="d"*84`):
```
fp = sNyzj7iEu5z5i/3B8cCOtJX3l/iB4ZOvz6/Pr8+vz6/Pr8+vz6/Pr8+vz6/Pr8+vz6/Pr8+vz6/Pr8+vz6/Pr4jjh/CcpoPnlqiQ7drp3u+Ku426geXVt9S2gbPU4diy1baCuIAbKkooFnRKKxx/S35PaAJxHCYQKU08VyUZSHVGcxEoQnFGICdADG1fPQ9sDmgDNFYxATEENgw5D20JblhuW28Pbw8rGFQQOFFmUmNSZQE5CjwNPg5oU2pbag9rWj0ONQxvD28Pal44A2FTZQVhWHJDAU0tSHBfbl9qDW1dawk+DmxfZlc0AmNXbggxBWUCNldnUHtPe0tzQXBdeUoKXm9calloVGVRNFZiVGMBZgc3DzkMPVprUzQEMwdjUmICMlRmBmFUNlBpDXgDPw85CDcGNQQzAjEAz/7bv8qzj6OWrZy92rbbrt7gvd6/3Lnau9i11rfUsdKz0K3Or8ypyqvIpcanxKHCo8Ddvt+82brbuJH5iPTO64bqiuiL2azEsdG30++K7YjjhuGE54LlgBt+GXwfeh14E3YRdBdyFXALbglsD2oNaANmAWQHYgVgO145XD9aPVgzVjFUN1I1UCtOKUwvSi1II0YhRCdCJUBbPlk8XzpdOFN0HX0fcFIcdAlhDGcHIHERfkBxFWAsSCZVMRZ7GX1BNEE1UXYbdhIsUTgaWhcwQTBJdSNLJBA9GmoIb1NlVmVCMlA4CjgENQInVTwGMgc+G2kfIxMhFiMEdBZ3EXxGJkYmRiZGJkYmRiZGJkYmRiZGJkYmRiZGJkYmRiZGJkYmRiZGJkYmRmMBc08qSHMUcF1lVzMBM1RmUzdVMBsqHSRCcxF2R3FJKUp4FiwaKxN2TXgW
```

**账号格式化**:手机号去符号后取本地形式;`0086`/`86` 前缀剥离;查询多账号列表(步骤 6)用 `0086+号码`;邮箱原样。**登录节流**:15 分钟内同账号最多 3 次尝试,超出直接本地拒绝。

**错误码语义**:
- `10012072, 70002080, 70008800, 70008804` 或描述含 `twoFactorList` → 需要验证码(提示用户换 Cookie 模式)
- `10000004` → 登录会话空白(多账号未选择/loginID 未选)
- `10000201, 10000202, 10001201` → 风控,冷却后再试
- 其余 → 账号或密码错误(展示 errorCode/errorDesc)

**Cookie 模式**:设置页允许直接粘贴浏览器 Cookie 串(解析 `k=v;` 列表),作为登录的替代/修复方式。

## 5. 云端 C — 查找网络 v1 API(配对/解绑用)

**BASE**: `https://nearby-find-api-drcn.hms.dbankcloud.com/nearby/findnetwork/v1/`

**通用头**(全部请求):
```
Content-Type: application/json; charset=UTF-8
Accept: application/json
aaid: <应用匿名广告ID,首次生成UUID后持久化>
deviceId: <设备UDID,首次生成64位hex后持久化>
srcTranID: <32位hex随机>
timeStamp: <unix秒>
language: zh-CN
deviceType: <机型,如 ELS-AN00>
sdkVersion: 61600330
osVersion: Android
version: 6.16.0.330
FindNetworkVersion: 20211217
Authorization: Bearer <账号AccessToken>   (设置页"高级设置"中由用户填入)
```

**端点与本应用相关的请求体**(POST JSON):
| 端点 | body |
|---|---|
| `tag/pairing/preparation` | `{"sessionId":"<S>","pubVersion":"<v>","pairingMsg":"<hex>"}` |
| `tag/pairing/completion` | `{"sessionId":"<S>","pairingMsg":"<hex>"}` |
| `tag/pairing/end` | `{"sessionId":"<S>","bindTime":<long>,"event":0}` → resp `result.bindTime` |
| `tag/unpairing` | `{"sn":"<fid>"}` |
| `tag/user/devlist` | `{}` |
| `devicesync/user/snlist` | `{}` |
| `tag/server_pub_key/list` | `{"version":"<v>"}` → 列表取最新:`{version(pubVersion), encPubKey, signPubKey, nonce}` |

**响应包装**:`{returnCode:"0", returnDesc, result}`;`isOK = returnCode=="0"`;解绑时 `RET_TAG_NOT_PAIRED` 同样视为成功(幂等)。
**错误码映射**(展示用):`40102001001/40102001002`→token 过期/无效;`40502001001`→API 未授权;`40402002001`→设备不存在;`-1179641480 族(见下)`→SN 已绑他人;`50002003001/50002004001/40002000001/40002000002`→服务器连接失败。

## 6. BLE 层(FreeClip 2 / 配件通道)

**GATT**:
```
Service : c574edb3-6551-473b-bad8-65035f07e4a8
Write   : 0f9f8001-2ab2-45fb-82db-ba8efceae4b6   (phone → earbud, WRITE_TYPE_DEFAULT)
Notify  : 0f9f8002-2ab2-45fb-82db-ba8efceae4b6   (earbud → phone, 订阅 CCCD 00002902-0000-1000-8000-00805f9b34fb)
```
- 扫描:`BLUETOOTH_SCAN`(S+) / 旧权限兼容;按 Service UUID 过滤或按名称 `FreeClip`
- 连接:`connectGatt(autoConnect=false, TRANSPORT_LE)`,连接成功后 `requestMtu(512)`,`onMtuChanged` 后 `discoverServices()`;通知回调数据为完整命令帧
- 长包:单帧超过 `(MTU-3)` 时按 TLV 边界拆分发送

**命令帧**(已确认的常量):
```
帧头 6 字节: [0]=seq(0..199, 递增取模)  [1]=cmdId  [2..4]=payload长度(LE24)  [5]=flags
[6..] = payload(TLV 列表;或配对成功后的加密载荷)
TLV: [type(1B)][len(2B LE)][value]
```
**命令表(serviceId 一律 0x33)**:
```
deviceDetail     cmdId=0x08  请求0x08   TLV types: 0x00..0x0D
DeviceStatus     cmdId=0x16  请求0x16   flags=0x01  TLV: 0x25,0x41,0x42
StartSound       cmdId=0x1D  请求0x13   TLV: 0x2D
StopSound        cmdId=0x1D  请求0x14   TLV: 0x2D
soundFinishNotification      通知0x15
connectAuth      cmdId=0x1D  请求0x68   TLV: 0x2D
deviceAdvFrequency cmdId=0x1D 请求0x1C   TLV: 0x2D
startNearLinkFind cmdId=0x1D 请求0x69 ; stopNearLinkFind 0x6A
CMD_CALIBRATE_KEY=103(0x67) CMD_ROTATE=25(0x19) CMD_COMMON_REPLY=29(0x1D)
```
**deviceDetail TLV 类型语义**(0x00..0x0D 依次):productId, subProductId, hotaVersion, hotaCustVersion, manufacturerId, manufacturerName, services, accessoryCapabilities, findNetworkVersion, firmwareVersion, batteryType, batteryLevel, deviceName, devicetypeId — 用于配对后读取设备详情并上报。

**响应校验**:`payload[0]==0x00` 成功,`0x01` 参数错误;帧校验失败/超时按设备离线处理。

## 7. 配对协议(绑定 FreeClip 2)— 精确规格

**密码学原语**(全部用 BouncyCastle,Android 端禁用自定义实现):
- 曲线 id:`0=secp224r1` `1=secp224k1` `2=secp256r1` `3=secp256k1` `4=X25519`;keySizePub={57,57,65,65,32},keySizePrv={28,28,32,32,32}
- `X25519(priv32, pub32) → shared32`
- `HKDF-SHA256(ikm, salt, info, L)`
- `AES-128-GCM`:三参形态 `gcm(key16, data, aad)` 输出 `IV16‖CT‖TAG16`(IV 随机);四参形态 `gcm(key16, data, aad, iv16)` 输出 `CT‖TAG16`
- `ECDSA-P256 验签`:输入 `signPubKey65B(未压缩点)`、明文、`sig64B(r32‖s32)`
- 长度常量:`C0_LEN=262` `C3_Y_LEN=524` `C4_LEN=110` `C4_MIN_LEN=107` `C5_LEN=80` `NONCE_LEN=32` `UID_LEN=20` `SN_LEN=22` `S_LEN=64` `SIGN_KEY_LEN=65` `PUBLIC_KEY_224=57` `PRIVATE_KEY_224=28`

**ECIES(C1 加密用,精确布局)**:
```
eciesEncrypt(serverPub32, plaintext):
  eph = X25519 新密钥对; nonce = random(32)
  share = X25519(eph.priv, serverPub)
  okm   = HKDF-SHA256(ikm=share, salt=null, info=nonce, L=32)
  key16 = okm[0..16]; iv16 = okm[16..32]
  ct    = gcm4(key16, plaintext, aad=null, iv16)        // CT‖TAG
  return nonce(32) ‖ eph.pub(32) ‖ ct
eciesDecrypt 反之(切片顺序 nonce→pub→ct)。
```

**流程(状态机)**:
```
[预置] 从 tag/server_pub_key/list 取最新版本 → pubVersion, serverEncPub32, serverSignPub65, nonce32
[会话] sessionId = 随机32hex;生成临时密钥 ephY = X25519新对;发送 connectAuth 与 deviceDetail 到耳机,
       读取设备 C0(262B:含耳机侧临时 X25519 公钥与其身份信息)
[C1]  c1 = <由 C0 与账号上下文组装的配对请求明文>                    // 262B C0 + 20B uid
       pairingMsg = hex( eciesEncrypt(serverEncPub32, c1) )
       POST tag/pairing/preparation {sessionId, pubVersion, pairingMsg}
       → resp.result.pairingMsg(hex) = [ Z(32) ‖ C2加密块 ]
[C2]  z = 前32B(校验为合法 X25519 公钥); c2ct = 其余
       wk1  = HKDF-SHA256(ikm=X25519(ephY.priv, z), salt="workkey1".UTF8, info=null, L=16)
       plainC2 = gcm3解密(wk1, c2ct, aad=z)                    // c2ct = IV‖CT‖TAG
       校验: plainC2 尾部64B = S2,对 plainC2 去掉S2的部分用 serverSignPub65 做 ECDSA-P256 验签
       mkOs = HKDF-SHA256(ikm=X25519(ephY.priv, z), salt=plainC2(去S2), info=null, L=16)
       random32 = plainC2尾部96..64段; uid20 = plainC2前20B; fids 按每151B拆分
[C3]  wkTO = HKDF-SHA256(ikm=X25519(ephY.priv, <plainC2内嵌的耳机公钥32B>), salt="workkey2".UTF8, L=16)
       ephP = secp224r1 新密钥对(28B/57B)
       bindBaseTime = 对齐:若账号已有其它配对设备,按 900000ms 周期对齐到已存 pairingTime 网格
       origin = LE64(bindBaseTime) ‖ uid20 ‖ S2 ‖ ephP.pub(57B)
       c3 = gcm3加密(wkTO, origin, aad=ephY.pub32)             // IV‖CT‖TAG
       将 c3 通过 BLE 下发耳机(cmdId 见配对命令),并等待设备响应
[C4C5] 设备返回 C4C5 块;按 fidNum 校验长度((n>1? 22:0) + C4_LEN + (n-1)*C4_MIN_LEN + 32)
       vkTO1 = HKDF-SHA256(ikm=mkTO, salt=fid.UTF8‖"TagOwnerPairingVerifyKey".UTF8, L=16)
       plainC4 = gcm3解密(vkTO1, c4, aad=nonce32)
       校验末2位状态字节均为 '0'(0x30)
       c5 = 响应块末尾 80B
       POST tag/pairing/completion {sessionId, pairingMsg=hex(c5)}
[End] POST tag/pairing/end {sessionId, bindTime=<本地时钟>, event:0} → resp.result.bindTime 为云权威绑定时间
       失败可对 event==0 重试一次
[持久化] mkTO、n、r、fid、bindTime、耳机 MAC → Room(加密存储)
```
**派生标签(UTF-8 字节,精确字符串)**:`"workkey1"` `"workkey2"` `"TagOwnerPairingVerifyKey"` `"UpdateVerifyKey"` `"pairingResponseMToOwner"` `"LongPeriod"` `"LongPeriodKey"` `"ShortPeriod"`

**长期密钥(本地响铃/近场命令加密用)**:
```
longKey(period) = HKDF-SHA256(ikm=mkTO, salt = fid.UTF8 ‖ n ‖ r ‖ "LongPeriodKey".UTF8 ‖ int32LE(period), L=16)
period 以 900000ms 为一格,由 bindTime 起算
近场命令 payload = gcm3加密(longKey, TLV载荷, aad=null)
```

**解绑流程**:`POST tag/unpairing {"sn": fid}` → 成功或 `RET_TAG_NOT_PAIRED` → 删除本地 Room 密钥记录 → 刷新设备列表。

## 8. 数据与存储

- DataStore:登录模式、账号名(不存密码明文,密码仅登录过程内存使用;可选"记住密码"用 security-crypto 加密)、deviceId(84hex)、fp、aaid/UDID、AccessToken(高级设置)、自动刷新间隔(默认 15 分钟,0=关)
- Room:`PairingKeyEntity{fid, sn, mac, mkTO(hex), n(hex), r(hex), bindTime, pairingTime, productId, displayName}`
- 会话 Cookie:内存 + 持久化(加密);每次响应吸收 Set-Cookie

## 9. UI(Jetpack Compose,Material 3,Navigation3,中英双语 values-zh/values)

```
LoginScreen        账号/密码登录、Cookie 粘贴、多账号选择(登录中弹选择)、错误分级提示
DeviceListScreen   分组卡片:我的设备 / 家人共享 / 防丢件;每卡:名称、型号、电量(耳机三部件)、定位状态、"详情"
DeviceDetailScreen 定位卡片(坐标/精度/时间/坐标系来源,按钮:刷新定位、响铃、停止响铃、打开地图、解绑)
                   耳机三部件电量条;exeResult=900 时显示"离线上次位置"标记
BindScreen         "绑定新耳机":扫描列表(RSSI)→选中→连接→步骤指示器(连接/C0/云端登记/完成)→结果与错误码
SettingsScreen     Cookie 状态与会话剩余、重新登录、AccessToken(高级)、自动刷新间隔、设备指纹deviceId 重置
```
状态:每个异步操作 `UiState<Loading/Error<Data>`,错误必须带协议错误码与 desc。响铃 30s 冷却在 UI 层呈现。

## 10. 权限

```
INTERNET
BLUETOOTH_SCAN (API31+, neverForLocation) / 旧: ACCESS_FINE_LOCATION
BLUETOOTH_CONNECT (API31+) / 旧: BLUETOOTH_ADMIN + BLUETOOTH
ACCESS_NETWORK_STATE
FOREGROUND_SERVICE + FOREGROUND_SERVICE_CONNECTED_DEVICE(绑定流程前台服务,扫描与GATT长操作)
POST_NOTIFICATIONS(前台服务通知)
```

## 11. 测试(必须全部通过,纯 JVM)

1. **坐标换算**:GCJ↔WGS 往返、BD→GCJ→WGS 用例;境外坐标直通
2. **fingerprint**:seal/unseal 往返 + §4 测试向量完全一致;padding 保留
3. **cookie 解析**:多格式键名(CSRFToken/hicloud_csrf/csrf_token)、Set-Cookie 吸收含删除
4. **traceId** 格式
5. **ECIES**:固定向量 roundtrip(用 §7 布局)
6. **HKDF 标签**:RFC 5869 向量 + 本规格 ikm/salt/info 组合的确定性输出
7. **GCM 两种形态**:roundtrip + IV 位置断言
8. **配对派生**:用固定 eph/salt 向量断言 c1..c5 各步输出长度与切片偏移(C0_LEN、C3_Y_LEN、C4 长度公式)
9. **BLE 帧编解码**:seq 模 200、头 6B、TLV 往返、MTU 拆分重组
10. **MockWebServer**:登录 10 步流程(含多账号分支、验证码错误分支)、设备列表→定位→轮询、响铃头断言、v1 配对端点 body 断言
11. **Room DAO** 内存测试

## 12. 构建与验收

- `gradlew.bat assembleDebug` 成功;`gradlew.bat test` 全绿;不引入 lint 报错
- 版本目录 `gradle/libs.versions.toml` 集中管理,新增依赖一律当前最新稳定版(可联网查询)
- 包名保持 `com.example.freeclipfinder`;应用名 "FreeClip Finder"
- Release 构建仅关调试符号,不启用 minify(协议类反射安全)
- 验收:编译过 + 单测绿 + 按本规格实现的类/方法齐全(UI 可用 MockWebServer 手动走查)
- 代码分层:`protocol/`(纯逻辑,零 Android 依赖,便于测试)`data/`(Retrofit+Room+DataStore)`ble/` `ui/` `di/`
