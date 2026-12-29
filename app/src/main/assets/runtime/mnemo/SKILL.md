---
name: mnemo
description: "外接记忆 mnemo：记事件（mnemo add）、搜回忆（mnemo search）的轻量事件流水。"
version: 4.0.0
author: Hermes Agent
license: MIT
metadata:
  hermes:
    tags: [memory, 记忆, 事件, mnemo, 流水]
---

# mnemo —— 事件流水记忆 CLI

轻量外接记忆工具：每条事件一行 JSON、追加写入、可检索（关键词默认，语义可选）。不常驻、不开端口、基础功能仅需标准库。

本说明书对应 v3.8（五维检索 + 语义时间权重 + lint 体检 + 导入自愈 + 失效链 + 检索可解释 + 主动召回 + 时间线 + 合并去重 + 附件引用）：纲（cats）+ 五维坐标（when/people/地点/项目线/场景），检索语法与词表 v3 均由 CLI 实现；环境细节保持抽象化（agent 只通过 `mnemo status` 感知语义环境）。能力归属：v3.6 = 失效链（supersedes）+ search --explain/--include-superseded + stats 统计 + todos 待办视图；v3.7 = brief 主动召回 + timeline 时间线；v3.8 = merge 合并去重/墓碑 + attachments 附件引用。

## 与其他记忆形式的分工

- 结论性语义事实（每轮必看）→ agent 内部记忆
- 生活叙事（有温度、给人读）→ 日记应用
- 可检索的事件证据（谁说了什么、何时定下了什么、原话引用）→ 本工具

三者互不改写、互不引用。写入纪律：一条只记事件要点 + 原文引用（不超三句）。

## 数据与目录

```
~/.hermes/mnemo/
├── events.jsonl     唯一数据源（默认 append-only，一行一条 JSON；显式编辑命令 update/delete/merge 例外，见下「写入铁律」）
├── mnemo.py         唯一代码入口
├── vectors.jsonl    嵌入索引（派生数据，不备份，可整段重建）
├── state.json       v3.6/v3.8 派生索引（失效链/墓碑，events_sha 自检，不备份，损坏自动重建；v3.8 墓碑从事件 tombstoned_by 派生）
├── taxonomy.yml     词表（可选；缺失 = 不启用词表）
├── pending.jsonl        v3.9 P3-a：候选池 append-only，状态以最后一次出现的 status 为准
├── pending_rejected.jsonl  v3.9/v4.0：被跳/TTL 过期的候选留证（append-only；reason_note 存人写驳回理由）
├── pending_audit.jsonl v3.9：审核审计（accept/reject/expire/refuse，只增不改）
├── pending_state.json  v3.9：批次元数据 + last_push_error（损坏按 pending 重建）
└── （语义检索的模型与独立 python 环境由 UI 管理，agent 无需关心路径）
```

`manifest.json` 不是目录内文件，仅存在于导出备份 zip 中（version/exported_at/count/sha256）。

## 环境要求与铺设（安装向导用）

- 基础功能：仅需 Python 3 标准库，无需联网
- 向导固化内容（幂等，仅这些进 assets）：目录骨架、`mnemo.py`、本 SKILL.md、空骨架 `taxonomy.yml`、`/usr/local/bin/mnemo` wrapper
  - 幂等：已存在且完整则跳过（比对更新）；数据文件永不覆盖
- 语义检索不进 APK、不经向导：由用户在记忆 UI 手动安装（见"语义检索"章）

## 命令

