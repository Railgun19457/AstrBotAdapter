# 更新日志

## v3.0.0

- 全新 v3 架构与 `astrbot-minecraft/v1` 安全通信协议：单 WebSocket 通道内建 Ed25519 双向认证、一次性配对钉扎、X25519 密钥交换与 AES-256-GCM 帧加密，支持 `ws://` 与 `wss://`。
- 多平台统一构建：支持 Paper / Folia、Velocity 与 Fabric，新增 Velocity `/backend` 子服加密隧道及 Query / Management API / RCON 原生回退。
- 统一采用 YAML 配置文件（`config.yml`），接入 BoostedYAML 实现保留注释的自动配置升级。
- 新增游戏内 `/ai <消息>` 私聊指令（含本地回显与格式自定义），公屏聊天全量接入 AstrBot 群聊会话并支持可配置的 MC 侧触发词与 MiniMessage 富文本格式模板。
- `/astrbot` 全管理指令支持全平台 Tab 补全。
- 增强状态与玩家数据采集：支持服务端 `server-icon.png` 图标回退、Velocity 图标去重与帧预算、TPS/MSPT 以及更详细的玩家属性与离线快照。
- 移除内置玩家绑定（`bind`），为后续独立认证插件集成留出空间。

## v2.0.6-beta

- 更新接口协议，统一代理端和独立端，添加 MSPT 接口并扩展接口功能。
- 添加离线玩家数据查询。
- 优化内部连接和配置文件同步。

## 更早版本

- v2.0.5
  - 重构后首个正式版
  - 支持前后端插件协作
  - 对应AstrBot插件版本2.0.1+

- v2.0.1-beta - v2.0.4-beta
  - 具体更新内容见commit记录

- v2.0.0-beta
  - 重构架构，支持多平台（Bukkit/Folia/Velocity）
  - 新增 Folia 区域化多线程支持
  - 新增 Velocity 代理服务器支持
  - 统一抽象层设计，更好的可扩展性
  - 改进的国际化支持
- v1.0.3
  - 支持AI聊天
  - 添加配置自动校验
- v1.0.2
  - 修复重复转发的bug
  - 精简代码，提高性能
  - 修改游戏内提示为中文
  - 为status命令添加详细连接信息
- v1.0.1
  - 修复bug
  - 修改配置文件
- v1.0.0
  - 实现基本功能
