# AstrBotAdapter v3 通信协议规范

本文档定义 AstrBotAdapter v3（传输协议域 `astrbot-minecraft/v1`）的通信协议，覆盖：

1. **AstrBot ↔ MC 服务端（独立服 / Velocity 代理）** 的 `/astrbot` 通道
2. **Velocity 代理 ↔ MC 子服（Paper / Folia / Fabric）** 的 `/backend` 通道

两条通道共用完全相同的握手、加密与帧格式，仅连接发起方向与 `client_role` 不同。本文档与 Java / Python 两侧实现保持严格一致，可作为第三方服务端实现（如 Forge / NeoForge）的基准规范。

---

## 1. 传输层与基础约束

| 项目 | 规范 |
| --- | --- |
| 传输协议 | WebSocket（支持 `ws://` 与 `wss://`，仅接受文本帧；二进制帧直接以状态码 `1003` 关闭） |
| 默认监听 | `127.0.0.1:8765`，AstrBot 入口路径 `/astrbot`，Velocity 子服入口路径 `/backend` |
| 字符编码 | UTF-8 JSON 对象（顶层必须是 JSON Object，禁止 `NaN`/`Infinity`） |
| 节点 ID 规则 | 正则 `^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$`（区分大小写） |
| Base64 编码 | RFC 4648 Base64URL **无填充**（去掉 `=`，正则 `^[A-Za-z0-9_-]+$`） |
| 公钥编码 | X.509 `SubjectPublicKeyInfo` DER 字节经 Base64URL 编码（Ed25519 与 X25519 均相同） |
| 公钥指纹 | 公钥 SPKI DER 字节的 SHA-256 小写十六进制摘要（64 字符） |
| 单帧上限 | WebSocket 帧 `MAX_FRAME = 65536` 字节；加密前明文 JSON `MAX_PAYLOAD = 47000` 字节 |
| 并发上限 | 服务端最多 `128` 个连接；单连接最多 `16` 个并发在途请求；同一 `role:node` 仅允许一条活跃连接 |
| 超时与保活 | 握手超时 `12s`；客户端心跳 `15s`，服务端失联检测 `30s`；客户端请求超时 `8s`，Velocity 转发子服超时 `5s` |
| 断线重连 | 指数退避：`1s → 2s → 4s → ... → 30s` 上限 |

---

## 2. 配对、双向认证与会话加密

协议在应用层内建 **Ed25519 身份认证 + X25519 前向保密密钥交换 + AES-256-GCM 端到端加密**，因此即使经由 `ws://` 传输也具备完整性、防重放与机密性保护（跨公网部署仍建议配合 `wss://` 反向代理）。

### 2.1 一次性配对凭证

由服务端管理员运行 `/astrbot pair create <astrbot|backend> <node>` 签发：

- `pairing_id`：16 字节随机数（Base64URL 为 22 字符）
- `pairing_code`：24 字节随机数（Base64URL 为 32 字符）
- 有效期 **10 分钟**，单次消费，同一节点重复签发会覆盖旧配对码，服务端最多同时保留 64 条未消费配对。
- 配对完成后双方持久化对方 Ed25519 公钥（TOFU 信任钉扎），后续重连不再需要 `pairing_id` / `pairing_code`。

### 2.2 Transcript 编码规则

用于签名、配对 MAC 与密钥派生的上下文字节串 `transcript(purpose, field_1, ..., field_n)` 定义为：

```text
"astrbot-minecraft/v1/" || UTF8(purpose) || 0x00
|| uint32_be(len(UTF8(field_1))) || UTF8(field_1)
|| ...
|| uint32_be(len(UTF8(field_n))) || UTF8(field_n)
```

### 2.3 五步握手流程

```text
Client (AstrBot / Backend)                    Server (Standalone / Velocity)
          |                                                |
          |  <--- 1. auth.challenge (明文) ---------------- |
          |  ---- 2. auth.prove (明文) ------------------>  |
          |       [双方派生 AES-256-GCM 双向密钥]             |
          |  <--- 3. auth.result (密文 seq=0) ------------ |
          |       [首次配对时 Client 钉扎 Server 公钥]        |
          |  ---- 4. auth.confirm (密文 seq=0) ---------->  |
          |       [首次配对时 Server 注册 Client 公钥]        |
          |  <--- 5. auth.ready (密文 seq=1) ------------- |
          |                                                |
          |  <=== 加密 RPC request / response / event ===> |
```