```bash
mnemo add < event.json              # 从 stdin 读一整条 JSON（id/created 由脚本生成）
mnemo search [位置token...] [--q 关键词] [--semantic|--mode semantic|keyword] [--k 5] [--min 0.42] [--people 人物] [--from|--f 日期] [--to|--t 日期] [--cat 分类] [--tags 标签] [--dim 维度:值] [--max-scan 20000] [--include-archived] [--recency 0..1] [--include-superseded] [--explain] [--attached image|audio|file]
    # 位置token：维度:值，维内 OR 用 `值1|值2`，跨维 AND；CLI 无引号语义，`|` 一律 OR、`:` 只拆第一个
    # --recency：语义排序时间权重，默认 0.45；0=关闭=纯相似度（回归口径）
    # v3.6 --include-superseded：默认排除被取代条；加此项才返回并带 superseded_by
    # v3.6 --explain：分解分走 stderr（mnemo explain: 行 + 汇总行），不污染正式 JSONL
    # v3.8 --attached：只返回含该类型附件的条目；关键词检索已覆盖附件 alt
mnemo stats                        # v3.6：本地聚合统计（单个 JSON，不读向量不联网）
mnemo todos [--since 日期] [--cat 分类] [--people 人物]   # v3.6：现役 #待办，when 升序，JSONL 与 search 同构
mnemo brief [--q 话题] [--k 5] [--days 7]  # v3.7：主动召回近 N 天，语义相关+近因+未办待办加权，JSONL 与 search 同构
mnemo timeline [--from 日期] [--to 日期]    # v3.7：按日分组时间线，D3 每日一行 JSON，被取代/墓碑条不出现
mnemo gen-fixture N            # 程序化构造规模集（验收用，兼容 --gen-fixture N 写法）
    # --alias-display 可选：输出按 alias 展示 canonical（默认关闭，保持数据原样）
mnemo get <id>                      # 按 id 取一条（被取代发 SUPERSEDED、墓碑发 TOMBSTONED notice）
mnemo update <id> < event.json      # 按 id 改
mnemo delete <id>                   # 按 id 删
mnemo merge <keep> <drops...> --yes # v3.8：合并去重，drop 记墓碑不物理删除，需 --yes 确认
# v3.9 P3-a / v4.0：候选池与消息审核（候选不进检索/统计/brief；UI 零改动）
mnemo pending add < event.json      # 注入一条候选（stdin：{event,when,scope,review_if,...} 或 {raw,payload}）；scope 取 situated|standing|unset（缺省 unset），review_if 为收回条件字符串；自动归当前未关闭批次
mnemo pending list [--all]          # 列候选（默认仅 pending；n 为展示序号）
mnemo pending check [--emit-summary] # 触发检测：pending≥5 且有新批时 triggered=true；--emit-summary 输出摘要 JSON（首行批次码+编号列表≤10），并置 notified 防重推
mnemo pending apply --reply "收 3 5" --src origin [--code 批次码] [--reason 驳回理由]  # 主人回复执行：收 n / 收 all / 跳（--reason 仅用于跳）
mnemo pending accept <序号...|all> --src origin|weixin_home [--code 批次码]  # 直接收，scope/review_if 随 payload 透传落库
mnemo pending skip --src origin|weixin_home [--code 批次码] [--reason 驳回理由]  # 本批全跳，理由写 pending_rejected.jsonl.reason_note 与审计
mnemo pending expire                # 14 天 TTL 扫描 → pending_rejected.jsonl
mnemo recent [N]                    # 最近 N 条
mnemo embed [--rebuild]             # 补缺嵌入 / 全量重建索引
mnemo similar <id> [--k 5]          # 以某条为种子找相近
mnemo status                        # 模型/依赖/索引健康自检
mnemo lint [--fix]                  # 体检：默认 dry-run 只报不动；--fix 仅修安全项
mnemo export [--out 路径]            # 导出备份 zip（不指定则写默认下载目录）
mnemo import < zip>                 # 从备份恢复（库非空默认拒绝，需 --force）；v3.5 起自动重建语义索引并打印 coverage
```

输出约定：`search` / `get` / `recent` / `brief` 输出固定 JSONL（一行一条 JSON，空结果无输出）；`timeline` 输出每日一行 `{"date","items":[...]}`（缺 when 的尾桶 date 为 `"null"` 并带 `when_inferred:true`）。检索通道标记走 stderr 一行 `mnemo mode: semantic|keyword`，brief 走 `mnemo mode: brief:semantic|brief:keyword`，均不进 JSONL；结构化提示走 stderr 一行 `mnemo notice: {"code","level","message"}`（W001–W010 / E001–E002 / v3.6 新增 E_supersedes_dangling、E_supersedes_cycle、W_supersedes_multi_successor、SUPERSEDED / v3.8 新增 W_merge_direction、W_attachment_missing、TOMBSTONED），App 会内联渲染；`status` 输出 JSON 含 `mode` 字段。
坐标模式零结果时发 `EMPTY_FILTERED` notice 且不降级，用户可移除坐标转全库模式（显式切换，非自动降级）。

