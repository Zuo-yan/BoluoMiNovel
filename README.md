# 📱 菠萝蜜小说（BoluoMiNovel）

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%208.0%2B-green.svg?style=flat-square" alt="Platform" />
  <img src="https://img.shields.io/badge/Based%20on-菠萝包轻小说-pink.svg?style=flat-square" alt="菠萝包轻小说" />
  <img src="https://img.shields.io/badge/AI-BYOK%20续写%20%26%20伴读-purple.svg?style=flat-square" alt="AI BYOK" />
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose%20%2B%20Liquid%20Glass-blue.svg?style=flat-square" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/Latest-v1.3.0-success.svg?style=flat-square" alt="v1.3.0" />
</p>

**菠萝蜜小说（BoluoMiNovel）** 是一款基于 **菠萝包轻小说** 打造的第三方 Android 阅读器与 AI 创作伴读工具。相比传统厚重的阅读客户端，它**专注性能、简洁与高效**——零广告干扰、毫秒级局部刷新、内存占用更轻、滚动与翻页更跟手；同时深度内置了 **AI 续写与剧情分支系统**，让你在追更或遇到断更、意难平桥段时，直接用自己配置的模型密钥继续写出喜欢的后续剧情。

> 本项目为个人独立第三方客户端，不隶属于菠萝包官方。仅读取公开内容及当前登录账号自身有权访问的内容，不提供绕过付费、自动购买或破解服务。

---

## ✨ 为什么选择菠萝蜜小说？

### ⚡ 更简洁高效的阅读性能
- **纯原生 Compose 渲染**：基于 Kotlin + Jetpack Compose + Material 3 Adaptive 从底层构建，消除冗余动画包袱与开屏/弹窗广告，启动迅速、滑动顺滑省电。
- **液态玻璃 & OLED 纯黑视觉**：支持自适应硬件通透玻璃材质、纯黑省电暗夜模式与 **8 套全局主题强调色**自由切换，深浅背景动态计算文本高对比度；同时原生适配手机与平板双栏布局。
- **极简高效的阅读器引擎**：支持仿真/平滑/滚动翻页、字号与行距无级微调、章节与段内精确位置记忆，以及本地 `TXT / Markdown / EPUB` 一键导入与导出。

### ✍️ 直接用 AI 续写你喜欢的小说（BYOK 自带密钥）
- **一键无缝续写 & 平行剧情分支**：基于你正在阅读的任意章节（或全书最新章），保留原著人物声纹、叙事人称与行文节奏，直接续写出风格贴近的下一章，或对关键节点开启 What-if 平行剧情分支；内置 `[原]` / `[AI]` 章节溯源标记。
- **反套路清洗与精细润色**：实时过滤推理模型的 `<think>`/`<thought>` 思考块与多余章节标题头，内建去 AI 味法则；生成后支持 **AI 定向润色精修（可随时撤销回上一版）**、**一键重新生成** 以及 **断网断点无缝续接**。
- **双层大纲 + 本地混合 RAG 防吃书**：支持与 AI 讨论制定主线总纲和分章细纲队列；本地 Room + 段落级 BM25 与可选向量重排（Hybrid RAG）自动召回早期伏笔，并为长篇自动生成结构化章节记忆卡。
- **从零创作工坊**：提供「共创讨论」「AI 提案」「主题直写」三种模式，支持参考资料挂载（本地文档 / 笔记 / 书架摘录）、讨论选项多选勾选组合发送、透明上下文用量总览与超窗对话自动浓缩记忆。
- **智能伴读与划线即问**：支持「不剧透伴读」与「全书回忆」双模式，阅读时选中任意段落即可解析伏笔、剖析人物心理或生成社区风格吐槽。
- **四大协议 & 思考强度可控**：原生支持 **OpenAI Chat Completions**、**OpenAI Responses**、**Anthropic Messages** 与 **Google Gemini** 四种协议；覆盖 DeepSeek、Anthropic、OpenAI、Google、智谱 AI、阿里云百炼、月之暗面、xAI、腾讯混元及任意兼容中转站/本地服务；支持 **5 档模型思考长度/推理强度（默认/关闭/低/中/高）** 与场景分流（大纲/续写/伴读/向量/TTS）。

