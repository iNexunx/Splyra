# Splyra Plugin Protocol v1 规范

> **状态**：Draft v1.0（设计定稿，供主仓、独立插件仓与第三方社区对齐）
> **机器可读 Schema**：[`plugin.schema.json`](plugin.schema.json)
> **演进与构想清单**：[`roadmap.md`](roadmap.md)

本文档定义 Splyra **基于标准 ZIP 容器的统一插件协议**，目标是让**任何插件开发者**（包括 `splyra-emu`、`splyra-ebpf`、`splyra-trace` 以及社区纯 Lua 插件）只需打包一份带 `plugin.json` 的 `.zip`，就能被 Splyra App、CLI、Sora 编辑器、Host Sandbox 及目标进程自动识别与加载，**彻底消除在主仓硬编码适配代码的做法**。

---

## 1. 版本策略与向前/向后兼容契约

### 1.1 向前兼容（Forward Compatibility — 新插件跑在旧宿主）

1. **必须忽略未知字段（Ignore Unknown Fields）**：
   宿主解析 `plugin.json`、`registry.json` 或辅助进程 JSON 消息时，**绝不得**因遇到不认识的字段、未知的 `capabilities` 字符串、未知的 `contributes.*` 子项而拒绝安装或崩溃。
2. **语义化版本号**：
   - `schema` 仅在发生不兼容的结构性破坏时递增（当前为 `1`）。新增可选字段永远保持 `schema: 1`。
   - `version`、`minSplyraVersion`、`maxSplyraVersion` 遵循 SemVer `MAJOR.MINOR.PATCH[-prerelease]`。
3. **自定义扩展命名空间**：
   插件作者自用的私有元数据必须放在 `x-<vendor>` 或 `x-<plugin>` 前缀字段下（例如 `"x-ebpf": { "ringbufBytes": 262144 }`），保证不会与未来官方标准字段冲突。
4. **未知能力优雅降级**：
   若新插件声明了旧宿主尚未实现的 `contributes.logHandlers` 或 `privilege.shizuku`：
   - 插件管理页应正常安装并在详情中标注「该扩展点需要更高版本 Splyra（当前宿主已忽略）」。
   - 只要插件的核心 `exports.modules` 可用，仍应允许正常 `require()` 使用。

### 1.2 向后兼容（Backward Compatibility — 旧插件跑在新宿主）

1. **兼容裸 `.so` 插件**：
   对于仅包含 `.so`（如早期 `splyra-emu v0.1.0`）的旧安装包或直接拖入的 `.so`：
   - 安装器允许通过 `dlsym("splyra_plugin_manifest_json")` 读取内嵌 JSON 清单；
   - 若不存在该符号，则回退调用既有 `splyra_plugin_meta()` 合成内存中的默认 `plugin.json` 清单。
2. **C ABI v1 冻结保护**：
   `splyra_plugin.h` 现有字段偏移与签名永久冻结；新宿主函数**只能**追加在 `SplyraHostApi` 结构体末尾，插件调用前必须校验 `host->struct_size >= offsetof(...) + sizeof(...)`。

---

## 2. 插件包格式（标准 `.zip`）与安装布局

### 2.1 推荐分发 ZIP 目录结构

标准插件分发包直接使用 **`.zip`** 后缀（如 `splyra-emu-0.2.0-arm64-v8a.zip`、`splyra-ebpf-0.1.0-arm64-v8a.zip`、`ssl-toolkit-1.0.0.zip`），内容如下：

```text
<plugin-name>-<version>[-<abi>].zip
├── plugin.json                     # [必需] 核心声明清单（唯一真相源，必须位于包根目录）
├── libs/                           # [可选] 原生插件动态库（遵循 Android ABI 目录名）
│   └── arm64-v8a/
│       └── libsplyra_<name>.so     #        仅导出 splyra_plugin_*，绝不重复链接 LuaJIT
├── bin/                            # [可选] 独立可执行辅助进程（如 eBPF Root daemon）
│   └── arm64-v8a/
│       └── splyra_<helper>         #        PIE 可执行文件，由宿主经 su / Shizuku 拉起
├── lua/                            # [可选] 纯 Lua 插件代码或原生插件的高阶 Lua 封装层
│   ├── init.lua
│   └── ...
├── stubs/                          # [可选] LuaLS 类型存根（安装后 Sora 自动加载补全）
│   └── <ModuleName>.lua
├── ui/                             # [可选] 使用 Splyra Ui.Page 编写的插件页面/面板
│   └── page.lua
├── assets/                         # [可选] 任意只读资源（.bpf.o / 规则库 / 图标 / 模型）
│   ├── icon.png
│   └── ...
├── templates/                      # [可选] 供新建项目使用的模板目录
├── LICENSE                         # [推荐] 开源协议全文（GPL/Apache/MIT）
└── README.md                       # [推荐] 使用说明
```