#### 第 1 步：`auth.challenge`（Server → Client，明文）

```json
{
  "type": "auth.challenge",
  "version": 1,
  "node": "Velocity",
  "role": "velocity",
  "key": "<Server Ed25519 SPKI Base64URL>",
  "ephemeral": "<Server X25519 SPKI Base64URL>",
  "nonce": "<32B Random Base64URL>",
  "signature": "<Ed25519 Signature Base64URL>"
}
```

- `role`：`"standalone"` 或 `"velocity"`。
- `signature`：使用 Server Ed25519 私钥对 `transcript("challenge", node, role, key, ephemeral, nonce)` 签名。
- Client 校验：`version == 1`、`node` 与 `role` 符合预期、`nonce` 解码为 32 字节；若本地已保存该服务端公钥，必须与 `key` 完全一致；最后验证 `signature`。

#### 第 2 步：`auth.prove`（Client → Server，明文）

```json
{
  "type": "auth.prove",
  "node": "astrbot-main",
  "key": "<Client Ed25519 SPKI Base64URL>",
  "ephemeral": "<Client X25519 SPKI Base64URL>",
  "nonce": "<32B Random Base64URL>",
  "pairing_id": "<首次配对填 22 字符 ID，已信任填空字符串>",
  "pairing_proof": "<首次配对填 HMAC-SHA256 Base64URL，已信任可省略或空字符串>",
  "signature": "<Ed25519 Signature Base64URL>"
}
```

构造认证上下文 `proof`：

```text
proof = transcript(
    "authenticate",
    server_node, server_role, server_key, server_ephemeral, server_nonce,
    client_node, client_role, client_key, client_ephemeral, client_nonce,
    pairing_id
)
```

- `client_role`：`/astrbot` 通道固定为 `"astrbot"`，`/backend` 通道固定为 `"backend"`。
- `signature`：使用 Client Ed25519 私钥对 `proof` 签名。
- 若 `pairing_id` 非空：
  - `pairing_code_bytes = base64url_decode(pairing_code)`（24 字节）
  - `pairing_proof = base64url(HMAC-SHA256(pairing_code_bytes, proof))`
  - 服务端校验 `pairing_id` 存在、未过期、归属该 `client_node`，并以常量时间比较 `pairing_proof`。
- 若 `pairing_id` 为空：
  - `pairing_code_bytes = b""`
  - 服务端校验 `client_node` 已在本地信任库中且公钥等于 `key`。

#### 密钥派生（HKDF-SHA256）

双方按如下步骤派生 32 字节（256-bit）单向密钥：

```text
shared     = X25519(local_ephemeral_priv, remote_ephemeral_pub)   # 32B
IKM        = shared || pairing_code_bytes                         # 32B 或 56B
salt       = SHA-256(proof)                                       # 32B
PRK        = HMAC-SHA256(salt, IKM)                               # 32B
client_key = HMAC-SHA256(PRK, "astrbot-minecraft/v1/client\x01")  # Client -> Server
server_key = HMAC-SHA256(PRK, "astrbot-minecraft/v1/server\x01")  # Server -> Client
```

> 注：以上与 RFC 5869 `HKDF-SHA256(salt=SHA-256(proof), IKM=shared||pairing_code_bytes, info="astrbot-minecraft/v1/{client|server}", L=32)` 完全等价。

#### 第 3～5 步：密钥确认与就绪（均走加密帧）

1. Server 发送加密帧：`{"type": "auth.result"}`（`seq = 0`）
2. Client 解密验证后，若是首次配对则持久化钉扎 `server_key`，再发送加密帧：`{"type": "auth.confirm"}`（`seq = 0`）
3. Server 解密验证后，注册活跃会话、若是首次配对则持久化 `client_key` 并销毁一次性配对凭证，随后发送加密帧（`seq = 1`）：

```json
{
  "type": "auth.ready",
  "capabilities": [
    "server.status",
    "player.list",
    "player.detail",
    "chat.send",
    "command.run",
    "log.query"
  ]
}
```

Velocity 代理的 `capabilities` 会额外包含 `"server.list"`。

### 2.4 加密帧封装格式

握手第 3 步起，所有 WebSocket 文本帧均为如下密文信封：

```json
{
  "seq": 0,
  "ciphertext": "<Base64URL(AES-256-GCM 密文 || 16B Tag)>"
}
```