### 📚 完整菠萝包体验 · 听书 · 漫画 · 云同步
- **菠萝包账号与内容体系**：支持账号云书架同步与追更检测、分类多标签组合筛选、作者作品集、常驻段首间贴气泡与完整楼中楼回复、正文插图高清缩放查看。
- **菠萝包漫画专区**：独立公开接口浏览漫画分类、搜索与原生长图垂直无缝阅读，支持章末下滑连看。
- **双引擎后台听书**：支持系统语音与 BYOK 高拟真 AI 语音合成，配合液态玻璃全局悬浮胶囊、通知栏媒体控制、息屏定时停止、自动切章退避重试与唤醒锁保活，长时间息屏听书稳如磐石。
- **可选多端自动同步**：支持自托管轻量同步服务端（`cloud/`），通过 Google / Microsoft OAuth 登录，自动端到端加密同步 API Key、书架、AI 续写章节、大纲与阅读进度。

---

## 🔒 隐私与安全设计

- **BYOK（Bring Your Own Key）原则**：所有大模型 API Key 与菠萝包会话均由 **Android Keystore** 加密保存在本机，AI 请求从手机端直连你指定的服务商，无官方或第三方抽成中转服务器。
- **按需直连与风控保护**：对匿名浏览、账号请求与 VIP 章节采用分场景重试与限流保护，遇到风控响应立即停止并如实透出提示。

---

## 🛠️ 技术栈

| 模块 | 技术选型 |
| --- | --- |
| 开发语言 & UI | Kotlin 2.0+ · Jetpack Compose · Material 3 Adaptive · Liquid Glass / Haze |
| 应用架构 | MVVM / MVI · Hilt 依赖注入 · Kotlin Coroutines & Flow |
| 持久化与检索 | Room Database (Schema v9) · Preferences DataStore · Android Keystore · 本地 BM25 + 向量混合检索 |
| 网络与模型协议 | Ktor Client · OkHttp SSE · OpenAI / Responses / Anthropic / Gemini 四协议适配 |
| 本地格式与同步 | TXT / Markdown / EPUB 解析导出 · Go + SQLite 自托管云同步服务（`cloud/`） |
| 目标环境 | Android SDK 36 · `minSdk 26`（Android 8.0+） · JDK 17 |

---

## 📦 下载安装与源码构建

### 直接安装（推荐）
前往本仓库的 [**GitHub Releases**](https://github.com/Zuo-yan/BoluoMiNovel/releases) 页面下载最新 **`v1.3.0`** 正式签名版 APK 安装即可；覆盖安装新版本不会改变包名，现有本地书籍、进度与配置均会自动保留。

### 本地从源码构建

> 注意：请确保使用 **JDK 17** 编译（Windows 下建议显式指定 `JAVA_HOME`）。

```powershell
git clone https://github.com/Zuo-yan/BoluoMiNovel.git
cd BoluoMiNovel
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:assembleRelease
```

构建产物位于 `app\build\outputs\apk\release\` 目录。

---

## 🚀 上手指南

1. **配置 AI 模型**：前往「设置 → 模型与 API → 添加提供商」，选择厂商预设或自定义网关填写 API Key，选定模型与合适思考长度后点击「测试模型接口连接」。
2. **连接书源与导入**：在「菠萝包」页面浏览/登录书架，或在「书架」中导入本地 `TXT / Markdown / EPUB` 书籍。
3. **沉浸阅读 & 间贴**：打开任意书籍开读，点击段落气泡即可查看间贴和楼中楼吐槽；长按选段可唤出伴读解析或开启听书。
4. **AI 续写 & 从零创作**：
   - 阅读时通过底部工具栏进入「AI 续写工作台」，点选快速续写或结合长期大纲生成下一章；
   - 切换「AI 助手 → 从零创作」，支持多选组合回复 AI 提问、自由构思开篇并一键入书架开启连载。

---

## ⚖️ 免责声明与许可证

本项目仅用于个人技术学习、阅读体验增强与本地数据管理。请遵守菠萝包轻小说及相关平台的用户协议与版权法规。项目不提供任何盗版资源、破解或付费绕过功能；当第三方接口或规则变更时，部分在线功能可能随上游变动受限。仓库源码按现有许可证约定发布，第三方接口与平台内容不随本项目授权。
