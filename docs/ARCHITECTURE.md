# 纯端侧全能型 Android Agent 系统架构设计方案（Project PocketForge / 掌上智造）

> [!IMPORTANT]
> **核心架构定位**：**100% 纯 Android 原生运行（Kotlin + Jetpack Compose + ART/JVM + JNI/NDK 原生库）**，**零 Linux 容器依赖（无需 Termux / PRoot / Chroot）**，结合云端旗舰多模态大模型（Gemini / Claude / OpenAI）与端侧轻量小模型（LiteRT / ONNX），打通**“搜集理解 -> 编码构建 -> 真机安装 -> 跨应用操控测试 -> 日志抓取修复 -> GitHub 协同交付”**的完整端侧自进化闭环。

---

## 一、 总体系统分层架构

为了在不依赖 Linux 容器的前提下兼顾**高并发稳定性、大内存编译隔离（防止主进程 OOM）与 Android 后台保活**，系统采用 **“单 App 多进程隔离 + 主从多智能体编排”** 架构：

- **`:main` 主进程**：Jetpack Compose 对话工作台、任务看板、代码/媒体预览器、**全局悬浮灵动胶囊（Overlay Capsule）**。
- **`:agent_core` 常驻引擎进程（ForegroundService）**：Durable Agentic Loop 状态机、四层记忆引擎、多模型网关、MCP/工具总线。
- **`:build_worker` 编译沙箱独立进程（`largeHeap="true"`）**：隔离运行 `kotlinc` / `ecj` / `R8(D8)` / `aapt2(JNI)`，编译完随时回收内存，绝不拖垮主界面。
- **`:media_worker` 媒体处理进程**：运行 Media3 硬件编解码管线、OpenCV JNI 与端侧语音识别（Sherpa-ONNX / Whisper NDK）。

```mermaid
flowchart TB
    subgraph UI["交互展现层 (:main 进程 - Jetpack Compose)"]
        ChatUI["多模态对话与任务工作台"]
        Capsule["全局悬浮胶囊窗 (跨App实时状态/一键接管/急停)"]
        Previewer["内置IDE预览器 / 视频时间轴 / Diff审查器"]
    end

    subgraph Brain["认知与编排核心 (:agent_core 前台服务进程)"]
        Orchestrator["Lead Orchestrator (DAG任务规划与上下文预算管理)"]
        SubAgents["专用子Agent池 (Builder / GUI Navigator / Researcher / Media)"]
        LoopEngine["Durable Loop Engine (Plan-Act-Verify-Reflect + 断点续跑)"]
        ModelRouter["混合模型网关 (云端旗舰LLM/VLM + 端侧LiteRT/ONNX Embedding)"]
    end

    subgraph Memory["四层混合记忆系统 (端侧持久化)"]
        L0["L0 工作记忆与大输出折叠器 (Artifact Blob Offloading)"]
        L1["L1 情景轨迹库 (Room / SQLite 任务执行账本)"]
        L2["L2 语义与时序知识图谱 (sqlite-vec向量 + FTS5全文 + 时序边)"]
        L3["L3 程序性技能库 (自蒸馏 SKILL.md 与 GUI SOP 宏)"]
    end

    subgraph Tools["六大纯原生能力工具域 (JVM + NDK/JNI + 系统服务)"]
        APKTool["端侧APK构建与真机闭环引擎 (:build_worker)"]
        GUITool["系统级GUI操控引擎 (无障碍 + Shizuku + SoM视觉)"]
        DocTool["全网搜集与文档引擎 (隐藏WebView池 + PDFBox + OOXML)"]
        MediaTool["硬件加速音视频引擎 (:media_worker Media3 + OpenCV)"]
        GitTool["原生Git与GitHub引擎 (libgit2 JNI + GitHub GraphQL/REST)"]
    end

    UI --> Orchestrator
    Orchestrator --> SubAgents
    SubAgents --> LoopEngine
    LoopEngine <--> ModelRouter
    LoopEngine <--> L0
    L0 <--> L1
    L0 <--> L2
    L0 <--> L3
    LoopEngine --> APKTool
    LoopEngine --> GUITool
    LoopEngine --> DocTool
    LoopEngine --> MediaTool
    LoopEngine --> GitTool
```

---

## 二、 核心突破一：无 Linux 容器的纯手机端 APK 编译与真机自愈闭环

