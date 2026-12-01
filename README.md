# ESL Panel · Display Studio

板端固件独立开源：[Huang22333/esl-panel-da14585](https://github.com/Huang22333/esl-panel-da14585)。本仓库只发布 Android 上位机。

为 DA14585 双图启动版从零编写的原生 Android 上位机。使用 Android 6.0（API 23）或更新系统及 BLE 手机，无第三方运行时、无网络权限。手机作为 Central，板子作为 Peripheral。

## 安装与使用

1. 从 [GitHub Releases](https://github.com/Huang22333/esl-panel-android/releases/latest) 下载最新 APK。安装来源需获系统允许；安装包使用本地调试证书，不是通过应用商店分发的版本。
2. 待板子启动画面结束，在「连接」页扫描并选择设备。Android 12+ 授予附近设备权限；Android 6–11 需要定位权限并打开系统定位。连接后核对板 ID。
3. 「画面」页可以使用内置示例，或导入系统支持的图片、无头 `.rgb565`（153600 字节，320×240 横屏逐行、大端）及 `.eli`。可把当前画面保存为 PNG；普通图片可选择填满裁切或适应留边，透明像素叠在黑底。四色预览显示的是量化前的 RGB565 画面，不是上屏结果。
4. 「投送原色 / 投送四色」只改变当前屏幕，不写 Flash。「设备」页可改背光和 RGB 灯，或清空当前屏幕。
5. 「资产」页按固件能力提供离线底图、ELI1 开机图、停留时长和广播名管理。写入时自动将当前画面转换为板端需要的 RGB565 或 16 色 ELI1，并显示写入预览。回读校验通过后可保存为 PNG，也可保留原始 `.rgb565` / `.eli`；时长和广播名显示在 App 中。每项操作按板子格式输入同一连接的屏显码（RGB 四位十进制；旧 ELI 十六位十六进制），结束后 App 会断开。
6. 图片槽为单槽，开始擦除后不能恢复旧图，中断不支持续传。先试在线投送，并按需备份旧图，再写 Flash。广播名在下一次广播时生效；开机图及停留时间在下次开机时生效。

## 实现范围

- 接口基准：[上游《接口参考.md》](https://github.com/Huang22333/esl-panel-da14585/blob/93059712c6034ec2bbe38eb89f5c72b14d5e4fa6/docs/ble-ap/%E6%8E%A5%E5%8F%A3%E5%8F%82%E8%80%83.md)。
- 发现目标服务，读取 `0003` 板 ID，启用 CCCD 通知；读取 `0005` 灯光及 `0006` 能力，协商 MTU。
- 在线 A2 RGB565 和 A5 四色按条带发送，A5 先对整张图量化，各条带共用同一四色调色板；无可用原色矩形能力时用 `0002` 图块。检查匹配的应用层确认，超时读回，新 ID 重发整对象；不是原子整帧更新。
- 资产以 `asset-management-v1.md` 为准：优先读 `0008`，按主版本和已知功能位启用操作，构建编号只显示。没有 `0008` 时回退 `0007`；两个特征都没有时只允许手选已知的原有资产格式，不启用新命令。能力格式异常、未知主版本或鉴权格式冲突时不写资产，原有在线功能不受影响。
- `0004` 逐条带响应写入；图片分片不跨 256 字节页，不自动重试 Flash 事务。读取时按 `0007` 实际块长推进并校验 CRC。此 App 不兼容板端做 Central 的历史镜像，也不提供在线 A0/A3/A4 调试工具。

## 构建和验证

Linux 下准备 JDK 17、Android SDK Platform 35、Build Tools 35.0.1、`zip`，并在项目根目录执行：

```sh
export JAVA_HOME=/path/to/jdk17
export ANDROID_SDK_ROOT=/path/to/android-sdk
bash build.sh test   # 固定字节向量、端序/坐标、CRC、分片边界、Flash 事务
bash build.sh        # 输出 build/ESL-Panel-v1.2.0.apk，并校验签名和对齐
```

默认将新生成的调试密钥保存在 `.toolchain/debug.jks`，不随源码分发。用同一密钥构建才能覆盖安装已有的同包名版本。需要自备签名时，设置 `ESL_SIGNING_KEYSTORE`、`ESL_SIGNING_ALIAS`、`ESL_SIGNING_STOREPASS`，可选 `ESL_SIGNING_KEYPASS`。

交付时已运行协议自测并验证 APK 签名。没有对手机或副屏执行安装、启动或 BLE 联调；上板后建议先检查扫描/板 ID，再测试灯光及在线示例，最后测试持久化。

## 许可证

[Apache License 2.0](LICENSE)。
