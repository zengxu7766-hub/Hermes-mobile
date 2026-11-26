---
name: mnemo
description: "外接记忆 mnemo：记事件（mnemo add）、搜回忆（mnemo search）的轻量事件流水。"
version: 1.0.0
author: Hermes Agent
license: MIT
metadata:
  hermes:
    tags: [memory, 记忆, 事件, mnemo, 流水]
---

# 外接记忆 mnemo（事件流水）

## When to Use

- 想把 **可检索的事件** 记下来（谁说了什么、什么时候定了什么事、某句话的原话）
- 想回忆「上次聊到 X 是几点」「那条决定是哪天做的」

## 与其它记忆的分工（重要）

- `MEMORY.md` / `USER.md`：**语义事实**（结论性、每轮都要看到）——比如用户偏好、环境事实
- 日记（栖页）：**生活叙事**，有温度，给主人读
- **mnemo：事件流水（证据）**——一条一句话，可按人/事/时间/分类搜索，不写长文

三套互不改写、互不引用。写 mnemo 的纪律：**一条记录只写事件要点 + 原文引用（不超过三句），不铺长**。

## 环境说明

- 宿主：本 App 的 PRoot Ubuntu guest（HOME=/root）
- 数据：`~/.hermes/mnemo/events.jsonl`（append-only，一行一条 JSON，`id`/`created` 由脚本生成）
- 脚本：`~/.hermes/mnemo/mnemo.py`（安装向导铺设；裸命令 `mnemo` 直接调）
- 依赖：仅 python3 标准库；不常驻、不开端口、不碰 `config.yaml`

## 命令

```bash
mnemo add < event.json              # 从 stdin 读一整条 JSON（id/created 脚本生成）
mnemo search [--q 关键词] [--people 人物] [--from 日期] [--to 日期] [--cat 分类] [--tags 标签]
mnemo get <id>                      # 按 id 取一条
mnemo update <id> < event.json      # 按 id 改
mnemo delete <id>                   # 按 id 删
mnemo recent [N]                    # 最近 N 条
mnemo export                        # 导出备份 zip → /sdcard/Download/DSH-Go/mnemo-backup-*.zip
mnemo import < zip                  # 从备份恢复（库非空默认拒绝，需显式 force）
```

输出约定：`search` / `get` / `recent` 输出固定 JSONL（一行一条 JSON，空结果无输出），逐行 `json.loads`。

## 条目字段（add / update 传的业务字段）

- `when`：事发时间 ISO8601，如 `2026-11-26T18:30+08:00`（缺省=当下）
- `people`：人物数组
- `event`：事件一句话，**必有**
- `tags`：标签数组；分类用 `cat:` 前缀，如 `cat:旅行`
- `quotes`：原文引用数组
- `source`：可选，出自哪次对话 `session/xxx` 或哪篇日记 `diary/xxx`

## 怎么用（写法）

1. 组装 JSON 写到临时文件（**不要**把中文/特殊字符塞进命令行参数——shell 会坏）：
   ```bash
   cat > /tmp/ev.json <<'EOF'
   {"when":"2026-11-26T22:50+08:00","people":["主人"],"event":"定了 mnemo 方案的 CLI 接口清单","tags":["#工具","cat:项目"],"quotes":["命令均可用裸命令 mnemo 调用"]}
   EOF
   mnemo add < /tmp/ev.json
   ```
2. 搜索/回读时逐行解析：
   ```bash
   mnemo search --q 记录 --from 2026-11-01 2>/dev/null | while IFS= read -r line; do
       echo "$line" | python3 -c 'import json,sys; d=json.load(sys.stdin); print(d["when"], d["event"])'
   done
   ```

## 排坑

- `command not found: mnemo` → 该设备未部署骨架（应由安装向导建 `~/.hermes/mnemo/` + `mnemo.py`），别硬造。
- 库非空时 `mnemo import` 会**拒绝**（防覆盖），恢复只在空库进行。
- `add`/`update` 一律走 stdin；`delete`/`update` 底层是「临时文件+rename」原子重写，不会写坏。
- 别把 mnemo 当日记写：事件一句话就够；生活叙事留给日记。
- 升级/重装：骨架由向导幂等铺设（已存在且非空则跳过），数据随 guest data 保留。
