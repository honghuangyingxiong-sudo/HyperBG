# HyperBG 二改版 v175 · 署名与许可

该版本由小菜小菜基于苍簇的 [HyperBackground](https://github.com/Solomonstery/HyperBackground) 二次修改和发布。二改内容与历史见 [MOD-NOTICE.md](MOD-NOTICE.md)。v175 发布副本整理日期为 2026-12-26。

- **HyperBackground** · Copyright (c) 2026 HyperBackground contributors。保留原版 [MIT 文本](LICENSE)。
- **HyperChanger** · Copyright 2026 btm_m。下列文件的源文件头标注 `AGPL-3.0-or-later`。保留 [AGPL 全文](LICENSE.HyperChanger-AGPL-3.0.txt) 和[上游声明](app/src/main/assets/licenses/HyperChanger-NOTICE.txt)。上游声明还介绍了 HyperChanger 自身的组成，实际纳入本工程的文件请对照源码。
- **HyperIsland** · 1812z 等。灵动岛间距计算的来源见 IslandModule.kt 文件头和 [MIT 文本](LICENSE.HyperIsland-MIT.txt)。
- **其他组件** · 依赖名称与版本见 [app/build.gradle.kts](app/build.gradle.kts)。附 [Apache 2.0 条款](LICENSE.Apache-2.0.txt) 和原有的[构建工具声明](THIRD_PARTY_NOTICES.md)。原声明提及的 ECJ JAR 未包含在本次发布中。

## 带 AGPL 标识的文件

以下路径相对于 `app/src/main/java/com/ciallo/hyperbackground/`。

- `island/IslandConfig.kt`
- `island/IslandModule.kt`
- `refresh/RefreshRateModule.kt`
- `signal/SignalHooks.kt`
- `signal/SignalPreferences.kt`

请保留各自文件头与许可声明。根目录 MIT 文本对应上游 HyperBackground，其他组件的条款和署名另见各自文件。

## 对应源码

[v175 对应源码](https://github.com/honghuangyingxiong-sudo/HyperBG/tree/v175) 与已签名 APK 使用的应用主源码、资源和原生源码一致。发布副本清除了 Gradle 属性文件中混入的日志，将脱敏测试的示例编号改成占位值，去掉了构建未引用的 xposed-stubs.jar，补充了文档和许可文件。公开版已删除上游赞赏码资源、捐赠页、路由和相关文案。