- **算法**：`AES/GCM/NoPadding`（256-bit 密钥，128-bit 认证标签，密文与标签拼接后 Base64URL 编码）
- **Nonce（12 字节）**：`0x00000000 || uint64_be(seq)`
- **AAD（8 字节）**：`uint64_be(seq)`
- **序号校验**：收发两方向各自维护独立计数器，均从 `0` 开始，每帧严格递增 `1`；任何乱序、重复或非整数 `seq` 均立即断开连接（WS `1008`）。

---

## 3. 应用层消息信封

解密后的明文 JSON 通过 `type` 区分三类消息：

### 3.1 请求（`request`）

- AstrBot → Server：
```json
{
  "type": "request",
  "id": "b1f2c3d4e5f6...",
  "op": "server.status",
  "data": { "include_assets": true }
}
```
- Velocity → Backend（`/backend` 通道转发时额外携带 `caller` 与 `request_id`，用于子服命令幂等去重与审计日志）：
```json
{
  "type": "request",
  "id": "<Velocity 生成的内部请求 ID>",
  "caller": "astrbot-main",
  "request_id": "<AstrBot 原始请求 ID>",
  "op": "command.run",
  "data": { "command": "list" }
}
```

### 3.2 响应（`response`）

成功：
```json
{
  "type": "response",
  "id": "b1f2c3d4e5f6...",
  "ok": true,
  "data": { ... }
}
```

失败：
```json
{
  "type": "response",
  "id": "b1f2c3d4e5f6...",
  "ok": false,
  "code": "command_denied",
  "message": "This command is not allowed"
}
```

### 3.3 服务端事件（`event`，Server → AstrBot）

```json
{
  "type": "event",
  "op": "chat.message",
  "data": { ... }
}
```

---

## 4. RPC 操作参考

> 在 Velocity 代理上，除 `server.list` 外，所有操作均可在 `data` 中传入可选字段 `"target": "<子服注册名>"` 将请求路由到指定子服；转发至子服适配器前 Velocity 会自动剥离 `target` 字段。

### 4.1 `server.list`（仅 Velocity）

列出 Velocity 已注册的子服 ID（最多 250 个，按字典序排列）。

- 请求 `data`：`{}`
- 响应 `data`：
```json
{
  "servers": ["creative", "lobby", "survival"]
}
```

### 4.2 `server.status`

查询服务器状态与性能指标。

- 请求 `data`：
  - `include_assets`（`bool`，可选，默认 `false`）：是否返回 `icon`（`data:image/png;base64,...`，单图 ≤ 32768 字符）
  - `target`（`string`，可选，仅 Velocity）：仅查询单个子服状态
- 独立服响应 `data`：
```json
{
  "server_id": "survival",
  "name": "Survival",
  "platform": "Paper",
  "minecraft": "1.21.11",
  "online": 3,
  "capacity": 20,
  "memory_mb": 1420,
  "memory_percent": 34.7,
  "uptime_seconds": 86400,
  "tps": 20.0,
  "mspt": 8.4,
  "icon": "data:image/png;base64,..."
}
```
  - `tps` / `mspt`：Paper、Fabric 与 Folia（通过全局区域采样）提供；若暂未采集到则省略。
  - `icon`：优先读取服务端已加载的 Favicon，缺失时回退读取工作目录 `server-icon.png`（≤ 24000 字节）。
- Velocity 代理响应 `data`（未指定 `target` 时）：
  - 顶层包含代理自身的 `server_id`、`name`、`platform`（`"Velocity"`）、`minecraft`、`online`、`capacity`、`memory_mb`、`memory_percent`、`uptime_seconds`、可选 `icon`，以及 `servers` 数组（最多 32 个子服）。
  - 每个子服对象包含上述状态字段及：`reachable`（`bool`）、`source`（`"adapter"` | `"ping"` | `"query"` | `"management"`）、可选 `adapter_connected`（`bool`）、`adapter_error`（如 `"backend_unavailable"`）、`proxy_online`、`motd`、`reported_online`、`started`。
  - **图标去重与帧预算**：当子服图标与代理顶层 `icon` 完全相同时，子服对象移除 `icon` 并设置 `"same_icon": true`；Velocity 控制整包图标总预算在 28000 字符内，确保不超出 `MAX_PAYLOAD`。

### 4.3 `player.list`

查询在线玩家名单。

