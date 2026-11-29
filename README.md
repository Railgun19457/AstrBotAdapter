# AstrBotAdapter

连接 Minecraft 服务端与 [AstrBot](https://github.com/AstrBotDevs/AstrBot) 的多平台适配器插件（v3），配合 [astrbot_plugin_minecraft_adapter](https://github.com/Railgun19457/astrbot_plugin_minecraft_adapter) 提供跨平台聊天互通、服务器与玩家查询、游戏内 AI 聊天及受控远程指令执行。

![:name](https://count.getloli.com/@astrbot_adapter?name=astrbot_adapter&theme=minecraft&padding=6&offset=0&align=top&scale=1&pixelated=1&darkmode=auto)

## 核心特性

- **多平台支持**：单仓库构建 **Paper / Folia**、**Velocity**、**Fabric** 三个服务端产物。
- **内建端到端加密协议**：基于单条 WebSocket 连接实现 Ed25519 身份认证、一次性配对钉扎、X25519 前向保密密钥交换与 AES-256-GCM 帧加密（支持 `ws://` 直连或 `wss://` 反向代理）。
- **Velocity 群组服协作**：单装 Velocity 即可自动发现子服并提供状态/名单/消息互通；配对子服适配器后，支持按子服查询 TPS/MSPT、详细玩家数据、离线快照、日志与控制台指令，并可选 Query / Management API / RCON 原生回退。
- **游戏内 AI 群聊与私聊**：公屏聊天全量同步至 AstrBot 群聊会话（支持 MC 侧触发词与 AstrBot 触发词），玩家可通过 `/ai <消息>` 进行私聊并在本地回显，消息格式与 AI 名称均支持 MiniMessage 自定义。
- **YAML 自动升级配置**：使用 BoostedYAML 管理 `config.yml`，后续版本新增配置项时自动补全并保留用户注释与自定义段；管理指令 `/astrbot` 全程支持 Tab 补全。

## 下载与安装

从 GitHub Releases 下载对应平台的 JAR 并放入相应目录（各平台具体兼容的 Minecraft 与 Java 版本见对应 Release 说明），首次启动服务端后会自动生成配置文件：

| 平台 | 安装目录 | 配置文件路径 |
| --- | --- | --- |
| **Paper / Folia** | `AstrBotAdapter-Paper-*.jar` → `plugins/` | `plugins/AstrBotAdapter/config.yml` |
| **Velocity** | `AstrBotAdapter-Velocity-*.jar` → `plugins/` | `plugins/astrbotadapter/config.yml` |
| **Fabric** | `AstrBotAdapter-Fabric-*.jar` + Fabric API → `mods/` | `config/astrbotadapter/config.yml` |

## 快速开始

### 1. 独立服接入（Paper / Folia / Fabric）

1. 将对应 JAR 放入 `plugins/` 或 `mods/` 并启动一次服务器生成 `config.yml`。
2. 在 `config.yml` 中确认 `node.id`、`transport.listen.host`（默认 `127.0.0.1`，跨容器/跨机可设为 `0.0.0.0`）和 `transport.listen.port`（默认 `8765`）。同机部署多个实例请分配不同端口。
3. 在 MC 控制台运行配对指令（末尾 ID 需与 AstrBot 插件配置中的 `client_id` 一致，默认 `astrbot-main`）：
   ```text
   astrbot pair create astrbot astrbot-main
   ```
4. 将返回的 `pairing_id` 与 `code` 填入 AstrBot 插件的「独立服」模板并保存。配对码有效期 10 分钟，首次认证完成后双方自动保存 Ed25519 公钥，后续断线自动重连，无需再次配对。

### 2. Velocity 群组服接入

1. 在 Velocity 上安装插件，配置 `node.id`（例如 `Velocity`）与监听端口，按上述步骤运行 `astrbot pair create astrbot astrbot-main` 并配对到 AstrBot 的「Velocity 群组服」模板。
2. 仅安装 Velocity 即可自动发现全部已注册子服，提供 Ping 状态、在线玩家、延迟、跨服聊天、游戏内 AI 与进退/换服通知。
3. 若需要子服 TPS/MSPT、详细玩家属性、离线快照、日志查询或子服控制台指令，在 Velocity 控制台为每个子服签发配对码（`<子服名>` 须与 `velocity.toml` 注册名一致）：
   ```text
   astrbot pair create backend survival
   ```
4. 将配对结果写入对应子服的 `config.yml`：
   ```yaml
   node:
     id: survival
   backend:
     url: "ws://127.0.0.1:8765/backend"
     proxy_id: "Velocity"
     pairing_id: "<Velocity 签发的配对 ID>"
     pairing_code: "<Velocity 签发的一次性配对码>"
     allow_config: false
   ```
   子服重启后会自动以 `backend` 模式反向连接到 Velocity 的 `/backend` 路径（与 `/astrbot` 共用监听端口）。认证成功后可清空配置中的 `pairing_id` / `pairing_code`；如需迁移到新代理，先按需撤销旧信任并删除子服目录内的 `upstream-keys/trusted.json`。

## 配置文件说明（`config.yml`）

```yaml
config_version: 1
node:
  id: survival              # 节点唯一 ID（1-64 位字母、数字、_ 或 -）
  name: Survival            # 展示名称
transport:
  listen:
    host: 127.0.0.1         # 监听地址
    port: 8765              # 监听端口
    astrbot_path: /astrbot  # AstrBot 接入路径
    # backend_path: /backend  # 仅 Velocity：子服接入路径
features:
  chat: true                # 外部群聊桥接
  ai: true                  # 游戏内 AI（公屏触发与 /ai 私聊）
  player_events: true       # 进服 / 退服 / 换服事件上报
  offline_players: true     # 玩家离开时保存离线快照（供 player.detail 查询）
  log_query: false          # 是否允许管理员远程查询 logs/latest.log
backend:                    # 仅独立服作为 Velocity 子服时填写
  url: ""
  proxy_id: ""
  pairing_id: ""
  pairing_code: ""
  allow_config: false       # 是否允许 Velocity 通过 /astrbot config 覆盖运行时配置
chat:
  game_to_group_prefix: "*" # 游戏发往外部群聊的前缀（留空则全量转发）
  incoming_format: "[{platform}] {sender}: {message}"
ai:
  name: "AI"                # 游戏内显示的 AI 名称
  group_triggers:           # 公屏触发 AI 回复的前缀列表
    - "@"
  group_reply_format: "<{ai_name}> {message}"
  private_echo_format: "[AI私聊] <{player}> {message}"
  private_reply_format: "[AI私聊] <{ai_name}> {message}"
commands:
  remote:
    enabled: false          # 远程指令总开关（默认关闭）
    allow:                  # 服务端允许远程执行的指令根名白名单
      - list
```

> Paper / Folia / Velocity 的聊天与 AI 模板原生支持 [MiniMessage](https://docs.advntr.dev/minimessage/format.html) 富文本格式（如 `<aqua>[AI私聊]</aqua> <<light_purple>{ai_name}</light_purple>> {message}`、`<gradient:aqua:blue>...</gradient>`、`<#55ffff>...`；占位符既可写 `{player}` 也可写 `<player>`，且玩家/AI 消息正文自动做防注入转义）。修改 `node.id`、监听地址/端口/路径或 `backend.url` 需重启服务端；其余项运行 `/astrbot reload` 即刻生效。

### Velocity 子服原生回退配置（可选）

在 Velocity 的 `config.yml` 中，可为任意未装子服适配器或需 RCON 回退的子服配置 `backends.<子服名>`（主机地址自动沿用 `velocity.toml` 中注册的地址）：

```yaml
backends:
  survival:
    query:
      port: 25565
    management:
      url: "ws://127.0.0.1:25576"
      secret: "<官方管理接口密钥>"
    command_source: adapter # adapter（默认）或 rcon
    rcon:
      port: 25575
      password: "<RCON 密码>"
      allow:
        - list
        - time
```

- **Query / Management API**：在子服适配器未连接时补充状态与在线名单；跨机使用官方管理接口时强制要求 `wss://`，本机环回允许 `ws://`。
- **RCON**：当 `command_source: rcon` 时使用 `rcon.allow` 作为该子服指令白名单。

## 指令与权限

| 指令 | 权限节点 | 默认权限 | 说明 |
| --- | --- | --- | --- |
| `/ai <消息>` | `astrbot.ai` | 所有玩家 | 与 AstrBot 进行游戏内 AI 私聊，本地回显提问并仅对本人展示回复 |
| `/astrbot status` | `astrbot.admin` | OP / 控制台 | 查看运行模式、节点 ID 与已认证连接数 |
| `/astrbot connections` | `astrbot.admin` | OP / 控制台 | 列出当前已认证连接及对方公钥 SHA-256 指纹 |
| `/astrbot reload` | `astrbot.admin` | OP / 控制台 | 重载运行时配置（聊天格式、AI 配置、远程指令白名单等） |
| `/astrbot pair create <astrbot\|backend> <node>` | `astrbot.admin` | OP / 控制台 | 生成有效期 10 分钟的一次性配对 ID 与配对码 |
| `/astrbot pair revoke <pairing_id>` | `astrbot.admin` | OP / 控制台 | 撤销尚未消费的配对码 |
| `/astrbot trust list` | `astrbot.admin` | OP / 控制台 | 列出所有已信任的 AstrBot 与子服节点 |
| `/astrbot trust revoke <astrbot\|backend> <node>` | `astrbot.admin` | OP / 控制台 | 撤销节点信任并立即断开其活跃连接 |
| `/astrbot config set <子服> <键> <值>` | `astrbot.admin` | OP / 控制台 | （仅 Velocity）远程覆盖启用 `backend.allow_config` 的子服运行时设置 |
| `/astrbot config reset <子服> <键>` | `astrbot.admin` | OP / 控制台 | （仅 Velocity）恢复子服对应项的本地配置 |

`/astrbot config` 支持的键：`node.name`、`features.offline_players`、`features.log_query`、`commands.enabled`、`commands.allow`（逗号分隔），覆盖值持久化在子服的 `managed-runtime.properties`。

## 从源码构建

需要 Gradle 9.5+：

- **构建全部模块（Paper / Velocity / Fabric，需 JDK 25）**：
  ```bash
  gradle build
  ```
- **仅构建 Paper 与 Velocity（需 JDK 21+）**：
  ```bash
  gradle :test :jar :velocity:jar
  ```

构建产物输出位置：
- Paper / Folia：`build/libs/AstrBotAdapter-Paper-*.jar`
- Velocity：`velocity/build/libs/AstrBotAdapter-Velocity-*.jar`
- Fabric：`fabric/build/libs/AstrBotAdapter-Fabric-*.jar`

## 协议与相关项目

- [v3 通信协议规范（`doc/protocol.md`）](doc/protocol.md)
- [AstrBot 端插件（`astrbot_plugin_minecraft_adapter`）](https://github.com/Railgun19457/astrbot_plugin_minecraft_adapter)
- [Forge 适配项目（`AstrBotAdapter_Forge`）](https://github.com/OMSociety/AstrBotAdapter_Forge)
- [更新日志](CHANGELOG.md) · [MIT 许可证](LICENSE)