> **注意**：`plugin.json` 必须位于 ZIP 根目录（或允许最多一层顶层包裹目录，解压器会自动识别剥离，但官方构建产物一律放根目录）。

### 2.2 宿主安装与隔离目录

每个插件拥有完全独立的隔离目录，升级采用原子替换，卸载零残留：

```text
<appFilesDir>/plugins/
├── registry.json                         # 已安装插件全局索引（id / enabled / version / sha256 / installedAt）
├── config/
│   └── <plugin-id>.json                  # 用户针对该插件的持久化配置（对应 configSchema）
├── data/
│   └── <plugin-id>/                      # 插件可读写私有数据目录（卸载时可选保留/清空）
└── installed/
    └── <plugin-id>/                      # 完整解压后的插件包（只读代码 + 资产）
        ├── plugin.json
        ├── libs/<abi>/*.so
        ├── bin/<abi>/*
        ├── lua/...
        ├── stubs/...
        ├── ui/...
        └── assets/...
```

### 2.3 安全与校验规则

| 检查项 | 规范要求 |
| :--- | :--- |
| **Zip-Slip 防护** | 严禁路径包含 `..`、绝对路径 `/`、Windows 盘符或反斜杠逃逸 |
| **符号链接** | 解压时忽略或拒绝 ZIP 中的符号链接条目 |
| **体积限制** | 单个 `.so` / 可执行文件默认上限 `64 MiB`，单包解压总上限 `128 MiB`（可在宿主高级设置放宽） |
| **ELF 校验** | 对 `libs/<abi>/*.so` 验证 ELF magic 与机器架构匹配；对导出 `splyra_plugin_init` 的原生库校验 `abiVersion` |
| **权限位** | `libs/<abi>/*.so` 与 `bin/<abi>/*` 设 `0755`（Android 10+ W^X 注意：私有目录 `dlopen` 与 `execve` 依 SELinux 上下文与宿主 `targetSdk` 规则处理；若受限于 W^X，辅助可执行文件经 `su` 释放到 `/data/local/tmp/splyra_helpers/<id>/<sha256>/` 运行） |
| **摘要记录** | 安装时计算整个 ZIP 的 SHA-256 写入 `registry.json`，并支持与 Release `SHA256SUMS.txt` 核对 |

---

## 3. `plugin.json` 全字段字典

状态标记说明：
- **`[P1]`**：Phase 1 基础落地（清单解析、注册、启停、纯 Lua & 原生模块加载）
- **`[P2]`**：Phase 2 联动（Sora 补全、UI 页面、更新检查、目标注入投递、CLI）
- **`[P3]`**：Phase 3 高级能力（Root/Shizuku helper 管理、终端命令、日志管线）
- **`[Future]`**：预留标准字段（当前宿主安全忽略，见 [`roadmap.md`](roadmap.md)）

### 3.1 基础元数据字段

