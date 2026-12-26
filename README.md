# HyperBG 二改版

> **非官方二次修改版。** 本项目基于 **苍簇** 的 [HyperBackground](https://github.com/Solomonstery/HyperBackground) 修改，由 **小菜小菜** 负责二改和维护。原项目及其贡献者保留原有署名。此仓库和这里发布的安装包由二改维护者提供。

[下载 v175 Lite](https://github.com/honghuangyingxiong-sudo/HyperBG/releases/tag/v175) · [原项目](https://github.com/Solomonstery/HyperBackground) · [二改记录](MOD-NOTICE.md) · [来源与许可](NOTICE.md)

HyperBG 是面向 Xiaomi HyperOS 的 LSPosed 模块。可以分别给设置首页、部分二级页面和短信会话设置背景，也可以单独调整卡片材质。

## 主要功能

- 支持静态图片、GIF 和视频背景，可分别配置不同页面。
- 设置卡片提供自定义颜色、磨砂与柔光玻璃，支持浅色和深色模式。
- 可调整“我的设备”样式、短信气泡与输入栏、网络上下行箭头、灵动岛尺寸和刷新率选项。
- 支持导出诊断日志，方便核对宿主加载版本。分享日志前请检查其中的个人信息。

## 安装 v175

| 项目 | 说明 |
| --- | --- |
| 版本 | `1.4.93-二改by小菜小菜` · versionCode `175` |
| 包名 | `com.ciallo.hyperbackground` |
| 系统 | APK 最低 API 33。适配目标为 HyperOS，具体效果取决于系统和宿主应用版本 |
| 框架 | 支持现代 Xposed API 101 的 LSPosed 环境 |
| 原生加速 | ARM64 按需启用，原生库不可用时保留回退路径 |

1. 从[本仓库 Releases](https://github.com/honghuangyingxiong-sudo/HyperBG/releases) 获取 APK，使用同页的 `SHA256SUMS.txt` 核对文件。**v175 内置的更新入口仍指向上游原版。**
2. 安装前备份配置。原版与二改版使用相同包名，签名不同无法直接覆盖。不要为解决签名冲突直接清除数据。
3. 在 LSPosed 中启用模块，按需要勾选作用域。只想调整设置首页时，可先选择系统设置。部分二级页面由其他应用承载。
4. 从模块界面设置背景与卡片样式，重新打开对应宿主检查效果。重载宿主会中断其当前操作，请先保存工作。

## v175 有哪些变化

本仓库的 v175 公开版移除了原版赞赏码、关联页面与路由。与早期同版本测试包相比，签名和版本号相同，文件哈希不同，请以本次发布的校验清单为准。

- 在设置主进程异步准备 Rust 库，缓存柔光模板和卡片名称匹配结果。保留系统实际绘制流程。
- 复制 2 MiB 及以上的背景文件时尝试原生传输。动态背景增加播放状态检查，防止重复启停和过期回调。
- 延续 v174 的批量诊断时间解析。v173 已移除相册水印功能。

去除赞赏码前的 v175 测试包在同一台手机与 v174 对比，每版 3 次冷启动、4 次热启动，设置首页卡顿帧分别为 7/145 和 5/145。冷启动中位数从 493 ms 变为 498 ms。样本有限，尚无整机节电结论。浅色采样区域一致，深色首页上方仍有局部差异。验证了 GIF 前后台切换，未覆盖视频和所有系统版本。

## 构建

已验证的路径使用手机 Termux Studio、JDK 21、Android SDK 37、NDK 29.0.14206865、Rust/Cargo 的 `aarch64-linux-android` 目标、Python、apksigner 和 zipalign。脚本默认使用本机的 ARM64 NDK 工具链和离线依赖缓存。请先准备好 Gradle、Android 和 Rust 依赖。仓库未提供完整 Gradle Wrapper。

```sh
bash build-lite.sh
# 可选，在已配置的 Android ART 环境验证原生库与回退路径
bash native/check/render.sh
```

产物位于 `app/build/outputs/apk/lite/app-lite.apk`。Lite 构建使用构建者本机的 debug 签名。仓库不包含发布者的密钥，自编译包的证书通常不同。

## 署名与许可

原工程的 [MIT 许可证](LICENSE)、[HyperChanger 的 AGPL 文本](LICENSE.HyperChanger-AGPL-3.0.txt) 和 [HyperIsland 的 MIT 许可证](LICENSE.HyperIsland-MIT.txt) 随源码保留。部分文件标有 `AGPL-3.0-or-later`。具体路径、作者及其他许可见 [NOTICE.md](NOTICE.md)。
