# 鲸鲸记账房 AstrBot 插件 v0.2.2

面向单主人、单手机账本的**只读脱敏同步接收器 + 主人私聊查账 + 可选异步同步提醒 + 防重个人资金日报**插件（兼容 AstrBot `>=4.29.3,<5` 与 `aiocqhttp` 适配器，默认关闭）。

> **核心定位**：手机 SQLite 是唯一主账本，关闭同步时手机 100% 独立可用；服务端仅维护字段白名单脱敏只读副本，财务数据绝不进入通用大模型。

---

## 数据流向与权限边界一览表

| 维度 | 本插件（v0.2.2）承诺边界 |
|---|---|
| **主账本归属** | 手机本地 SQLite 为唯一主账本；QQ 端仅只读查账，**不支持通过聊天记账、改账、撤销或删除** |
| **大模型隔离** | **零 `@filter.llm_tool`**；命中 `/记账` 指令由纯 Python 整数分引擎确定性计算并中止事件流，财务数据不进通用 LLM |
| **脱敏字段白名单** | 仅接收：`amount_fen`（整数分）、`currency`（CNY）、`transaction_date`、`platform`、`kind`、`category`（分类号）、`status`（confirmed）、`parent`（退款原单引用） |
| **明确拒收字段** | 服务端严格校验白名单，**拒收并永不存储**：备注、商户姓名、订单号、原始截图、客户端指定收件人 |
| **网络与监听边界** | 同步接收器默认关闭；开启后**仅监听 `127.0.0.1`**（默认 `18641`，`reuse_address=True`），`/v1/pair` 按来源 IP 分桶失败限流（60s 内 6 次失败 429，桶上限 256） |
| **QQ 访问控制（Fail-Closed）** | `OwnerPrivate` 前置守卫：`owner_id` 留空默认**全静默拒绝**；仅允许主人 QQ 经 `aiocqhttp` 私聊触发；群聊/非主人/其他平台/不匹配会话均 **0 响应、0 泄露** |
| **异步同步提醒（4G 新增）** | `notify.on_sync_success` **默认关闭**；开启后仅在首次新提交事件（排除幂等重放）异步合并推送脱敏私聊提醒（默认防抖窗口 3 秒），**绝不阻塞 HTTP 200 回执** |
| **日报防重与调度互斥** | 先占位再发送（`pending / sent / failed / uncertain`）；`uncertain` 绝不自动二次重发；`disabled` / `standalone`（默认 `00:07`）/ `external_hook` 三选一互斥 |

---

## 一、开源三场景自部署接入推荐表（4G 路线 A 升级）

| 部署场景 | 推荐 HTTPS 接入方案 | 配套模板（`jingjing-ledger-0.2.2-deploy-kit.zip`） | 核心特点 |
|---|---|---|---|
| **云服务器（无备案域名 · 主推）** | **路线 A · Let's Encrypt 公网 IP 证书（`shortlived`）+ 加固 Nginx Sidecar** | `deploy/nginx-ip-sidecar/` | 手机零 VPN、免域名、免 ICP 备案、国内外直连；Nginx ~5–10 MB + `cert_renew_ip.sh --execute --bootstrap` 一键解决首次 80/443 签发并自动切换完整 HTTPS，日常 `--days 3` 零停机续签；另附仅开 443 的 `Caddyfile.shortlived.example` |
| **本地部署（家庭电脑 / NAS / 无公网 IP · 推荐）** | **Tailscale Serve Sidecar**（仅 Tailnet 私网 HTTPS） | `deploy/tailscale-sidecar/` | 0 公网端口暴露、免公网 IP、`TS_USERSPACE=true` 零内核特权、`--accept-dns=false`、`mem_limit: 128m` |
| **云服务器（已有备案域名 · 进阶）** | **加固 Nginx + 域名 DNS-01** | `deploy/nginx-sidecar/` | 全程不开 80 端口 + `ssl_reject_handshake on;` 隐藏证书 |

---

## 二、安装、配置与指令一览

1. 导入 `astrbot_plugin_jingjing_ledger-v0.2.2.zip`（含顶层目录 `astrbot_plugin_jingjing_ledger/`），兼容 4D/4E/4F/4G 旧配置与既有 `ledger.sqlite`。
2. 配置分组：
   - `receiver`：`enabled`（默认 `false`）、`port`（默认 `18641`）；
   - `owner`：`owner_id`（默认 `""`）、`target_umo`（默认 `""`，由主人私聊 `/记账 状态` 自动绑定）；
   - `report`：`mode`（默认 `disabled`）、`timezone`（`Asia/Shanghai`）、`push_time`（默认 `00:07`）、`catchup_enabled`（`true`）；
   - `notify`（4G 新增）：`on_sync_success`（默认 `false`）、`batch_window_seconds`（默认 `3`，范围 `1–15`）。
3. 主人私聊只读指令：`/记账 今日｜昨日｜本周｜本月｜明细 [YYYY-MM-DD] [页码]｜分类 [范围]｜补报 YYYY-MM-DD｜状态｜帮助`。
4. 配对与吊销：`python3 service.py pair <DATA_DIR>` / `python3 service.py revoke <DATA_DIR>`；在线一致性备份使用 `backup_ledger.py`。
