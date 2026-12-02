# 菡萝蜜小说 Rust Android 客户端

这是原 Kotlin + Jetpack Compose 客户端的 Rust 重写。应用代码在 `crates/` 里，打出来的包名仍是 `com.novelai.assistant`，minSdk 26。`cloud/` 的 Go 同步服务不在这次重写里，协议按现有服务端实现。

本目录是这个分支要构建的应用。仓库根上的 Kotlin 工程还在，方便对照，不参与这条构建。

## 工具链

在本环境里实际编过的版本：

| 组件 | 版本 |
| --- | --- |
| rustc | 1.100.1（stable，2026-11-25） |
| Android NDK | 26.3.11579264 |
| Android SDK 平台 | android-34 |
| build-tools | 34.0.0 |
| minSdk / targetSdk | 26 / 34 |

Kotlin 工程的 targetSdk 是 36。这里用 34，是因为本环境只装了 android-34。minSdk 仍是 26。

NDK 和 SDK 放在 `$HOME/android-sdk`。链接脚本也认 `ANDROID_NDK_HOME` 和 `ANDROID_NDK_ROOT`。

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
export ANDROID_NDK_HOME="$HOME/android-sdk/ndk/26.3.11579264"
export ANDROID_SDK_ROOT="$HOME/android-sdk"
cd rust-android
cargo test --workspace
cargo build -p boluomi-android --lib --target aarch64-linux-android
./scripts/assemble-apk.sh
```

`assemble-apk.sh` 用 build-tools 里的 `aapt`、`zipalign`、`apksigner` 打出 `boluomi-debug.apk`。签名是脚本当场生成的 debug 证书，不入库。本环境已经用这条路径打出并 `apksigner verify` 通过一份 arm64 调试包：包名 `com.novelai.assistant`，`versionName` 1.4.0，`minSdk` 26，`targetSdk` 34，`native-code` arm64-v8a，`android:hasCode=false`。

armeabi-v7a 和 x86_64 的链接器已经写在 `.cargo/config.toml`，本环境只把 arm64 库打进了 APK。

宿主上还可以跑一帧预览，不需要设备：

```sh
cargo run -p boluomi-android
```

它在当前目录写下 `boluomi-shelf.ppm` 和 `boluomi-reader.ppm`。

## 选用的栈

没有用 wgpu、egui 或 Slint。界面是一块软件帧缓冲，用 `ab_glyph` 画字。CJK 用随包的 Droid Sans Fallback，拉丁字母、数字和 ASCII 标点用随包的 Roboto，因为 Fallback 字库不含这些字形。这样宿主测试不需要 GPU，Android 侧也不需要一套 C 图形栈。

Android 壳是 `android-activity` 0.6 的 NativeActivity，库类型是 `cdylib`。网络走 JNI 调用 `java.net.HttpURLConnection`，密钥走 Android Keystore 的 `AES/GCM/NoPadding`。没有引入 `ring` 或 `rustls`，交叉编译不必再带一套 C TLS。

本地书架是内存里的 JSON 模型，不是 Room schema v9，不能直接打开旧版数据库文件。

## 非 Rust 文件

没有 Kotlin 或 Java 源文件。

| 文件 | 为什么留着 |
| --- | --- |
| `apk/AndroidManifest.xml` | `aapt` 必须有清单才能声明 NativeActivity、权限、包名和 minSdk。`hasCode=false`，没有 Java 类。 |
| `scripts/*-android-clang.sh` | rustc 调用 NDK clang 的链接包装，不是应用逻辑。 |
| `scripts/assemble-apk.sh` | 把 cdylib、资源和清单打成 APK。 |
| `assets/fonts/DroidSansFallbackFull.ttf`、`Roboto-Regular.ttf` | 软件渲染没有系统字体 API。两套字体都是 Apache-2.0，说明在旁边的 `NOTICE.txt`。 |
| `assets/sf-map.json` | 原客户端已有的公开正文替换表，数据而不是代码。 |
| `.cargo/config.toml` | 三个 Android 目标的链接器路径。 |

`crates/boluomi-android/Cargo.toml` 里还留着 cargo-apk 的包元数据，作为另一条打包入口。本环境验证过的是上面的 aapt 脚本，没有安装 cargo-apk。

## 和现有 Go 同步服务的关系

`cloud/` 没有改。客户端仍使用：

- 源站 `https://novel-sync.zuoyan.shop`
- `POST /v1/auth/start`、`POST /v1/auth/exchange`、`GET /v1/me`、`GET /v1/vault/key`、`GET|POST /v1/sync`
- `Authorization: Bearer` 和 `X-Boluomi-Account-Scope: 1`
- 同步记录的 `op`、`key`、`revision`、`stamp`、`value`，以及书籍、章节、大纲、进度的字段名

进度百分比仍是 `(章节序号 + 段落下标 / 段落数) / 章节数 × 100`。保险库 v2 不写 `salt` 和 `wrappedKey`。Go 的校验把 `salt` 当成字符串、把 `wrappedKey` 当成指针；Kotlin 序列化默认会写出这两个 null，服务端有可能拒绝。Rust 侧省略这两个字段，是为了让 v2 记录能被现有服务端收下。这一点没有在服务端上实测过往返。

安装这个 APK 会替换同一包名的 Kotlin 应用。`assetlinks.json` 没有改。

## 已经移植并有测试的部分

`cargo test --workspace` 覆盖核心库和应用库：

- TXT / Markdown / EPUB 的导入和导出。TXT 章节标题少于 3 处时按 12000 字回退。编码只认 BOM、UTF-16、严格 UTF-8 和 GB18030。
- 段落级进度、仿真翻页、覆盖翻页、上下滚动的提交，以及手机单栏 / 平板导航轨的宽度分界。
- 四种模型协议、思考长度、SSE 思考标签清理、旧 Anthropic 配置迁移。
- BM25 与可选向量重排，剧透章节截止。
- 大纲节拍拆分。
- 续写、润色、伴读、创作标签解析和参考资料预算。
- 公开接口签名、未购买章节拒绝、楼中楼回复、漫画图片域名白名单。
- 同步变更校验、保险库 v2、与 Kotlin 投影一致的 JSON 字段。
- 设备侧密钥封存后，明文 key 不出现在请求 URL 里。
- 一帧中文界面，平板使用侧栏而不是底栏。

公开接口只读取公开内容和已登录账号有权阅读的正文。未购买、试读或空正文会拒绝，不会补一条绕过路径。

## 这一轮没有忠实补齐的部分

- 画面不是 Compose，也不是 Haze 模糊。玻璃只是强调色 8% 的叠层。没有启动器图标。
- 三种翻页在状态机里都会换页，没有卷页网格动画。
- 系统 TTS、通知栏媒体控件、前台服务和 WakeLock 只声明了权限并保留队列状态机，没有绑定 `TextToSpeech` 或 MediaSession。
- 厂商预设只有 DeepSeek、Anthropic、OpenAI、Google、Moonshot、xAI 和自定义。智谱、阿里云百炼、腾讯混元、SiliconFlow 的完整预设没有搬过来。
- Shift-JIS、Big5 等额外编码探测没有移植。
- 作者作品集的 HTML 解析没有移植。漫画目录的 HTML 解析没有移植；公开 JSON 和图片域名白名单在。
- 网络层读完整个响应再交给界面，画面不会逐 token 重绘。缓冲下来的 SSE 会先按协议解码，再写入续写章节或伴读会话。
- 点击坐标已经接到界面命中。账号、搜索词和提示词还没有接到 Android 输入法，这些动作目前由应用模型的方法直接构造请求。
- 进度键是 `progress/{bookId}`。章节键是稳定的 `chapter/{id}`，同一章重复同步不会另起一条记录。原文章节 `file:` 哈希在核心库里。
- 创作提示词按行为移植，长文案比 Kotlin 短。
