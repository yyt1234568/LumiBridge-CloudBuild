# LumiBridge 0.5.0：安卓电视解析节点

本目录是 [LuckyWDGS/YingShiCang](https://github.com/LuckyWDGS/YingShiCang) 的 **独立 TV 安装包源码补丁**，不是原版 APK 自带的服务。包名 `com.lumi.bridge.tv`，Java 命名空间保持上游兼容。不会覆盖原影视仓，不需要 Google 服务、root 或实体 Apple TV。针对可安装兼容 Android APK 的 ARM 电视或电视盒子；电视品牌名称本身不代表其系统开放 APK 或一定允许后台运行。

## 从零使用

1. 安装下面构建得到的 leanback APK，遥控器打开 **LumiBridge**；屏上如无配对码，选择「刷新 6 位配对码」。只在可信家庭网使用，不要设置路由器公网端口映射。
2. 映屿影视仓的「JAR 解析节点」选择发现的设备、输入配对码。发现不可用时，用安卓屏显示的私网 IPv4 和端口直接配对。配对码 10 分钟有效，成功后立即失效；错 5 次锁定，必须在安卓端刷新。不要发送配对码、令牌、配置地址或带签名的订阅链接给别人。
3. 已配对 tvOS 客户端可切换 HTTP / HTTPS 订阅。**新地址第一次**会提示需授权：在安卓节点确认地址的协议、主机（含显式端口）和指纹，按「允许此订阅」，返回电视端重试。为避免泄露订阅凭据，详情中不显示 URL 路径和查询参数；HTTP 订阅明确标记「明文 HTTP」（未加密，可能被窃听或篡改），优先使用 HTTPS。未批准的来源绝不直接加载；已批准的相同完整 URL 或当前使用中的订阅无需再次确认。本功能运行第三方安卓插件，不提供代码沙箱；只批准你有权使用且信任的内容。不要以“一键测试”为由启用未知插件。
4. 服务状态页可撤销单台或全部设备、重启服务、打开系统后台设置；「停止服务并关闭开机启动」会保留配对但停止 LAN 入口。首次手动启动后才尝试开机/更新后自启。支持部分唤醒锁，默认关闭。若 Wi-Fi 漫游或 DHCP 换 IP，客户端应先验证身份再发送已有令牌。
5. **TCL、创维、东芝等**：不同地区/批次有不同系统，只在设备实际开放安卓应用安装、LAN 连接、支持对应 ABI 时使用；在电视管家里按需要允许自启动、不限制电池、局域网/通知。**华为智慧屏 S6**：先确认具体机型/固件支持安卓 APK，原生鸿蒙或封闭系统不在已验证范围，可用单独的安卓盒子作为转接节点。无网、访客网络/AP 隔离会影响连接；不支持 mDNS 不影响手工地址。强制停止应用后一般需从桌面再开一次；不会规避厂家电源管理。

## 构建 / 验证

核对上游版本：[`d46ad2509ac3e95d7458462de792a5d90bee2e02`](https://github.com/LuckyWDGS/YingShiCang/tree/d46ad2509ac3e95d7458462de792a5d90bee2e02)。先准备同一提交的**完整独立上游副本**（勿对日常使用的源码仓库运行）。仅更改注册、入口、组件声明与 `applicationId`；不改上游 ABI 包装策略，正常双 ARM 构建保留 armeabi-v7a、arm64-v8a，不要传测试专用的 `-PtestAbi`。

```sh
python3 -B Companion/Android/prepare.py /path/to/YingShiCang --check
python3 -B Companion/Android/prepare.py /path/to/YingShiCang
python3 -B Companion/Android/prepare.py /path/to/YingShiCang --check   # 0 项
python3 -B Companion/Android/verify_android.py
cd /path/to/YingShiCang
# 必须先按对应提交 docs/build.md 准备带本地原生库的 Media3 Maven 仓库。
./gradlew :app:assembleLeanbackDebug --console=plain
```

`verify_android.py` 使用真实 JDK17、Android API30 android.jar、NanoHTTPD 2.3.1 和 Gson 编译全部五个产品 Java 文件。其上游接口桩与真实 API 签名对齐，JVM 测试使用内存首选项、时钟/设备替身和离线数据；**不代表 APK 构建或真机测试**。依赖位置可用 `--jdk --android --nano --gson` 指定，或设 JAVA_HOME / ANDROID_JAR / NANOHTTPD_JAR / GSON_JAR；脚本不自动下载。APK 通常位于 `app/build/outputs/apk/leanback/debug/`。独立包、独立应用数据；正式分发仍需自有签名并按上游许可证提供源码。

完整 APK 的要求以 [对应上游构建说明](https://github.com/LuckyWDGS/YingShiCang/blob/d46ad2509ac3e95d7458462de792a5d90bee2e02/docs/build.md) 为准：JDK21、Python3.10、platform android-37、build-tools 36、Gradle 9.9.3 / AGP 9.5.3、定制 Media3 1.11.1-ysc 本地 Maven 包及双 ARM 原生库、相应 NDK/CMake 和 Chaquopy。验证机已找到 JDK17、SDK30 和 Build Tools 30.0.1，未找到满足这次上游构建所需的完整上述组合，未生成 APK。未实测具体电视 OEM 的配对、mDNS、升级、自启、休眠保活或第三方插件兼容性。

## 协议

HTTP、同一可信家庭私有 IPv4（10/8、172.16/12、192.168/16 或其 IPv4-mapped IPv6 表示）。要求 Host 精确匹配节点实际 LAN 地址；任何大小写的 Origin 头均拒绝。所有 JSON POST 使用 Content-Type: application/json、Content-Length，正文最多 8 KiB。GET 不修改配对/订阅。服务注册 `_lumibridge._tcp.`，实际端口由 Server 分配。

| 调用 | 作用 |
|---|---|
| POST /lumi/pair | JSON `{code,deviceName}`，成功返回 `{ok,token,deviceName,serviceName}`。GET 只返回 POST 说明。 |
| POST /lumi/identity | 不发 token，JSON `{challenge,endpoint}`。32 位小写十六进制 challenge；endpoint 为节点当下 IPv4:port。返回 `proofs`：对 ASCII `LumiBridge-identity-v1\n<challenge>\n<endpoint>` 作 HMAC-SHA256，密钥为私有 token UTF-8 的 SHA-256 原始 32 字节，结果 base64url 无填充。节点数≤16；客户端须验证后才允许变更地址。 |
| GET /lumi/&lt;token&gt;/status | `{ok,online,deviceName,serviceName,siteCount,version}`，不返回订阅 URL。 |
| POST /lumi/&lt;token&gt;/switch | JSON `{url}`。已授权来源经 SourceManager.save / activate 回调确认，等候最多 60 秒；200 返 `{ok,siteCount,config}`，409 approval_required / busy / load_failed，超时 408。GET 不修改。超时不是成功，客户端不要盲目重放。 |
| GET /lumi/&lt;token&gt;/config | 当前可见 Type 3 站点映射到同源相对 Type 4 API，加解析器、直播和声明性规则。不执行规则脚本。 |
| GET /lumi/&lt;token&gt;/s-&lt;label&gt; | 按 key 调用真实 SiteApi 的主页、分类、搜索、详情、播放。安全处理缺省/ext = null，透传允许的 UA/Referer/Origin/Cookie 和弹幕。 |

JSON 中包含回环 URL 的字段统一把本机 `127.0.0.1` / `localhost` 的端口前缀替换为运行中 Server 的 LAN 地址，保留路径及查询。独立包对外关闭上游原有管理/文件等未经本桥鉴权的 LAN 入口；可播放的上游 `/proxy` URL 须先在该已认证客户端的响应内被明确返回。临时许可绑定同一私网地址及原始路径/查询，十分钟到期，撤销设备时清空。涉及其他私有路由、插件自建监听端口、HLS 嵌套回环、长时间未使用后再 seek 等未做通用兼容。不向外开放任意转发。HTTP 不加密，局域网内有恶意设备时不能保护凭据；身份挑战也不替代 TLS。请勿跨不可信网络使用。

实现按上游 GPL-3.0-only 提供，参见[上游许可证](https://github.com/LuckyWDGS/YingShiCang/blob/main/LICENSE.md)。