在 Android 10+（`targetSdk >= 29`）严格的 `W^X` 与 SELinux 限制下，无法在可写数据目录直接下载并执行外部二进制文件。本方案采用 **“纯 JVM 字节码工具链 + APK 内置 `jniLibs` 原生库（`libaapt2`）+ GitHub Actions 弹性兜底”** 的双轨架构。

### 1. 纯手机端本地编译流水线（零容器、离线可用）

| 编译阶段 | 纯 Android 原生技术选型（无容器） | 工程关键细节 |
| :--- | :--- | :--- |
| **1. 依赖解析** | Maven Resolver（纯 JVM/OkHttp） | 解析 `pom.xml` / 简化版 `build.gradle.kts`，从 Maven Central / Google Maven 下载 `.aar` 与 `.jar`，解压并按 SHA-256 缓存在本地仓库 |
| **2. 清单合并** | `com.android.tools.build:manifest-merger` | 官方纯 JVM 库，合并主工程与所有 `.aar` 依赖的 `AndroidManifest.xml`，自动注入包名与调试探针 |
| **3. 资源编译链接** | **`libaapt2_jni.so`（ARM64 Bionic 编译）** | 打包于 App 的 `jniLibs/arm64-v8a/` 目录，具备合法执行上下文；在 `:build_worker` 子进程通过 JNI 或原生路径完成 `compile`（生成 `.flat`）与 `link`（结合内置 `android.jar` 生成 `resources.ap_` 与 `R.jar`） |
| **4. 代码编译** | **Shaded `kotlinc-embeddable` + Eclipse `ecj`** | Java 采用极速纯 JAR 的 `ecj`；Kotlin 采用适配 Android ART 的裁剪版 `kotlin-compiler-embeddable`（剥离桌面端 `java.lang.management` 依赖），在 `largeHeap` 独立进程中增量编译生成 `.class` |
| **5. 字节码转 DEX** | **Google `R8 / D8`（纯 JVM）** | 第三方依赖库首次下载即预编译为独立 `.dex` 缓存（Pre-dexing）；每次修改业务代码仅增量 `D8` 编译变更类，秒级合并 Multidex |
| **6. 打包与对齐** | 纯 Kotlin ZIP 引擎 / `apkzlib` | 合并 `resources.ap_`、`classes*.dex`、`assets/` 与 `lib/`，严格执行 **16KB 页对齐（适配 Android 15+ 最新规范）** |
| **7. 签名输出** | **Google `apksig`（`ApkSigner` 纯 JVM）** | 支持 v1 + v2 + v3 签名，内置调试证书并支持用户导入正式 `.jks` 密钥库直接产出可发布 APK |

> [!TIP]
> **超大型多模块工程弹性双轨机制**：对于单模块/中小型原生项目，100% 走手机本机秒级编译；当遇到重度依赖 KSP、Hilt、CMake C++ 的巨型多模块仓库时，Agent 可无缝通过内置 GitHub 引擎推送到临时分支，触发 **GitHub Actions 云端编译**，自动拉回产物 APK 继续进入下方的**本机安装与真机测试闭环**。

### 2. 本机安装 -> 自动拉起测试 -> 日志捕获自愈闭环（核心杀手锏）

传统云端编码 Agent 只能“盲写代码”，而本移动端 Agent 运行在真实 Android 手机上，具备**物理真机闭环验证能力**：

```mermaid
sequenceDiagram
    autonumber
    participant Loop as Builder Sub-Agent
    participant Compiler as :build_worker (端侧编译器)
    participant Installer as 安装执行器 (PackageInstaller / Shizuku)
    participant TargetApp as 新编译的目标 APK
    participant GUI as GUI Navigator + Logcat 探针

    Loop->>Compiler: 编写/修改源码并触发增量构建
    alt 编译报错 (语法/资源/符号缺失)
        Compiler-->>Loop: 返回结构化诊断信息 (File + Line + Error)
        Loop->>Loop: AST定位并自动修复代码 (无需人工介入)
    else 编译成功 (产出 Signed APK)
        Compiler-->>Installer: 移交 signed-debug.apk
        Installer->>TargetApp: Shizuku 静默安装 (pm install -r) 或系统安装器一键安装
        Installer->>TargetApp: 自动拉起主 Activity (am start)
        Loop->>GUI: 下发验收测试用例 (如：点击登录、验证列表渲染)
        GUI->>TargetApp: 无障碍树检查 + SoM截图视觉验收 + 监听崩溃日志
        alt 发生 Crash / ANR / UI异常
            TargetApp-->>GUI: 捕获堆栈 (Shizuku logcat 或 自动注入的 Crash SDK 回传)
            GUI-->>Loop: 返回崩溃堆栈 + 异常时刻截图 + 视图树
            Loop->>Compiler: 定位根因 -> 打补丁 -> 重新构建验证
        else 验收全部通过
            GUI-->>Loop: 返回测试通过报告与运行截图证据
        end
    end
```