v3.6 检索可解释：`search --explain` 时，每个候选一条 `mnemo explain: {id,raw_cos,lexical,recency_factor,sort_score,hit_reason}` 走 stderr，末条 `mnemo explain summary: {recalled,filtered,hit,returned}`；`hit`=`returned`=经 k/limit 截断后的命中返回数（非召回数）。`hit_reason` 为闭合枚举 `semantic|keyword|fallback|filtered_by_min`，被 `--min` 剔除的标 `filtered:true`。正式结果行字段集不变，agent 不得把 explain 行当检索结果。
`--min`（默认 0.42）是**语义相似度阈值，仅在语义通道生效**：关键词模式的分数是词命中率（命中词数/查询词数），与相似度不同口径，不走 min 过滤；因此 `filtered_by_min` 只出现在语义路径。这是对 v3.5 既有口径的沿用，关键词模式传 `--min` 不影响结果。
v3.6 失效链：常规 search 不返回已被取代的旧条；`get <旧id>` 会发 `SUPERSEDED` notice 指明接任 id。写入（add/update）带 `supersedes` 时硬校验悬空引用与成环，违规拒写。

v3.6 统计与待办：`stats` 输出单个 JSON（total/by_cat/by_dim/people_top10/last_7d/last_30d/earliest_when/latest_when/superseded_count/todo_open），不读向量；`todos` 输出现役 `#待办`，按 when 升序、缺 when 落尾，行格式与 search 同构。二者只输出结构化数据，人类视图交 UI。**待办判定（单一口径）**：含 `#待办`（tag 或 event 文本）且**不含 `#已办`**、未归档、未被新条通过 supersedes 取代——`tags:["#待办","#已办"]` 视为已完成，不进 todos。`#已办` 作为任务级状态标签，以当前条自身标签判定即可。**D5 约束**：`stats.todo_open` 与 `todos` 条数同源（同一判定函数 `_is_open_todo`），agent 可据此互相校验。

v3.7 主动召回与时间线：
- `brief` 取近 `--days`（默认 7）天内事件（when 缺回落 created，超窗/未来不纳入），按 **语义相关 + 近因 + 未办待办** 加权输出 `--k`（默认 5）条 JSONL（行格式与 search 同构），stderr 出汇总 `mnemo brief summary: {...}`。有 `--q` 且语义环境就绪时走 `mode brief:semantic`（权重 semantic 0.55 / recency 0.30 / todo 0.15）；**无 `--q` 或语义不可用时退化** `mode brief:keyword`（仅 recency 0.85 + 待办 0.15），不生成自然语言夜报。被取代/墓碑/归档条不进召回。默认路径（近因+待办）与 `--q` 路径（叠加语义相关）区分力由验收 fixture 比对。
- `timeline [--from/--to]` 按 D3 每日一行 `{"date","items":[{"id","when","event","cat","people"}]}` 输出，日期升序、日内按 when 升序；被取代/墓碑/归档条不出现；**缺 when 的条目落尾到 `"date":"null"` 专用桶并标 `when_inferred:true`**（不输出空日）。有区间过滤时缺 when 条目不参与。

