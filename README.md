# EDIFIERPods ColorOS

基于 **[nicochanyo/sonypods-coloros](https://github.com/nicochanyo/sonypods-coloros)** 架构移植、专为 **ColorOS 16 / 17**（LibXposed API 102）打造的 **漫步者 (EDIFIER)** 蓝牙耳机原生系统整合模块。

> 重点深度适配机型：**`EDIFIER Fit900NB Turbo`（#610）**，同时内置从官方 **Edifier Connect v8.5.8** 整理而来的 **359 款产品目录**、**21 个产品系列** 与 **1,537 张离线 WebP 官图与操控图示**（约 8 MB），支持依据 `0xEC 0xD8` 能力位图动态适配多型号功能。

- **包名**：`io.github.panda35064.edifierpods`
- **当前版本**：`v1.0.0`
- **建议 LSPosed 作用域**：
  - `com.android.bluetooth`（蓝牙）
  - `com.heytap.mydevices`（设备服务 / 我的设备）
  - `com.oplus.wirelesssettings`（无线设置）
  - `com.oplus.melody`（OPPO 欢律）
  - `com.android.settings`（系统设置）
  - `com.android.systemui`（系统界面）
  - `com.heytap.accessory`（配件服务）
  - `com.edifier.edifierconnect`（Edifier Connect，选填：用于打开官方 App 时自动让位）
- **适用系统**：ColorOS 16 / 17（Android 16 / 17）
- **Xposed API**：LibXposed API 102
- **开源协议**：GPL-3.0（详见 [LICENSE](LICENSE)）

---

## 核心特性（v1.0.0）

### 1. 漫步者官方私有协议栈
- **完整帧格式支持**：
  - **V2 明文帧**：`[0xAA/0xBB/0xCC, 0xEC/0xED, cmd, len_hi, len_lo, payload..., sum8]`（`Fit900NB Turbo` 等 156 款机型）。
  - **V2 XOR 加密帧**：payload 按字节异或 `0xA5`（87 款机型）。
  - **V1 经典帧**：`[0xAA/0xBB/0xCC, len, cmd, payload..., sum16_hi, sum16_lo]`（`0x2019` 校验种子，23 款早期机型）。
- **能力位图动态展开**：解析 `0xEC 0xD8` 32 字节能力位图，内置 **54 组 ANC 降噪模式**、**98 组 EQ 预设**、**23 组场景/游戏模式**，连接不同耳机时按实际能力渲染对应控件。
- **进阶音频控制**：
  - 降噪 / 环境声多档位与三段滑档（突出人声 / 平衡 / 突出背景声）。
  - 独立「开启耳机 LDAC 协议」开关与条件显示 LDAC 采样率（`96kHz` / `44.1·48kHz`）及 A2DP 编码切换。
  - **发烧友 4 段参量自定义 EQ**（增益 / Q 值 / 频点），仅在当前选中发烧友模式时显示入口。

### 2. ColorOS 16 / 17 原生整合与欢律空间音频
- **原生开盖弹窗与防误弹策略**：同步官方 OUI 校验、泛用名过滤与 RSSI 阈值策略，减少远处或非漫步者 BLE 设备误弹窗。
- **一／二级详情页与流体云**：
  - 一级快捷面板精简保留动态降噪/环境声子模式切换与头戴式「立即关机」。
  - 二／三级设置页整合声音与降噪、操控与智能交互、连接与音质、电源与设备及更多设置。
  - 原生接入 **流体云胶囊**、**控制中心电量** 与 **音量面板降噪控制**。
- **OPPO 欢律空间音频联动**：直接对接 `com.oplus.melody` 系统级空间音频设置页。
- **官方 App 自动让位**：打开官方 `Edifier Connect` 时自动释放 RFCOMM 控制通道，退至后台后自动恢复接管。

### 3. COUI 17 Living Flow 视觉打磨
- ColorOS 17 凝光视效风格融合图标，主界面支持两行自适应标题排版。
- 参照 **COUI-Kit** 规范打磨跨窗口毛玻璃下拉菜单（`28dp` 圆角、`40dp` 紧凑行高、`160–256dp` 宽度）与悬浮确认弹窗（`45dp` 平滑圆角、红色通透材质关机按钮）。
- 深浅色自适应官方操控图示展示板、平滑胶囊滑块、分类手动指定型号与跨进程详细调试日志。

### 4. 与 `SonyPods-ColorOS` 100% 隔离共存
- 独立包名 `io.github.panda35064.edifierpods`、独立 Provider Authorities、独立广播 Action、`Settings.Global` 键、缓存目录与通知 ID。
- 严格区分设备白名单（排除索尼及苹果等非漫步者设备），可与 `SonyPods-ColorOS` 在 LSPosed 中同时启用且互不干扰。

---

## English

**EDIFIERPods ColorOS** is a native **ColorOS 16 / 17** Xposed module (LibXposed API 102) ported from **[nicochanyo/sonypods-coloros](https://github.com/nicochanyo/sonypods-coloros)** for **EDIFIER** Bluetooth headsets.

- **Priority Model**: `EDIFIER Fit900NB Turbo` (#610), with 359 bundled official models across 21 series and 1,537 offline WebP assets (~8 MB).
- **Package Name**: `io.github.panda35064.edifierpods`
- **Recommended Scopes**: `com.android.bluetooth`, `com.heytap.mydevices`, `com.oplus.wirelesssettings`, `com.oplus.melody`, `com.android.settings`, `com.android.systemui`, `com.heytap.accessory`, `com.edifier.edifierconnect` (optional handover).
- **Highlights**:
  - Edifier V2 Plain / V2 XOR (`0xA5`) / V1 protocol stack with capability-bitmap-driven ANC, EQ, scene modes, LDAC toggle & sample-rate selector, and 4-band parametric Audiophile Custom EQ (shown only when Audiophile preset is active).
  - Native ColorOS pairing popups (hardened with official OUI & RSSI gating), Fluid Cloud capsule, Control Center battery, volume-slider ANC, OPPO Melody system Spatial Audio link, and automatic handover to `Edifier Connect`.
  - COUI 17 Living Flow visual polish with frosted-glass dropdown menus, floating confirmation dialogs (translucent red destructive buttons), and dark-mode-ready control guides.
  - Fully isolated to coexist side-by-side with `SonyPods-ColorOS`.
- **License**: GPL-3.0 (see [LICENSE](LICENSE)).

---

## 构建方式 / Build

本仓库使用轻量化无 Gradle 构建脚本 `build.ps1`（依赖 OpenJDK 17 与 Android SDK 35 `build-tools/35.0.0`）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
```

输出产物：`out\EdifierPods-ColorOS-1.0.0-b*.apk`（未配置 `keystore.properties` 时会自动生成本地 `debug.keystore` 签名）。

---

## 致谢与版权声明 / Credits & License

本项目严格遵循 **GNU General Public License v3.0 (GPL-3.0)** 开源协议，**完整保留原作者全部署名**：

- **维护者**：**Panda君 ([@Panda35064](https://github.com/Panda35064/edifierpods-coloros))**
- **原作者**：**o永夜o (@nicochanyo)**（酷安 UID `25380289`）— 原项目 [nicochanyo/sonypods-coloros](https://github.com/nicochanyo/sonypods-coloros)
- **参考致谢**：[Mercury000 / SonyPods](https://github.com/Mercury000/SonyPods)
- **参考致谢**：[ByteJuno / HuaweiPods-ColorOS](https://github.com/ByteJuno/HuaweiPods-ColorOS)

> 本模块于 GitHub 免费开源提供，请勿在任何第三方平台或群组付费购买，谨防受骗。