- 请求 `data`：
  - `include_assets`（`bool`，可选）：附带玩家皮肤纹理哈希 `skin`（32–64 位小写十六进制，对应 `https://textures.minecraft.net/texture/<hash>`）
  - `include_ping`（`bool`，可选）：附带玩家延迟 `ping`（ms）
  - `target`（`string`，可选，仅 Velocity）：指定子服
- 返回数量上限：`include_assets` 或 `include_ping` 为 `true` 时最多返回 `30` 人，否则最多 `250` 人；`total` 始终为实际在线总人数。
- 响应 `data`：
```json
{
  "total": 2,
  "players": [
    {
      "name": "Alex",
      "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5",
      "server": "survival",
      "ping": 32,
      "skin": "a1b2c3..."
    }
  ]
}
```
  - `server` 字段在 Velocity 上提供（标识所在子服）。

### 4.4 `player.detail`

查询在线玩家实时详情，或在玩家离线且服务端启用 `features.offline_players` 时返回最近一次离线的持久化快照。

- 请求 `data`：
  - `player`（`string`，必填，≤ 64 字符）：玩家名（忽略大小写）或带连字符 UUID
  - `include_assets`（`bool`，可选）：是否包含 `skin`
  - `online_only`（`bool`，可选）：为 `true` 时不回退离线快照，离线直接返回 `player_offline`
  - `target`（`string`，可选，仅 Velocity）：指定子服（查询离线快照时需指定）
- 响应 `data`（字段按平台支持程度提供）：
```json
{
  "name": "Alex",
  "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5",
  "server": "survival",
  "ping": 32,
  "world": "world",
  "biome": "plains",
  "game_mode": "SURVIVAL",
  "health": 20.0,
  "max_health": 20.0,
  "food_level": 20,
  "saturation": 5.0,
  "level": 30,
  "exp": 0.45,
  "is_op": false,
  "play_time_seconds": 54320,
  "first_played": "2026-01-15T08:30:00Z",
  "position": [128.5, 64.0, -256.2],
  "skin": "a1b2c3..."
}
```
  - 离线快照会移除 `ping`，并增加 `"offline": true` 与 `"last_seen": "<ISO-8601 UTC>"`。

### 4.5 `chat.send`

向游戏内投递外部群聊桥接消息或 AI 回复（Paper / Folia / Velocity 服务端按 MiniMessage 渲染格式模板，并对传入文本参数做防注入转义）。

- 请求 `data`：
  - `kind`（`string`，必填）：`"bridge"`（外部平台转发）或 `"ai"`（AI 群聊/私聊回复）
  - `text`（`string`，必填，1–1500 字符）：消息正文
  - `player`（`string`，必填，≤ 36 字符）：目标玩家 UUID；为空字符串 `""` 时表示广播（`kind="bridge"` 必须为空）
  - `platform`（`string`，`kind="bridge"` 时必填，≤ 40 字符）：来源平台名
  - `sender`（`string`，`kind="bridge"` 时必填，≤ 80 字符）：来源发送者名称
  - `target`（`string`，可选，仅 Velocity）：限定投递子服；为空时广播至全部已连入子服的玩家，或按 UUID 在全代理定位私聊玩家
- 响应 `data`：
```json
{
  "delivered": 3
}
```
  - 指定 `player` 但该玩家不在线时返回错误 `player_offline`。

### 4.6 `command.run`

在服务端控制台执行单行指令（须经过服务端 `commands.remote.enabled` 与 `commands.remote.allow` 校验，且禁止控制字符）。

- 请求 `data`：
  - `command`（`string`，必填，1–256 字符）：指令文本（开头 `/` 自动剥离）
  - `target`（`string`，可选，仅 Velocity）：在指定子服执行（走子服适配器或 RCON）
- 幂等去重：服务端按 `client:target:requestId` 缓存最近最多 512 条指令结果，防止重传导致重复执行。
- 响应 `data`：
```json
{
  "accepted": true,
  "output": ["There are 2 of a max of 20 players online: Alex, Steve"]
}
```
  - `output` 最多捕获 16 行，每行最多 320 字符。

### 4.7 `log.query`

读取服务端 `logs/latest.log` 末尾最多 256 KiB 内容并筛选（需开启 `features.log_query`）。

- 请求 `data`：
  - `tail_lines`（`int`，可选，1–100，默认 `20`）
  - `keyword`（`string`，可选，≤ 128 字符，不区分大小写子串匹配）
  - `level`（`string`，可选，≤ 16 字符，如 `INFO`、`WARN`、`ERROR`）
  - `target`（`string`，可选，仅 Velocity）
