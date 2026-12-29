# Splyra 插件生态与扩展能力构想清单（Roadmap）

本文档记录 Splyra 插件协议后续可逐步解锁的各类方向与脑洞，**不要求一次性全部实现**，主要为后续主仓架构演进与社区开发提供统一方向和扩展槽位参考。

---

## 一、核心逆向引擎插件（优先方向）

| 插件 / 方向 | 推荐形态 | 依赖能力 | 核心价值 |
| :--- | :--- | :--- | :--- |
| **`splyra-emu`（Unicorn ARM64）** | Hybrid ZIP（已上线 v0.1.0，待迁至 v1 ZIP） | `lua.module`, `editor.completions` | 离线运行加密 `.so`、`stubImport`、教学靶场；后续可补充 `lua/` 层 `stubLibc()` 预设与 `uc:hookIntr`/`hookCode` |
| **`splyra-ebpf`（CO-RE eBPF）** | Native + Root Daemon + `.bpf.o` | `privilege.root`, `privilege.daemon`, `runtime.requiresBtf` | 跨 Magisk/KernelSU/APatch 零注入外部观测、免证书抓 HTTPS 明文（`SSL_write`/`SSL_read`）、系统调用追踪 |
| **`splyra-trace`（QBDI）** | Native + Target Delivery | `inject.delivery`, `log.exporter` | 专治 OLLVM 控制流平坦化、VMP、自定义加解密指令级追踪，一键导出 Tenet / IDA / Perfetto trace |
| **`splyra-blutter` / Dart AOT 辅助** | Pure-Lua / Hybrid | `lua.module`, `ui.page`, `log.viewer` | 读取 Blutter 导出符号与对象池偏移，配合 `Native.attach` 的全寄存器现场（`x15`/`x27`/`x28`）一键还原 Flutter 请求与对象 |
| **`splyra-dumper`（Dex/SO 脱壳增强）** | Hybrid | `inject.delivery`, `fs.write`, `ui.overlay` | 一键内存中 dump 修复 DEX / SO（ELF 段修复、重建重定位）、配合 `Kernel.readMem` 无痕跨进程 dump |
| **`splyra-yara` / 特征扫描引擎** | Native + `assets/` 规则库 | `lua.module`, `assetsDir`, `ui.page` | 在目标进程或离线 `.so` 中高速跑 YARA / 字符串 / 加固特征识别 |
| **`splyra-disasm`（Capstone / Keystone）** | Native | `lua.module`, `editor.completions` | 在手机端沙箱和悬浮窗内直接反汇编 / 汇编 ARM64 指令，配合无痕热补丁体验极佳 |

---

## 二、特权通道与进程控制扩展

- **统一 Root 调度器（`privilege.root` / `su`）**：
  - 插件声明 `root.exec` 并经用户授权后，可托管运行 `bin/<abi>/` 中的辅助守护进程（如 `splyra_ebpf_daemon`），或发起受限 `su` 命令，无需每个插件自己重复封装 `libsu` / shell 解析与生命周期清理。
  - 提供统一 `Root.exec(cmd)` / `Root.spawnHelper(id, args)` 抽象，自动管理超时、stdout/stderr 流回传与进程回收。
- **Shizuku 对接（`privilege.shizuku`）**：
  - 面向无 Root 玩家：借助 Shizuku 获得 ADB Shell 级能力（`pm`/`am`/`cmd`/`dumpsys`/logcat 采集、`/data/local/tmp` 管理、应用启停、截图等），实现「无 Root 也能玩转半自动化分析」。
- **KPM 桥接统一访问（`privilege.kpm`）**：
  - 让第三方插件（经权限授权）可复用 Splyra 的 KPM Session Token 或在纯 KPM 代理模式下协同工作（如 `ebpf` + `kpm` 互补选路）。
- **多端远程代理 / ADB Helper**：
  - 类似 `frida-server` 的可选后台服务模式，通过安全本地 Socket/TCP 把设备端插件能力暴露给 PC 端 MCP / Python / IDA 插件联动。

---

## 三、UI、编辑器、终端与日志系统扩展

- **插件设置页与工具页（`contributes.uiPages`）**：
  - 插件自带 `ui/page.lua`（复用现有 `Ui.Page` DSL），用户点开插件卡片即可调参数、启停功能、查看实时状态。
  - 自动表单模式：仅声明 `configSchema`，宿主自动生成 Mochi/Miuix 风格开关、输入框与下拉选择器。
- **宿主页面插槽（`contributes.uiSlots`）**：
  - **首页 / 工具箱**：快捷入口卡片（如「HTTPS 明文抓包」「离线 SO 模拟器」「内存扫描器」）。
  - **项目页 / 编辑器**：一键运行插件分析工具（如「生成 Hook 模板」「导入 Frida 脚本转换」「反汇编选中十六进制」）。
  - **日志页 / 文件浏览器**：针对特定文件扩展名（如 `.so`/`.dex`/`.pb`/`.trace`）注册右键「用插件打开」。