- **双模式日志捕获设计（免 Shizuku 也能抓崩溃！）**：
  1. **Shizuku 增强模式**：通过无线调试激活 Shizuku 后，Agent 拥有 `shell` 级权限，不仅能 `pm install -r` 静默安装，还能直接执行 `logcat --pid=<target_pid>` 实时读取目标 APK 的全量日志、ANR 与帧率内存数据（`dumpsys gfxinfo/meminfo`）。
  2. **零权限探针注入模式（独创机制）**：即便用户未开启 Shizuku，`:build_worker` 在合并 Debug 版 `AndroidManifest.xml` 与字节码时，会自动注入一个极轻量的 **`AgentTelemetryInitProvider`**（全局 `UncaughtExceptionHandler` + 本地 Socket/Broadcast 回传通道）。目标 APK 一旦崩溃或打印业务日志，会直接将完整堆栈回传给本 Agent App！

---

## 三、 核心突破二：领先的 Agentic Loop 工作引擎（2026 前沿范式）

摒弃早期的单线程扁平 ReAct 循环（容易上下文爆炸、死循环、杀后台丢失进度），采用 **“分层主从编排（Hierarchical Multi-Agent）+ 持久化状态机（Durable Execution）+ 可验证自愈（Verify-Before-Done）”** 架构。

### 1. 主从上下文隔离（Sub-Agent Context Isolation）
- **Lead Orchestrator（主控大脑）**：只维护全局目标、动态任务 DAG 检查表（Checklist）、关键决策摘要与用户交互，**绝不直接吞入几千行编译日志或几十张手机截屏**。
- **Specialized Sub-Agents（专职子智能体）**：
  - `Builder Agent`：专注代码读写、APK 编译修复、单测与真机 Crash 修复，完成后仅向主控返回构建摘要与 APK 路径。
  - `GUI Navigator Agent`：独立运行高频 `截图 -> SoM标注 -> 动作执行 -> 状态校验` 循环，仅保留**最近 2~3 帧屏幕图像** + 历史动作文本轨迹，Token 消耗降低 85% 以上。
  - `Deep Research Agent`：并行派发多路网页搜索、隐藏 WebView 抓取与本地 PDF 解析，汇总带引用的结构化报告返回主控。
  - `Media Studio Agent`：负责音视频探测、字幕对齐、生成剪辑脚本（EDL）并调用硬件管线渲染。

### 2. Loop 核心工作机制与防失控护栏

```mermaid
stateDiagram-v2
    [*] --> Intake: 接收用户多模态指令
    Intake --> MemoryRecall: L1/L2/L3 混合记忆检索与技能匹配
    MemoryRecall --> Plan: 生成/更新任务 DAG 与验收标准
    Plan --> Act: 并行工具调用 / 委派专职 Sub-Agent (Kotlin Coroutines)
    Act --> Checkpoint: Room/SQLite 写入状态快照 (防杀后台断点续跑)
    Checkpoint --> Verify: 领域验证器校验 (编译码/UI前后Diff/文件完整性)
    Verify --> Done: 所有子目标通过验收标准
    Verify --> Reflect: 验证失败 / 触发异常
    Reflect --> Plan: 策略转向 (若连续3次同类错误强制切换方案或请求人工确认)
    Done --> Consolidate: 异步写入情景记忆并提取可复用技能
    Consolidate --> [*]
```

