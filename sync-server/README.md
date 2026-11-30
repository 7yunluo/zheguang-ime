# 晢珖云端词库同步服务

给晢珖输入法用的零知识端到端加密词库同步后端（纯 Python 标准库 + SQLite，零第三方依赖）。服务端只存客户端加密后的同步包与少量元数据，拿不到同步密码，也拿不到明文词库或剪贴板内容。

## 数据与加密口径

- 客户端用同步密码经 PBKDF2-HMAC-SHA256（310,000 次）派生两把钥匙：`auth_key` 只用于登录，`encryption_key` 只留在设备上加密同步包。
- 服务端只保存 `auth_key` 的 scrypt 哈希与随机盐，不保存密码、`auth_key` 或 `encryption_key`。
- 每个同步包都是 AES-256-GCM 密文，备份名也用同一把数据钥匙加密后上传；服务端只看到大小、时间和不透明字节。
- 忘记密码就解不开已有备份，这是零知识设计的代价，客户端设置页会明确提示。

## 快速部署

> [!IMPORTANT]
> 移动端与桌面端客户端对**公网地址强制要求 HTTPS**（仅 `localhost` / 局域网私有网段允许明文 HTTP）。公网部署请在服务端前放置支持 HTTPS 的反向代理（如 Caddy 或 Nginx）。

### 方式一：Docker Compose（推荐）

默认 [`compose.yaml`](compose.yaml) 将服务监听在本机回环地址 `127.0.0.1:8787`，数据持久化到 `./data`：

```bash
cd sync-server
docker compose up -d --build
curl -fsS http://127.0.0.1:8787/health
```

### 方式二：systemd（直接用系统 Python 3）

```bash
useradd --system --no-create-home --shell /usr/sbin/nologin zheguang-sync
mkdir -p /opt/zheguang-sync /var/lib/zheguang-sync
cp server.py /opt/zheguang-sync/
chown -R zheguang-sync:zheguang-sync /opt/zheguang-sync /var/lib/zheguang-sync
```

创建 `/etc/systemd/system/zheguang-sync.service`：

```ini
[Unit]
Description=ZheGuang E2EE Sync Server
After=network.target

[Service]
Type=simple
User=zheguang-sync
WorkingDirectory=/opt/zheguang-sync
Environment=ZG_SYNC_HOST=127.0.0.1
Environment=ZG_SYNC_PORT=8787
Environment=ZG_SYNC_DATA=/var/lib/zheguang-sync
Environment=ZG_SYNC_TRUST_PROXY=1
ExecStart=/usr/bin/python3 /opt/zheguang-sync/server.py
Restart=on-failure

[Install]
WantedBy=multi-user.target
```

启动并验证：

```bash
systemctl daemon-reload
systemctl enable --now zheguang-sync
curl -fsS http://127.0.0.1:8787/health
```

### HTTPS 反向代理示例

**Caddy**（自动申请与续期证书）：

```caddyfile
sync.example.com {
    reverse_proxy 127.0.0.1:8787
}
```

若挂在子路径下（如 `https://example.com/zheguang-sync`），可在反代层剥离前缀，或在服务端设置 `ZG_SYNC_BASE_PATH=zheguang-sync`：

**Nginx**：

```nginx
location /zheguang-sync/ {
    proxy_pass http://127.0.0.1:8787/;
    proxy_http_version 1.1;
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    client_max_body_size 64m;
    proxy_read_timeout 120s;
}
```

部署完成后，在客户端「同步 → 自建云同步 → 服务器地址」填入 `https://sync.example.com`（或带子路径的地址）即可注册登录。

## 环境变量

| 变量 | 默认 | 说明 |
|---|---|---|
| `ZG_SYNC_HOST` | `0.0.0.0` | 监听地址（生产环境建议设为 `127.0.0.1` 仅允许本机反代访问） |
| `ZG_SYNC_PORT` | `8787` | 监听端口 |
| `ZG_SYNC_DATA` | `./data` | 数据目录（包含 SQLite 数据库与 `users/` 密文分片） |
| `ZG_SYNC_MAX_BACKUP_BYTES` | `67108864` | 单个同步包上限（64 MB） |
| `ZG_SYNC_MAX_MANUAL_BACKUPS` | `100` | 每个账号的手动备份数量上限 |
| `ZG_SYNC_MAX_TOTAL_BYTES` | `2147483648` | 每个账号的密文总空间上限（2 GB） |
| `ZG_SYNC_TOKEN_TTL` | `604800` | 登录 token 有效期（秒） |
| `ZG_SYNC_TRUST_PROXY` | `0` | 为 `1` 时从 `X-Forwarded-For` 取客户端 IP |
| `ZG_SYNC_BASE_PATH` | 空 | 反代不剥前缀时填子路径（如 `zheguang-sync`） |

## HTTP 接口

除 `/health` 外都需要 `Authorization: Bearer <token>`。备份正文是客户端加密后的原始字节。

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/health` | 健康检查 |
| `POST` | `/api/v1/register` | `{username, kdf_salt, auth_key}`，返回 token |
| `POST` | `/api/v1/login` | `{username, auth_key}`，返回 token |
| `GET` | `/api/v1/salt?username=...` | 取账号的 KDF 盐，换设备登录用 |
| `GET` | `/api/v1/backups` | 列出备份元数据 |
| `PUT` | `/api/v1/backups/{id}` | 上传密文，头 `X-ZG-Slot`、`X-ZG-Name` |
| `GET` | `/api/v1/backups/{id}` | 下载密文 |
| `GET` | `/api/v1/clipboard/wait?since=...&timeout=30` | 剪贴板长轮询，变化时直接返回密文，超时返回 `204` |
| `DELETE` | `/api/v1/backups/{id}` | 删除备份 |

自动同步清单固定用 `id=auto`，各增量分片用 `id=auto-base` / `auto-learned` / `auto-dict-<hash>`（`X-ZG-Slot: auto`）；剪贴板同步固定用 `id=clipboard`（`X-ZG-Slot: clipboard`）；手动备份用随机 id（`X-ZG-Slot: manual`）。`X-ZG-Name` 是加密后的备份名，服务端不解。`GET /api/v1/backups/{id}` 支持 `ETag` / `If-None-Match` 返回 `304`。

## 测试

```bash
python3 -m unittest discover -s sync-server -v
```