| 字段 | 类型 | 必填 | 默认值 | 状态 | 校验规则与含义 |
| :--- | :--- | :---: | :--- | :---: | :--- |
| `schema` | `integer` | **是** | — | `[P1]` | 清单协议主版本，当前固定为 `1`。 |
| `id` | `string` | **是** | — | `[P1]` | 全球唯一反向域名 ID，正则 `^[a-z0-9][a-z0-9_-]*(\.[a-z0-9][a-z0-9_-]*)+$`（例：`dev.splyra.emu`）。用作安装目录与配置键。 |
| `name` | `string` | **是** | — | `[P1]` | 插件展示名称（1–80 字符，例：`"Splyra Emu"`）。 |
| `version` | `string` | **是** | — | `[P1]` | SemVer 版本号（例：`"0.2.0"`）。 |
| `summary` | `string` | 否 | `""` | `[P1]` | 卡片副标题一句话简介（≤140 字符）。 |
| `description` | `string` | 否 | `""` | `[P1]` | 详情页完整说明（≤2000 字符）。 |
| `author` | `string \| object` | 否 | `""` | `[P1]` | 字符串 `"Name"` 或对象 `{ "name": "...", "url": "...", "email": "..." }`。 |
| `license` | `string` | 否 | `""` | `[P1]` | SPDX 协议标识（例：`"MIT"`、`"Apache-2.0"`、`"GPL-2.0-only"`）。 |
| `homepage` | `string (uri)` | 否 | `""` | `[P2]` | 插件主页链接。 |
| `repository` | `string` | 否 | `""` | `[P2]` | GitHub 仓库（`"owner/repo"`）或 URL，供详情页跳转与检查更新。 |
| `icon` | `string` | 否 | `""` | `[P2]` | 包内图标相对路径（如 `"assets/icon.png"`）。 |
| `tags` | `string[]` | 否 | `[]` | `[P2]` | 分类标签（如 `["emulator", "arm64", "trace", "ssl"]`）。 |
| `minSplyraVersion` | `string` | 否 | — | `[P1]` | 最低兼容的 Splyra 主版本（SemVer）。低于此版本安装时提示升级或警告。 |
| `maxSplyraVersion` | `string` | 否 | — | `[P2]` | 可选最高兼容 Splyra 版本。 |
| `abiVersion` | `integer` | 否 | `1` | `[P1]` | 原生库所需的 C ABI 主版本（纯 Lua 插件可省略）。 |
| `abis` | `string[]` | 否 | `["any"]` | `[P1]` | 支持的架构枚举：`arm64-v8a`、`armeabi-v7a`、`x86_64`、`x86`、`any`。 |

### 3.2 `runtime`（运行环境要求）

用于插件管理页提前展示兼容徽章，并在运行环境不满足时自动降级（避免脚本直接崩）：

| 字段 | 类型 | 默认值 | 状态 | 含义 |
| :--- | :--- | :--- | :---: | :--- |
| `runtime.modes` | `string[]` | `["sandbox"]` | `[P1]` | 支持的运行模式：`sandbox`（宿主实验室）、`inject`（注入目标 App）、`standalone`（独立 APK 模块打包）、`cli`（宿主机 CLI 扩展）。 |
| `runtime.minAndroidApi` | `integer` | `24` | `[P2]` | 最低 Android API 等级（如 eBPF 需要 `31` / Android 12）。 |
| `runtime.minKernelVersion` | `string` | `""` | `[P3]` | 最低 Linux 内核版本（如 `"5.10"`）。 |
| `runtime.requiresRoot` | `boolean` | `false` | `[P2]` | 是否需要 Root（`su`）权限。 |
| `runtime.requiresShizuku` | `boolean` | `false` | `[P3]` | 是否需要 Shizuku ADB 级特权服务。 |
| `runtime.requiresKpm` | `boolean` | `false` | `[P2]` | 是否依赖 `splyra_bridge.kpm`（APatch KernelPatch）。 |
| `runtime.requiresBtf` | `boolean` | `false` | `[P3]` | 是否需要内核 BTF 支持（`CONFIG_DEBUG_INFO_BTF=y`，供 CO-RE eBPF 判定）。 |
| `runtime.kernelConfigs` | `string[]` | `[]` | `[Future]` | 期望探测的内核编译项（如 `["CONFIG_BPF_SYSCALL", "CONFIG_UPROBE_EVENTS"]`）。 |

### 3.3 `permissions` 与 `capabilities`（权限声明与能力标识）

- **`permissions`**：插件请求宿主授予或向用户明示的高风险权限（安装前展示在确认卡片上，未授权时插件应降级）。
- **`capabilities`**：插件声明「我能提供什么能力」，便于宿主和其它插件按能力发现（而不按插件 ID 硬编码）。

详见第 4 节标准命名表。

### 3.4 `exports`（导出资源与入口）