v3.8 合并去重与附件引用：
- `mnemo merge <keep> <drops...> --yes`：把每个 drop 的 `quotes`/`tags`/`links` 归拢到 keep（去重保序），drop **不物理删除**、在自身标 `tombstoned_by:<keep>` 作为墓碑。`--yes` 必填防误操作。方向校验：若某 drop 的 `supersedes` 含 keep（它是 keep 的接任新条），报 `W_merge_direction` 并跳过该 drop。幂等：已合并进 keep 的 drop 再 merge 不重复吸收。常规 search/stats/todos/brief/timeline **默认排除墓碑条**；`get <墓碑id>` 仍可见并发出 `TOMBSTONED` notice（含 keep id）。
- 附件 `attachments`（可选）：数组，每项 `{type:image|audio|file, ref, alt}`；**只存引用不搬字节**。`alt` 纳入关键词与语义检索文本；`search --attached image|audio|file` 只返回含该类型附件的条目；引用形状不合规只发 `W_attachment_missing` notice、不阻断写入。ref 指向日记/会话资源通道（如 `diary/123#res/45`），CLI 只验"存取/过滤/告警"，**UI 缩略图渲染为双方联调项**，不并入 mnemo 单方闭环。

## 条目字段

- `when`：事发时间 ISO8601，如 `2026-11-26T18:30+08:00`（缺省 = 当下；import 缺 when 写 null 并标 `when_inferred:"import"`，读取/更新会保留该标记）
- `people`：人物数组，一人一个标准写法，别名不入（"他""她"不行）
- `event`：事件一句话（必填）；主谓宾 + 明确动词（"决定了""更换了"），实体名（人/项目/设备/App）必须出现
- `tags`：标签数组；分类用 `cat:` 前缀；状态型条目标 `#状态`
- `quotes`：原文引用数组，带说话人前缀 `"说话人：『原文』"`，不超 3 句
- `source`：`session/<id>` 或 `diary/<id>`；状态型更新时新条 `links` 旧条，旧条不删
- `supersedes`（v3.6，可选）：本条取代的旧事件 id 数组，如 `["evt-20261201-xxx"]`；旧条内容不改，失效状态记在 state.json。写入时硬校验引用存在与无环（悬空/成环拒写）；常规检索默认不返回被取代条。`#待办` 完成用新条带 `#已办` 并 `supersedes` 旧待办条，不回头改旧条
- `attachments`（v3.8，可选）：附件引用数组 `[{"type":"image","ref":"diary/123#res/45","alt":"蓝花瓶"}]`；type 取 image/audio/file，只存引用不搬字节；alt 可被检索；引用失效只报 `W_attachment_missing`
- `tombstoned_by`（v3.8，可选，系统写入）：本条被 merge 合并入的 keep id；带此字段即为墓碑，常规检索/统计不出现，`get` 仍可见并发 `TOMBSTONED` notice。agent 不手写此字段
- `scope`（v4.0，可选）：口径作用域 `situated`（具体情境）/ `standing`（长期偏好）/ `unset`（待定）；缺省 `unset`，旧事件读时补默认，不回填历史行。`pending add` 校验枚举（非法 `E_pending_bad_scope`），`pending accept` 随 payload 透传落库
- `review_if`（v4.0，可选）：口径收回条件字符串，缺省 `""`；与 `scope` 同路径透传。驳回理由另存 `pending_rejected.jsonl.reason_note` 与 `pending_audit.jsonl.reason_note`（原 `reason` 保持 `skip`/`ttl` 机器码）

## 语义检索

### 形态

- CLI 进程内计算：不常驻、不开端口、跑完即退
- 全本地，记忆内容不出设备

### 安装与卸载（UI 手动，不进 APK）

- 语义检索的模型与独立运行环境均由 App 记忆页的 UI 管理，agent 不直接安装、不直接删除。
- agent 判断语义检索是否可用：执行 `mnemo status`；报未启用时照常用关键词检索，并提示用户可在 App 里开启，不自行尝试安装。
- 安装/卸载的进度与结果由 UI 呈现；无论装或卸，关键词检索与 `add` 记录都不受影响。
- 卸载会回收空间并退回关键词检索——具体释放多少、删哪些目录由 UI 决定，agent 不假设路径或体积。

决策门：首次启用需联网；离线则按钮置灰，基础记录不受影响。

### 语义排序时间权重（--recency）

