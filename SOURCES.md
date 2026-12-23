# 版本与来源

Mac 1.5.6 是独立的非官方改编。保留原作者 wbero 和项目贡献者的版权声明。本站新增及改编部分同样按 [CC BY-NC-SA 4.0](LICENSE) 提供，使用或分享改编时请署名、注明变更、非商业使用并保持同一许可。该许可限制商业用途，不符合 [OSI 开源定义第 6 条](https://opensource.org/osd)。第三方权利另计。

## 直接依赖和参考

|项目|定位版本|使用范围|
|---|---|---|
|[Flysky701/LimingjieDesktop](https://github.com/Flysky701/LimingjieDesktop/tree/b1f7690e7ff5648ffbbc1c559340e4edf739d2a4)|[desktop-v2.1.2](https://github.com/Flysky701/LimingjieDesktop/releases/tag/desktop-v2.1.2)，源码归档提交 b1f7690e7ff5648ffbbc1c559340e4edf739d2a4|主上游。改编批量控制器、首领页确认、编队搜索、商店及 ADB 截图等 Kotlin 源码，含编译期接口声明。保留核心规划、协议和识别引擎。在本地取用原版 Windows ZIP 中的 JVM 库、模型、许可证与应用图标，不运行 Windows 可执行文件。|
|[Flysky701/LimingjieNN](https://github.com/Flysky701/LimingjieNN)|随上述 ZIP 的 r3_v3_a128_b128_dist4_s45，limingjie_twotower_onnx_v3|选队推理与 Path B 规划参考。模型文件及其 SHA256SUMS.txt 由固定版 ZIP 提供。|
|[nioehwrs/pcr-labyrinth-auto](https://github.com/nioehwrs/pcr-labyrinth-auto/tree/b74407d758c9a2d833f2ada481c1cb6f91a9291e)|b74407d758c9a2d833f2ada481c1cb6f91a9291e|参考 MazeLoop.kt、Route.kt、RerollJudge.kt、ScoreCeiling.kt 的过场并行、牌面复用、购买后重新评估、路线权重和分数上限思路。Mac 独立实现，没有移植读写游戏内存的模块。|
|[AutoPCR](https://github.com/cc004/autopcr) 及 AutoPCR_Web|界面显示 1.8.0|对照开局筛选偏好和行为。未使用网页会话、网页源码或绑定服务，不能据此推断后端提交。|

另有 Android 参考包文件名标注 autopcr 1.2.16、labyrinth-auto 0.7.26 和 0.7.36。仅作背景对照，未将文件名当作源码提交依据。仓库不含 APK。

## 继承的署名

详见保留的[上游第三方声明](THIRD_PARTY_NOTICES.md)（删去了交流群号）。其中“本项目”“发行包”等表述指上游桌面版。原始业务逻辑来自 [wbero](https://github.com/wbero/limingjie-assistant)，历史兼容改动来自 [SatenRuiko10032](https://github.com/SatenRuiko10032/limingjie-assistant) 和 quickgk。另含花阳亲的米团子、LandosolRoster、priconne-database、Kokkoro、autopcr-db-builder、redive.estertion.win、MaaTouch 1.1.0、OCR、社区评分及美术资源等来源。未给出独立版本的间接来源以上游 2.1.2 记录为准，无法确认其独立提交。

## Mac 端变更及依赖

- SwiftUI 外壳、钥匙串存储、USB 设备选择和本机坐标换算。Swift 视觉实验模式与协议模式分开。
- Java/Kotlin 适配引擎，在构建时使用编译器自带 ASM 修改指定版本的类调用并单独打包 mac.jar。批次恢复、分数复核、商店缓存、日志和截图处理有 Mac 专用改动。
- [依赖校验表](Mac/SHA256SUMS)和[下载脚本](Mac/prepare.sh)共同锁定 12 个输入。Corretto 21.0.13.1.2、ONNX Runtime 1.21.0、Skiko 0.9.4.2、AndroidX SQLite 2.5.2、Kotlin 编译器与脚本运行库 2.1.20、stdlib 2.1.21、reflect 1.6.10、协程 1.10.2、trove4j 1.0.20200330。Python 依赖见 [requirements.txt](requirements.txt)。Swift 工具链与 Android Platform Tools 由本机提供。
- 本地应用包 Resources 下保留上游 LICENSE、THIRD_PARTY_NOTICES.md、licenses/DEPENDENCIES.md、licenses/SOURCES.md、runtime/legal 及 Platform Tools NOTICE。游戏图像、评分、名录、模型、数据和第三方代码各有独立权利或许可。请勿将本仓库许可视为再分发整个应用包的授权。