| 字段 | 类型 | 必填 | 状态 | 含义 |
| :--- | :--- | :---: | :---: | :--- |
| `exports.modules` | `ModuleExport[]` | 否 | `[P1]` | 注册到 LuaJIT `package.preload[name]` 的模块列表（一个插件可导出多个模块！）。 |
| `exports.modules[].name` | `string` | **是** | `[P1]` | `require("<name>")` 的模块名（支持大小写与子命名空间，如 `"Emu"`、`"Ebpf"`、`"Trace"`、`"Ssl.Pinning"`）。 |
| `exports.modules[].kind` | `"native" \| "lua" \| "hybrid"` | **是** | `[P1]` | `native`=仅加载 `.so`；`lua`=仅加载 Lua 入口；`hybrid`=先加载 `.so` 再用 `luaWrapper` 包装返回表。 |
| `exports.modules[].library` | `string` | 条件 | `[P1]` | `libs/<abi>/` 下的文件名（如 `"libsplyra_emu.so"`）。`native` / `hybrid` 必填。 |
| `exports.modules[].entry` | `string` | 条件 | `[P1]` | 包内相对 Lua 路径（如 `"lua/init.lua"`）。`lua` 必填。 |
| `exports.modules[].luaWrapper` | `string` | 否 | `[P1]` | `hybrid` 模式加载的 Lua 包装脚本，执行时可通过 `local native = ...` 接收原生模块表并附加高阶便利 API（如 `Emu.stubLibc()`）。 |
| `exports.modules[].modes` | `string[]` | 否 | `[P1]` | 该模块在哪些模式下暴露（不填则继承 `runtime.modes`）。 |
| `exports.modules[].preload` | `boolean` | 否 | `[P1]` | 是否延迟注册进 `package.preload`（默认 `true`）。 |
| `exports.helpers` | `HelperExport[]` | 否 | `[P3]` | 随包携带的独立辅助进程（`bin/<abi>/`），如 `splyra_ebpf_daemon`。 |
| `exports.helpers[].id` | `string` | **是** | `[P3]` | 辅助进程标识（如 `"ebpf_daemon"`）。 |
| `exports.helpers[].binary` | `string` | **是** | `[P3]` | `bin/<abi>/` 下的文件名。 |
| `exports.helpers[].privilege` | `"none" \| "root" \| "shizuku"` | 否 | `[P3]` | 拉起时所需的权限上下文。 |
| `exports.helpers[].transport` | `"unix_socket" \| "stdio" \| "binder_fd"` | 否 | `[P3]` | 与插件或宿主通信的传输通道（推荐 `unix_socket`）。 |
| `exports.helpers[].lifecycle` | `"on_demand" \| "session" \| "daemon"` | 否 | `[P3]` | `on_demand`=单次命令；`session`=随沙箱/附加会话存活；`daemon`=常驻后台直到用户停止。 |
| `exports.helpers[].args` | `string[]` | 否 | `[P3]` | 默认启动参数（支持占位符 `${socket}`, `${dataDir}`, `${assetsDir}`）。 |
| `exports.stubs` | `string[]` | 否 | `[P2]` | 包内 LuaLS `.lua` 存根路径列表，Sora 编辑器自动纳入补全与签名提示。 |
| `exports.assetsDir` | `string` | 否 | `[P1]` | 插件只读资源根目录（默认 `"assets"`）。 |
| `exports.uiPage` | `string` | 否 | `[P2]` | 快捷字段：等价于在 `contributes.uiPages` 中声明一个 `placement: "plugin_detail"` 的页面入口。宿主执行时传入上下文表 `ctx = { pluginId, installDir, assetsDir, configPath, config, action }`；若脚本返回一个表 `{ title = "...", sections = { { title = "...", items = { { type = "text"|"kv"|"button", label = "...", value = "...", action = "..." } } } } }`，宿主将自动渲染为原生表单卡片（点击 `button` 会携带 `ctx.action` 重新执行脚本），`print()` 输出也会同时展示在底部控制台区域。 |

### 3.5 `contributes`（宿主扩展点声明）

