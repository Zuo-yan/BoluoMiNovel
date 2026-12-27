# 菠萝蜜小说（BoluoMiNovel）

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%208.0%2B-green.svg?style=flat-square" alt="Platform" />
  <img src="https://img.shields.io/badge/Based%20on-菠萝包轻小说-pink.svg?style=flat-square" alt="菠萝包轻小说" />
  <img src="https://img.shields.io/badge/AI-BYOK%20续写%20%26%20伴读-purple.svg?style=flat-square" alt="BYOK AI" />
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose%20%2B%20Material%203-blue.svg?style=flat-square" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/Latest-v1.8.3-success.svg?style=flat-square" alt="v1.8.3" />
</p>

**菠萝蜜小说（BoluoMiNovel）** 是一款基于 **菠萝包轻小说** 设计的第三方 Android 阅读器。相比官方客户端，整体设计更偏向简洁、轻量和高性能，去除了开屏广告、推广模块与冗余视图；支持将菠萝包轻小说下载并导出到本地离线阅读，同时集成了基于 BYOK（自带 API Key）的 AI 续写与创作功能，可以在阅读时直接续写自己喜欢的小说或延伸平行剧情分支。

> **重要说明（本地下载与合规声明）**
>
> - **菠萝包轻小说下载到本地**：本软件最常用的核心功能之一是将菠萝包轻小说的小说章节批量下载到本地，支持离线阅读，并可将书籍或选定章节导出为 `TXT`、`Markdown` 或 `EPUB` 格式保存到本机设备，便于个人离线留存，或作为本地 AI 伴读与续写的参考上下文。
> - **独立第三方客户端声明**：本项目为个人独立开发的第三方客户端，不隶属于菠萝包官方。下载与导出功能仅读取公开免费章节以及当前登录账号本身已购/有权访问的章节，不提供任何绕过付费、代购或破解功能；本地下载内容仅供个人离线阅读与备份使用，请遵守原平台用户协议与版权规定，切勿用于传播或商业用途。

---

## 主要特点

- **简洁高效**：纯原生 Kotlin 与 Jetpack Compose 构建，界面结构精简，无广告与推送干扰，日常浏览、目录加载和翻页响应更流畅，内存与电量开销更低。
- **视觉与自适应排版**：支持液态玻璃渲染、OLED 纯黑暗夜模式以及 8 套全局主题强调色切换，深浅背景动态计算前景对比度；原生适配手机单栏与平板双栏布局。
- **BYOK 本地隐私模型接入**：所有大模型 API Key 与平台登录会话均通过 Android Keystore 在本机加密保存，请求直接发往用户配置的服务商或网关，不经过作者中继服务器。

---

## 核心功能

### 1. AI 续写与从零创作
- **小说直接续写与剧情分支**：可在任意章节（或全书最新章）末尾续写后续正文，保留原著叙事视角、人物语气与行文风格，支持平行剧情分支及 `[原]` / `[AI]` 章节来源标识。
- **文本清洗与润色微调**：流式输出阶段自动过滤推理模型的 `<think>`/`<thought>` 思考标签与多余章节标题头；支持按方向进行 AI 定向润色（支持撤销回上一版）、重新生成及断网断点续写。
- **双层大纲与防吃书检索（Hybrid RAG）**：支持编写主线总纲与分章细纲队列；通过本地 Room 长期章节记忆卡与段落级 BM25 + 可选向量重排，自动召回前文关联设定。
- **从零创作工坊**：提供「共创讨论」「AI 提案」「主题直写」三种模式，支持挂载参考资料（TXT / Markdown / EPUB / 笔记 / 书架摘录）、讨论选项多选勾选组合回复，以及透明的上下文长度查看与超窗早期讨论自动浓缩记忆。
- **智能伴读与划线即问**：支持「不剧透伴读」和「全书回忆」双模式，阅读时选中段落即可进行伏笔解析、情绪分析与人物心理梳理。
- **四协议接入与思考长度配置**：原生兼容 OpenAI Chat Completions、OpenAI Responses、Anthropic Messages 与 Google Gemini 四种协议；内置主流厂商预设及自定义接口支持，支持「大纲 / 续写 / 伴读 / 向量 / TTS」按场景分流，并可在模型配置页设置 5 档思考长度（默认 / 关闭 / 低 / 中 / 高）与自定义思考预算。