- **大输出自动折叠（Off-Context Artifact Store）**：任何工具返回超过阈值（如 `> 2000 chars` 的网页正文、Git Diff、Logcat）自动落盘为本地 `blob://artifact_id`，上下文内仅保留结构化摘要（行数、错误行索引、关键片段），Agent 按需通过 `read_artifact_range` 精准拉取局部内容。
- **死循环熔断与反思转向（Loop Breaker & Forced Pivot）**：内置工具调用指纹检测器，若连续 3 次出现相同编译错误或 GUI 页面状态哈希未变化，强制注入系统级 `Reflection Interrupt`，要求模型推翻当前假设或通过悬浮窗呼叫用户协助（如遇到验证码/人脸支付）。
- **Android 级断点续跑（Crash-Proof Durable State）**：每一步 Tool Call 的输入输出与消息栈增量写入本地 SQLite WAL 模式事务表；即使系统电量耗尽重启或网络切换，打开 App 即可从断点毫秒级恢复执行。

---

## 四、 核心突破三：四层混合记忆系统与“充电睡眠巩固”机制

结合 MemGPT/Letta（自管理核心记忆）、Zep/Graphiti（时序知识图谱）与 Claude Skill（程序性记忆）的最新范式，针对移动端本地存储与算力特性定制：

| 记忆层级 | 存储介质与检索引擎 | 存储内容 | 核心工作机制 |
| :--- | :--- | :--- | :--- |
| **L0 核心与工作记忆**<br>*(Core & Working)* | 内存 + 置顶 JSON 块（常驻 System Prompt） | 用户画像、当前活跃项目上下文、设备环境参数（机型/SDK/Shizuku状态） | Agent 拥有 `core_memory_update` 工具，可自主增删改置顶认知块；超长对话触发无损摘要压缩 |
| **L1 情景记忆**<br>*(Episodic Ledger)* | Room / SQLite + `FTS5` | 历史会话摘要、每次任务的完整决策链、踩坑与排错记录 | 带时间衰减权重的混合检索，支持回溯“上周修过的那个签名问题怎么解决的” |
| **L2 语义与时序图谱**<br>*(Temporal Graph)* | **`sqlite-vec`（NDK 向量库）** + `FTS5`（BM25） + 关系边表 | 个人知识库切片、代码库索引、跨实体关系（带 `valid_from` / `invalid_at` 时序戳） | **端侧 LiteRT/ONNX 运行量化多语言 Embedding 模型**（如 `bge-small` / `multilingual-e5`），实现离线毫秒级 `向量 + BM25 + RRF 重排`；旧偏好变更时标记失效时间而非暴力覆盖，彻底消除新旧事实冲突幻觉 |
| **L3 程序性技能记忆**<br>*(Procedural Skills)* | 本地 `skills/` 目录（`SKILL.md` + 参数化动作模板） | **成功跑通的跨 App 操作 SOP**、特定框架构建排错配方、常用文档/剪辑流水线 | 当 Agent 经历多步试错成功完成某复杂任务（如“从微信下载账单解析后生成 Excel”），反思器自动将其提炼为可复用的参数化 Skill，下次调用步数减少 70%+ |

> [!NOTE]
> **移动端独创：“空闲充电期记忆睡眠巩固”（WorkManager Sleep Consolidation）**
> 白天高频交互时，记忆写入采用极低开销的 Append-only 日志；当手机处于 **夜间充电 + Wi-Fi + 息屏空闲** 状态时，通过 Android `WorkManager` 唤醒后台整理任务：合并重复实体、更新时序知识图谱冲突边、重算文档向量索引，并从当天的成功任务轨迹中蒸馏新的 `SKILL.md` 程序性技能。

---

## 五、 其余四大核心能力模块的纯 Android 原生实现方案

### 1. 系统级手机操控能力（GUI Agent：无障碍 + Shizuku + SoM 视觉定位）
- **三模融合感知（解决纯无障碍树看不见游戏/Flutter/WebView/自绘 Canvas 的痛点）**：
  1. 通过 `AccessibilityService` 提取可见控件树（坐标框、文本、ID、可点击/可滚动属性），过滤无效嵌套节点。
  2. 调用 Android 11+ `AccessibilityService.takeScreenshot()`（无需每次弹窗申请录屏权限！）或 Shizuku `screencap` 获取屏幕图像。
  3. **端侧 Set-of-Mark (SoM) 渲染**：在截图的可交互控件框上直接用 Canvas 绘制高对比度数字标签 `[#1]`, `[#2]`，连同精简控件索引表一并送入云端多模态模型（Gemini / Claude），点击准确率较纯坐标预测大幅提升。