| 字段 | 状态 | 含义 |
| :--- | :---: | :--- |
| `contributes.uiPages[]` | `[P2]` | 声明插件自有界面（复用 `Ui.Page` DSL）：`{ id, title, entry, placement }`，`placement` 支持 `plugin_detail` / `home_tool` / `settings_section` / `editor_panel`。 |
| `contributes.uiSlots[]` | `[Future]` | 向宿主既有页面注入快捷操作按钮或信息卡片（如在项目菜单、日志页、编辑器更多菜单挂一个动作）。 |
| `contributes.injectHooks[]` | `[P2]`/`[P3]` | 声明可**自动注入**目标 App 的脚本：`{ id, entry, stage, autoEnable, deliverLibs, scope }`；`deliverLibs: true` 表示推送项目/全局注入时自动携带插件 `libs/<abi>/*.so`（QBDI `Trace` 关键能力！）。 |
| `contributes.terminalCommands[]` | `[P3]` | 在 Host Sandbox 终端中注册自定义命令（如 `ebpf()`, `maps()`, `trace()`）。 |
| `contributes.logHandlers[]` | `[Future]` | 注册日志/追踪管线处理器：`kind` 支持 `sink`（落盘/转发）、`formatter`（自定义格式化）、`filter`（规则过滤）、`viewer`（自定义视图，如二进制 Hex / Trace 时间线）、`exporter`（如导出 Tenet / IDA / Perfetto / JSONL）。 |
| `contributes.cliCommands[]` | `[Future]` | 扩展 `./splyra <name>` 命令行子命令（如 `./splyra ebpf ssl -p com.example`）。 |
| `contributes.projectTemplates[]` | `[P2]` | 向 App「新建项目」与 `./splyra init` 注入自定义模板。 |

### 3.6 依赖、配置与更新字段

| 字段 | 类型 | 状态 | 含义 |
| :--- | :--- | :---: | :--- |
| `dependencies[]` | `{ id, version?, optional? }[]` | `[P2]` | 声明依赖的其他插件 ID 与 SemVer 范围；`optional: true` 表示缺失时降级而非阻止安装。 |
| `configSchema` | `JSON Schema object` | `[P2]` | 描述插件可配置项（布尔开关、字符串、数字范围、枚举）；宿主可据此自动渲染设置表单，无需手写 Kotlin UI，值保存在 `plugins/config/<id>.json`。 |
| `update` | `{ provider, repo?, assetPattern?, manifestUrl? }` | `[P2]` | 自动检查更新配置：`provider` 支持 `github_release`（按 `repo` + `assetPattern` 匹配最新 Release）、`url_json`（自定义更新 JSON）、`none`。 |

---

## 4. 标准 `capabilities` 与 `permissions` 命名表

统一使用 **小写点分命名空间**，第三方如需自定义可使用 `<vendor>.*` 前缀。

### 4.1 能力标识（`capabilities`）

| 命名 | 状态 | 含义 |
| :--- | :---: | :--- |
| `lua.module` | `[P1]` | 导出一个或多个可 `require()` 的 Lua 模块 |
| `editor.completions` | `[P2]` | 提供 LuaLS 存根文件增强 Sora 补全与签名提示 |
| `inject.delivery` | `[P2]` | 支持将插件 `.so` / `.lua` 自动分发进目标 App 进程（如 QBDI `Trace`） |
| `inject.auto` | `[P3]` | 可作为全局或按包名自动启用的注入 Hook 插件运行 |
| `privilege.root` | `[P3]` | 需要通过宿主 Root 通道（`libsu` / `su`）执行特权操作 |
| `privilege.daemon` | `[P3]` | 携带受宿主生命周期托管的后台辅助进程（如 `splyra_ebpf_daemon`） |
| `privilege.shizuku` | `[Future]` | 可通过 Shizuku 执行免 Root ADB 级特权指令或 Binder 调用 |
| `privilege.kpm` | `[P2]` | 依赖或增强 `splyra_bridge.kpm` 内核桥接能力 |
| `ui.page` | `[P2]` | 提供可独立打开的 `Ui.Page` 页面 |
| `ui.slot` | `[Future]` | 向主页 / 编辑器 / 日志 / 项目页注入按钮或卡片 |
| `ui.overlay` | `[Future]` | 在目标进程或宿主提供可拖动悬浮窗面板（复用 `Ui.Overlay`） |
| `terminal.command` | `[P3]` | 向沙箱终端注册自定义交互命令 |
| `terminal.tab` | `[Future]` | 在终端内提供独立流式视图/标签页（如实时抓包流） |
| `log.sink` / `log.formatter` / `log.filter` / `log.viewer` / `log.exporter` | `[Future]` | 自定义日志与追踪记录管线（重写视图、自定义筛选、导出 Tenet/IDA/Perfetto） |
| `hook.backend` | `[Future]` | 为统一抽象（如 `Native.watchWrite`）提供可选底层实现后端 |
| `cli.command` | `[Future]` | 向宿主机 Python CLI 扩展子命令 |
| `project.template` | `[P2]` | 提供新建项目脚手架模板 |
| `event.bus` | `[Future]` | 订阅/发布跨插件事件（如目标进程启停、Hook 命中、抓包流） |

