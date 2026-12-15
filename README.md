# Yance Simple Chat

**Minecraft Java 1.21.1 · NeoForge 21.1.x**

Yance Simple Chat 是一个纯客户端好友与论坛模组：主界面右上角有“好友”和“论坛”按钮，按 **O** 打开好友。好友、注册账号、公共频道和好友私信由独立的 **Yance Simple Chat Hub**（Python HTTPS 服务，不是 Minecraft 服务端）管理。

> 内部 modId 仍为 `craftfriends`，所以配置文件继续叫 `config/craftfriends-client.properties`；显示名已经是 **Yance Simple Chat**。不影响现有账号、好友和论坛数据。

## 功能

- **好友**：添加/接受/拒绝/取消/删除好友、在线状态和 Minecraft 皮肤头像
- **注册/登录**：每个玩家都必须先注册才能使用好友和论坛；账号名就是当前 Minecraft 玩家名，密码 6–64 位
- **论坛**：公共频道 + 好友私信；点公共频道里的发言人名字可直接申请好友
- **头像快捷私聊**：在好友界面点击好友头像，直接打开和该好友的私信
- **聊天栏通知**：登录后新收到的好友私信会在游戏聊天栏显示为 `【好友私信】玩家名：内容`
- **消息限制**：每个客户端最多保留最近 50 条消息；Hub 保存全部历史，不自动删除
- 密码用 PBKDF2-HMAC-SHA256 加盐哈希保存；账号绑定 Minecraft UUID；连续 5 次密码错误锁定 30 秒
- **E2EE 端到端加密（1.1.0 新增）**：公共频道和好友私信全部在客户端加密后才发给 Hub，Hub 只存密文

## 下载与安装

1. 使用 **Minecraft 1.21.1 + NeoForge 21.1.x** 客户端。
2. 下载 [YanceSimpleChat-1.1.0-neoforge-1.21.1.jar](dist/YanceSimpleChat-1.1.0-neoforge-1.21.1.jar)（或到 [Releases](https://github.com/Yance-468/Yance-Simple-Chat/releases/latest) 下载）。
3. 把 jar 放进客户端的 `mods` 文件夹。
4. 启动游戏，点击主界面右上角“好友”或“论坛”。
5. 第一次使用会进入注册界面：输入密码和确认密码，点“注册并进入”。

客户端默认连接公开 Hub：`https://frp-shy.com:33558`。

## 配置

`config/craftfriends-client.properties`：

```properties
hubUrl=https://frp-shy.com:33558
hubCertSha256=A65ED9D9BD46B4BAAFD468B3AD66A12A0D9B592F5B1EC7AAF10739C5AC84C00D
# 登录成功后客户端自动写入，不要分享
# token=...
```

- Hub 使用自签 TLS 证书。客户端用 `hubCertSha256` 固定证书 SHA-256 指纹，并照常校验主机名，不是关闭证书验证。
- 删除 `token=` 行等于退出登录。
- 如果自建 Hub，请把 `hubUrl` 和证书指纹改成自己的。
- 默认 Hub 是公开服务器，请不要在上面发隐私内容。

## E2EE 端到端加密

从 1.1.0 开始，公共频道与好友私信在客户端加密后才发送，Hub 和网络中间人都看不到明文。

- **身份密钥**：每个客户端首次使用时会生成 X25519 密钥对，存放在 `config/craftfriends-e2ee.key`（**私钥只在本机，不要分享/上传**）。公钥会在登录/同步时自动上报 Hub。
- **好友私信**：双方用 X25519 共享密钥派生的会话密钥做 AES-256-GCM 加密；发送者和接收者都能解密，Hub 不能。
- **公共频道**：发送者随机生成内容密钥（AES-256-GCM）加密正文，再分别用每个已上报公钥的用户的 X25519 共享密钥把内容密钥包裹起来；只有对应私钥的持有者能解开。
- **向后兼容**：没有 `E2EE1:` 前缀的历史消息按普通文本显示；旧版客户端（没有 E2EE）会看到 `🔒 已加密消息（无法解密）`，请双方都更新到 1.1.0+。
- **新用户/没公钥的用户**：旧版客户端没有公钥，私信发不出去（会提示 `E2EE 加密失败`）；对方更新并登录一次后即可加密私信。
- Hub 新增保存每个用户的公钥（`pubkeys` 字段随快照返回），并允许 `E2EE1:` 开头的密文最长 20000 字符（普通消息仍限制 400 字）。
- 自建 Hub 需要同步更新 `hub/craftfriends_hub.py`（1.1.0 版的脚本）。

## 自建 Hub（可选）

仓库的 [`hub/craftfriends_hub.py`](hub/craftfriends_hub.py) 是零第三方依赖的 Python HTTPS 服务，提供注册/登录、好友、公共论坛和好友私信。它**不运行 Minecraft 服务端内核**。

```powershell
python hub/craftfriends_hub.py --host 0.0.0.0 --port 25888
```

详细说明见 [hub/README.md](hub/README.md)。

## 从源码构建

Windows + JDK 21：

```powershell
.\build.ps1
```

脚本参数可以指定 `-NeoForgeHome`、`-Jdk`、`-ClientJar`；默认值对应作者的本地目录布局。产物在 `build/libs/` 并复制到 `dist/`。

## 目录

```
src/main/java/dev/craftfriends/   客户端模组 Java 源码
src/main/resources/              mods.toml、语言文件、图标
hub/                             可自建的 Python HTTPS Hub
dist/                            模组 jar 和发布包
build.ps1                        离线构建脚本
```

## 许可

MIT。见 [LICENSE](LICENSE)。