- **双通道动作执行与安全红线**：
  - 常规通道走 `AccessibilityService` 手势注入与节点点击；高阶通道走 `Shizuku`（基于手机本机 Android 11+“无线调试”一键配对激活，免 Root、免插电脑）。
  - **敏感操作强拦截**：识别到支付密码框、转账确认页、删除联系人/仓库等高危语义或特定包名 Activity 时，**硬件级暂停执行**，通过屏幕顶部**悬浮胶囊窗**震动提示用户真人接管确认。

### 2. 文档资料的全网搜集与深度处理能力
- **全网搜集（API + 端侧隐藏 WebView 爬虫池双引擎）**：
  - 搜索层接入 Tavily / Exa / Brave Search API 快速获取高信噪比线索。
  - **端侧 Chromium WebView 无头提取池**：利用 Android 系统自带的完整 WebView 内核（后台离屏实例），支持完整执行现代 SPA 网页 JS 渲染、注入 `Readability.js` + `Turndown` 直接将复杂动态网页洗成干净的 Markdown，甚至在用户授权下复用登录态抓取受限技术文档或公众号文章。
- **全格式本地文档解析与生成**：
  - **PDF**：`PdfRenderer`（原生极速渲染页面转图，配合多模态模型识别复杂跨页表格与公式）+ `PDFBox-Android`（文本提取、合并拆分、批注生成）+ **Google ML Kit 文档扫描与离线 OCR**。
  - **Office 三件套（`.docx` / `.xlsx` / `.pptx`）**：针对移动端内存优化，采用基于 `XmlPullParser` 的流式 OOXML 解析器与轻量级生成器（避免完整 Apache POI 在大表格下引发 OOM），并支持将 Markdown/HTML 通过系统 `PrintDocumentAdapter` 渲染导出排版精美的 PDF 报告。

### 3. 图像与视频的硬件加速处理能力
- **视频处理（告别容器内慢速软解 FFmpeg，全面拥抱手机 GPU/NPU 硬件加速）**：
  - **核心管线：`AndroidX Media3 Transformer` + `MediaCodec`**：直接调用手机 SoC 硬件编解码器，实现低功耗、超高速的视频精准裁剪、多段拼接、分辨率/码率转码、音轨分离与混音、画中画、动态字幕与水印叠加（`OverlayEffect`）及 AGSL 着色器滤镜。
  - **端侧语音转字幕 + 智能剪辑闭环**：内置 **Sherpa-ONNX / `whisper.cpp`（ARM64 NEON/Vulkan NDK 编译）** 本地离线提取逐字时间戳字幕（SRT），结合关键帧抽帧送入多模态大模型理解画面内容（如“剪掉所有口误和静音片段，挑出高光时刻拼成 60 秒竖屏短视频并加字幕”），大模型输出结构化剪辑时间轴 JSON（EDL），由 Media3 硬件管线一键渲染成片！
  - **格式兼容补充**：可选挂载 `JNI libavformat` 原生动态库处理冷门封装格式（MKV/FLV 无损转封装、GIF 高清调色板生成）。
- **图像处理**：
  - **OpenCV Android NDK**（透视矫正、长图拼接、图像去噪）+ **ML Kit Subject Segmentation**（端侧毫秒级主体抠图换背景）+ 云端图像生成/局部重绘 API 协同。

### 4. GitHub 全生命周期操作能力
- **本地完整 Git 引擎（零命令行依赖）**：
  - 采用 **`libgit2`（ARM64 NDK 编译 + JNI 封装）** 或 **Eclipse JGit**，在手机端原生支持完整的 `clone`（默认支持 `--depth=1` 浅克隆与 Sparse Checkout 节省手机流量与空间）、分支管理、`diff`、`commit`、`rebase`、`stash`、`push/pull`，支持 HTTPS Token 与 SSH 密钥认证（存储在 Android Keystore 硬件安全区）。
- **GitHub 平台深度协同（REST v3 + GraphQL v4）**：
  - 通过 Chrome Custom Tabs 完成 GitHub OAuth / Device Flow 安全授权。
  - 全套工具集：搜索趋势与源码、拉取阅读仓库、自动创建分支提交代码、发起 Pull Request 并逐行回复 Code Review、管理 Issues/Projects、触发与监控 **GitHub Actions**，以及**将手机本机编译签名的 APK 一键上传发布为 GitHub Release 附件**。

---

## 六、 Android 客户端模块化工程结构规划