- `mnemo search --semantic --recency 0..1`：默认 0.45；0 = 关闭 = 纯相似度（top-k 逐 id 与旧版一致）
- 两段式（v3.5）：召回集合由 raw 分（cos+lexical，clamp 到 [0,1]）过 0.42 决定，与 r 无关；recency 系数只对已召回候选重排，绝不改变命中集合
- 只动语义排序，不动关键词模式、不动 k 截断；总分 clamp 到 [0,1] 与 --min 阈值同口径
- `sort_score = raw × (1 - r + r × recency_factor)`；时间基准 when，缺失回落 created
- recency 分档：≤7天 ×1.00 / ≤30天 ×0.92 / ≤90天 ×0.80 / ≤365天 ×0.65 / 更早或无日期 ×0.55

### 索引与检索

- `vectors.jsonl` 每行：`{id, hash(正文SHA256), dim, model, vec}`；正文/模型任一变化即重算，换模型整库重建
- `add` 时环境可用顺手补嵌（一次命令只启动一次 venv）；整理/删除后 `embed --rebuild`
- 语义检索一次载入索引、venv 内 numpy 批量算余弦、只回传 TopK（不再逐条冷启动/全量读索引）；打分含词面加权、轻度时间衰减、archived 降权，归一化后低于 `--min`（默认 0.42）不进结果；默认 `--k 5`
- 中文 query 无空格时按整串+二元词切分，不依赖空格；语义零结果自动回退关键词并标注 mode
- 回退链：语义环境缺失/tokenizer 失败 → 静默关键词；索引缺条 → 现场补算；维度/模型不符 → 重建；语义算出向量但零结果 → 关键词。**任何失败不阻止写入**
- 单写者锁（fcntl.flock）保护 append/整体写，避免多会话并发丢数据；导出/恢复不覆盖既有库（非空默认拒绝，需 --force）

## 备份与恢复

- export 包含 `events.jsonl` + `taxonomy.yml`，zip 内 manifest（version=2, count, sha256）；`--out` 可指定 zip 路径，不指定写默认下载目录（跟随环境，不写死项目名）
- import 兼容旧格式（version=1，仅 events+manifest）；先验 sha256 再逐行验 JSON 原子写入
- `vectors.jsonl` 与语义检索环境均为派生/可再生数据，不进备份
- 恢复顺序：铺骨架 → import（v3.5 起自动重建索引，无需再手动 embed）

## 词表（taxonomy.yml）

- v3 结构：`schema_version: 3` + cats / people / dims（维度值） / aliases（精确别名）；文件缺失或损坏即降级（fail-open），删除文件 = 不启用词表，一切放行
- 旧格式词表（仅 cats/people、无 schema_version）自动按 v3 内存升级（补 dims 三键 地点/项目线/场景 + 空 aliases），立即启用纲/维注册；不改写文件，首次注册新值时落盘为 v3
- 降级态：注册/首次提示/同义提示/护栏/别名停用，但维度过滤基于事件 tags 字面匹配照常工作，历史数据可检索
- 写入侧软校验：新纲/新维度首次提示、新值静默、同义（编辑距离≤1 或内置拼音小表）提示 W005、保留名拒绝 E002、多纲拒绝 E001、护栏 len(dims)>8 提示 W006；均不阻断写入
- alias 精确命中归一 canonical（不模糊）：查询侧与写入侧均生效，写入时 `维度:值` 的值部分（含 cat 与自定义维度）同样归一；只改 aliases，绝不改历史事件数据
- 用户经 App 词表页维护 cats/people 与别名；dims 由程序维护、UI 保真不抹除；词表页可只读看用量统计、单独导出/导入 v3 词表 yaml
- `search --alias-display` 让输出按 canonical 的首个别名展示（P3），不改变存储与过滤

```yaml
schema_version: 3
cats: [决定, 约定, 项目, 环境, 家人, 其他]
people: [主人, 瑶瑶, 阿拾]
dims:
  地点: [重庆, 北京]
  项目线: []
  场景: [验收, 复测]
aliases:
  瑶瑶: [瑶]
```

## lint 体检（默认 dry-run，只报不动）

