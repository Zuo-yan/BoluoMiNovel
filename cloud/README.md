# 菠萝蜜云同步

Android 1.4.0 支持多账号云同步。Google 或 Microsoft 个人账号首次登录可建立独立云空间。登录后可在账号页绑定另一种身份，两种身份访问同一份数据，已属于其他云空间的身份无法绑定。

同一次 Android 安装保留本机数据，并记住使用过的云账号。退出后可以用原账号的任一已绑定身份重新登录。自 Android 1.4.1 起，可从退出后的账号页切换到其他云账号。登录新账号后，先查看合并预览，再确认同步书架、阅读进度等数据。模型配置和 API Key 需要单独确认。多个独立账号也可使用不同设备或 Android 用户资料。

## 本地验证

```sh
go test ./...
NOVEL_ORIGIN=https://novel-sync.zuoyan.shop NOVEL_LISTEN=127.0.0.1:8080 go run .
curl --fail http://127.0.0.1:8080/live
```

留空两个 OAuth 客户端的配置可运行健康检查。登录会提示提供商不可用。

## 美国服务器启用步骤

1. 为 Google 注册 Web OAuth 客户端并添加 `https://novel-sync.zuoyan.shop/oauth/google/callback`。为 Microsoft 注册仅允许个人账号的 Web 应用，添加 `https://novel-sync.zuoyan.shop/oauth/microsoft/callback` 和委托权限 `User.Read`。两个客户端密钥均保存在服务器。
2. 在独立目录复制本目录的服务端文件。用 `.env.example` 建立仅部署用户可读的 `.env`，填入 OAuth 配置。完成迁移和两账号验收后，将 `NOVEL_PUBLIC_SIGNUP` 设为 `true` 开放新用户登录。将发行 APK 的 `apksigner verify --print-certs` SHA-256 摘要按冒号分隔字节填写到 `NOVEL_ANDROID_CERTIFICATES`。发行链在旧 Android 上使用的证书也需登记。
3. 启动独立 Compose 服务。为 `novel-sync.zuoyan.shop` 添加指向美国服务器的 DNS 记录，在现有 Caddy 配置中增加独立站点块，保留其余站点。

```caddy
novel-sync.zuoyan.shop {
    log_skip
    reverse_proxy boluomi-sync:8080
}
```

完成 Caddy 配置校验后再重载。该站点保留无查询参数的健康检查，并避免记录 OAuth 回调和 App Link 的查询字符串。

4. 检查 `/live`、`/.well-known/assetlinks.json` 和 Android 域名验证状态。`/v1/me` 返回当前账号 ID 和已绑定的个人资料，`/v1/avatar?provider=...` 与 `/v1/vault/key` 仅返回当前账号的数据。核对既有 New API 入口。
5. 新增接口与安全能力：
   - `POST /v1/auth/unlink`：在事务中解绑 `google` 或 `microsoft`（至少保留 1 个身份，否则返回 `409 {"error":"last_identity"}`），清理对应 `session` 后返回最新 `profile`。
   - `/v1/auth/result`：失败时返回结构化错误码（`unsupported_tenant`、`identity_already_linked`、`account_mismatch`、`registration_closed`、`client_update_required`、`oauth_failed`）。
   - `POST /v1/feedback` 支持匿名或带 Bearer 会话提交用户反馈。服务端先写入 SQLite `feedback` 表，再通过 Resend HTTP API（`NOVEL_RESEND_API_KEY`、`NOVEL_FEEDBACK_FROM`）或标准 SMTP（465 SSL / 587 STARTTLS）转发至 `NOVEL_FEEDBACK_TO`。未配置发件凭据时，服务端保留反馈并返回 `200 {"id":"...","delivered":false}`。当前数据库 schema 版本为 5。
   - `/v1/auth/start` 与 `/v1/feedback` 均启用按真实客户端 IP 的内存滑动窗口限流。
6. 在隔离环境使用两个账号、虚构书籍和测试 API Key 验证独立注册、跨账号绑定被拒、解绑身份、两种身份登录同一空间、书架与进度双向同步、密钥隔离、离线编辑、草稿冲突和删除。

## 从单账号升级

先备份 SQLite，再在私有副本运行新版本。启动时会在一个事务中把已有 Google、Microsoft 身份、会话、同步记录、游标、操作去重记录和密钥库迁入同一个原有账号，无需重新绑定。已安装的旧版仍能访问该原有账号，新账号需要 Android 1.4.0 或更新版本。

生产迁移时停止旧实例的写入，保留原数据卷，用最终一致快照启动新版本。验证身份数量和数据完整性后再开放注册。如果开放后已有新写入，旧卷仅用于灾难恢复，切回时需要先保全新卷及其新写入。

## 备份与恢复

数据库使用 WAL。服务每天生成一致的 SQLite 副本，保留最近七份。备份位于数据卷的 `backups` 中。备份含阅读与创作记录，导出时按私有数据处理。

恢复时先停止云同步容器，另行保存原数据卷。把选定的备份还原到新数据卷，用独立服务验证健康、身份和记录后再切换。恢复旧快照可能使设备游标领先于服务器。遇到 HTTP 409 时保留设备上的本地数据和待同步修改，恢复或合并后再启用同步。
