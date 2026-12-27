<div id="top"></div>
<!--
*** 感谢使用 EDIFIERPods ColorOS！
*** 如果本项目对你有帮助，欢迎点一个 Star，或通过 Issue / Pull Request 一起完善更多漫步者机型适配。
-->

<!-- 项目 SHIELDS -->
<div align="center">

[![Contributors][contributors-shield]][contributors-url]
[![Forks][forks-shield]][forks-url]
[![Stargazers][stars-shield]][stars-url]
[![Issues][issues-shield]][issues-url]
[![GPL-3.0 License][license-shield]][license-url]
[![ColorOS][coloros-shield]][repo-url]
[![LibXposed API 102][xposed-shield]][xposed-url]

</div>

<!-- 项目 LOGO -->
<br />
<div align="center">
  <a href="https://github.com/Panda35064/edifierpods-coloros">
    <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="Logo" width="88" height="88">
  </a>

  <h3 align="center">EDIFIERPods ColorOS</h3>

  <p align="center">
    专为 ColorOS 16 / 17 打造的漫步者 (EDIFIER) 蓝牙耳机原生系统整合 LSPosed 模块
    <br />
    <a href="https://github.com/Panda35064/edifierpods-coloros/releases"><strong>下载发行版 »</strong></a>
    <br />
    <br />
    <a href="https://github.com/Panda35064/edifierpods-coloros/issues">反馈 Bug</a>
    ·
    <a href="https://github.com/Panda35064/edifierpods-coloros/issues">请求新功能</a>
  </p>
</div>

<!-- 目录 -->
<details>
  <summary>目录</summary>
  <ol>
    <li>
      <a href="#关于本项目">关于本项目</a>
      <ul>
        <li><a href="#核心特性">核心特性</a></li>
        <li><a href="#构建工具">构建工具</a></li>
      </ul>
    </li>
    <li>
      <a href="#开始">开始</a>
      <ul>
        <li><a href="#依赖">依赖</a></li>
        <li><a href="#安装">安装</a></li>
      </ul>
    </li>
    <li><a href="#使用方法">使用方法</a></li>
    <li><a href="#路线图">路线图</a></li>
    <li><a href="#贡献">贡献</a></li>
    <li><a href="#许可证">许可证</a></li>
    <li><a href="#联系我们">联系我们</a></li>
    <li><a href="#致谢">致谢</a></li>
  </ol>
</details>

<!-- 关于本项目 -->
## 关于本项目