- 安全脱敏：服务端自动过滤包含 `pairing_id=` 的日志行；单行截断至 240 字符；若总字节超 40000 字节则截断至末尾 24 行并标记 `"truncated": true`。
- 响应 `data`：
```json
{
  "lines": ["[12:00:01 INFO]: Done!"],
  "bytes_scanned": 16384,
  "truncated": false
}
```

### 4.8 `config.update`（Velocity → Backend 内部管理操作）

由 Velocity 管理员执行 `/astrbot config set|reset` 时经 `/backend` 下发给启用了 `backend.allow_config: true` 的子服。

- 请求 `data`：
  - `key`（`string`）：仅允许 `node.name`、`features.offline_players`、`features.log_query`、`commands.enabled`、`commands.allow`
  - `value`（`string`）：`reset=false` 时的新值（`commands.allow` 用英文逗号分隔）
  - `reset`（`bool`）：为 `true` 时清除覆盖项、恢复子服本地 `config.yml` 值
- 响应 `data`：`{"updated": true, "key": "<key>"}`

---

## 5. 服务端事件参考（Server → AstrBot）

> 当子服运行在 `backend` 模式（连接至 Velocity）时，聊天、AI 与进退服事件均由 Velocity 统一上报，子服不重复发送。

### 5.1 `chat.message`

玩家在公屏发言时上报（同时承载外部群聊桥接与 AstrBot 公屏群聊 AI 会话）。

```json
{
  "name": "Alex",
  "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5",
  "server": "survival",
  "text": "今天天气怎么样",
  "bridge": false,
  "wake": true
}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `name` | `string` | 玩家名 |
| `uuid` | `string` | 玩家 UUID |
| `server` | `string` | 可选，Velocity 上报时附带所在子服名 |
| `text` | `string` | 供 AstrBot 会话处理的聊天正文（≤ 1500 字符；命中 `ai.group_triggers` 时已剥离触发前缀） |
| `bridge` | `bool` | 是否满足 `chat.game_to_group_prefix` 条件、应转发到外部群聊 |
| `bridge_text` | `string` | 可选，仅 `bridge=true` 时附带，已剥离群聊转发前缀的正文 |
| `wake` | `bool` | 是否命中 MC 侧 `ai.group_triggers`（为 `true` 时 AstrBot 侧以 `@机器人` 形式触发唤醒） |

### 5.2 `ai.request`

玩家执行 `/ai <消息>` 发起游戏内 AI 私聊时上报。

```json
{
  "name": "Alex",
  "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5",
  "server": "survival",
  "text": "帮我查一下今天的天气"
}
```

### 5.3 `player.join` / `player.leave` / `player.switch`

需要服务端开启 `features.player_events`。

- `player.join` / `player.leave`：
```json
{
  "name": "Alex",
  "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5",
  "server": "survival"
}
```
- `player.switch`（仅 Velocity）：
```json
{
  "name": "Alex",
  "uuid": "069a79f4-44e9-4726-a5be-fca90e38aaf5",
  "server": "creative",
  "previous": "survival"
}
```

---

## 6. 标准错误码

| 错误码 | 含义 |
| --- | --- |
| `bad_request` | 请求参数缺失、类型错误或超出长度/范围限制 |
| `unsupported` | 当前服务端不支持该 `op` |
| `busy` | 在途请求数达到上限（16）或指令去重队列已满（512） |
| `offline` | 服务端正在关闭或客户端未连接 |
| `disabled` | 对应功能（AI、聊天桥接、日志查询或远程配置）已在服务端关闭 |
| `player_offline` | 目标玩家不在线且无可用离线快照（或 `online_only=true`） |
| `unknown_target` | Velocity 上找不到指定的 `target` 子服 |
| `backend_offline` | 目标子服未连接适配器或响应超时 |
| `command_denied` | 远程指令未开启，或该指令不在服务端白名单 `commands.remote.allow` 中 |
| `command_unknown` | 指令已发出但子服超时或断连，执行结果未知（禁止自动重试） |
| `log_unavailable` | 无法读取 `logs/latest.log` |
| `snapshot_unavailable` | 读取离线玩家快照文件失败 |
| `config_unavailable` | 写入子服 `managed-runtime.properties` 失败 |
| `rcon_config` | 子服配置为 RCON 执行源但缺少有效 RCON 端口配置 |
| `internal_error` | 服务端内部未预期异常 |
