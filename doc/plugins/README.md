# Splyra 插件协议与扩展生态文档 (`doc/plugins/`)

本目录定义 **Splyra 统一插件协议（Plugin Protocol v1）**：使用标准 **ZIP 格式** 作为插件分发容器，以 **`plugin.json`** 作为元数据与能力声明的唯一真相源，让原生重型引擎（`Emu`、`eBPF`、`QBDI`）、纯 Lua 工具库、UI 页面扩展、终端/日志扩展及特权辅助进程都能在**不修改 Splyra 主仓 Kotlin/Zig 适配代码**的前提下动态安装、识别、启停和协同。

---

## 文档导航

| 文档 | 定位 | 适用读者 |
| :--- | :--- | :--- |
| **[protocol-v1.md](protocol-v1.md)** | 完整规范：版本与向前兼容规则、ZIP 目录布局、`plugin.json` 全字段字典、能力/扩展点/权限模型、C ABI v1.x 演进、Root/Shizuku 辅助进程 IPC 指南、4 份完整参考清单 | 插件开发者、主仓实现者、Agent |
| **[plugin.schema.json](plugin.schema.json)** | 机器可读 JSON Schema（Draft 2020-12），供 CLI、App、CI 与编辑器做清单校验 | 工具链、CI、IDE |
| **[roadmap.md](roadmap.md)** | 未来可扩展能力清单（eBPF / QBDI / Blutter / YARA / 自动注入 / Root & Shizuku / 终端 & 日志重写 / 市场与签名）及分期落地计划 | 架构规划、社区贡献者 |

---

## 整体架构

```mermaid
flowchart LR
    PKG["plugin.zip (标准 ZIP 容器)"] --> META["plugin.json (元数据与能力清单)"]
    META --> PM["PluginManager + registry.json"]
    PM --> ENG["plugin_loader.zig (require 动态注册)"]
    PM --> APP["App 插件页 (卡片 / 启停 / Ui.Page / 更新检查)"]
    PM --> ED["Sora 编辑器 (自动加载 stubs/*.lua 补全)"]
    PM --> CLI["splyra plugin CLI / 扩展命令"]
    PM --> PRIV["特权运行时 (Root daemon / Shizuku / KPM)"]
```

---

## 三种插件形态

| 形态 | 是否需要 NDK | 典型目录 | 代表场景 |
| :--- | :--- | :--- | :--- |
| **Native 原生插件** | 是 | `plugin.json` + `libs/<abi>/libsplyra_*.so` + `stubs/` | 高性能引擎、已有 C/C++/Rust/Zig 库 |
| **Pure-Lua 纯脚本插件** | 否 | `plugin.json` + `lua/` + `stubs/` + `ui/` | 通用算法/反检测/抓包工具集、自动注入包、设置页扩展 |
| **Hybrid 混合插件** | 是 | 上述全部 + `bin/<abi>/` + `assets/` | `splyra-emu`（Unicorn + Lua 封装）、`splyra-ebpf`（CO-RE `.bpf.o` + Root daemon）、`splyra-trace`（QBDI + Tenet 导出器） |

---

## 核心兼容原则（速览）

1. **向前兼容（Forward-Compatible）**：宿主解析 `plugin.json` 时必须**忽略未知字段**，私有自定义字段统一放进 `x-*` 命名空间。
2. **向后兼容（Backward-Compatible）**：完全兼容既有裸 `.so` 插件（如 `splyra-emu v0.1.0`），缺失 `plugin.json` 时回退读取 `splyra_plugin_meta()`。
3. **单一真相源**：App、CLI、编辑器、原生加载器均以 `plugin.json` 为准，绝不为单个插件硬编码适配分支。
4. **最小权限与优雅降级**：未获 Root / Shizuku / KPM 或缺少目标 ABI 时，`isAvailable()` 返回 `(false, reason)`，禁止崩进程。
