# 掌上智造 PocketForge — 纯端侧全能型商业 Android Agent

**PocketForge（掌上智造）** 是一款 **100% 纯 Android 原生运行（零 Linux 容器依赖，无需 Termux / PRoot / Root）** 的商业级自主智能体应用。

## 仓库

- GitHub（私有）：<https://github.com/YXT-yx/PocketForge>
- 克隆：

```bash
git clone https://github.com/YXT-yx/PocketForge.git
```

## 核心商业特性

1. **纯手机端无容器直编签名 APK + 真机自愈闭环 (`:capabilities:apk-builder`)**
   - 内置纯 Kotlin **二进制 AndroidManifest.xml (AXML `0x00080003`) 编译器** + **宿主运行时反射字节码桩生成器 (`RuntimeClassStubEmitter`)**（无需内置 60MB `android.jar`）+ **Eclipse ECJ 编译器** + **Google D8 DEX 编译器** + **16KB 页对齐打包器（适配 Android 15/16+）** + **Google ApkSigner V1/V2/V3 签名引擎**。
   - 独创 **免 Root 崩溃回传探针 (`PocketForgeCrashProbe`)** 自动注入机制：编译产出的 APK 在本机安装运行后一旦发生异常，堆栈实时广播回传给 Agent 自动定位修补。
2. **2026 前沿主从编排 Durable Agentic Loop (`:core:agent-runtime`)**
   - `Plan-Act-Verify-Reflect` 动态 DAG 检查表、Kotlin 协程多工具并行调用、`delegate_subagent` 专职子智能体上下文隔离、3 次重复指纹死循环熔断转向、大输出自动落盘折叠 (`ArtifactBlobStore`) 与 SQLite WAL 杀后台断点续跑。
3. **四层混合记忆与充电睡眠巩固 (`:core:memory`)**
   - **L0** 自管理常驻核心块 + **L1** 情景轨迹账本 + **L2** 端侧多语言稠密向量与 SQLite `FTS5 (BM25)` **RRF 混合检索**及**时序知识图谱（冲突事实自动打失效时间戳 `invalid_at`）** + **L3** `SKILL.md` 程序性技能库与 `WorkManager` 充电空闲期自动蒸馏巩固。
4. **GitHub & 端侧 JGit 全生命周期研发 (`:capabilities:github-vcs`)**
   - 内置 Eclipse JGit 实现免命令行 `init / clone / branch / diff / commit / push`，深度集成 GitHub Search、PR/Issue、GitHub Actions 触发及**将手机编译出的签名 APK 一键发布至 GitHub Releases**。
5. **全网深度搜集与 Office/PDF 文档引擎 (`:capabilities:doc-research`)**
   - 聚合 Tavily / Brave / DuckDuckGo 免密钥兜底检索 + 端侧离屏 Chromium `WebView` 动态网页提取；流式解析并原生导出 **PDF / Word (`.docx`) / Excel (`.xlsx`) / PPT (`.pptx`)**。
6. **SoC 硬件加速音视频工坊与跨应用 GUI 视觉领航 (`:capabilities:media-studio`, `:capabilities:gui-automator`)**
   - 基于 **AndroidX Media3 `Transformer`** 硬件裁剪、拼接、缩放与动态字幕烧录 + 关键帧多模态抽样 + **Google ML Kit 离线中英文 OCR**。
   - **无障碍静默截屏 + Set-of-Mark (`[#1]..[#N]`) 视觉标注 + Shizuku 免 Root 特权桥 + 全局悬浮灵动胶囊窗**（支持跨应用实时监控、高危动作拦截授权与一键急停）。

## 模块结构

- [app](./app) — Jetpack Compose 五大商业工作台、前台保活服务与 Android Keystore 硬件加密保险箱
- [core/common](./core/common) — 领域模型、`SecureVault` (AES-256-GCM)、`ArtifactBlobStore` 上下文折叠器
- [core/llm-gateway](./core/llm-gateway) — Google Gemini / Anthropic Claude / OpenAI & DeepSeek 统一流式多模态网关
- [core/memory](./core/memory) — L0-L3 四层混合记忆与 `SleepConsolidationWorker`
- [core/agent-runtime](./core/agent-runtime) — `DurableAgentLoop` 状态机、工具注册中心与子智能体协调器
- [capabilities/apk-builder](./capabilities/apk-builder) — 纯端侧无容器 APK 编译、16KB 对齐、V2/V3 签名与真机闭环验证器
- [capabilities/github-vcs](./capabilities/github-vcs) — 端侧 JGit 引擎与 GitHub REST/Release 客户端
- [capabilities/doc-research](./capabilities/doc-research) — 多源全网检索、离屏 WebView 提取与 PDF/DOCX/XLSX 引擎
- [capabilities/media-studio](./capabilities/media-studio) — Media3 硬件视频管线与 ML Kit 离线中英 OCR
- [capabilities/gui-automator](./capabilities/gui-automator) — 无障碍 SoM 视觉操控、Shizuku 桥接与全局悬浮胶囊窗

## 环境要求

- JDK 17
- Android SDK 36（`compileSdk = 36`）
- 在项目根目录创建 `local.properties`：

```properties
sdk.dir=/path/to/Android/Sdk
```

## 本地构建与测试

```powershell
# Windows
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat testDebugUnitTest assembleDebug
```

```bash
# macOS / Linux
export JAVA_HOME=/path/to/Android/Studio/jbr
./gradlew testDebugUnitTest assembleDebug
```

## 签名说明

`keystore/legacy-debug.keystore` **不会提交到仓库**（已在 `.gitignore` 中忽略）。

- 如果你需要生成与旧手机安装包同签名的 APK：把该文件放回 `keystore/legacy-debug.keystore`，或构建时传入：

```powershell
.\gradlew.bat assembleDebug -PpfDebugKeystore="C:\path\to\legacy-debug.keystore"
```

- 如果只是在新电脑上开发调试：不提供该文件即可，Gradle 会使用本机默认的 Android debug keystore。首次安装可能需要卸载旧包，因为签名不同。
