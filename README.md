# LumiBridge 安卓电视云端打包

本仓库提供 LumiBridge 的安卓电视补丁和 GitHub Actions 工作流。工作流从固定的 [YingShiCang 提交](https://github.com/LuckyWDGS/YingShiCang/tree/d46ad2509ac3e95d7458462de792a5d90bee2e02) 构建 Android 7.0 及以上适用的 Leanback Debug APK。

## 三步云端出包

1. 在 GitHub 创建一个空的**私有**仓库，建仓时跳过 README、`.gitignore` 和许可证初始化。
2. 在本目录执行以下两条命令，将 `OWNER/REPO` 替换为自己的账号或组织及仓库名。

   ```bash
   git remote add origin https://github.com/OWNER/REPO.git
   git push -u origin main
   ```

3. 打开 **Actions → Build LumiBridge TV APK → Run workflow**，选择 `main` 并启动。推送到 `main` 也会自动触发，可直接使用这次运行。成功后在运行详情的 **Artifacts** 下载 `LumiBridge-TV-APKs.zip`，其中包含两个 APK、`SHA256SUMS.txt` 和 `INSTALL-TV.txt`。

## 选包与安装

- `LumiBridge-tv-arm64-v8a.apk` 适用于支持 64 位安卓应用的电视和盒子。TCL T7L Ultra、较新款创维或东芝等 64 位安卓电视优先选这个包。
- `LumiBridge-tv-armeabi-v7a.apk` 适用于 32 位安卓电视或盒子。电视运行 32 位安卓系统时，即使处理器是 64 位，也选这个包。
- 华为智慧屏 S6 需确认具体型号的系统和固件是否支持安卓 APK 安装。如果系统不支持，可外接独立的安卓电视盒子。

解压后，将对应 APK 拷到电视或盒子，用文件管理器打开并按系统提示安装。

## 与 Apple TV 映屿影视仓配对

1. 将安卓电视或盒子和 Apple TV 接入同一局域网，在安卓端打开 LumiBridge 查看 6 位配对码。
2. 在 Apple TV 的映屿影视仓进入「JAR 解析节点」，选择 LumiBridge 并输入配对码。
3. 首次切换订阅时，在安卓电视端人工核验显示的订阅地址并允许，然后回到 Apple TV 重试。

CI 使用免原生 MPV/FFmpeg 的 Media3 占位配置（`manifest.kind=ci-stub`）。`.jar` 插件解析与局域网转接不依赖这些原生库。
