# LumiBridge 0.7.3（Build 28）：安卓电视解析节点

本目录是 [LuckyWDGS/YingShiCang](https://github.com/LuckyWDGS/YingShiCang) 的 **独立 TV 安装包源码补丁**，不是原版 APK 自带的服务。包名 `com.lumi.bridge.tv`，Java 命名空间保持上游兼容。不会覆盖原影视仓，不需要 Google 服务、root 或实体 Apple TV。针对可安装兼容 Android APK 的 ARM 电视或电视盒子；电视品牌名称本身不代表其系统开放 APK 或一定允许后台运行。

## 从零使用

1. 安装下面构建得到的 leanback APK，遥控器打开 **LumiBridge**；屏上如无配对码，选择「刷新 6 位配对码」。只在可信家庭网使用，不要设置路由器公网端口映射。
2. 映屿影视仓的「JAR 解析节点」选择发现的设备、输入配对码。发现不可用时，用安卓屏显示的私网 IPv4 和端口直接配对。配对码 10 分钟有效，成功后立即失效；错 5 次锁定，必须在安卓端刷新。不要发送配对码、令牌、配置地址或带签名的订阅链接给别人。
3. 新版 LumiBox 发起配对后，其设备指纹会出现在双方屏幕，需在安卓选择「确认配对设备权限」，核对两端一致的 16 位指纹并信任此设备（只做一次）。请只信任你控制的 LumiBox，因为解析订阅可能在安卓运行其中的第三方插件。确认后此设备的每次切换均由签名授权，任何符合格式的 HTTP/HTTPS 订阅可随 LumiBox 自动同步，不需要在安卓登记/批准每条地址。**旧版本的明文配对凭据不会自动升级：更新两端并重新配对一次。** 旧版设备仍只能使用当前或本机登记的可信地址；它们的登记入口保留在「管理旧版设备的可信订阅来源」。无论新旧，任何配对都可随时撤销。不要暴露到公网或不可信 Wi-Fi，优先 HTTPS。
4. 服务状态页可撤销单台或全部设备、重启服务、打开系统后台设置；「停止服务并关闭开机启动」会保留配对但停止 LAN 入口。首次手动启动后才尝试开机/更新后自启。支持部分唤醒锁，默认关闭。若 Wi-Fi 漫游或 DHCP 换 IP，客户端应先验证身份再发送已有令牌。
5. **TCL、创维、东芝等**：不同地区/批次有不同系统，只在设备实际开放安卓应用安装、LAN 连接、支持对应 ABI 时使用；在电视管家里按需要允许自启动、不限制电池、局域网/通知。**华为智慧屏 S6**：先确认具体机型/固件支持安卓 APK，原生鸿蒙或封闭系统不在已验证范围，可用单独的安卓盒子作为转接节点。无网、访客网络/AP 隔离会影响连接；不支持 mDNS 不影响手工地址。强制停止应用后一般需从桌面再开一次；不会规避厂家电源管理。

## 构建 / 验证

核对上游版本：[`d46ad2509ac3e95d7458462de792a5d90bee2e02`](https://github.com/LuckyWDGS/YingShiCang/tree/d46ad2509ac3e95d7458462de792a5d90bee2e02)。先准备同一提交的**完整独立上游副本**（勿对日常使用的源码仓库运行）。额外在固定上游 `VodConfig.initSite` 的现有预热步骤旁挂接诊断（不改变上游错误处理/执行顺序），并更改注册、入口、组件声明与 `applicationId`；不改上游 ABI 包装策略，正常双 ARM 构建保留 armeabi-v7a、arm64-v8a，不要传测试专用的 `-PtestAbi`。

```sh
python3 -B Companion/Android/prepare.py /path/to/YingShiCang --check
python3 -B Companion/Android/prepare.py /path/to/YingShiCang
python3 -B Companion/Android/prepare.py /path/to/YingShiCang --check   # 0 项
python3 -B Companion/Android/verify_android.py
cd /path/to/YingShiCang
# 必须先按对应提交 docs/build.md 准备带本地原生库的 Media3 Maven 仓库。
./gradlew :app:assembleLeanbackDebug --console=plain
```

`verify_android.py` 使用真实 JDK17、Android API30 android.jar、NanoHTTPD 2.3.1 和 Gson 编译全部十一个产品 Java 文件（含 catvod transport helper；离线 JVM 以专用桩检查 OkHttp 接口，实际 APK 使用上游真实 OkHttp）。其上游接口桩与真实 API 签名对齐，JVM 测试使用内存首选项、时钟/设备替身和离线数据；**不代表 APK 构建或真机测试**。依赖位置可用 `--jdk --android --nano --gson` 指定，或设 JAVA_HOME / ANDROID_JAR / NANOHTTPD_JAR / GSON_JAR；脚本不自动下载。APK 通常位于 `app/build/outputs/apk/leanback/debug/`。独立包、独立应用数据；正式分发仍需自有签名并按上游许可证提供源码。

完整 APK 的要求以 [对应上游构建说明](https://github.com/LuckyWDGS/YingShiCang/blob/d46ad2509ac3e95d7458462de792a5d90bee2e02/docs/build.md) 为准：JDK21、Python3.10、platform android-37、build-tools 36、Gradle 9.9.3 / AGP 9.5.3、定制 Media3 1.11.1-ysc 本地 Maven 包及双 ARM 原生库、相应 NDK/CMake 和 Chaquopy。验证机已找到 JDK17、SDK30 和 Build Tools 30.0.1，未找到满足这次上游构建所需的完整上述组合，未生成 APK。未实测具体电视 OEM 的配对、mDNS、升级、自启、休眠保活或第三方插件兼容性。

## 协议

HTTP、同一可信家庭私有 IPv4（10/8、172.16/12、192.168/16 或其 IPv4-mapped IPv6 表示）。要求 Host 精确匹配节点实际 LAN 地址；任何大小写的 Origin 头均拒绝。所有 JSON POST 使用 Content-Type: application/json、Content-Length，正文最多 8 KiB。GET 不修改配对/订阅。服务注册 `_lumibridge._tcp.`，实际端口由 Server 分配。

| 调用 | 作用 |
|---|---|
| POST /lumi/pair | JSON `{code,deviceName,publicKey?,proof?}`，成功返回 `{ok,token,deviceName,serviceName,subscriptionGrant,fingerprint?}`。新版公钥和证明必须同时提供；缺省为旧版权限。GET 只返回 POST 说明。 |
| POST /lumi/identity | 不发 token，JSON `{challenge,endpoint}`。32 位小写十六进制 challenge；endpoint 为节点当下 IPv4:port。返回 `proofs`：对 ASCII `LumiBridge-identity-v1\n<challenge>\n<endpoint>` 作 HMAC-SHA256，密钥为私有 token UTF-8 的 SHA-256 原始 32 字节，结果 base64url 无填充。节点数≤16；客户端须验证后才允许变更地址。 |
| GET /lumi/&lt;token&gt;/status | `{ok,online,deviceName,serviceName,siteCount,version,jarReady,jarState,lastSiteFailure,subscriptionGrant}`，不返回订阅 URL。 |
| POST /lumi/&lt;token&gt;/switchChallenge | JSON `{}`，仅已确认新版设备获得 `{nonce,ttlSeconds:60}`；未授权拒绝。 |
| POST /lumi/&lt;token&gt;/switch | 新版 JSON `{url,nonce,signature}`。签名验证后，经 SourceManager.save / activate 回调确认；200 返回状态和 JAR 诊断；无效/重放/过期签名 403 switch_signature_invalid。仍在旧版权限的设备仅能用 `{url}` 切换可信地址（陌生地址为 403 source_trust_required）；待批准新版 403 subscription_grant_required。并发/加载失败 409，超时 408。GET 不修改。超时不是成功，客户端不要盲目重放。 |
| GET /lumi/&lt;token&gt;/config | 当前可见 Type 3 站点映射到同源相对 Type 4 API，加解析器、直播和声明性规则。不执行规则脚本。 |
| GET /lumi/&lt;token&gt;/s-&lt;label&gt; | 按 key 调用真实 SiteApi 的主页、分类、搜索、详情、播放。安全处理缺省/ext = null，透传允许的 UA/Referer/Origin/Cookie 和弹幕。 |

JSON 中包含回环 URL 的字段统一把本机 `127.0.0.1` / `localhost` 的端口前缀替换为运行中 Server 的 LAN 地址，保留路径及查询。独立包对外关闭上游原有管理/文件等未经本桥鉴权的 LAN 入口；可播放的上游 `/proxy` URL 须先在该已认证客户端的响应内被明确返回。临时许可绑定同一私网地址及原始路径/查询，十分钟到期，撤销设备时清空。涉及其他私有路由、插件自建监听端口、HLS 嵌套回环、长时间未使用后再 seek 等未做通用兼容。不向外开放任意转发。HTTP 不加密，局域网内有恶意设备时不能保护凭据；身份挑战也不替代 TLS。请勿跨不可信网络使用。

实现按上游 GPL-3.0-only 提供，参见[上游许可证](https://github.com/LuckyWDGS/YingShiCang/blob/main/LICENSE.md)。


### Build 15 安全诊断与实际边界

- `jarReady` 不从站点数推断。对于配置主 JAR，按上游 `BaseLoader.loadedHash(jar)` 的实际加载摘要判断；站点列表可正常返回而预热失败。状态为 `ready`、`not_required`、`deferred`（每站按需）、`unverified`（无充分证据）或 `failed`（捕获到预热异常）。后续成功按需加载后重读 status 即反映新状态。未加载的按需站点不等于失败，也不等于已经可播。
- `jar_download/jar_checksum/jar_invalid/jar_entry_init/plugin_native/plugin_class/plugin_tls/plugin_dns/plugin_timeout/plugin_init/plugin_failed` 均为固定阶段；缺少依据时不杜撰原因。detail 只含固定阶段、白名单异常类型及可选数值 HTTP 状态，不回传原异常内容。最近站点故障会显示在安卓节点和已配对 status；不会显示订阅 URL、查询、Cookie 或令牌。
- 服务首次启动如无站点，沿用上游 `init().preferSaved().load` 恢复；SourceManager.save 在请求线程，activate 按上游 Sources 调度到 UI；仅新增准确的 IPv4 映射回环地址，不放行任意 IPv6 或其他 127/8。
- JVM 合约覆盖使用的是本地替身和虚构地址，不执行未知插件、不等同实体 Android TV 或本次 Actions APK 已成功构建。


### Build 16：一次性设备确认及签名协议

- 使用 P-256（secp256r1）X9.63 未压缩公钥 65 字节及 ECDSA-SHA256 DER 签名；全部数据使用 base64url 不带填充。配对证明签名 UTF-8 `LumiBridge-pair-v2\n<code>\n<deviceName>\n<publicKey>`，名称须与服务端修整后字符串一致。设备指纹为 UTF-8 `LumiBridge-device-key-v2\n<publicKey>` 的 SHA256 前 8 字节转小写十六进制。
- PIN 正确且持有对应私钥的设备初始为 pending，最多 10 分钟；只可身份验证与查询状态，不能获取配置、调用插件、切源或取得切源挑战。安卓用户比较指纹后一键 grant，显示设备状态。取消、撤销及超时使待确认请求失效；重启后丢弃未完成的配对，不降级为旧版设备。
- 已授信设备每次从 switchChallenge 获取 128 位随机、有效期 60 秒的 nonce，签名 UTF-8 `LumiBridge-switch-v2\n<base64url(SHA256(token))>\n<nonce>\n<base64url(SHA256(url))>`。严格核对实际收到的订阅原字符串；nonce 绑定到对应已授信设备、验证成功后一次性消耗。每台设备最多 8 个未用挑战、每分钟最多 24 次发放；签名不能跨设备、篡改地址、重放或在撤销之后使用。放行后进入已有 URL 合法性校验、互斥与主线程流程，最终激活前复核设备授权。
- 私钥不交给安卓，已授信的公开密钥保存在安卓应用私有设置，配对 token 仍只保存摘要。与旧 HTTP bearer 相比，签名额外阻止监听/篡改切源权限，但 LAN HTTP 并不提供其他数据（例如播放内容/订阅地址）的保密性或完整性；仅在可信 LAN 使用。未提供插件沙箱。
- TLS 失败保留最具体可识别的 SSL/证书异常类，不再因内层未知异常而退化为 Exception。只输出约定 `(TLS certificate_expired|certificate_not_yet_valid|certificate_trust|hostname|protocol|https_downgrade|proxy|unknown)`。上游 JAR/校验下载已经启用系统证书与主机名验证、拒绝 HTTPS 降级；Build16 不关闭验证，也不会把 HTTPS 降级成 HTTP。实体安卓原故障的 TLS 精确根因待新版读取诊断确认。


### Build 17：故障详细日志（默认不在界面显示）

- 在安卓节点开启「详细日志」可查看最近诊断及脱敏报告。关闭时不显示，基本状态、配对与撤销操作仍可用。日志仅在内存中暂存，重启清空，不自动上传，不保存原 URL、代理地址或证书原文。
- /status 自 Build 17 提供已配对设备的 diagnosticContext（API、时刻、构建号）和 diagnosticJournal。待确认设备没有详细日志权限。每台设备最多 64 条事件且输出 UTF-8 JSON 不超过 24 KiB，撤销后对应日志丢弃。id 是非凭据关联标识（16 位十六进制），at 为 UTC epoch 秒、stage/event/result 白名单、ms 为单阶段耗时，http 数字是该阶段实际 HTTP（若可获知），causes 标准异常类型最多8；JAR 缓存实际摘要匹配时标注 digestMatch，JAR 主包实证状态由 jarState/jarReady 表达。
- 上游 VodConfig 实际加载线程、配置阶段、JAR 校验/下载/入口初始化与可信缓存选择均接入同一切源关联标识。待加载插件的首页/分类/搜索/详情/播放请求有各自关联标识。未进入桥接处理的外部请求不会污染已配对设备日志，插件自行启动的异步任务若无法安全关联则不擅自归属某设备。
- TLS tlsDiagnostic 指明 stage（jar_checksum、jar_download、plugin、unknown），hostDigest 是实际失败 HTTPS 重定向节点的规范主机 SHA256，而非订阅域名；保留数值端口及连接尝试实际 proxy 类型（direct/http/socks/unknown），不回传代理地址。reason 为标准 CertPathValidatorException BasicReason/PKIXReason 名称或 UNKNOWN；当路径可获得时给出 certIndex、chainLength 与最多 8 个证书的 SHA256、有效期（秒）。路径缺失就不杜撰证书数据；链长度少不代表一定缺少中间证书。
- NO_TRUST_ANCHOR: 核对电视系统日期、系统 CA 更新、代理或 VPN 是否拦截 TLS；如服务端链不完整请服务商补齐由系统信任的完整链。EXPIRED/NOT_YET_VALID: 核对时钟并要求服务端更新过期证书。其余 reason 或 UNKNOWN 则依证据处理，不关闭证书验证，不能盲目添加根证书。实际失败连接由已有严格 TLS 验证流程提供诊断，不发起信任所有证书的第二次探测。


### Build 19：仅对 Gitee 官方公开原始文件的备用传输

实际报告已证实某订阅的 JAR 下载链由 gitee.com 302 跳转到 raw.giteeusercontent.com；该 HTTPS 节点的证书验证失败。因此不再只重复下载，而增加有条件的官方 API 备用传输：

- 只在实际验证失败节点正是 raw.giteeusercontent.com:443 且失败确属 TLS、原始地址为无凭据/查询/片段且路径无歧义的 HTTPS gitee.com/{owner}/{repo}/raw/{ref}/{path} 时尝试一次。仅支持当前有效 HTTPS 订阅明确声明的主 spider 包；需要其原本声明的有效 MD5（字面值或由严格 HTTPS 获取的校验值）。未声明校验值、旧配置、未绑定站点包或其他 TLS 错误均不触发。
- 只访问 Gitee 官方 HTTPS API 的 contents（同一 owner/repo/ref/path）；如公开返回文件元数据而无正文，仅可请求该元数据对应的官方 git/blobs/{sha}。独立客户端使用平台默认 CA、主机名校验及系统网络；不携带订阅/仓库令牌、Cookie、应用自定义认证头或代理认证，不跟任何 HTTP 重定向，不使用 download_url，不越过 401/403/404/429 等访问限制。服务文档：https://gitee.com/api/v5/swagger_doc 。
- 文件上限 8 MiB，JSON 解码上限约 11 MiB，总 API 时间预算15秒。严格验证文件类型、原始路径、声明大小、标准 Base64、同一官方 Git blob 对象 SHA-1/SHA-256 以及原本期望的 MD5。MD5 用于同一官方源的内容一致性另检，不是独立发布者签名或全局信任授权。只有这些检查成功才写入既有私有暂存文件并继续上游 JarArtifact 原有 ZIP/DEX 检查、摘要、原子安装与失败缓存回退。
- 状态及详细日志 jar_fallback 事件报告 gitee_api_ok（仅表示备用传输内容通过校验，最终是否可加载看 jarReady）、gitee_api_no_checksum（原源绑定或可靠校验前提不足）、gitee_api_not_applicable（不满足严格路线/路径）、gitee_api_denied（无权限/不存在/限流）、gitee_api_http、gitee_api_tls、gitee_api_timeout、gitee_api_malformed、gitee_api_too_large、gitee_api_mismatch、gitee_api_io、gitee_api_archive_invalid。失败继续保留原始 TLS 诊断，并不降低证书验证。
- 真实用户配置的 JAR 路径形状、声明校验值及该官方 API 的实际内容/权限/大小未实测，不能据实现或离线夹具通过认定实际播放恢复。不会为验收下载或执行未知插件。


### Build 20：显式选定一个独立的官方固定插件版本

- Build 19 原始 HTTPS 路径和声明 MD5 备用机制保持原有保护。未知 query 与缺少发布者校验值不会被自动忽略。实机的原始 JAR 仍可能因 TLS、配置或其他网络/服务器原因无法访问。
- 当真实原始下载在已验证传输上于 Gitee CDN 发生 TLS 故障且没有已声明校验值时，已授权 P-256 配对设备可在 LumiBox 选择「核验固定备用版本」。选定前只从 Gitee 官方 HTTPS 匿名获取公开仓库、精确分支→固定 commit（完整 commit 引用独立确认）、逐层树元数据和唯一 regular blob 标识/大小；不下载内容，不转发原 query 或身份，不猜分支、不跟随跳转。用户明确确认的是独立 Git 对象而不是原地址字节等价或安全认证。
- /pinCandidate、/pinApprove、/pinRevoke 均使用 /switchChallenge 签发的一次性 60 秒 nonce，P-256 DER 签名域 LumiBridge-pin-v1，UTF8 换行字段依次为 token SHA256 base64url、nonce、candidate/approve/revoke、sourceDigest、declarationDigest、commit、blob、decimal size。候选使用空 commit/blob、size 0；授权与撤销绑定同一候选及作用域。授权候选 5 分钟内有效，只有完整原始订阅和插件声明的 SHA256（含原始 query）匹配、原配对设备仍被授权时才可用；不用再确认同一固定对象。
- 选定后的重新同步仍先走完整原始 HTTPS URL。只有指定 CDN 的真实 TLS 失败才尝试官方固定 Blob HTTPS API。内容须匹配已批准 blob SHA（Git 对象头+字节）与大小，最大 8 MiB、15 秒、Base64 严格校验及上游 JarArtifact DEX/ZIP 门禁。平台证书/域名验证与访问限制不变。固定替代与原始下载分别使用独立随机 pinId 的磁盘路径、标记及独立 loader key；没有原始校验值时绝不把替代字节写入原 URL 的缓存。每次读取固定缓存重算 Git blob hash。跨订阅、声明变化或撤销后不允许复用旧固定加载器及其代理；已执行的插件可能留在进程中，撤销后重新同步，必要时重启节点。
- status/switch/site 诊断增加 pinState（unselected/candidate_ready/approved/used/failed/not_required）、双 scope digest、已知固定 commit/blob/size 和安全原因 artifactFallbackReasons；approved 不等于已下载，used 不等于所有站点可播。报告不输出原地址、query、用户名、cookie 或 token。无真实第三方插件用于自动化验收。


### 0.6.0（Build 21）：对齐真实上游配置、站点与直播语义

- 上游固定提交继续使用 LuckyWDGS/YingShiCang `d46ad2509ac3e95d7458462de792a5d90bee2e02`。本轮 GitHub 官方比较 API 确认该提交与当时 main 完全一致；不更换上游、不重写已通过验收的配对/插件协议。
- 依据上游 Site 的 `getCategories()/isQuickSearch()/isChangeable()/isIndex()/getTimeout()`，桥接 config.sites 额外导出有序去重的 categories、quickSearch/changeable/indexs（0/1）、timeout（秒；毫秒向上取整，限 1–120）。原站点 type=3 映射 type=4 的本机桥接路径保留；不返回原 crawler api、ext、jar 或站点身份头，也不把直连源重复迁入桥接。
- 上游 SiteApi.playerContent 继续负责实际插件请求；补全明确非敏感的 Accept、Accept-Language、X-Requested-With，保留已有 User-Agent/Referer/Origin/Cookie，由 tvOS 继续严格匹配实际播放目标，同源 Cookie 隔离不放松；拒绝 Authorization、未知头、超长及控制字符注入。
- 上游 VodConfig 告知 LiveConfig.parse(object) 时，若共享 JAR 声明与当前已批准固定备用完全一致，则直播使用与点播同一个受保护虚拟装载键；变更原声明、撤销或切源不适用。独立直播配置 loadPlugin=true 保持原始逻辑。导出已解析直播组时过滤安卓本机收藏组 Group.isKeep() 和密码组，保留公开可用组及播放/EPG信息。
- 仍维持已有站点查询、直播组/URL、签名固定版本、诊断协议。未新增会改变安卓正在播放内容或本机活跃直播源的远程直播解析端点；针对另一个未解析的插件直播源，不承诺其已能远程按需启动。实际未知第三方插件不用于开发和自动化测试。


### Build 22：第三方验证窗的安全退出与手机/电视横竖屏

- 该类验证窗口可能由同进程运行的第三方 JAR 自己创建；未在官方 app 静态源中找到该窗口的标题，不能据此认定具体插件类。上游 DriveLoginWindow 明确记录部分插件窗口自身没有关闭按钮，也可能不接受普通 Back 回调。本版本不接管、修改、模拟点击、关闭或跳过任何验证、付款或登录流程。
- Android 10（API29）及以上，在 LumiBridge 管理页面失去焦点后的短期内，仅使用 Android 公共 WindowInspector 查看**本应用进程刚附着的非系统普通 Dialog**。必须同时命中特定标题「请您先验证接口」、存在可编辑控件和明确可点击的「激活」/「激活接口」控件。本程序不读取输入控件内容、图片、二维码、WebView或凭据，不触摸第三方窗。遇到未知形状、旧窗口或更低API不自动检测。
- 命中后以单独宿主提示展示「继续自行验证」与「退出验证并暂停插件」。继续按钮只关闭宿主提示，第三方验证原样保留。提示中的返回键是明示的安全退出方式；程序无自动终止逻辑。若第三方窗不可取消，用户选择退出时先持久化本地暂停，阻断后续插件调用与切源预热、清理临时播放代理许可，然后停止本应用服务、关闭本应用任务并终止本应用进程。所谓退出不是验证成功；任何第三方访问权均未改变。
- 已有配对凭据、固定备用授权、订阅及其他用户数据均保留。暂停期间服务可由用户重新打开，以供配对和状态/诊断使用，但不会自动恢复上次源，已授权的远程签名操作也不能解除安全暂停。管理页「恢复第三方插件」需要用户手动选择，只清除安全暂停；随后由用户在 LumiBox 自主重新同步。状态明确 pluginPaused/verification_required 或 plugin_paused，jarReady=false。
- 无法匹配窗口时（包括 API24–28、独立第三方Activity/系统层或未知界面），前台服务通知中的明确「退出并暂停插件」仍是本应用安全出口；若主线程被第三方卡死，仍需 Android 系统停止应用再打开。没有通过反射或系统级覆盖强制控制第三方窗口，不承诺所有未知弹窗能自动关闭。
- 管理页新增屏幕方向「自动（跟随系统）/横屏/竖屏」持久化本地选择，电视自动模式默认 sensorLandscape。屏幕旋转由同一 Activity 处理 configChanges，保留 ScrollView、全部控制按钮、滚动/遥控焦点及配对状态，不因旋转重新启动转接服务或触发订阅。实体手机/电视现场实际窗口和旋转仍需用户核验。
- 既有 0.6.0 桥接快速搜索能力补齐：只有明确 quick=true 且上游 Site.isQuickSearch() 为真才用快速模式，普通搜索不变。


### 0.6.1（Build 23）：播放桥接契约、作用域与可定位诊断

- 使用固定上游 SiteApi.detailContent 已准备的 Vod.getFlags / Flag.getFlag/getShow / Episode.getUrl 线路，详情每个 VOD 增加 `bridge_lines: [{flag,name,episodes:[{name,id}]}]`。只以结构中真实数据为准（空数组也有效）；由旧客户端读取的原始线路字符串保持原样，不再全局替换 localhost 内容。
- 仅实际媒体、图片、字幕、弹幕和指定配置 URL 字段允许回环代理 URL 改写；不改写站点/影片/剧集标识、线路、筛选、头字段和其他字符串。代理授权依旧按同一私网客户端、路径和查询限制。
- 新配置的站点路由绑定当前 sourceId，可由旧客户端重新加载配置后使用；历史裸路由只能配合精确的 source 参数使用，否则 409 source_changed；客户端应刷新站点详情。桥接目录查询并行，播放解析串行，桥接切源与查询互斥；若本机操作改变配置身份或修订号，丢弃旧结果，不误调同 key 的新站点。
- 通过固定上游两处真实 JSON 播放解析与 Source.fetch 调用以及播放器异常出口记录插件调用、提供方响应、地址提取、桥接序列化阶段。providerStatus 是提供方 JSON 固定状态码，bridgeStatus 是实际桥响应状态，reportedStatus 仅为可识别异常前缀中的数字；不输出供应商原消息、URL、头字段或密钥。提供方登录/人工验证仍须通过其规定流程，绝不绕过。
- JVM 合成回归覆盖含空格、中文、+、百分号、分隔符、回环形态的精确不透明ID/线路、显式媒体地址回环改写、sourceId/revision 过期拒绝、串行播放器、切源互斥及敏感诊断。实际在线片源、登录/验证及设备播放仍需实机授权验收。


### 0.7.0（Build 24）：正式上游解析能力协商与电视等效交互

- 只向已配对的同一订阅导出解析名称、0–4 类型、支持条件和源绑定 43 位标识，不暴露解析地址、脚本命令、请求头或认证信息。必须由用户显式选用某个配置解析器。旧客户端可以直接播放；远程解析需要新客户端。
- Type 1：按官方 ParseJob 的 JSON URL 拼接及顶层/嵌套 data.url 响应约定，独立系统 CA/主机验证 HTTPS 客户端（不使用上游默认兼容 TLS），15 秒/1 MiB/32级 JSON 边界。拒绝不安全链接、重定向、源 Cookie 转交给第三方解析器、外部响应伪造本地代理授权。
- Type 2 / 3：复用官方 Json/Mix 反射方法，但绑定该片源已经验证加载的准确 JAR，而非易串台的全局 recent；用户选择后才能调用。一旦超时，若底层第三方代码仍未退出，桥接拒绝新播放和切源。已批准第三方插件的内部实现仍不受桥接控制。
- Type 4：复用官方按 flag 筛选的 Type 1 候选和总超时竞争，仅实际成功的 JSON 媒体地址可播；不创建隐藏 WebView。Type 0、要求网页交互的 2/3/4 结果、DRM 和提供方登录/验证码均有明确失败原因，不绕过规则。
- 在 Android 管理页显式打开同包上游官方 HomeActivity 可按片源要求完成本机合法登录/验证/播放。该会话期间阻止远程解析及切源，用户返回管理页再恢复；没有自动导出 WebView 或 DRM 结果的承诺。原安全暂停、撤销、固定包授权与屏幕方向保留。
- 原始质量索引在线路解析的官方 Result→Source.fetch 之前生效；其它清晰度只导出标签与索引，当前质量返回实际处理后的媒体地址。真实资源字幕标志、格式、开始播放位置、封面；媒体自己的音轨/章节由实际播放器发现，不凭空生成。
- 真实 Vod 的视频/文件夹/动作、style/ratio 结构化导出；文件夹沿用官方 categoryContent 和原 opaque id/filter，动作只提供不可执行展示 ID，不透传脚本或调用 actionContent。旧的站点作用域和播放锁仍生效。
- 离线合成断言不代表任何真实付费、登录、DRM、网页或外部片源已通过；实体硬件、官方UI合法交互与用户源仍须分项验收。


#### 24 独立安全退出增量（验证窗恢复）

- 独立「LumiBridge 安全退出」桌面入口和可选通知动作使用 :recovery 进程及独立任务，不依赖插件窗口具体文字、EditText、WebView 或 API29 检测。启动面板、Intent 参数、返回键、切焦点均不执行退出；仅本机明确点「确认退出并暂停插件」。Android 13+ 可由管理页用户手动允许通知。若系统Launcher合并同包图标或不提供通知入口，须按设备能力使用管理页或系统应用列表；不擅改系统权限。
- 先在 app 私有目录同步内容并原子替换 pause marker；主进程插件入口每次核对此标记。随后只有系统确认同一 UID、同一应用包、准确主进程名、有效非恢复进程 PID，且再次核对不变，才向该自身进程请求结束。不可验证或系统限制时保持暂停并明确提示，不猜 PID 或处理其他应用。
- :recovery 的上游 App.onCreate 在插件/日志/缓存初始化之前返回，禁止正常运行时启动；不写配对、订阅、固定源或旧设置，不启动用户的片源。恢复仅在本机管理页明确确认，旧远程挑战失效，不重新执行验证；既有第三方验证仍需按提供方流程完成。
- 当前仅合成进程身份、真实私有标记文件和主进程门禁验证。独立恢复活动实际在 Android/HarmonyOS 启动、通知授权和卡死插件退出须真机验证；未触碰用户真实验证窗口。


### 0.7.0（Build 25）：远程解析与官方前台界面边界

- 官方 App.activity 只在用户明确开启本机官方影视仓模式时提供真实普通前台 Activity；管理、独立恢复页面永远不是插件的官方宿主。远程请求或后台模式的 App.whenInFront 不执行、不排队操作；用户结束本机模式后，上一次本机会话的待办 UI 回调不会在以后复活。
- 保留 App.post 主线程调度及移除回调语义，远程请求的诊断上下文通过实际官方 spider call、主线程调度和扩展解析 worker 传播。单纯查找 Activity 不等于必须验证或登录；只有明确请求本机前台操作或实际匹配的窗口上下文错误时才返回既有 TV24 的 parser_interactive_required，不返回虚假媒体成功。普通非UI调用继续运行。
- 远程 playerContent 禁止上游 CloudLoginChooser 的自动窗口处理、DriveLogins 本机提示与 LoginWait 延长预算，改为正常有界 spiderCall；官方用户明确本机模式保持原流程。离开本机时逐帧/失焦观察立即停止，不扫描随后管理页窗口。普通通知不误标交互需求。
- 已批准来源内的未知 JAR 是同 Android UID 的外部程序，仍可能绕开官方 App API 自持 Activity 或自行启动界面；此补丁隔离已确认的官方入口，不承诺拦截任何第三方自定义系统窗口，不绕过验证。若仍出现窗口，使用独立安全退出面板；进一步进程隔离是独立工程，不能冒充已实现。


### 0.7.1（Build 26）：完整桥接方法补齐

- 共享直播仅当官方 LiveConfig.getUrl 与当前 VodConfig.getUrl 严格相等才导出，避免 Android 独立直播误混。动态直播只展示源绑定的匿名 capability；用户显式选择并由已授予订阅控制的配对设备调用，使用已经验证加载的 JAR 的真实 liveContent 和官方 LiveParser 格式解析临时副本，不下载新包、不变更本机收藏或密码保护。未知/未加载/不支持插件明确拒绝。
- 动态频道短时配对设备/源/快照绑定，真实线路编号与格式；显式选择频道及原线路索引后用官方 LiveApi.getUrl 处理该频道，返回实际地址及允许的播放头。DRM、需本机点击/验证、未知协议拒绝，不生成许可证或直接暴露未合法解析的媒体；可显式采用已配置解析器。倒计时/超时若底层插件仍未结束，拒绝再次调用及切源直到实际结束。
- 动态直播由上游生成的本地 /proxy 地址，绑定当前已授予配对身份、精确共享直播声明、已加载 JAR 和配置修订号；原有授权 peer/path/query 不变。上游 Proxy 的实际 worker 只用绑定的 JAR 专属 static proxy 或该 live 的实际 siteKey Spider proxy；不走易串台的全局 recent/其他包。过期、冲突、错误源、未授权子请求拒绝。没有扩大本地代理路径范围或任意转发。
- 明确刷新当前订阅新增独立签名 /reload 动作，复用 one-use challenge 且只接受精确当前URL，真正调用官方 SourceManager.reload；签名switch与reload互不能替代。自动同步仍用activate；上游失败回滚不清配对/固定批准。
- site danmaku/Style、解析 ext.flag、实际 Result 的安全弹幕候选/分页计数和动态频道格式/DRM/线路信息补齐。移除不属于目录展示的原执行命令、诊断消息、嵌入站点私有配置。仅当实际HTTPS、指定解析类型与合法JAR条件成立才声明可用；需要用户本机交互仍显示边界。
- 已验证初始URL至所选媒体接口的合成闭环；实体 Android/HarmonyOS/Apple TV、真实插件、实际直播媒体与提供方授权结果未实测。下层第三方JAR的内部网络和认证行为不由桥接改写；没有绕过TLS/登录/DRM或模拟验证码。未发行其他同号二进制。


#### 独立 P1 核对结果

- 真实上游 Result.needParse 与 isUseParse 双判定：配置 flags 命中且 playUrl 空、配置有解析器时，即使 parse/jx=0 也要求解析。状态 parse=1、固定 parseReason、当前 source 的 parserCandidateIds；没有用户明确选择时不返回未解析媒体URL/头。指定 parse:name / json:URL 只允许确实匹配已配置候选；不向电视暴露未配置的解析器地址。
- 解析器真实返回的 danmaku 字段按官方 DanmakuAdapter 的 URL字符串、JSON数组/数组字符串处理；与原 Result 候选按实际 URL 合并，行 origin 与 origins 保留来源。外部解析输出不接受显式私网/本地地址，不向未配置陌生服务自动发送标题，也不转交媒体原 Cookie。DNS域名本身的解析地址没有额外绑定验证；安全声明不等于完整SSRF防护。
- Android 逐方法独立矩阵在相邻审核目录，29 个上游实际核心类、716个公共方法/重载定位。它不把每个 Android setter、Parcel 或内部生命周期函数冒充需外发的用户功能。实体设备、外部源和未支持条件由独立验收报告记录。

### 0.7.2（Build 27）：直播分组保护

- 固定上游 Group/Live JSON 在 Gson 投影前保留原始 hidden/pass 和显式 groups 声明的远端限制布尔状态，不修改或导出密码。hidden 只接受真正布尔 false，group pass 只接受空字符串为公开；畸形、数值、null 或不匹配保守拒绝。
- 已声明或已加载的内联分组经保护过滤后，只导出公开组，不回退原直播地址或动态别名；完全过滤、畸形源不出现在可请求列表。纯合法 HTTP(S) 地址的公开源保持原行为。动态插件 JSON 同样执行保护判断，刷新撤销该配对设备/源/声明旧频道快照与已签发媒体授权；不影响其它配对或本机原始数据。
- 未获得密码组、DRM、交互或未知插件权限不绕过；在原生安卓端使用合法用户交互。Build 27 仍需独立实体设备验证。

### 0.7.3 (Build 28): independent live, persistent safe identity and selected-line catchup

- Explicit paired signed switchLive/liveConfig, separate owner-scoped temporary source state without VOD or native live configuration mutation. Empty capability preflight is local only. Bounded strict TLS source retrieval, no redirects/recursive source loading; official decoding and live model/parser used. Independent live always reparses only the explicitly signed raw source; never exports already merged native text groups. A previously loaded verified plugin is necessary for dynamic bridge selection; never download unknown plugins automatically. Static sources remain native tvOS sources. The signed switchLive call only prepares a 120-second candidate; a separate one-use signed commitLive atomically replaces only that owner’s previous exact session after the client validates the full dynamic manifest. cancelLive and authenticated liveCandidate receipts preserve the previous selection on failure, cancellation or expiration; a lost commit response can be recovered by the read-only receipt. Native text parsing remains unchanged but has no safe remote projection provenance; even empty/merged native text groups have no fallback or dynamic alias. Raw JSON and bounded remote parsing retain original protection metadata.
- Snapshot channel IDs remain ephemeral. Stable SHA-256 identities use unique real provider tvgId (not a derived name) or exact opaque line URL sets, plus exact line identity; collisions are not rebound or guessed. Parent EPG/time zone and actual catchup rules are retained.
- Explicit selected channel/line and completed programme start/end only: original official format semantics in actual live source time zone, bounded declared replay days (otherwise a conservative server-side one day), same-origin public HTTP(S), no arbitrary regex/URL/DRM/auth bypass. Provider replay success and physical hardware require independent testing.

### 0.7.3（Build 29）：独立管理控制面与窗口安全恢复

- 普通 LumiBridge 启动器位于独立 `:control` 进程及独立 singleTask，安全退出第二入口仍在 `:recovery`。两者不初始化上游插件/库/后台上传流程。默认进程仅负责实际解析、转接、明确由用户打开的本机官方界面。两 Android flavor 的原生首页不再对外提供可直接打开插件的入口；管理页内显式启动仍保留。
- 配对、撤销、旧版来源登记、诊断及服务状态经非导出、签名级权限、本机同 UID 不同 PID 的有界 IPC 访问。管理 UI 不同步等待插件或解析主线程。安全退出不依赖标题、二维码、EditText、WebView 或通知权限。
- 用户明确确认后首先原子保存暂停标记。仅请求结束本应用解析主进程：已连接本机 Binder 可在独立工作线程请求解析器自退出；备用方案仅依据 Android 提供且重复核实的自身 UID、包名、进程名和 PID。未能确认停止时如实提示。保留配对、已保存订阅、固定备用源和其他持久授权，不提交、模拟或绕过第三方验证。
- 已暂停状态跨进程和冷启动保留；只有新的暂停解析进程且无忙碌旧任务时可手动恢复。启动管理页不自动重新加载上次插件；恢复后由已授权的 LumiBox 明确同步订阅，或用户主动点击恢复已保存订阅。旧在途调用不自动重放。
- 本次服务运行代次绑定受保护的请求、队列、直播快照、动态候选、解析工作与媒体授权；暂停或停止后旧结果不能作为新请求成功，已有代理读取检查当前代次和安全暂停标记。独立直播配置的后台任务开始、真实 HTTP call 执行前及结果处理前都再次核对原请求代次；排队期间暂停不启动旧配置请求。真正结束进程会断开在途连接，已经传输的字节无法撤回。实际原生 JAR staged cache 在提交前检查暂停，保持旧成功缓存/校验记录。
- 已知边界：第三方程序若使用自己持有的窗口或 Android 未授权的系统级覆盖层，不属于已保证的同进程官方 App 前台接口；本方案提供隔离任务、明确退出与自身解析进程控制，而不是完整的任意同 UID 恶意代码沙箱。普通应用模态不能阻止重新打开独立管理任务。实际片源仍可能需要用户本机合法验证，普通 IOException 不是验证成功或验证要求的证据。独立实验 APK、合成窗口和 AVD 仅用于测试，不嵌入发行软件。桥 HTTP 数据协议沿用 Build28 schema（capability version 28），Android 应用版本为 0.7.3(29)。
