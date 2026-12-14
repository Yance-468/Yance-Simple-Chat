# Yance Simple Chat Hub

Yance Simple Chat 的独立账号、好友与论坛服务器。纯 Python 标准库实现，监听 HTTP(S)，**不运行 Minecraft 服务端内核**。

## 运行

```powershell
python craftfriends_hub.py --host 0.0.0.0 --port 25888
```

- 脚本同目录有 `hub.crt` / `hub.key` 时自动启用 HTTPS；没有证书时回退到 HTTP（仅建议本机测试）。
- `--no-tls` 强制 HTTP；`--cert` / `--key` / `--data` 可指定证书、私钥和数据文件。
- 数据文件：`friends-data.json`；日志：`hub.log`；健康检查：`GET /health`。
- 客户端默认连接公开 Hub：`https://frp-shy.com:33558`。自建时请把客户端的 `hubUrl` 改到自己的 HTTPS 地址。

## TLS 证书

公网使用时请准备可匹配域名的证书，并把 SHA-256 指纹填到客户端配置的 `hubCertSha256`（去掉冒号）。例如：

```bash
openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 3650 \
  -keyout hub.key -out hub.crt -subj "/CN=Yance Simple Chat Hub" \
  -addext "subjectAltName=DNS:your.host.example,IP:127.0.0.1"
openssl x509 -in hub.crt -noout -fingerprint -sha256
```

自签证书不能用系统 CA 验证，所以客户端使用证书指纹固定（仍会校验 HTTPS 主机名）。不要把 `hub.key` 或 `friends-data.json` 提交到仓库。

## API 摘要

`POST /api/action`，JSON 请求。

- `register` / `login`：`me`、`password`、`uuid`；登录返回 `token`。
- 其他操作：都要带 `me`、`token`、`uuid`。
- 好友：`sync`、`add`、`accept`、`deny`、`cancel`、`remove`，需要 `friend`。
- 论坛：`forum_get` / `forum_post`，`channel` 为空或 `public` 是公共频道，`channel=<好友名>` 是好友私信；内容 1–400 字符。
- `sync` 可带 `dmAfter`（已看到的私信 id），响应里的 `messages` 是之后的新私信，`dmLastId` 是当前最大私信 id。客户端会把新的好友私信显示到游戏聊天栏。

安全与限制：

- 密码只保存 PBKDF2-HMAC-SHA256 加盐哈希；日志不记录密码或 token。
- 账号绑定首次注册时的 Minecraft UUID，登录与后续请求都会检查。
- 同一账号连续 5 次密码错误锁定 30 秒。每次登录会轮换 token。
- 好友上限 100、待确认请求上限 20，30 秒无心跳算离线。
- Hub 的 `forum` 历史全部保存在 `friends-data.json`，不自动删除；接口每次最多返回 50 条，客户端最多保留 50 条。
- Hub 是 HTTP(S) 服务，不是游戏协议服务器。请把 HTTPS 放在可信网络/隧道后面，不要把未加密端口直接暴露公网。