### 4.2 权限标识（`permissions`）

| 权限名 | 风险级别 | 含义 |
| :--- | :---: | :--- |
| `native.dlopen` | 中 | 允许加载包内原生 `.so` 进入 LuaJIT 进程 |
| `fs.read` / `fs.write` | 中 | 访问插件私有目录及用户授权的路径 |
| `network.http` | 中 | 发起网络请求（如插件内在线查询符号/规则更新） |
| `inject.target` | 高 | 允许把代码/库注入目标 App 进程 |
| `root.exec` | 极高 | 允许通过 `su` 执行命令或启动 Root 辅助进程 |
| `shizuku.exec` | 高 | 允许通过 Shizuku 执行 ADB 级命令或调用系统服务 |
| `kpm.call` | 极高 | 允许请求 KPM 内核桥 Token 或管理内核规则 |
| `log.intercept` | 中 | 允许读取、过滤、重写或导出全局/会话日志 |
| `ui.overlay` | 中 | 允许显示悬浮窗面板 |

> **安全边界**：在未获用户授权前，宿主**绝不**静默授予 `root.exec`、`shizuku.exec`、`kpm.call`、`inject.target`。

---

## 5. 原生 C ABI v1 → v1.x 演进与辅助进程指南

### 5.1 保持 ABI v1 兼容的扩展方式

1. **可选元数据导出符号（推荐）**：
   原生 `.so` 可额外导出：
   ```c
   __attribute__((visibility("default")))
   const char *splyra_plugin_manifest_json(void);
   ```
   返回静态只读 UTF-8 JSON 字符串（结构同 `plugin.json`），让**即使脱离 ZIP 的裸 `.so`** 也能自描述作者、仓库、能力与权限。未导出时宿主回退 `splyra_plugin_meta()`。

2. **能力查询接口（`struct_size` 守卫，后续按需在 `SplyraHostApi` 末尾追加）**：
   ```c
   // 仅在 host->struct_size >= offsetof(SplyraHostApi, query_interface) + sizeof(void*) 时安全调用
   const void *(*query_interface)(const char *name, uint32_t min_version);
   ```
   规划中的可选接口名（按 COM/Vulkan 模式独立版本演进，永不膨胀主结构体）：
   - `"splyra.assets"` v1：读取本插件 `assets/` 文件与获取 `dataDir`
   - `"splyra.privilege.root"` v1：请求宿主以 `su` 启动 `plugin.json` 中已声明的 helper 或执行命令
   - `"splyra.privilege.shizuku"` v1：通过宿主 Shizuku 通道执行命令/转发 Binder
   - `"splyra.events"` v1：订阅/发布跨插件事件总线
   - `"splyra.log"` v1：注册自定义日志 sink / 格式化器
   - `"splyra.kpm"` v1：查询 KPM 状态或复用宿主授权 Token

3. **线程与生命周期硬性约束**（不变）：
   - 严禁插件链接第二份 LuaJIT；所有 Lua 栈操作必须走 `SplyraHostApi`。
   - 任何后台线程（如 eBPF ringbuf 读取线程）回调 Lua 前必须成对调用 `host->lock_lua()` / `host->unlock_lua()`。
   - 必须通过 `host->register_reset_cb()` 注册资源回收函数，确保 `Splyra.reset()` 清理干净不泄漏。

### 5.2 特权辅助进程（`bin/<abi>/splyra_*`）通信约定（eBPF 等场景）

针对 Android 12+ 普通宿主 UID 即使已 Root 也无法直接调用 `bpf()` 的限制，推荐 `splyra-ebpf` 等特权插件遵循统一 Helper 模式：

