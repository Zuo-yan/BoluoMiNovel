# 菠萝蜜小说火券购章评估

**结论**　现阶段适合查看余额、引导用户到官方菠萝包购买，回到本应用后按需刷新阅读权限。应用内扣券属于有条件可行。接入前需取得平台对第三方购章的明确支持，以及可以验证的报价、扣款和订单查询契约。

## 现有能力

| 环节 | 当前实现与证据 |
| --- | --- |
| 账号 | `SfApi` 建立菠萝包 App 会话并校验账户。`SfSessionRepository` 加密存储会话，签名请求直连菠萝包。现有代码处理客户端标识拒绝、会话失效、限流和安全验证。 [SfApi](../app/src/main/java/com/novelai/assistant/data/sf/SfApi.kt) · [SfSessionRepository](../app/src/main/java/com/novelai/assistant/data/sf/SfSessionRepository.kt) |
| 余额 | 钱包通过 `GET user/money` 读取火券、代券、VIP 等级和月票。`fireCoin` 目前只是火券字段的兼容候选，缺失字段最终回落为 `0`。因此不能把余额展示当作独立火币账本，也不能用它推算扣哪类券。 [SfApi](../app/src/main/java/com/novelai/assistant/data/sf/SfApi.kt) · [钱包界面](../app/src/main/java/com/novelai/assistant/ui/discover/SfHomeScreen.kt) |
| 目录和购后阅读 | 目录用 `isVip` 和价格字段标记付费章节。读付费正文时使用登录会话，正文解析会识别未购和试读。目录里的标价不足以确定当前账号的实际成交价。 [SfApi](../app/src/main/java/com/novelai/assistant/data/sf/SfApi.kt) · [SfProtocol](../app/src/main/java/com/novelai/assistant/data/sf/SfProtocol.kt) |
| 购章 | 项目源码没有单章订阅、批量订阅、扣款报价或购章订单查询实现。官方站点确认 VIP 章节可消费火券，另有活动区分充值火券和奖励代券。本次查阅的公开资料未找到第三方可用的购章契约、代券适用范围、优先级或回退规则。 [官方 VIP 章节消费说明](https://book.sfacg.com/Novel/632673/fans) · [官方活动钱包说明](https://pages.sfacg.com/h5/act/cardbattle6/) |

## 接入条件与风险

| 风险 | 接入所需证据或控制 |
| --- | --- |
| 券种误扣 | 平台报价应按章节返回拟扣火券和代券、折扣及总额。若产品承诺「仅用代券」，服务端必须能拒绝转扣火券。用户确认时显示章节和各券种费用，报价变化时重新确认。 |
| 重复扣款与超时 | 平台需支持幂等凭据或等效的订单唯一键，并提供订单查询。超时或断线时应先查交易结果和阅读权限，避免重发扣款。余额变化无法单独证明哪一笔订单成功。 |
| 批量部分成功 | 批量接口需明确顺序、总价、哪些章节已购及部分成功时的结果。先验证单章，再评估批量。 |
| 账号风控与协议变更 | 现有第三方会话已可能遇到签名、客户端标识和安全验证。能读取余额或已购正文无法据此推断有扣款权限。交易凭据与原始响应不能进入日志。 [菠萝包隐私条款](https://pages.sfacg.com/h5/app/about/novel/Privacy.html) |
| 平台条款 | 官方通行证条款要求遵守各单项服务规则，并限制未经同意的商业使用。上线之前应向平台确认第三方购章、订单争议与退款责任，以及购后内容的缓存和使用范围。 [SF 网络服务条款](https://passport.sfacg.com/licence.html) · [菠萝包技术支持](https://pages.sfacg.com/h5/app/about/novel/Support.html) |

最小可交付路径是「查看钱包 → 前往官方菠萝包购章 → 回到同一账号刷新权限 → 重开该章」。评估依据为当前源码与公开资料，未登录账户试扣，也未验证批量购买或实际券种优先级。