- `mnemo lint`：逐条打印 `{级别} {id} events.jsonl:{行号} {描述} -> 建议动作`，结尾汇总 `W:n / E:n`
- `mnemo lint --fix`：仅修三类安全项并打印前后值——别名归一（按 taxonomy.aliases）、值首尾空格、大小写统一；其余规则只报不修
- 8 条规则：W_dim_unknown（维度不在 dims）/ W_val_unknown（值不在词表无别名）/ W_cat_unknown（cat 不在六纲）/ W_people_unknown（人不在词表）/ W_dup_suspect（同日正文前 40 字符相近，正文 <20 字跳过；输出配对 id）/ W_stale_todo（`#待办` 未归档超 30 天）/ E_id_dup（同 id 多行）/ W_when_missing（when 为空；带 when_inferred 标记的推断/导入事件不报）
- v3.6 新增 3 条：E_supersedes_dangling（supersedes 指向不存在 id）/ E_supersedes_cycle（supersedes 成环或自指，与写入同一判定函数）/ W_supersedes_multi_successor（一条旧条被多条新条接任，只报不拦；检索取 when 最新的接任者）
- v3.8 新增的 W_merge_direction / W_attachment_missing / TOMBSTONED 属**命令期 notice**（merge/add/get 路径），不是 lint 规则，lint 不检这三项
- 配合检索三件套翻欠账：`mnemo search --q "#待办" --mode keyword`；翻项目线：`mnemo search "项目线:X" --mode keyword`；翻时段：`--from/--to`

## 健康检查与修复边界

流程两步：先检查出问题清单 → 用户勾选 → 按清单修复。无一键全修。

| 文件 | 性质 | 缺失时 | 损坏时 |
|---|---|---|---|
| `mnemo.py` | 程序资产 | 自动重铺 | 自动重铺 |
| `state.json`（v3.6） | 派生索引 | 从 events 静默重建 | from-scratch 重算（events_sha 自检） |
| 语义检索环境 | 可再生物（UI 管理） | UI 重装 | UI 卸载后重装 |
| `taxonomy.yml` 空骨架 | 结构文件 | 可恢复（行为不变） | 只报告 |
| `taxonomy.yml` 含内容 | 用户数据 | 不自动重建 | 只报告，不动 |
| `events.jsonl` | 核心数据 | 不重建；报错并建议 import | 只报告 + 备份建议，绝不覆盖 |
| `vectors.jsonl` | 派生数据 | 自动重建 | 自动重建 |

三条铁律：只补缺失、只重置派生；永不覆盖有内容的文件；核心数据损坏只报警不动手。

### 写入铁律（events.jsonl 编辑边界，D7 定档）

- **系统自动流程**（add/import/derive/重建/后台任务）一律 append-only，绝不改写历史行。
- **显式编辑命令**（update / delete / merge）是例外：由人明确指定 id（merge 还需 `--yes`）时，允许在**单事务原子改写**命中行——`update` 改字段、`delete` 删行、`merge` 给 keep 归拢字段并给 drop 标 `tombstoned_by`。命令输出即审计轨迹（stdout 回执 + notice）。
- 墓碑依赖事件字段 `tombstoned_by` 而非仅存 state.json，是为保证 state 重建后合并信息不丢失（drop 不会复活）；这是受控例外，不是随意覆写。
- agent 只读不修：除上述显式命令外，任何自动流程不得借"自愈/修正"名义改写 events。

### v3.9 P3-a 消息审核（安全口径，写死不许美化）

- **这是"上下文判定 + 审计"，不是字段级硬鉴权**。CLI 侧只能硬验"来源标记是否家庭通道白名单"（`--src` ∈ `origin` / `weixin_home`）；`group`/`other`/缺失直接拒执行（E_pending_src_denied）+ 审计。
- "回复者是不是主人本人"由 agent 按对话上下文认定，CLI 无字段级保证；"转发/他人代答无效"依赖批次码 + 仅最近批次 + 来源白名单三重约束与 agent 上下文判断，**不是密码学保证**。
- 三道硬闸：① 来源白名单 `--src`；② `pending_audit.jsonl` 记录 accept/reject/expire/refuse，只增不改；③ 批次防呆码（单批免码，多批必须 `K7Q2 收 1` 前缀，缺码拒执行）。码只防误触，不做身份判定。
- 降级（fail-open）：推送失败候选原样保留，不告警不阻断。推送接线与候选生成器属 P3-b（本期不做，宿主 agent 侧另行接入）。`last_push_error` 由**宿主**在推送失败时写入 `pending_state.json`，CLI 不写此字段，只初始化、读取并在 `mnemo status` 展示。
- 验收项：a 触发 / b 收后落库与 add 一致 / c 跳全批 rejected / d 来源白名单与多批码拒执行 / e 14 天 TTL / f 候选不进检索统计 brief / g 批次规则 / h 审计完备。