- **悬浮窗插件（`ui.overlay`）**：
  - 目标进程或宿主弹出可拖动控制台/实时寄存器面板/网络抓包浮窗（复用现有零权限 `Ui.Overlay`）。
- **终端扩展（`contributes.terminalCommands` / `terminal.tab`）**：
  - 向 Host Sandbox Termux 风格终端注入插件命令（如 `ebpf()`, `ssl()`, `disasm()`, `yara()`），甚至支持独立标签页承载实时抓包/追踪高速流（不冲刷主日志）。
- **日志管理重写与自定义管线（`contributes.logHandlers`）**：
  - `sink`：把日志/事件流实时转发到本地 HTTP/WebSocket、PC 端 Wireshark（PCAPNG）、SQLite 或文件。
  - `formatter`：自定义着色与结构化展开（如自动识别并高亮 Protobuf / JSON / Hexdump / HTTP）。
  - `filter`：高阶脚本化过滤规则（按包名/TID/调用栈/正则）。
  - `viewer`：接管特定类型日志的展示界面（例如指令 Trace 时间线、调用树 FlameGraph、抓包瀑布流）。
  - `exporter`：一键导出为 **Tenet trace**、**IDA Python 注释脚本**、**Perfetto JSON**、**HAR / PCAP**。

---

## 四、自动注入、协同与脚本生态

- **全局 / 按包名自动注入（`contributes.injectHooks`）**：
  - 把社区插件（如 SSL Unpinning、反检测绕过包、OkHttp 抓包套件）像小型 Xposed 子模块一样按作用域一键开关，无需手动建项目粘贴脚本。
- **多插件自动组合（`dependencies` + `event.bus`）**：
  - 例如：`抓包插件` 捕获到密文 → 通过 `event.bus` 通知 `Emu 解密插件` 自动离线还原明文 → 送入 `Protobuf 解码器` → 推给 `自定义日志视图` 高亮显示。
- **项目模板扩展（`contributes.projectTemplates`）**：
  - 安装 `splyra-emu` / `splyra-ebpf` / `splyra-trace` 后，「新建项目」页自动出现对应开箱即用模板。
- **Frida / Objection 迁移助手（Pure-Lua）**：
  - 将常见 `Interceptor.attach` / `Java.perform` 片段半自动转译为 Splyra Lua API，降低新用户迁移成本。
- **AI / MCP 桥接插件（`cli.command` + RPC）**：
  - 暴露只读/受控插件能力（如读取当前 Trace、查询导出符号、触发 Emu 函数调用），让 AI Agent 直接闭环辅助逆向分析。

---

## 五、分发、安全与治理

- **开放插件源（`plugins-index.json`）**：
  - 官方维护一个静态 JSON 索引源（GitHub Pages / Releases），同时允许用户在 App 内添加第三方/私有源 URL，实现发现、搜索、版本对比、一键安装与升级。
- **签名与来源信任等级**：
  - 官方插件源签名校验（Ed25519 / Sigstore Cosign）+ SHA-256 完整性验证。
  - 在 UI 清晰区分「官方认证 / 已验证签名 / 本地未签名导入」，对请求 `root.exec` / `shizuku.exec` / `inject.target` 的插件做显式二次确认。
- **插件开发 SDK 与脚手架**：
  - 提供 `./splyra plugin new <id> --kind lua|native|ebpf` 一键生成含 `plugin.json`、CI 工作流、`stubs/`、`tests/` 的标准模板。
  - 提供 `./splyra plugin validate <dir-or-zip>`（基于 `plugin.schema.json` 做静态与安全检查）和 `./splyra plugin pack <dir>`。

---

## 六、推荐分期落地顺序

1. **Phase 1（底座）**：`PluginManager` 迁至 `registry.json` + `installed/<id>/` 隔离目录，支持解析 `plugin.json`（ZIP + 兼容裸 `.so`）、启停开关、`plugin_loader.zig` 动态注册 `native`/`lua`/`hybrid`（彻底移除 `BUILTIN_PLUGIN_NAMES` 硬编码）。
2. **Phase 2（体验联动）**：Sora 自动加载已启用插件的 `stubs/*.lua`；App 插件管理页改为清单驱动卡片 + `uiPage` 入口 + `configSchema` 自动表单 + GitHub Release 检查更新；`./splyra plugin validate/pack/install`。
3. **Phase 3（特权与注入分发）**：落地 `exports.helpers`（Root daemon / Shizuku 生命周期托管）与 `inject.delivery`（目标进程插件分发），全力支撑 **`splyra-ebpf`** 与 **`splyra-trace` (QBDI)** 正式接入。
4. **Phase 4（生态与重写扩展）**：落地 `terminalCommands`、`logHandlers`（sink/formatter/viewer/exporter）、`uiSlots`、`event.bus` 与 `plugins-index.json` 开放插件源。
