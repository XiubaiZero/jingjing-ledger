# 路线 A 运维 · v0.2.1

主容器只映射 80、443。接收器仅监听容器内 127.0.0.1:18641。先在本地准备所需镜像和 acme.sh，重建命令不拉取镜像。将本目录部署为 /root/dafeiyu/ledger-nginx-ip，配套 scripts 目录部署为 /root/dafeiyu/ledger-scripts，保留原证书、配置和数据库。所有脚本默认预演。

## 初装与续签

在服务器维护窗口由站点管理员设置 PUBLIC_IP 为证书对应的公网 IPv4。首次部署用 `bash cert_renew_ip.sh --execute --bootstrap` 引导 80 端口验证，再切换完整模板。续签定时任务更新为 `bash cert_renew_ip.sh --execute`，到期检查用 `bash check_cert_expiry.sh --execute`。旧定时任务省略 --execute 时只会打印预演。

## 每日维护片段

将以下调用放在原每日 05:00 主容器维护命令成功之后，替换原 Sidecar 操作。确保定时任务导出 PUBLIC_IP，并按需导出 TS_ENABLED=1。仅在路线 A 与 Tailscale 同时启用时设该标志。

```bash
bash /root/dafeiyu/ledger-nginx-ip/auto-restart.sh --execute
```

也可独立执行 `bash /root/dafeiyu/ledger-scripts/repair_route_a.sh --execute`。等待接收器未授权请求返回 401，最多 60 秒。脚本用当前 AstrBot 完整 ID 渲染网络模式，再执行 `docker compose -f "$ROUTE_A_COMPOSE" up -d --force-recreate --pull never`。开启 Tailscale 时也重建其独立项目。curl 直连回环 443 并以公网 IP 校验证书和 Host，必须收到 401。失败时保留证书与数据库。

运行 `bash /root/dafeiyu/ledger-scripts/verify_v021_health.sh --execute` 检查接收器、宿主端口、Sidecar 状态与内存、证书与 Serve、数据库文件权限、网络模式。可指定 LEDGER_ROUTE=a、tailscale 或 both。主容器 ID 必须与网络模式中 container: 后的完整 ID 一致，名称或 ID 前缀不通过。请同时更新 compose.yaml。仅 Tailscale 场景先导出 ASTRBOT_ID=$(docker inspect -f '{{.Id}}' dafeiyu-video-astrbot-1)，在其独立目录执行 `docker compose up -d --force-recreate --pull never`。

本机 401 只能证明回环链路可用。外部仍不可达时检查安全组、宿主防火墙、映射与手机网络。回退先预演 `bash /root/dafeiyu/ledger-scripts/rollback_4g.sh`，需要停用时才加 --execute。独立项目不可与主容器共用 Compose 文件。