**v3.9/v4.0 错误码**（符号命名空间，不占 W001–W010/E001–E002）：`W_pending_batch_multi`（多批缺码）、`E_pending_src_denied`（来源非白名单）、`E_pending_code_missing`（多批无码）、`E_pending_bad_spec`（序号非法）、`E_pending_batch_unknown`（批次码不存在/已关闭）、`E_pending_bad_reply`（回复无法解析）、`PENDING_TTL`（TTL 过期 notice）、`PENDING_ACCEPTED`/`PENDING_SKIPPED`（结果 notice）；**v4.0 新增** `E_pending_bad_scope`（scope 不在 situated|standing|unset）、`E_pending_bad_review_if`（review_if 非字符串）。

> P3 宿主侧接线（推送、候选生成、回复认定、fail-open 写入）见 `~/.hermes/mnemo/docs/P3消息审核-宿主侧接线指南.md`（随包安装，全文不在此重复）。

## 配套 UI 行为约定（摘要）

- 词表页：分类（单选）/人名（多选）两分区，停用需二次确认，空状态提供"启用词表"，页脚固定提示
- 健康检查页：列表状态与建议操作；勾选执行；涉及用户数据按钮置灰；索引过期提供"重建索引"（显示预计耗时）；语义启用时提供"卸载语义检索"
- UI 只做渲染与触发，不解析修复逻辑，不自动修复/清理，不开常驻服务、不开端口
- 数据契约不变：events.jsonl 仍是唯一真相源

## 排坑

- `command not found: mnemo` → 骨架未部署，应由安装向导创建
- 库非空时 `import` 拒绝，恢复需空库或 --force
- 坐标零结果发 `EMPTY_FILTERED`、`add` 缺 when 发 `W001`、import 缺 when 标 null+`W002`——这些都是 notice，不是错误，照常处理
- `add`/`update` 走 stdin；底层为临时文件+rename 原子重写，不断电不坏
- 事件条目保持一句话；生活叙事交日记应用
- 重装向导不覆盖数据；语义检索环境由 UI 管理，重装不自动删

## 附录：notice 符号码映射（编号一经占用不得重排）

| 符号 | 级别 | 含义 | 引入版本 |
|---|---|---|---|
| W001–W010 | warn | add/import/词表/多纲/扫描池等既有提示 | ≤v3.5 |
| E001 / E002 | error | 多纲 / 保留名维度 | ≤v3.5 |
| E_supersedes_dangling | error | supersedes 指向不存在 id | v3.6 |
| E_supersedes_cycle | error | supersedes 成环或自指 | v3.6 |
| W_supersedes_multi_successor | warn | 一条旧条被多条新条接任 | v3.6 |
| SUPERSEDED | notice | get 命中被取代条 | v3.6 |
| EMPTY_FILTERED | notice | 坐标模式零结果 | ≤v3.5 |
| W_merge_direction | warn | merge 方向违反先后（drop 曾取代 keep），跳过该 drop | v3.8 |
| W_attachment_missing | warn | 附件 ref 形状不合规 / 可能失效，不阻断写入 | v3.8 |
| TOMBSTONED | notice | get 命中墓碑条（已 merge 入 keep） | v3.8 |

> 说明：v3.6 起新码采用**符号命名**而非数字编号，与 W001–W010/E001–E002 数字序列互不占用；本表为权威清单，新增符号只追加、不重排。