### 2. 菠萝包阅读、本地下载与漫画
- **菠萝包小说下载到本地**：支持按目录批量下载菠萝包轻小说章节至本地离线阅读（保留已缓存章节、AI 续写内容与本地阅读进度），并可将全书或选定章节导出为 `TXT`、`Markdown` 或 `EPUB` 文件保存到本机。
- **追更和批量下载**：书架分类栏右侧的下载菜单可打开追更中心、批量多选和下载队列。导出前可查看缺章并补下载，EPUB 支持打包可取得的插图。
- **短评与间贴**：登录菠萝包账号后，可在作品详情的「读者书评」里写短评和点赞，也可在阅读器的间贴面板发间贴、回复楼中楼和点赞。AI 回复建议可回填草稿，由读者确认发送。
- **菠萝包账号与发现页**：支持登录账号云书架与追更检测、分类与多标签组合筛选、作者作品集查看、段首间贴气泡与楼中楼完整回复查看、正文插图点击放大，以及基于独立公开接口的菠萝包漫画原生长图浏览。
- **本地阅读器**：支持仿真翻页、覆盖平滑翻页与上下滚动模式，支持字号、行距、边距、段距调整以及段落级精确阅读进度记录；支持导入本地 `TXT / Markdown / EPUB` 书籍至本机书架管理。

### 3. 后台听书与跨端同步
- **双引擎后台听书**：同时支持系统 TTS 语音引擎与 BYOK AI 语音合成模型，具备液态玻璃悬浮控制胶囊、定时关闭、通知栏媒体控制、后台自动切章退避重试以及 `PARTIAL_WAKE_LOCK` 保活机制。
- **可选跨端自动同步**：配套 `cloud/` 自托管 Go + SQLite 同步服务，支持 Google 或 Microsoft 个人账号登录，每个账号有独立云空间，可在账号页绑定另一种登录方式。登录后同步书架、阅读进度、AI 续写章节、大纲和加密的 API Key，密钥库解密密钥由同步服务托管。

---

## 技术栈

| 模块 | 实现 |
| --- | --- |
| 语言与 UI | Kotlin · Jetpack Compose · Material 3 Adaptive · Liquid Glass / Haze |
| 应用架构 | MVVM · Hilt · Kotlin Coroutines & Flow |
| 数据与检索 | Room Database（Schema v9）· DataStore · Android Keystore · 本地 BM25 + 向量混合检索 |
| 网络与模型协议 | Ktor · OkHttp SSE · OpenAI / Responses / Anthropic / Gemini 四协议适配 |
| 本地文件与云端 | TXT / Markdown / EPUB 解析与导出 · Go + SQLite 自托管同步服务端（`cloud/`） |
| 构建环境 | Android SDK 36 · `minSdk 26`（Android 8.0+） · JDK 17 |

---

## v1.8.3 更新

- 在书架下载菜单中打开「离线检查」，查看已下载、临时缓存、免费缺章与 VIP 缺章。没有本机目录时可先获取目录，确认后再补下载免费缺章。
- EPUB 导入保留混排段落和页眉中的章节标题。目录引用的章节文件缺失时会提示并取消导入。之前已漏掉的内容需要从原文件重新导入。
- 调整目录顺序后优先按章节身份恢复阅读，兼容旧版进度。修复下载队列重新启动后被过期任务暂停、创作项目在新设备上恢复失败的问题。

## 下载与构建

### 直接安装 APK
前往本仓库的 [**GitHub Releases**](https://github.com/Zuo-yan/BoluoMiNovel/releases) 下载最新 **`v1.8.3`** 正式签名版安装包。同签名覆盖安装会保留现有本地书籍、进度与配置。

### 本地源码构建

> 构建建议使用 **JDK 17 或 21**，在 Windows 下建议显式指定 `JAVA_HOME`。

```powershell
git clone https://github.com/Zuo-yan/BoluoMiNovel.git
cd BoluoMiNovel
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:assembleRelease
```

---

## 免责声明与许可证

本项目仅用于个人技术学习、阅读辅助与本机数据管理。使用者应遵守菠萝包轻小说及相关平台的用户协议与版权规定。项目不提供任何盗版内容、破解或付费绕过功能；当第三方接口或平台策略发生变化时，部分在线功能可能受影响。仓库代码按项目内现有许可证约定发布，第三方接口与平台内容不随本项目授权。