1. **声明**：在 `plugin.json` 的 `exports.helpers[]` 中申报 `binary`、`privilege: "root"`（或 `"shizuku"`）、`transport: "unix_socket"`、`lifecycle: "session"`。
2. **启动与握手**：宿主经 `su`（或 Shizuku）拉起 helper，传入抽象或私有路径 Unix Domain Socket（如 `@splyra_hlp_<plugin>_<pid>` 或私有目录 socket）。
3. **控制协议**：推荐 **换行分隔 JSON（JSONL）** 做控制面（`attach`/`detach`/`rule_add`/`rule_del`/`ping`/`stop`），高频二进制事件流（如 eBPF ringbuf）可在同一 socket 切换为长度前缀二进制帧或独立数据 socket。
4. **退出清理**：helper 监听 socket 断连与 `SIGTERM`，宿主 `Splyra.reset()` 或插件停用时确保自动摘除内核 uprobe/BPF Map 并退出，不留僵尸进程。

---

## 6. 完整参考清单示例

### 6.1 `splyra-emu`（Unicorn ARM64 离线模拟器 — 混合插件）

```json
{
  "schema": 1,
  "id": "dev.splyra.emu",
  "name": "Splyra Emu",
  "version": "0.2.0",
  "summary": "Unicorn 2.1.4 AArch64 offline ELF & shellcode emulator",
  "author": {
    "name": "Splyra Team",
    "url": "https://github.com/splyra-dev"
  },
  "license": "GPL-2.0-only",
  "repository": "splyra-dev/splyra-emu",
  "tags": ["emulator", "unicorn", "arm64", "offline"],
  "minSplyraVersion": "0.6.2",
  "abiVersion": 1,
  "abis": ["arm64-v8a"],
  "runtime": {
    "modes": ["sandbox"],
    "minAndroidApi": 24,
    "requiresRoot": false,
    "requiresKpm": false
  },
  "permissions": ["native.dlopen", "fs.read"],
  "capabilities": ["lua.module", "editor.completions"],
  "exports": {
    "modules": [
      {
        "name": "Emu",
        "kind": "hybrid",
        "library": "libsplyra_emu.so",
        "luaWrapper": "lua/init.lua",
        "preload": true
      }
    ],
    "stubs": ["stubs/Emu.lua"],
    "assetsDir": "assets"
  },
  "update": {
    "provider": "github_release",
    "repo": "splyra-dev/splyra-emu",
    "assetPattern": "splyra-emu-*-arm64-v8a.zip"
  }
}
```

### 6.2 `splyra-ebpf`（CO-RE eBPF 零注入观测 — 原生 + Root Daemon + `.bpf.o`）

```json
{
  "schema": 1,
  "id": "dev.splyra.ebpf",
  "name": "Splyra eBPF",
  "version": "0.1.0",
  "summary": "Zero-injection CO-RE eBPF uprobe & SSL plaintext tracer",
  "author": {
    "name": "Splyra Team",
    "url": "https://github.com/splyra-dev"
  },
  "license": "Apache-2.0",
  "repository": "splyra-dev/splyra-ebpf",
  "tags": ["ebpf", "uprobe", "ssl", "zero-injection"],
  "minSplyraVersion": "0.7.0",
  "abiVersion": 1,
  "abis": ["arm64-v8a"],
  "runtime": {
    "modes": ["sandbox"],
    "minAndroidApi": 31,
    "minKernelVersion": "5.10",
    "requiresRoot": true,
    "requiresBtf": true,
    "kernelConfigs": ["CONFIG_BPF", "CONFIG_BPF_SYSCALL", "CONFIG_UPROBE_EVENTS", "CONFIG_DEBUG_INFO_BTF"]
  },
  "permissions": ["native.dlopen", "root.exec", "fs.read"],
  "capabilities": ["lua.module", "editor.completions", "privilege.root", "privilege.daemon", "terminal.command"],
  "exports": {
    "modules": [
      {
        "name": "Ebpf",
        "kind": "native",
        "library": "libsplyra_ebpf.so",
        "preload": true
      }
    ],
    "helpers": [
      {
        "id": "ebpf_daemon",
        "binary": "splyra_ebpf_daemon",
        "privilege": "root",
        "transport": "unix_socket",
        "lifecycle": "session",
        "args": ["--sock", "${socket}", "--bpf", "${assetsDir}/splyra_probe.bpf.o"]
      }
    ],
    "stubs": ["stubs/Ebpf.lua"],
    "assetsDir": "assets"
  },
  "contributes": {
    "terminalCommands": [
      {
        "name": "ebpf",
        "description": "Inspect active eBPF uprobes and ringbuf stats",
        "entry": "lua/term_cmd.lua"
      }
    ]
  },
  "update": {
    "provider": "github_release",
    "repo": "splyra-dev/splyra-ebpf",
    "assetPattern": "splyra-ebpf-*-arm64-v8a.zip"
  },
  "x-ebpf": {
    "probeFile": "assets/splyra_probe.bpf.o",
    "readOnly": true
  }
}
```