**EDIFIERPods ColorOS** 是基于 **[nicochanyo/sonypods-coloros](https://github.com/nicochanyo/sonypods-coloros)** 架构移植的 **漫步者 (EDIFIER)** 耳机原生系统整合模块，运行于 **ColorOS 16 / 17** 与 **LibXposed API 102**。

项目重点深度适配 **`EDIFIER Fit900NB Turbo`（#610）**，内置从官方 **Edifier Connect v8.5.8** 整理而来的 **359 款产品目录**、**21 个产品系列** 与 **1,537 张离线 WebP 官图与操控图示**（约 8 MB），并接入独立协议与配置仓 **[Panda35064/edifier-protocol](https://github.com/Panda35064/edifier-protocol)** 实现免重装云端配置与 BLE 过滤规则热更新，同时与原版 `SonyPods-ColorOS` 完全隔离共存。

### 核心特性

* **漫步者官方私有协议栈**：支持 **V2 明文帧**（`Fit900NB Turbo` 等 156 款机型）、**V2 XOR 加密帧**（payload 异或 `0xA5`，87 款机型）与 **V1 经典帧**（`0x2019` 校验种子，23 款早期机型）。
* **能力位图动态展开**：解析 `0xEC 0xD8` 32 字节能力位图，内置 **54 组 ANC 降噪模式**、**98 组 EQ 预设** 与 **23 组场景/游戏模式**，连接不同耳机时按实际能力渲染对应控件。
* **进阶音频与 EQ 控制**：支持降噪 / 环境声多档位与三段滑档（突出人声 / 平衡 / 突出背景声）、18 组高清编码协议与互斥 LDAC / LHDC 开关（条件显示采样率，支持双设备互斥联动与 `96kHz / 192kHz` 系统 A2DP 实时协商同步）、A2DP 编码切换，以及仅在开启发烧友模式时显示的 **4 段参量自定义 EQ**。
* **ColorOS 16 / 17 原生整合**：原生开盖弹窗（同步官方 OUI 校验、泛用名过滤与 RSSI 阈值防误弹，且已配对耳机自动回连时原地无缝刷新为「已连接 + 电量」卡片）、精简一／二级详情页（含头戴式「立即关机」）、**流体云胶囊与两段式交互**（连接先展开横幅、点胶囊原生展开、点展开卡打开一级面板并收起回胶囊）、**控制中心电量** 与 **音量面板降噪控制**。
* **OPPO 欢律空间音频双向联动**：直接对接 `com.oplus.melody` 系统级空间音频设置页，切换模式同步至耳机端并触发提示音，修复「开始试听」误报断开连接，返回「声音与降噪」页即时刷新状态文本。
* **跨进程实时同步与官方 App 让位**：修复「模式循环顺序」跨进程同步竞态，确保音量条、快捷磁贴与原生面板即时生效；打开官方 `Edifier Connect` 时自动释放 RFCOMM 控制通道，退至后台后自动恢复接管。
* **COUI 17 Living Flow 视觉打磨**：两行自适应主标题、参照 COUI-Kit 规范打磨的跨窗口毛玻璃下拉菜单（`28dp` 圆角、`40dp` 紧凑行高、`160–256dp` 宽度）、悬浮确认弹窗（`45dp` 圆角与红色通透材质关机按钮）、平滑胶囊滑块及深浅色自适应官方操控图示。
* **与 `SonyPods-ColorOS` 100% 隔离共存**：独立包名 `io.github.panda35064.edifierpods`、独立 Provider Authorities、广播 Action、`Settings.Global` 键、缓存目录与通知 ID，严格隔离设备白名单，可同时启用且互不干扰。

<p align="right">(<a href="#top">返回顶部</a>)</p>

### 构建工具

* [Android SDK 35](https://developer.android.com/studio)（Java / `build-tools/35.0.0`）
* [LibXposed API 102](https://github.com/libxposed)
* **Edifier Official Protocol**（V1 / V2 Plain / V2 XOR `0xA5`）
* **COUI 17 Living Flow**（自研原生 View，参照 COUI-Kit 规范打磨）

<p align="right">(<a href="#top">返回顶部</a>)</p>

<!-- 开始 -->
## 开始

以下为普通用户安装激活与开发者本地构建的步骤说明。

### 依赖

**运行环境：**
* ColorOS 16 / 17（Android 16 / 17）
* 已取得 Root 权限并安装支持 **LibXposed API 102** 的 LSPosed 框架

**本地构建环境（可选）：**
* OpenJDK 17
* Android SDK 35（含 `build-tools/35.0.0`）
* Windows PowerShell（本仓库采用轻量化无 Gradle 脚本 `build.ps1`）

### 安装

**方式一：普通用户安装**

1. 前往 [Releases](https://github.com/Panda35064/edifierpods-coloros/releases) 下载最新 `EdifierPods-ColorOS-*.apk` 并安装。
2. 在 LSPosed 管理器中启用 **EDIFIERPods ColorOS**（包名：`io.github.panda35064.edifierpods`）。
3. 勾选推荐作用域（详见下方「使用方法」）。
4. 重启相关作用域进程或直接重启手机后生效。

**方式二：开发者本地构建**

1. 克隆本仓库
   ```sh
   git clone https://github.com/Panda35064/edifierpods-coloros.git
   ```
2. 进入仓库目录并运行构建脚本
   ```powershell
   cd edifierpods-coloros
   powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
   ```
3. 在 `out\` 目录获取输出产物 `EdifierPods-ColorOS-1.0.0-b*.apk`（未配置 `keystore.properties` 时会自动生成本地 `debug.keystore` 签名）。

<p align="right">(<a href="#top">返回顶部</a>)</p>

<!-- 使用方法 -->
## 使用方法

在 LSPosed 中启用模块后，建议勾选以下作用域：

| 作用域包名 | 作用说明 |
| --- | --- |
| `com.android.bluetooth` | 蓝牙协议通信、状态监听与模式控制 |
| `com.heytap.mydevices` | 设备服务 / 原生开盖弹窗与实时回连刷新 |
| `com.oplus.wirelesssettings` | 无线设置详情页与一／二级控制面板 |
| `com.oplus.melody` | OPPO 欢律系统级空间音频双向联动与试听修复 |
| `com.android.settings` | 系统设置耳机入口整合 |
| `com.android.systemui` | 流体云胶囊、控制中心电量与音量面板降噪控制 |
| `com.heytap.accessory` | 配件服务整合 |
| `com.edifier.edifierconnect` | （选填）打开官方 Edifier Connect 时自动让位 |

**常用功能提示：**
* **空间音频**：在「声音与降噪」中点击空间音频会跳转 OPPO 欢律系统页面，切换状态实时同步到耳机端，返回后文本自动刷新。
* **自定义 EQ**：仅在当前 EQ 预设切换为「发烧友」时显示「自定义均衡器（发烧友）」入口。
* **与 `SonyPods-ColorOS` 共存**：两个模块在包名、广播、Provider、缓存目录与设备白名单上完全隔离，可在 LSPosed 中同时开启。

<details>
  <summary>English Overview</summary>
  <p>
    <strong>EDIFIERPods ColorOS</strong> is a native <strong>ColorOS 16 / 17</strong> Xposed module (LibXposed API 102) ported from
    <a href="https://github.com/nicochanyo/sonypods-coloros">nicochanyo/sonypods-coloros</a> for <strong>EDIFIER</strong> Bluetooth headsets.
  </p>
  <ul>
    <li><strong>Package</strong>: <code>io.github.panda35064.edifierpods</code> | <strong>License</strong>: GPL-3.0</li>
    <li><strong>Priority Model</strong>: <code>EDIFIER Fit900NB Turbo</code> (#610), plus 359 bundled official models across 21 series and 1,537 offline WebP assets (~8 MB).</li>
    <li><strong>Protocol</strong>: Edifier V2 Plain / V2 XOR (<code>0xA5</code>) / V1 stack with capability-bitmap-driven ANC, EQ, scene modes, standalone LDAC toggle &amp; sample-rate selector, and 4-band parametric Audiophile Custom EQ.</li>
    <li><strong>System Integration</strong>: Native pairing popup with OUI/RSSI gating and in-place discovery-to-connected transition, Fluid Cloud capsule, Control Center battery, volume-slider ANC (with cross-process real-time cycle-order sync), OPPO Melody Spatial Audio bidirectional sync (with fixed preview playback and instant status refresh), and automatic handover to <code>Edifier Connect</code>.</li>
    <li><strong>Coexistence</strong>: Fully isolated to run side-by-side with <code>SonyPods-ColorOS</code>.</li>
  </ul>
</details>

<p align="right">(<a href="#top">返回顶部</a>)</p>

<!-- 路线图 -->
## 路线图

- [x] 完成 `EDIFIER Fit900NB Turbo`（#610）全功能协议深度适配
- [x] 内置 359 款官方机型目录、21 个产品系列与 1,537 张离线 WebP 图示
- [x] 按 COUI 17 Living Flow 视觉规范重塑设置页、毛玻璃菜单与悬浮弹窗
- [x] 对接 OPPO 欢律系统级空间音频双向联动并修复「开始试听」状态误判
- [x] 修复「模式循环顺序」跨进程同步竞态与蓝牙发现弹窗原地回连刷新
- [x] 实现与原版 `SonyPods-ColorOS` 100% 隔离共存
- [ ] 更多漫步者真无线 / 头戴式机型的真机联调与档位微调
- [ ] 持续完善多语言文案（简体中文 / 繁體中文 / English）
  - [x] 简体中文
  - [x] 繁體中文
  - [x] English

到 [open issues](https://github.com/Panda35064/edifierpods-coloros/issues) 页查看所有请求的功能以及已知的问题。

<p align="right">(<a href="#top">返回顶部</a>)</p>

<!-- 贡献 -->
## 贡献

贡献让开源社区成为了一个非常适合学习、启发和创新的地方。你所做出的任何贡献都是**受人尊敬**的。

如果你有好的建议或完成了其他漫步者机型的真机适配，请复刻（fork）本仓库并且创建一个拉取请求（pull request）。你也可以创建一个议题（issue），并附上设备型号与 LSPosed 调试日志。不要忘记给项目点一个 star！

1. 复刻（Fork）本项目
2. 创建你的 Feature 分支 (`git checkout -b feature/AmazingFeature`)
3. 提交你的更改 (`git commit -m 'Add some AmazingFeature'`)
4. 推送到该分支 (`git push origin feature/AmazingFeature`)
5. 创建一个拉取请求（Pull Request）

<p align="right">(<a href="#top">返回顶部</a>)</p>

<!-- 许可证 -->
## 许可证

根据 **GNU General Public License v3.0 (GPL-3.0)** 许可证分发。打开 [LICENSE](LICENSE) 查看更多内容。

> 本模块于 GitHub 免费开源提供，请勿在任何第三方平台或群组付费购买，谨防受骗。

<p align="right">(<a href="#top">返回顶部</a>)</p>

<!-- 联系我们 -->
## 联系我们

**维护者**：Panda君 - [酷安主页](https://www.coolapk.com/u/3656913) · [@Panda35064](https://github.com/Panda35064)

项目链接: [https://github.com/Panda35064/edifierpods-coloros](https://github.com/Panda35064/edifierpods-coloros)
协议与配置仓: [https://github.com/Panda35064/edifier-protocol](https://github.com/Panda35064/edifier-protocol)

<p align="right">(<a href="#top">返回顶部</a>)</p>

<!-- 致谢 -->
## 致谢

本项目严格保留原作者全部署名，并衷心感谢以下开源项目与资源：

* **原作者**：**o永夜o (@nicochanyo)**（酷安 UID `25380289`）— 原项目 [nicochanyo/sonypods-coloros](https://github.com/nicochanyo/sonypods-coloros)
* [Panda35064 / edifier-protocol](https://github.com/Panda35064/edifier-protocol) — 漫步者协议规范与云端设备配置目录（MITNC-1.1）
* [Mercury000 / SonyPods](https://github.com/Mercury000/SonyPods)
* [ByteJuno / HuaweiPods-ColorOS](https://github.com/ByteJuno/HuaweiPods-ColorOS)
* **COUI-Kit** — ColorOS / COUI 17 视觉规范参考
* [songjiahao-wq / Best-README-Template-zh](https://github.com/songjiahao-wq/Best-README-Template-zh)
* [Img Shields](https://shields.io)
* [LibXposed](https://github.com/libxposed)

<p align="right">(<a href="#top">返回顶部</a>)</p>

<!-- MARKDOWN 链接 & 图片 -->
<!-- https://www.markdownguide.org/basic-syntax/#reference-style-links -->
[contributors-shield]: https://img.shields.io/github/contributors/Panda35064/edifierpods-coloros.svg?style=for-the-badge
[contributors-url]: https://github.com/Panda35064/edifierpods-coloros/graphs/contributors
[forks-shield]: https://img.shields.io/github/forks/Panda35064/edifierpods-coloros.svg?style=for-the-badge
[forks-url]: https://github.com/Panda35064/edifierpods-coloros/network/members
[stars-shield]: https://img.shields.io/github/stars/Panda35064/edifierpods-coloros.svg?style=for-the-badge
[stars-url]: https://github.com/Panda35064/edifierpods-coloros/stargazers
[issues-shield]: https://img.shields.io/github/issues/Panda35064/edifierpods-coloros.svg?style=for-the-badge
[issues-url]: https://github.com/Panda35064/edifierpods-coloros/issues
[license-shield]: https://img.shields.io/github/license/Panda35064/edifierpods-coloros.svg?style=for-the-badge
[license-url]: https://github.com/Panda35064/edifierpods-coloros/blob/main/LICENSE
[coloros-shield]: https://img.shields.io/badge/ColorOS-16%20%2F%2017-0066FF.svg?style=for-the-badge
[xposed-shield]: https://img.shields.io/badge/LibXposed-API%20102-1E1E1E.svg?style=for-the-badge
[xposed-url]: https://github.com/libxposed
[repo-url]: https://github.com/Panda35064/edifierpods-coloros
