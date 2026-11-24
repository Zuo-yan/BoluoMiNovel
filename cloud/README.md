# 菠萝蜜云同步

Android 1.0.0 使用 `https://novel-sync.zuoyan.shop`。服务端保存一个授权账号，两种登录方式可以绑定到该账号。App 仍可离线使用。

## 本地验证

```sh
go test ./...
NOVEL_ORIGIN=https://novel-sync.zuoyan.shop NOVEL_LISTEN=127.0.0.1:8080 go run .
curl --fail http://127.0.0.1:8080/live
```

留空两个 OAuth 客户端的配置可运行健康检查。登录会提示提供商不可用。

## 美国服务器启用步骤

1. 为 Google 注册 Web OAuth 客户端并添加 `https://novel-sync.zuoyan.shop/oauth/google/callback`。为 Microsoft 注册仅允许个人账号的 Web 应用，添加 `https://novel-sync.zuoyan.shop/oauth/microsoft/callback` 和委托权限 `User.Read`。两个客户端密钥均保存在服务器。
2. 在独立目录复制本目录的服务端文件。用 `.env.example` 建立仅部署用户可读的 `.env`，填入 OAuth 配置，并用 `NOVEL_OWNER_GOOGLE_EMAIL` 指定唯一具备首次绑定资格的 Gmail 地址。将实际发行 APK 的 `apksigner verify --print-certs` SHA-256 摘要按冒号分隔字节填写到 `NOVEL_ANDROID_CERTIFICATES`。发行链在旧 Android 上使用的证书也需登记。
3. 启动独立 Compose 服务。为 `novel-sync.zuoyan.shop` 添加指向美国服务器的 DNS 记录，在现有 Caddy 配置中增加独立站点块，保留其余站点。

```caddy
novel-sync.zuoyan.shop {
    log_skip
    reverse_proxy boluomi-sync:8080
}
```

完成 Caddy 配置校验后再重载。该站点保留无查询参数的健康检查，并避免记录 OAuth 回调和 App Link 的查询字符串。

4. 检查 `/live`、`/.well-known/assetlinks.json` 和 Android 域名验证状态。使用指定 Gmail 的 Google 账号建立云书架，再到 App 账号页绑定 Microsoft。两种方式之后均可直接登录，且 `/v1/me` 返回 `profiles` 列表、`/v1/avatar?provider=...` 支持自由切换个人资料、`/v1/vault/key` 为免口令自动同步 API Key 密钥库提供服务端保护的账号密钥。核对既有 New API 入口。
5. 两台验证设备使用虚构书籍和测试 API Key 验证首次合并、离线编辑、草稿冲突、删除及解锁。确认容器在 128 MiB 限额内运行后再覆盖更新主力设备。

## 备份与恢复

数据库使用 WAL。服务每天生成一致的 SQLite 副本，保留最近七份。备份位于数据卷的 `backups` 中。备份含阅读与创作记录，导出时按私有数据处理。

恢复时先停止云同步容器，另行保存原数据卷。把选定的备份还原到新数据卷，用独立服务验证健康、身份和记录后再切换。恢复旧快照可能使设备游标领先于服务器。遇到 HTTP 409 时保留设备上的本地数据和待同步修改，恢复或合并后再启用同步。