### 6.3 `splyra-trace`（QBDI 进程内动态指令追踪 — 需分发至目标进程 + 导出器）

```json
{
  "schema": 1,
  "id": "dev.splyra.trace",
  "name": "Splyra Trace (QBDI)",
  "version": "0.1.0",
  "summary": "In-process ARM64 instruction & memory tracing with Tenet/IDA export",
  "author": {
    "name": "Splyra Team",
    "url": "https://github.com/splyra-dev"
  },
  "license": "Apache-2.0",
  "repository": "splyra-dev/splyra-trace",
  "tags": ["qbdi", "trace", "ollvm", "vmp", "tenet"],
  "minSplyraVersion": "0.7.0",
  "abiVersion": 1,
  "abis": ["arm64-v8a"],
  "runtime": {
    "modes": ["inject", "sandbox"],
    "minAndroidApi": 24,
    "requiresRoot": false
  },
  "permissions": ["native.dlopen", "inject.target", "fs.write"],
  "capabilities": ["lua.module", "editor.completions", "inject.delivery", "log.exporter"],
  "exports": {
    "modules": [
      {
        "name": "Trace",
        "kind": "native",
        "library": "libsplyra_trace.so",
        "preload": true
      }
    ],
    "stubs": ["stubs/Trace.lua"]
  },
  "contributes": {
    "injectHooks": [
      {
        "id": "qbdi_runtime",
        "entry": "lua/inject_bootstrap.lua",
        "stage": "onNativeInit",
        "autoEnable": false,
        "deliverLibs": true
      }
    ],
    "logHandlers": [
      {
        "id": "tenet_exporter",
        "kind": "exporter",
        "entry": "lua/export_tenet.lua",
        "formats": ["tenet", "ida-txt", "jsonl"]
      }
    ]
  },
  "update": {
    "provider": "github_release",
    "repo": "splyra-dev/splyra-trace",
    "assetPattern": "splyra-trace-*-arm64-v8a.zip"
  }
}
```

### 6.4 社区纯 Lua 插件示例（零 NDK 编译 + 自动注入 + UI 配置页）

```json
{
  "schema": 1,
  "id": "dev.community.ssl-toolkit",
  "name": "SSL Toolkit",
  "version": "1.0.0",
  "summary": "Pure-Lua SSL unpinning & TrustManager bypass pack with settings UI",
  "author": "Community Contributor",
  "license": "MIT",
  "tags": ["ssl", "network", "pure-lua", "auto-inject"],
  "minSplyraVersion": "0.7.0",
  "abis": ["any"],
  "runtime": {
    "modes": ["inject"],
    "requiresRoot": false
  },
  "permissions": ["inject.target"],
  "capabilities": ["lua.module", "editor.completions", "inject.auto", "ui.page"],
  "exports": {
    "modules": [
      {
        "name": "SslToolkit",
        "kind": "lua",
        "entry": "lua/init.lua",
        "preload": true
      }
    ],
    "stubs": ["stubs/SslToolkit.lua"],
    "uiPage": "ui/page.lua"
  },
  "contributes": {
    "injectHooks": [
      {
        "id": "auto_unpin",
        "entry": "lua/auto_unpin.lua",
        "stage": "onPackageReady",
        "autoEnable": false,
        "deliverLibs": false
      }
    ]
  },
  "configSchema": {
    "type": "object",
    "properties": {
      "trustAllCerts": { "type": "boolean", "default": true, "title": "Trust all certificates" },
      "logTlsErrors": { "type": "boolean", "default": false, "title": "Log TLS handshake errors" }
    }
  }
}
```