项目采用高内聚、低耦合的 **Kotlin Multi-Module（Gradle Kotlin DSL）** 架构，便于并行开发与按需裁剪：

```text
PocketForge-Agent/
├── app/                          # 主壳工程：Application、进程声明、DI 装配 (Hilt/Koin)、导航路由
├── core/
│   ├── agent-runtime/            # Durable Loop 状态机、主从编排器、上下文折叠器、断点持久化
│   ├── llm-gateway/              # Gemini / Claude / OpenAI 流式适配器、Tool Calling 统一协议、多模态输入封装
│   ├── memory/                   # L0-L3 四层记忆引擎 (Room + sqlite-vec JNI + FTS5 + LiteRT Embedding + WorkManager巩固)
│   └── common-security/          # Android Keystore 密钥管理、高危动作拦截器、权限与 Shizuku 状态中心
├── capabilities/
│   ├── apk-builder/              # 纯端侧编译引擎 (:build_worker, libaapt2 JNI, ecj/kotlinc, D8, apksig, Crash探针注入)
│   ├── gui-automator/            # AccessibilityService、Shizuku Binder桥、SoM视觉标注器、真机验收执行器
│   ├── doc-research/             # 搜索API聚合、离屏WebView提取池、PDFBox/MLKit OCR/流式OOXML解析与生成
│   ├── media-studio/             # Media3 Transformer硬件管线、Sherpa-ONNX端侧字幕、OpenCV/MLKit图像工具箱
│   └── github-vcs/               # libgit2 JNI / JGit 本地仓库引擎 + GitHub REST/GraphQL 全量客户端
└── ui/
    ├── workbench/                # Jetpack Compose 多模态聊天流、思维链与工具调用可视化卡片、代码Diff编辑器
    └── overlay-capsule/          # WindowManager 全局悬浮灵动胶囊窗 (跨App执行实况、语音输入、暂停/急停按钮)
```

---

## 七、 分阶段落地路线图（MVP -> 完全体）

| 阶段 | 里程碑目标 | 交付核心内容 |
| :--- | :--- | :--- |
| **Phase 1：底座与大脑原型**<br>*(第 1~2 周)* | 跑通端侧持久化 Agent Loop 与记忆底座 | 搭建 Kotlin + Compose 多进程工程骨架；打通云端多模态模型流式 Tool Calling；落地 **Durable Loop 状态机** 与 **SQLite + `sqlite-vec` + FTS5 混合记忆引擎**；完成本地文件沙箱读写。 |
| **Phase 2：GitHub 与文档搜集**<br>*(第 3~4 周)* | 具备研究员与代码管理能力 | 集成 `libgit2`/JGit 与 GitHub OAuth/API；实现离屏 WebView 网页提取池 + 搜索 API + PDF/Office 本地解析与报告生成；实现大输出自动折叠机制。 |
| **Phase 3：纯端侧 APK 编译与真机闭环**<br>*(第 5~7 周)* | 实现手机写代码 -> 编 APK -> 装机自测 | 集成 `libaapt2` + ManifestMerger + `ecj`/裁剪版 `kotlinc` + `D8` + `apksig` 独立编译进程；实现 Debug 崩溃回传探针自动注入 + PackageInstaller/Shizuku 安装拉起闭环。 |
| **Phase 4：GUI 跨应用操控与音视频工作站**<br>*(第 8~10 周)* | 补齐多模态创作与全手机接管自进化 | 上线无障碍 + Shizuku + SoM 视觉定位 GUI 子智能体与全局悬浮胶囊窗；接入 Media3 硬件剪辑管线 + 端侧离线字幕生成；上线 **L3 程序性技能自蒸馏与充电睡眠巩固**。 |

---

## 八、 下一步待您确认的决策点

1. **首期切入重点**：您希望我们先在当前工作区（`d:\AI\Mobile Agent`）直接**初始化完整的 Android 多模块 Gradle 工程骨架 + Phase 1 核心 Agent Loop 与记忆引擎代码**，还是先针对技术难度最高的 **“纯端侧无容器 APK 编译器（`:apk-builder`）”** 编写可运行的最小验证原型（PoC）？
2. **最低支持的 Android 系统版本（`minSdk`）**：建议定为 **`minSdk = 30`（Android 11，原生支持无障碍静默截图与本机无线调试一键激活 Shizuku）**，是否符合您的目标设备范围？
