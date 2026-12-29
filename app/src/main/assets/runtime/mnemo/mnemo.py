#!/usr/bin/env python3
"""mnemo — 外接记忆事件流水 CLI（基础功能仅 python3 标准库；语义检索可选）。

一行一条 JSON，存于 ~/.hermes/mnemo/events.jsonl（append-only）。
命令：add/search/get/update/delete/recent/export/import/embed/similar/status
      v3.6：search --explain/--include-superseded（分解分走 stderr，不污染结果行）
      v3.6：stats（聚合 JSON，不读向量）/ todos（现役待办，与 search 行格式同构）
      v3.7：brief（主动召回，近因+语义+未办待办加权）/ timeline（按日分组事件流水）
      v3.8：merge（合并去重+墓碑）/ 附件 attachments（引用+alt 检索+--attached 过滤）
约定：add/update 从 stdin 读 JSON；search/get/recent/brief 输出 JSONL；错误走 stderr。
语义检索：依赖独立 venv（~/.hermes/mnemo/venv/bin/python），缺失时静默退关键词，
         任何向量环节失败都不阻止写入。

五维检索（v2.6）：纲 cats + 坐标 五维（when/people/地点/项目线/场景）。
检索语法：位置 token `维度:值`，`值1|值2` 维内 OR，`|` 一律 OR、`:` 只拆第一个，
CLI 层无引号语义；违规值跳过并 W004。排序契约见 4.10（含 null 兜底）。

v3.6（F1 失效链 + F2 可解释）：新条可选 supersedes:[旧id]，旧条不改写；
失效状态记在派生 state.json（events_sha 自检，可整段重建，不进备份）；
常规检索默认排除被取代条，--include-superseded 放行并标 superseded_by；
get 命中被取代条发 SUPERSEDED notice。写入硬校验 dangling/cycle（与 lint 同一函数）。

v3.7（F5 brief + F6 timeline）：brief 复用 v3.5/v3.6 评分中间量，按
语义相关+近因+未办待办加权召回近 N 天；无模型或空 query 退化 mode brief:keyword。
timeline 按 D3 每日一行 JSON 输出，被取代/墓碑条不出现，缺 when 落尾并标 when_inferred。

v3.8（F7 merge + F8 attachments）：merge 把多个 drop 的 quotes/tags/links 归拢到 keep，
drop 不物理删除、记 tombstoned_by 墓碑（从事件派生 state.tombstoned），常规检索/统计排除墓碑；
方向校验 W_merge_direction，幂等不重复吸收。attachments 只存 {type,ref,alt} 引用不搬字节，
alt 纳入关键词/语义检索，--attached 过滤，引用失效只报 W_attachment_missing（UI 缩略图联调项）。
"""
import sys
import os
import json
import hashlib
import tempfile
import zipfile
import argparse
import subprocess
import random
import uuid
import re
from datetime import datetime, timezone, date
import fcntl

HOME = os.environ.get("HOME", "/root")
DATA_DIR = os.path.join(HOME, ".hermes", "mnemo")
EVENTS = os.path.join(DATA_DIR, "events.jsonl")
VECTORS = os.path.join(DATA_DIR, "vectors.jsonl")
STATE = os.path.join(DATA_DIR, "state.json")       # 派生索引（失效链/墓碑），events_sha 自检，不进备份
TAXONOMY = os.path.join(DATA_DIR, "taxonomy.yml")
MODELS = os.path.join(DATA_DIR, "models")
VENV_PY = os.path.join(DATA_DIR, "venv", "bin", "python")
EMBED_MODEL = "bge-small-zh-int8"
EMBED_DIM = 512
BACKUP_DIR = os.environ.get("MNEMO_BACKUP_DIR") or os.environ.get("XDG_DOWNLOAD_DIR") or os.path.join(HOME, "Download")
# v3.9 P3-a：pending 候选池与消息审核（独立文件，不混入 events）
PENDING = os.path.join(DATA_DIR, "pending.jsonl")
PENDING_REJECTED = os.path.join(DATA_DIR, "pending_rejected.jsonl")
PENDING_AUDIT = os.path.join(DATA_DIR, "pending_audit.jsonl")
PENDING_STATE = os.path.join(DATA_DIR, "pending_state.json")
PENDING_TTL_DAYS = 14
PENDING_SRC_ALLOW = ("origin", "weixin_home")

# 扫描池上限（5.2）：打分前按 created 写入序取前 N 条进入候选池，默认 20000。
MAX_SCAN_DEFAULT = 20000
# 维度保留名（4.4）：不得作为自定义维度名注册。
RESERVED_DIM_NAMES = {"cats", "dims", "when", "people", "cat", "tags", "dim"}
# 内置维度名（五轴里走标签的三个 + 纲）。
BUILTIN_DIM_NAMES = {"地点", "项目线", "场景", "cat"}

DEFAULTS = {
    "id": None,
    "when": None,
    "people": [],
    "event": "",
    "tags": [],
    "quotes": [],
    "source": None,
    "created": None,
    "links": [],
    "archived": False,
    "supersedes": [],   # v3.6 F1：本条取代的旧 id 列表（可选字段，旧数据 fail-open）
    "attachments": [],  # v3.8 F8：附件引用 [{type,ref,alt}]，只存引用不搬字节（可选，fail-open）
    "scope": "unset",   # v4.0：口径作用域 situated|standing|unset（可选字段，旧数据读时补默认）
    "review_if": "",    # v4.0：口径收回条件（可选字段，旧数据读时补默认）
}
SCOPE_ENUM = ("situated", "standing", "unset")
BUSINESS_FIELDS = ("when", "people", "event", "tags", "quotes", "source")

# ---------------- notice 结构化（W001-W010 / E001-E002）----------------
# 每条 notice = {code, level, message}；全部走 stderr，不污染 stdout 的 JSONL。
_NOTICES = []


def notice(code, message, level="warn"):
    _NOTICES.append({"code": code, "level": level, "message": str(message)})


def flush_notices():
    for n in _NOTICES:
        print("mnemo notice: " + json.dumps(n, ensure_ascii=False, separators=(",", ":")), file=sys.stderr)
    del _NOTICES[:]


def err(msg, code=None):
    if code:
        notice(code, msg, "error")
        flush_notices()
    print("mnemo: " + str(msg), file=sys.stderr)
    sys.exit(1)


def now_iso():
    """本地时区 ISO8601（带偏移），跟随设备/guest 时区。"""
    return datetime.now().astimezone().isoformat(timespec="seconds")


def _tz_offset_stamp():
    return datetime.now().astimezone().strftime("%Y%m%d-%H%M%S%z")


def make_id(when_value):
    date_part = ""
    try:
        date_part = datetime.fromisoformat(when_value).strftime("%Y%m%d")
    except Exception:
        date_part = datetime.now().astimezone().strftime("%Y%m%d")
    ms = int(datetime.now().timestamp() * 1000) % 1000000
    rnd = os.urandom(2).hex()[:3]
    return "evt-{}-{}-{}".format(date_part, "%06d" % ms, rnd)


def _when_missing(item):
    """when 缺失态：无键、None、空串都算缺失（4.1 null 合法待修正态）。"""
    w = item.get("when")
    return w is None or (isinstance(w, str) and not w.strip())


def normalize(raw, for_update=False, fill_when=False):
    if not isinstance(raw, dict):
        err("条目必须是 JSON 对象")
    item = {}
    for key, default in DEFAULTS.items():
        val = raw.get(key, default)
        item[key] = val
    # D2：when_inferred 非 DEFAULTS 键，须显式透传，否则读取链路 normalize 会丢标
    if raw.get("when_inferred") is not None:
        item["when_inferred"] = raw["when_inferred"]
    # v3.8 F7：tombstoned_by 非 DEFAULTS 键，显式透传（被 merge 合并且指向保留条）
    if raw.get("tombstoned_by") is not None:
        item["tombstoned_by"] = raw["tombstoned_by"]
    # v3.8 F8：attachments 字段护栏——只保留 {type,ref,alt} 合法项，畸形降级为空（fail-open）
    item["attachments"] = _valid_attachments(item.get("attachments"))
    # v4.0：scope/review_if 读时补默认并护栏（旧数据无键、非法值均 fail-open 归默认）
    if item.get("scope") not in SCOPE_ENUM:
        item["scope"] = "unset"
    if not isinstance(item.get("review_if"), str):
        item["review_if"] = ""
    for key in ("people", "tags", "quotes", "links"):
        if not isinstance(item[key], list):
            item[key] = []
    if not isinstance(item["archived"], bool):
        item["archived"] = bool(item["archived"])
    if not item.get("event"):
        err("事件(event)不能为空")
    if not for_update:
        if fill_when and _when_missing(item):
            item["when"] = now_iso()
        if not item.get("id"):
            item["id"] = make_id(item["when"])
        if not item.get("created"):
            item["created"] = now_iso()
    return item


def normalize_import(raw):
    """import 专用（4.1）：when 缺失写 null + when_inferred=import，不填充当下时刻。"""
    item = normalize(raw)
    if _when_missing(raw):
        item["when"] = None
        item["when_inferred"] = "import"
        notice("W002", "导入条目缺 when，标记 null（可被全库模式召回，建议 update --when 修正）")
    return item


def read_all():
    if not os.path.isfile(EVENTS):
        return []
    out = []
    with open(EVENTS, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                out.append(normalize(json.loads(line)))
            except Exception:
                continue
    return out


# ---------------- v3.6 F1/F7：派生索引 state.json（可弃可重建，不进备份）----------------

def _events_sha():
    """events.jsonl 内容 hash；文件不存在视为空库 hash，供 state 自检。"""
    h = hashlib.sha256()
    if os.path.isfile(EVENTS):
        with open(EVENTS, "rb") as f:
            for chunk in iter(lambda: f.read(65536), b""):
                h.update(chunk)
    return h.hexdigest()


def _successor_time(item):
    """接任者排序键：when 缺失回落 created（与 _sort_time_value 同口径）。"""
    return item.get("when") or item.get("created") or ""


def rebuild_state():
    """从 events.jsonl 全量重算 state.json。任何损坏/缺失都走这里，不读不修复旧 state。"""
    items = read_all()
    by_id = {it.get("id"): it for it in items if it.get("id")}
    superseded = {}     # 旧id -> [接任id...]（按 when 降序，现役代表取 [0]）
    for it in items:
        iid = it.get("id")
        if not iid:
            continue
        for old in (it.get("supersedes") or []):
            if old in by_id:                     # dangling 由 add 写入时硬拒；这里只接纳存在的
                superseded.setdefault(old, []).append(iid)
    for old, succs in superseded.items():
        # 去重 + 按接任者 when 降序（多条接任时现值代表取最新）
        succs = list(dict.fromkeys(succs))
        succs.sort(key=lambda sid: _successor_time(by_id.get(sid, {})), reverse=True)
        superseded[old] = succs
    tombstoned = {}     # v3.8 F7：被合并id -> 保留id（从事件 tombstoned_by 派生）
    for it in items:
        iid = it.get("id")
        keeper = it.get("tombstoned_by")
        if iid and keeper and keeper in by_id and keeper != iid:
            tombstoned[iid] = keeper
    state = {
        "version": 1,
        "events_sha": _events_sha(),
        "superseded": superseded,
        "tombstoned": tombstoned,
        "generated_at": now_iso(),
    }
    os.makedirs(DATA_DIR, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix="state-", suffix=".json", dir=DATA_DIR)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(state, f, ensure_ascii=False, separators=(",", ":"))
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, STATE)
    except Exception:
        try:
            os.unlink(tmp)
        except OSError:
            pass
    return state


def ensure_state():
    """读 state；events_sha 不一致或文件损坏则静默全量重建（派生可弃铁律）。"""
    try:
        with open(STATE, "r", encoding="utf-8") as f:
            state = json.load(f)
        if state.get("version") == 1 and state.get("events_sha") == _events_sha():
            if "superseded" in state and "tombstoned" in state:
                return state
    except Exception:
        pass
    return rebuild_state()


def _active_superseded(state=None):
    """返回 {旧id: 现役接任id}（多条接任取 when 最新者）。"""
    state = state or ensure_state()
    return {old: (succs[0] if succs else None)
            for old, succs in (state.get("superseded") or {}).items() if succs}


def _active_tombstoned(state=None):
    """v3.7 供 brief/timeline 排除墓碑：返回 {被合并id: 保留id}（v3.8 F7 从事件派生）。"""
    state = state or ensure_state()
    return {k: v for k, v in (state.get("tombstoned") or {}).items() if k}


# ---------------- v3.8 F7/F8：合并墓碑与附件引用 ----------------

def _valid_attachments(raw):
    """F8：附件数组护栏——只保留 {type,ref,alt} 形状合法的项，畸形的丢弃（fail-open）。"""
    out = []
    if not isinstance(raw, list):
        return out
    for a in raw:
        if not isinstance(a, dict):
            continue
        typ, ref = a.get("type"), a.get("ref")
        if typ not in ("image", "audio", "file") or not isinstance(ref, str) or not ref:
            continue
        out.append({"type": typ, "ref": ref, "alt": str(a.get("alt") or "")})
    return out


def _attachment_alt_text(it):
    """F8：把附件的 alt 拼进可检索文本（关键词检索覆盖 alt）。"""
    return " ".join(str(a.get("alt") or "") for a in (it.get("attachments") or []) if isinstance(a, dict))


def _check_attachment_refs(items):
    """F8：引用查不到只报 W_attachment_missing（只报不拦，UI 联调项）。
    ref 形如 diary/<id>#res/<n>；这里只做基本形状与目的库是否存在的轻量校验，不解析资源本体。"""
    for it in items:
        for a in (it.get("attachments") or []):
            if not isinstance(a, dict):
                continue
            ref = str(a.get("ref") or "")
            # 形状：diary/...#res/... 或以已知前缀开头；畸形引用报缺失提示
            ok = ("#res/" in ref) or ref.startswith(("diary/", "session/", "file/"))
            if not ok:
                notice("W_attachment_missing",
                       "附件引用可能失效: {} (id={})".format(ref, it.get("id")), "warn")


def _merge_direction_issue(keep, drops, items):
    """F7 W_merge_direction：不许合并「曾取代 keep 的新条」——若某 drop 的 supersedes 含 keep，
    说明 drop 是 keep 的接任新条，反向合并违反先后。返回违规 drop id 列表（只报并跳过）。"""
    bad = []
    for d in drops:
        did = d.get("id")
        if did and keep.get("id") in (d.get("supersedes") or []):
            bad.append(did)
    return bad


def _supersedes_issues(items, item):
    """纯判定：返回 item 的 supersedes 问题列表 [(符号码, 描述)]，写入与 lint 共用（D1 同一函数）。
    items 为库内全部条目（item 若已在库中，应已替换为新值）。"""
    issues = []
    ids = {it.get("id") for it in items if it.get("id")}
    succs = item.get("supersedes") or []
    if not isinstance(succs, list):
        return [("E_supersedes_dangling", "supersedes 必须是 id 数组")]
    for old in succs:
        if old not in ids:
            issues.append(("E_supersedes_dangling", "指向不存在的 id: " + str(old)))
    # 成环检测：边 = 新条 -> 其 supersedes 的旧条；从本条出发沿边 DFS，能回到自身即环。
    iid = item.get("id")
    graph = {}                                  # 新id -> [被取代的旧id...]
    for it in items:
        if it.get("id"):
            graph[it["id"]] = list(it.get("supersedes") or [])
    if iid:
        graph[iid] = list(succs)
        if iid in succs:
            issues.append(("E_supersedes_cycle", "自指"))
        else:
            seen = set()
            stack = list(succs)
            cycle = False
            while stack:
                node = stack.pop()
                if node == iid:
                    cycle = True
                    break
                if node in seen:
                    continue
                seen.add(node)
                stack.extend(graph.get(node, []))
            if cycle:
                issues.append(("E_supersedes_cycle", "环形取代"))
    return issues


def _validate_supersedes(items, item):
    """写入硬校验（D1 双轨）：dangling/cycle 任一问题即 err() 退出，先校验后落盘。"""
    issues = _supersedes_issues(items, item)
    if issues:
        code, desc = issues[0]
        err("supersedes " + desc, code)


def _lock_fd():
    os.makedirs(DATA_DIR, exist_ok=True)
    return os.open(os.path.join(DATA_DIR, ".write.lock"), os.O_RDWR | os.O_CREAT, 0o644)


def append_one(item):
    os.makedirs(DATA_DIR, exist_ok=True)
    line = json.dumps(item, ensure_ascii=False, separators=(",", ":")) + "\n"
    lfd = _lock_fd()
    try:
        fcntl.flock(lfd, fcntl.LOCK_EX)
        fd = os.open(EVENTS, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o644)
        try:
            os.write(fd, line.encode("utf-8"))
            os.fsync(fd)
        finally:
            os.close(fd)
    finally:
        fcntl.flock(lfd, fcntl.LOCK_UN)
        os.close(lfd)


def atomic_write_all(items, replace_all=False):
    os.makedirs(DATA_DIR, exist_ok=True)
    lfd = _lock_fd()
    try:
        fcntl.flock(lfd, fcntl.LOCK_EX)
        if not replace_all:
            latest = read_all()
            by_id = {it["id"]: it for it in items}
            for it in latest:
                if it.get("id") not in by_id:
                    items = list(items) + [it]
        fd, tmp = tempfile.mkstemp(prefix="events-", suffix=".jsonl", dir=DATA_DIR)
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                for it in items:
                    f.write(json.dumps(it, ensure_ascii=False, separators=(",", ":")) + "\n")
                f.flush()
                os.fsync(f.fileno())
            os.replace(tmp, EVENTS)
        except Exception:
            try:
                os.unlink(tmp)
            except OSError:
                pass
            raise
    finally:
        fcntl.flock(lfd, fcntl.LOCK_UN)
        os.close(lfd)


def display_alias_map(tax):
    """P3：canonical -> 首个 alias（4.11 S3 输出按 alias 展示）。"""
    out = {}
    for canonical, aliases in tax.aliases.items():
        if aliases:
            out[canonical] = aliases[0]
    return out


def apply_alias_display(item, amap):
    """把事件 tags/people 里的 canonical 值替换为 alias 展示（不改原数据，仅输出副本）。"""
    d = dict(item)
    tags = item.get("tags", []) or []
    nt = []
    for t in tags:
        if isinstance(t, str) and t.startswith("cat:"):
            v = t[4:].strip()
            nt.append("cat:" + amap[v] if v in amap else t)
        else:
            nt.append(t)
    d["tags"] = nt
    d["people"] = [amap.get(p, p) for p in (item.get("people", []) or [])]
    return d


def emit(items):
    for it in items:
        print(json.dumps(it, ensure_ascii=False, separators=(",", ":")))


def read_stdin_json():
    data = sys.stdin.read()
    if not data.strip():
        err("需从 stdin 读 JSON：mnemo add < event.json")
    try:
        return json.loads(data)
    except Exception as e:
        err("stdin 不是合法 JSON: " + str(e))


def find_by_id(items, ident):
    for i, it in enumerate(items):
        if it.get("id") == ident:
            return i, it
    return -1, None


def _first_cat(item):
    """多纲存量事件按首纲归位（4.2 S2）。"""
    for t in item.get("tags", []) or []:
        if isinstance(t, str) and t.startswith("cat:") and t[4:].strip():
            return t[4:].strip()
    return None


def _all_cats(item):
    out = []
    for t in item.get("tags", []) or []:
        if isinstance(t, str) and t.startswith("cat:") and t[4:].strip():
            out.append(t[4:].strip())
    return out

# ---------------- 词表 v3（4.12 降级契约 / 4.6 同义 / 4.11 别名）----------------
# 内置小型拼音表：覆盖常见汉字，用于 4.6「拼音全等」同义检测。
# guest 纯标准库无拼音包，按用户拍板退化为此小表；表外字不参与拼音判定，仅靠编辑距离。
_PINYIN_TABLE = {}


def _build_pinyin_table():
    # 常见字 → 全拼（无声调）。只收录记忆场景高频的人名/地名/常用字。
    groups = {
        "zhang": "张章长掌涨仗丈", "wang": "王汪亡网往忘", "li": "李理里立力丽历厉利",
        "zhao": "赵照兆找招朝", "chen": "陈晨沉称辰", "liu": "刘流留六柳",
        "yang": "杨阳洋羊样养", "huang": "黄皇晃煌", "zhou": "周州舟洲粥",
        "wu": "吴五午舞武物务", "xu": "徐许需须续", "sun": "孙损笋",
        "ma": "马码妈吗麻", "zhu": "朱珠猪竹主住注", "hu": "胡虎湖户护",
        "guo": "郭国果过锅", "he": "何和河合贺", "gao": "高告糕",
        "lin": "林临邻淋", "luo": "罗落洛螺", "zheng": "郑正争整政",
        "xie": "谢写鞋协", "song": "宋松送颂", "tang": "唐糖汤趟",
        "deng": "邓等灯登", "cao": "曹草操", "peng": "彭碰棚",
        "zeng": "曾增赠", "xiao": "肖笑小校晓孝", "tian": "田天甜填",
        "dong": "董懂动东冬", "pan": "潘盘判畔", "yuan": "袁源圆远元院",
        "cai": "蔡才彩采菜", "jiang": "蒋江将讲奖", "yu": "于余鱼雨语玉遇",
        "du": "杜度读独渡", "ye": "叶夜爷页业", "cheng": "程成城称承诚",
        "su": "苏素速诉", "wei": "魏伟卫为位味未", "lv": "吕绿旅律",
        "ding": "丁定订顶", "ren": "任人认仁", "shen": "沈身深神审",
        "yao": "姚瑶遥要药", "an": "安按暗案", "chang": "常长场厂唱",
        "chong": "重庆充虫重", "qing": "清青轻情请晴", "wan": "万完晚湾碗",
        "zhou2": "州舟", "yan": "严言眼烟盐", "zhi": "志智知直支只纸",
        "zhong": "中钟忠终众", "shan": "山闪善删", "xi": "西希洗喜细系",
        "nan": "南北难男", "bei": "北备被背杯", "dong2": "东冬懂动",
        "shang": "上商尚", "hai": "海害孩还", "tian2": "天天甜",
        "jin": "金今进近紧", "yin": "银音因饮印", "hua": "华花划话画",
        "mei": "美没每妹", "hao": "好号豪毫", "xing": "星行型姓醒",
    }
    for py, chars in groups.items():
        base = py.rstrip("0123456789")
        for ch in chars:
            _PINYIN_TABLE.setdefault(ch, base)


_build_pinyin_table()


def _pinyin_of(text):
    """整串拼音全等判定用：每个汉字的拼音拼接，表外字返回 None（退化为不判定）。"""
    out = []
    for ch in text.lower():
        if "\u4e00" <= ch <= "\u9fff":
            if ch not in _PINYIN_TABLE:
                return None
            out.append(_PINYIN_TABLE[ch])
        elif ch.isalnum():
            out.append(ch)
        else:
            return None
    return "".join(out) if out else None


def _edit_distance_le1(a, b):
    """编辑距离 ≤1（含相等）。"""
    if a == b:
        return True
    if abs(len(a) - len(b)) > 1:
        return False
    if len(a) == len(b):
        diff = 0
        for x, y in zip(a, b):
            if x != y:
                diff += 1
                if diff > 1:
                    return False
        return True
    if len(a) > len(b):
        a, b = b, a
    i = j = 0
    skipped = False
    while i < len(a) and j < len(b):
        if a[i] == b[j]:
            i += 1
            j += 1
        else:
            if skipped:
                return False
            skipped = True
            j += 1
    return True


def _is_similar(a, b):
    """4.6 同义判定：小写归一 + 编辑距离≤1，或拼音全等。"""
    a, b = str(a).lower(), str(b).lower()
    if a == b:
        return True
    if _edit_distance_le1(a, b):
        return True
    pa, pb = _pinyin_of(a), _pinyin_of(b)
    return bool(pa and pb and pa == pb)


class Taxonomy:
    """v3 词表内存模型。文件缺失/解析失败/旧格式无可用 cats+people → degraded=True（fail-open）；旧格式有 cats/people 则内存升级为 v3。"""

    def __init__(self):
        self.degraded = True
        self.schema_version = None
        self.cats = []            # 有序，保首次提示顺序
        self.people = []
        self.dims = {}            # dim名 -> [值...]
        self.aliases = {}         # canonical -> [alias...]
        self._reverse_alias = {}  # alias -> canonical

    def rebuild_reverse(self):
        self._reverse_alias = {}
        for canonical, aliases in self.aliases.items():
            for a in aliases:
                self._reverse_alias[str(a).strip()] = canonical

    def alias_of(self, value):
        """查询/写入侧精确别名归一（4.11）：alias → canonical，否则原值。"""
        return self._reverse_alias.get(str(value).strip(), value)


def load_taxonomy():
    """解析 v3；文件缺失/损坏/旧格式无可升级内容 → 降级模型（degraded=True）；旧格式有 cats/people → 内存自动升级 v3。"""
    t = Taxonomy()
    if not os.path.isfile(TAXONOMY):
        return t
    try:
        raw = open(TAXONOMY, "r", encoding="utf-8").read()
        # 极简 YAML 子集：顶层 key: 后接 '  - value'，或内联 [a, b, c]；aliases 用 canonical: [a, b]。
        top = {}
        section = None
        for line in raw.splitlines():
            s = line.rstrip()
            if not s.strip() or s.lstrip().startswith("#"):
                continue
            indented = s.startswith((" ", "\t"))
            st = s.strip()
            if not indented:
                section = None
                if ":" not in st:
                    continue
                key, _, rest = st.partition(":")
                key = key.strip()
                rest = rest.strip()
                if key in ("cats", "people"):
                    if rest.startswith("["):
                        top[key] = _parse_inline_list(rest)
                    else:
                        section = key          # 块列表：cats:\n  - 值
                        top[key] = []
                elif key in ("schema_version",):
                    top[key] = rest.split("#", 1)[0].strip()
                elif key in ("dims", "aliases"):
                    section = key
                    top[key] = {}
                continue
            if section and st.startswith("-"):
                value = st.lstrip("-").strip().split("#", 1)[0].strip()
                if value.startswith("cat:"):
                    value = value[4:].strip()
                if value and isinstance(top.get(section), dict):
                    top[section].setdefault("_list", []).append(value)
                elif value and isinstance(top.get(section), list):
                    top[section].append(value)   # cats/people 块列表
                continue
            if section == "aliases" and ":" in st:
                k, _, v = st.partition(":")
                k, v = k.strip(), v.strip()
                if k and v.startswith("["):
                    top["aliases"][k] = _parse_inline_list(v)
                continue
            if section == "dims" and ":" in st:
                k, _, v = st.partition(":")
                k, v = k.strip(), v.strip()
                if k and v.startswith("["):
                    top["dims"][k] = _parse_inline_list(v)
        if "schema_version" not in top:
            # R2：现网旧词表（仅 cats/people）自动升级到内存 v3，立即享受纲/维注册；
            # 不改写文件，后续写入由 warn_taxonomy 自然落盘为 v3。
            if top.get("cats") or top.get("people"):
                t.schema_version = "3"
                t.cats = list(dict.fromkeys(top.get("cats", [])))
                t.people = list(dict.fromkeys(top.get("people", [])))
                t.dims = {"地点": [], "项目线": [], "场景": []}
                t.aliases = {}
                t.degraded = False
            return t
        t.schema_version = top["schema_version"]
        try:
            if int(t.schema_version) < 3:
                return t
        except Exception:
            return t
        t.cats = list(dict.fromkeys(top.get("cats", []) if isinstance(top.get("cats"), list) else []))
        t.people = list(dict.fromkeys(top.get("people", []) if isinstance(top.get("people"), list) else []))
        dims = top.get("dims", {})
        for k, v in dims.items():
            if k == "_list":
                continue
            t.dims[k] = list(dict.fromkeys(v if isinstance(v, list) else []))
        t.aliases = {k: list(dict.fromkeys(v)) for k, v in (top.get("aliases", {}) or {}).items()
                     if k != "_list" and isinstance(v, list)}
        t.rebuild_reverse()
        t.degraded = False
        return t
    except Exception:
        return t


def _parse_inline_list(rest):
    inner = rest.strip().lstrip("[").rstrip("]")
    return [x.strip().strip("'\"").split("#", 1)[0].strip()
            for x in inner.split(",") if x.strip() and x.strip().split("#", 1)[0].strip()]


def _save_taxonomy(t):
    """回填词表（自动注册用）。保持 v3 结构，注释简洁。"""
    lines = ["schema_version: 3", "cats:"]
    for c in t.cats:
        lines.append("  - " + c)
    lines.append("people:")
    for p in t.people:
        lines.append("  - " + p)
    lines.append("dims:")
    for d, vals in t.dims.items():
        if vals:
            lines.append("  " + d + ": [" + ", ".join(vals) + "]")
        else:
            lines.append("  " + d + ": []")
    lines.append("aliases:")
    for k, vals in t.aliases.items():
        lines.append("  " + k + ": [" + ", ".join(vals) + "]")
    os.makedirs(DATA_DIR, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix="taxonomy-", suffix=".yml", dir=DATA_DIR)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            f.write("\n".join(lines) + "\n")
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, TAXONOMY)
    except Exception:
        try:
            os.unlink(tmp)
        except OSError:
            pass


def _register_value(t, dim, value, seen_new):
    """自动注册一个维度值；返回是否真的新增。"""
    if not value:
        return False
    if dim == "cats":
        bucket = t.cats
    elif dim == "people":
        bucket = t.people
    else:
        bucket = t.dims.setdefault(dim, [])
    if value in bucket:
        return False
    bucket.append(value)
    seen_new.append((dim, value))
    return True


def warn_taxonomy(item):
    """写入侧（4.6/4.2/4.4/4.7/4.8）：自动注册 + 首次提示 + 同义提示 + 保留名拒绝 + 护栏。"""
    # cat 唯一（add 侧 E001）：存储约束，与词表无关，降级态也必须强制
    cats = _all_cats(item)
    if len(cats) >= 2:
        err("一条事件只能一个纲(cat)，实际 {} 个：{}".format(len(cats), ", ".join(cats)), "E001")
    t = load_taxonomy()
    if t.degraded:
        notice("W008", "词表缺失/损坏：已降级，注册/提示/护栏/别名停用，结构过滤照常执行")
        return
    seen_new = []
    # alias 归一（4.11）：写入时 alias 精确命中 → canonical，不新增注册
    tags = item.get("tags", []) or []
    norm_tags = []
    for tg in tags:
        if isinstance(tg, str) and ":" in tg:
            # D1：cat 与自定义维度统一按「维度:值」的值部分做 alias 精确归一
            key, _, v = tg.partition(":")
            v = v.strip()
            cv = t.alias_of(v)
            norm_tags.append(key + ":" + cv if cv != v else tg)
        else:
            norm_tags.append(tg)
    item["tags"] = norm_tags
    people = [t.alias_of(p) for p in (item.get("people", []) or [])]
    item["people"] = people
    # 同义提示（写入侧，模糊检测）：同维度内比对，alias 精确命中不提示
    # 覆盖 cats/people 及所有自定义维度（4.6「同维度内比对」）
    syn_groups = [("cats", [x[4:] for x in norm_tags if isinstance(x, str) and x.startswith("cat:")], t.cats),
                  ("people", people, t.people)]
    for d, vals in t.dims.items():
        dim_values = [x[len(d)+1:] for x in norm_tags
                      if isinstance(x, str) and x.startswith(d + ":") and ":" not in x[len(d)+1:]]
        syn_groups.append((d, dim_values, vals))
    for dim, values, bucket in syn_groups:
        for v in values:
            if not v or v in bucket or t.alias_of(v) != v:
                continue
            hit = next((b for b in bucket if _is_similar(v, b)), None)
            if hit:
                notice("W005", "同义提示：{} '{}' 与词表 '{}' 相近，建议统一写法".format(dim, v, hit))
    # 自动注册（新值静默，新维度首次提示）
    for v in [t2[4:] for t2 in norm_tags if isinstance(t2, str) and t2.startswith("cat:")]:
        if v and v not in t.cats:
            _register_value(t, "cats", v, seen_new)
            notice("W004", "新分类 '{}' 已注册（首次提示）".format(v))
    for p in people:
        if p and p not in t.people:
            _register_value(t, "people", p, seen_new)
    for rawtag in norm_tags:
        if not isinstance(rawtag, str) or ":" not in rawtag or rawtag.startswith("#"):
            continue
        d, _, v = rawtag.partition(":")
        if not d or d in RESERVED_DIM_NAMES and d not in BUILTIN_DIM_NAMES:
            notice("E002", "保留名 '{}' 不得注册为维度名，已跳过".format(d), "error")
            continue
        if d in ("cat",):
            continue
        if ":" in v or "|" in v:
            notice("W003", "标签 '{}' 含保留字符，原样写入但不注册、不参与维度过滤".format(rawtag))
            continue
        if v and v not in t.dims.get(d, []):
            newkey = d not in t.dims
            _register_value(t, d, v, seen_new)
            if newkey:
                notice("W004", "新维度 '{}' 已注册（首次提示）".format(d))
    # 护栏：len(dims) 自定义维度数 > 8 提示不阻止
    if len(t.dims) > 8:
        notice("W006", "自定义维度数 {} > 8，建议收敛".format(len(t.dims)))
    if seen_new:
        _save_taxonomy(t)

# ---------------- 查询解析（方案 A：无引号语义 / 首拆冒号 / | 一律 OR）----------------
# 中文高频虚词
_STOP_ZH = set("的了在是我你他她和与及有这那把被从对为以之其于上下中是个们")


def tokenize_query(q):
    """关键词切词：有空格按空格，无空格按整串+二元词。返回保序去重的词列表。"""
    q = (q or "").strip()
    if not q:
        return []
    if " " in q:
        parts = [p for p in q.split() if p]
    else:
        parts = [q]
        parts += [q[i:i + 2] for i in range(len(q) - 1)]
        if len(q) <= 2:
            parts += list(q)
    seen, out = set(), []
    for p in parts:
        pl = p.lower()
        if not pl or pl in seen:
            continue
        if len(pl) == 1 and pl in _STOP_ZH:
            continue
        if all(ch in _STOP_ZH for ch in pl):
            continue
        seen.add(pl)
        out.append(p)
    return out


def parse_query_tokens(tokens, dim_args=None):
    """把位置 token + --dim 解析成结构条件。
    返回 (conditions, keywords, has_filter)。
    conditions: {dim: [值...]}，dim 取 'cat'/'people'/'when'/'地点'/'项目线'/'场景'/自定义。
    方案 A：`|` 一律 OR；`:` 只拆第一个；值含 `:` 或 `|` → 跳过该条件 W004；
    无冒号 token 视为关键词；`--tags` 不在本函数（走旧语义）。
    """
    conditions = {}
    keywords = []
    dim_args = dim_args or []

    def add_val(dim, raw):
        # 别名归一（降级态 aliases 不可用 → 只认 canonical）
        value = tax.alias_of(raw)
        if ":" in value or "|" in value or not value:
            notice("W004", "查询值 '{}' 含保留字符，跳过该维度条件".format(raw))
            return False
        conditions.setdefault(dim, [])
        if value not in conditions[dim]:
            conditions[dim].append(value)
        return True

    tax = load_taxonomy()
    all_tokens = list(tokens) + list(dim_args)
    for tok in all_tokens:
        tok = str(tok)
        if ":" not in tok:
            keywords.append(tok)
            continue
        dim, _, rest = tok.partition(":")   # 只拆第一个冒号
        dim = dim.strip()
        if not dim:
            keywords.append(tok)
            continue
        # `值1|值2` 维内 OR；管道来自位置 token 的多值
        for v in rest.split("|"):
            v = v.strip()
            if v:
                add_val(dim, v)
    # 有结构条件即坐标模式
    return conditions, keywords, bool(conditions)


def _to_utc(iso):
    """ISO8601（带或不带偏移）→ UTC 可比较字符串；解析失败返回 None。"""
    if not iso:
        return None
    try:
        dt = datetime.fromisoformat(str(iso))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt.astimezone(timezone.utc).isoformat()
    except Exception:
        return None


def match_dimensions(it, conditions, tax):
    """事件是否满足全部结构条件（跨维 AND，维内 OR）。返回 (matched, hit_axes)。
    hit_axes = 精确命中的轴数（仅统计查询显式给出的轴）。
    4.2 S2：多纲存量只按首纲参与纲级匹配。
    """
    hit = 0
    for dim, wanted in conditions.items():
        if not wanted:
            continue
        if dim == "cat":
            first = _first_cat(it)
            ok = bool(first and any(w == first for w in wanted))
        elif dim == "people":
            ppl = it.get("people", []) or []
            ok = any(any(w == p for p in ppl) for w in wanted)
        elif dim == "when":
            # 时间区间：wanted 形如 ['>=ISO', '<=ISO'] 或单值前缀匹配。
            # 4.1/验收16：带偏移的 ISO 统一转 UTC 比较，避免跨偏移字典序错位。
            when = it.get("when")
            if not when:
                ok = False
            else:
                ok = True
                wu = _to_utc(when)
                for w in wanted:
                    if w.startswith(">="):
                        if wu is None or wu < _to_utc(w[2:]):
                            ok = False
                    elif w.startswith("<="):
                        if wu is None or wu > _to_utc(w[2:]):
                            ok = False
                    else:
                        if not str(when).startswith(w):
                            ok = False
        else:
            # 自定义维度（地点/项目线/场景/扩展）：基于 tags 的 `维度:值` 字面匹配，
            # 不依赖词表（4.12 方案 b，降级态照常工作）。
            tags = it.get("tags", []) or []
            present = set()
            for tg in tags:
                if isinstance(tg, str) and ":" in tg:
                    d, _, v = tg.partition(":")
                    if d == dim:
                        present.add(v.strip())
            ok = any(w in present for w in wanted)
        if not ok:
            return False, 0
        hit += 1
    return True, hit


def _sort_time_value(it):
    """排序键 when 轴：when 缺失(null) 以 created 参与比较（4.10 null 兜底）。"""
    return it.get("when") or it.get("created") or ""



# ---------------- 优化包二：mnemo lint 体检（默认 dry-run，只报不动） ----------------

def _lint_items():
    """读原始行（带行号），不经过 normalize，避免掩盖 when 缺失/id 重复等脏项。"""
    rows = []
    if not os.path.isfile(EVENTS):
        return rows
    with open(EVENTS, "r", encoding="utf-8") as f:
        for ln, line in enumerate(f, 1):
            if not line.strip():
                continue
            try:
                rows.append((ln, json.loads(line)))
            except Exception:
                rows.append((ln, None))   # 坏 JSON 行单独报
    return rows


def cmd_lint(args):
    tax = load_taxonomy()
    rows = _lint_items()
    fixes = []          # (行号, 原字典, 新字典, 描述)
    counts = {"W": 0, "E": 0}
    dim_names = set(tax.dims.keys())
    dim_values = set()
    for vals in tax.dims.values():
        dim_values.update(str(v) for v in vals)
    all_canonical = set(dim_values) | set(tax.aliases.keys())
    seen_ids = set()
    today = datetime.now(timezone.utc).date()
    # v3.6：供 supersedes 判定用的库内条目快照（含脏行，fail-open）
    lint_items = [x[1] for x in rows if isinstance(x[1], dict)]
    # v3.6：一条旧条被多条新条接任 → W_supersedes_multi_successor（只报不拦）
    succ_count = {}
    for _it in lint_items:
        for _old in (_it.get("supersedes") or []):
            succ_count[_old] = succ_count.get(_old, 0) + 1
    multi_succ_olds = {k for k, v in succ_count.items() if v > 1}

    def report(level, ln, item, desc, suggestion):
        counts[level] = counts.get(level, 0) + 1
        eid = (item.get("id") or "?") if isinstance(item, dict) else "?"
        print("{} {} {}:{} {} -> {}".format(level, eid, "events.jsonl", ln, desc, suggestion))

    for ln, item in rows:
        if item is None:
            report("E", ln, {}, "JSON 解析失败", "人工核查该行或删除")
            continue
        cur = dict(item)
        changed = False

        # 规则 7：id 重复（E，不修）
        eid = item.get("id")
        if eid:
            if eid in seen_ids:
                report("E", ln, item, "id 重复: " + str(eid), "人工合并/删除其中一条")
            seen_ids.add(eid)
        else:
            report("W", ln, item, "缺 id", "脚本补 id（不自动修）")

        # 规则 8：when 缺失（W，不修）——S5：推断/导入的 null-when 合法，不报
        when = item.get("when")
        if not when and not item.get("when_inferred"):
            report("W", ln, item, "when 为空", "mnemo update <id> 补 --when 或确认归档")

        # v3.6 规则：supersedes dangling/cycle（E，不修，与写入同一判定函数）
        if item.get("supersedes"):
            for code, desc in _supersedes_issues(lint_items, item):
                report("E", ln, item, code + ": " + desc, "人工核查 supersedes 引用")
        # v3.6：本条取代的旧条若被多条接任，报 W（只报不拦）
        for _old in (item.get("supersedes") or []):
            if _old in multi_succ_olds:
                report("W", ln, item, "W_supersedes_multi_successor: " + str(_old),
                       "确认是否多条新条重复接任同一旧条")

        tags = list(item.get("tags", []) or [])
        new_tags = []
        for tg in tags:
            if not isinstance(tg, str):
                new_tags.append(tg)
                continue
            # --fix 安全项：值首尾空格（strip）——D1：trim 发生变化就标记落盘
            norm = tg.strip()
            if norm != tg:
                changed = True
            if ":" in norm:
                dim, _, val = norm.partition(":")
                val = val.strip()
                norm = dim + ":" + val
                # 规则 1：维度未知（W，不修）
                if dim != "cat" and dim not in dim_names:
                    report("W", ln, item, "未知维度: " + dim, "确认是否写入 taxonomy.dims 或拼写错误")
                # 规则 2/3：值未知 + --fix 别名归一/大小写统一
                canon = tax.alias_of(val)
                if canon == val:
                    # 大小写统一：仅在大小写不同的唯一 canonical 命中时归一，避免误改
                    ci_bucket = set(tax.cats) if dim == "cat" else (set(dim_values) | set(tax.aliases.keys()))
                    hits = [c for c in ci_bucket if str(c).lower() == val.lower()]
                    if len(hits) == 1 and str(hits[0]) != val:
                        canon = str(hits[0])
                if canon != val:
                    if args.fix:
                        norm = dim + ":" + canon
                        changed = True
                        new_tags.append(norm)   # 归一后的值必须保留，不能 continue 丢掉
                        continue
                    # 别名/大小写待归一：也只报（dry-run）
                    report("W", ln, item, "别名/大小写待归一: {}:{} -> {}".format(dim, val, canon),
                           "mnemo lint --fix 安全归一")
                elif dim == "cat" and canon not in set(tax.cats):
                    report("W", ln, item, "cat 不在六纲: " + canon, "确认分类拼写")
                elif dim != "cat" and canon not in dim_values and canon not in all_canonical:
                    suggestion = _lint_suggest(canon, dim_values | all_canonical)
                    report("W", ln, item, "维度值不在词表: {}:{}".format(dim, canon),
                           "确认写入 taxonomy.dims 或拼写" + suggestion)
            elif norm != tg:
                changed = True
            new_tags.append(norm)
        cur["tags"] = new_tags

        # 规则 4：people 未知 + --fix 首尾空格/别名归一
        ppl = list(item.get("people", []) or [])
        new_ppl = []
        for pp in ppl:
            if not isinstance(pp, str):
                new_ppl.append(pp)
                continue
            v = pp.strip()
            if v != pp:
                changed = True    # D1：people 首尾空格归一也须落盘
            canon = tax.alias_of(v)
            if canon == v:
                hits = [c for c in set(tax.people) | set(tax.aliases.keys())
                        if str(c).lower() == v.lower()]
                if len(hits) == 1 and str(hits[0]) != v:
                    canon = str(hits[0])
            if canon != v:
                if args.fix:
                    v = canon
                    changed = True
                else:
                    report("W", ln, item, "人物别名/大小写待归一: " + v + "->" + canon, "mnemo lint --fix 安全归一")
            if canon not in set(tax.people) and canon not in set(tax.aliases.keys()):
                report("W", ln, item, "人物不在词表: " + canon, "确认是否写入 taxonomy.people")
            new_ppl.append(v)
        cur["people"] = new_ppl

        # 规则 5：疑似重复（同 when 且正文前 40 字符相近）——记录待办，跨行比对在下方
        # 规则 6：悬挂待办（#待办 且未归档且事件距今>30天）
        event = str(item.get("event") or "")
        if "#待办" in json.dumps(cur, ensure_ascii=False) and not cur.get("archived"):
            tval = when or item.get("created")
            age = _lint_age_days(tval, today)
            if age is not None and age > 30:
                report("W", ln, item, "悬挂待办 >30 天（{} 天）".format(age), "落实后 update 销项或置 archived")

        if changed:
            fixes.append((ln, item, cur))

    # 规则 5：疑似重复（同 when + 正文前 40 字符相近）——按 when 分组比对
    by_when = {}
    for ln, item in rows:
        if not isinstance(item, dict):
            continue
        w = item.get("when") or item.get("created")
        if not w:
            continue
        key = str(w)[:10]
        by_when.setdefault(key, []).append((ln, item))
    for key, group in by_when.items():
        for i in range(len(group)):
            for j in range(i + 1, len(group)):
                a = str(group[i][1].get("event") or "")[:40]
                b = str(group[j][1].get("event") or "")[:40]
                # S4：极短正文（<20字）语义信息不足，跳过重复判定避免误报
                if len(a) < 20 or len(b) < 20:
                    continue
                if a and b and (_is_similar(a, b) or a == b):
                    pa, pb = group[i][1], group[j][1]
                    report("W", group[j][0], pb,
                           "疑似与 {}(行{}) 重复".format(pa.get("id") or "?", group[i][0]),
                           "人工核对是否重复记录")

    # v3.8 验收 P1-2：lint 扫描存量附件引用，形状不合规报 W_attachment_missing（与 add 同一判定口径）
    for ln, item in rows:
        if not isinstance(item, dict):
            continue
        for a in (item.get("attachments") or []):
            if not isinstance(a, dict):
                continue
            ref = str(a.get("ref") or "")
            ok = ("#res/" in ref) or ref.startswith(("diary/", "session/", "file/"))
            if not ok:
                report("W", ln, item, "W_attachment_missing: 附件引用可能失效: " + ref,
                       "形状校验；真伪依赖日记资源通道（UI 联调项）")

    # --fix：仅安全项落盘（别名归一/首尾空格/大小写统一），按行号精确替换
    if args.fix and fixes:
        with open(EVENTS, "r", encoding="utf-8") as f:
            lines = f.readlines()
        for ln, old, new in fixes:
            lines[ln - 1] = json.dumps(new, ensure_ascii=False, separators=(",", ":")) + "\n"
            print("FIX {}:{} {} -> {}".format("events.jsonl", ln,
                  json.dumps(old, ensure_ascii=False), json.dumps(new, ensure_ascii=False)))
        with open(EVENTS, "w", encoding="utf-8") as f:
            f.writelines(lines)

    print("lint 汇总: W:{} / E:{} / 修复:{}".format(counts.get("W", 0), counts.get("E", 0), len(fixes)))


def _lint_suggest(value, candidates):
    """给 W_val_unknown 一个编辑距离≤1 的建议值（若有）。"""
    for c in candidates:
        if _is_similar(str(value), str(c)):
            return "（是否想写 '{}'？）".format(c)
    return ""


def _lint_age_days(tval, today):
    if not tval:
        return None
    try:
        d = date.fromisoformat(str(tval)[:10])
        return (today - d).days
    except Exception:
        return None


def _recency_factor(item, today=None):
    """语义排序时间权重：基于 when（缺失回落 created）算 age_days，五档系数。
    ≤7天 1.00 / ≤30天 0.92 / ≤90天 0.80 / ≤365天 0.65 / 更早或无日期 0.55。
    """
    raw = item.get("when") or item.get("created")
    if not raw:
        return 0.55
    day = str(raw)[:10]
    if today is None:
        today = datetime.now(timezone.utc).date()
    try:
        d = date.fromisoformat(day)
    except Exception:
        return 0.55
    age = (today - d).days
    if age < 0:
        age = 0
    if age <= 7:
        return 1.00
    if age <= 30:
        return 0.92
    if age <= 90:
        return 0.80
    if age <= 365:
        return 0.65
    return 0.55


def contract_sort(scored):
    """4.10 锁定排序键：(round(score,4)↓, 坐标命中轴数↓, when↓(null用created), id↓)。
    稳定排序从次要键到主要键依次排（字符串无法取负，用 reverse 参数）。"""
    scored.sort(key=lambda x: x[1].get("id") or "", reverse=True)      # id DESC
    scored.sort(key=lambda x: _sort_time_value(x[1]), reverse=True)     # when DESC（null 用 created）
    scored.sort(key=lambda x: x[2], reverse=True)                       # 坐标命中轴数 DESC
    scored.sort(key=lambda x: round(x[0], 4), reverse=True)             # score DESC
    return scored

# ---------------- 语义检索（可选，失败静默）——沿用原实现 ----------------

def item_text(it):
    parts = [it.get("event", "")]
    parts += list(it.get("people", []) or [])
    parts += list(it.get("tags", []) or [])
    parts += list(it.get("quotes", []) or [])
    parts += [_attachment_alt_text(it)]   # v3.8 F8：附件 alt 纳入语义文本
    return " ".join(str(p) for p in parts if p)


def item_hash(it):
    return hashlib.sha256(item_text(it).encode("utf-8")).hexdigest()


_ENV_READY = None


def env_ready():
    global _ENV_READY
    if _ENV_READY is not None:
        return _ENV_READY
    if not (os.path.isfile(VENV_PY) and
            os.path.isfile(os.path.join(MODELS, "embed-int8.onnx")) and
            os.path.isfile(os.path.join(MODELS, "tokenizer.json"))):
        _ENV_READY = False
        return False
    try:
        r = subprocess.run([VENV_PY, "-c", "import onnxruntime, tokenizers, numpy"],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=15)
        _ENV_READY = (r.returncode == 0)
        return _ENV_READY
    except Exception:
        _ENV_READY = False
        return False


def load_vectors():
    if not os.path.isfile(VECTORS):
        return {}
    out = {}
    with open(VECTORS, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                row = json.loads(line)
                if row.get("id"):
                    out[row["id"]] = row
            except Exception:
                continue
    return out


def write_vectors(rows):
    os.makedirs(DATA_DIR, exist_ok=True)
    fd, tmp = tempfile.mkstemp(prefix="vectors-", suffix=".jsonl", dir=DATA_DIR)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            for row in rows:
                f.write(json.dumps(row, ensure_ascii=False, separators=(",", ":")) + "\n")
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, VECTORS)
    except Exception:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise


def embed_worker(texts):
    if not env_ready():
        return None
    payload = json.dumps(texts, ensure_ascii=False)
    tok_path = os.path.join(MODELS, "tokenizer.json")
    model_path = os.path.join(MODELS, "embed-int8.onnx")
    code = (
        "import sys,json,numpy as np,onnxruntime as ort\n"
        "d=json.loads(sys.stdin.read())\n"
        "from tokenizers import Tokenizer\n"
        "tk=Tokenizer.from_file('__TOK__')\n"
        "enc=tk.encode_batch(d)\n"
        "ids=[e.ids[:512] for e in enc]\n"
        "mask=[[1]*len(x) for x in ids]\n"
        "ids=[x+[0]*(512-len(x)) for x in ids]\n"
        "mask=[x+[0]*(512-len(x)) for x in mask]\n"
        "seg=[[0]*512 for _ in d]\n"
        "s=ort.InferenceSession('__MODEL__',providers=['CPUExecutionProvider'])\n"
        "o=s.run(None,{'input_ids':np.array(ids,dtype=np.int64),"
        "'attention_mask':np.array(mask,dtype=np.int64),"
        "'token_type_ids':np.array(seg,dtype=np.int64)})[0]\n"
        "v=o[:,0,:].astype('float32')\n"
        "n=np.linalg.norm(v,axis=1,keepdims=True); n[n==0]=1\n"
        "print(json.dumps((v/n).tolist()))\n"
    ).replace("__TOK__", tok_path).replace("__MODEL__", model_path)
    try:
        p = subprocess.run([VENV_PY, "-c", code], input=payload.encode("utf-8"),
                           stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=120)
        if p.returncode != 0:
            return None
        vecs = json.loads(p.stdout.decode("utf-8"))
        if not isinstance(vecs, list) or any(len(v) != EMBED_DIM for v in vecs):
            return None
        return vecs
    except Exception:
        return None


def score_worker(query, candidates):
    if not env_ready() or not candidates or not query:
        return None
    ids = [c[0] for c in candidates]
    vecs = [c[1] for c in candidates]
    payload = json.dumps({"q": query, "v": vecs, "ids": ids}, ensure_ascii=False)
    tok_path = os.path.join(MODELS, "tokenizer.json")
    model_path = os.path.join(MODELS, "embed-int8.onnx")
    code = (
        "import sys,json,numpy as np,onnxruntime as ort\n"
        "d=json.loads(sys.stdin.read())\n"
        "from tokenizers import Tokenizer\n"
        "tk=Tokenizer.from_file('__TOK__')\n"
        "enc=tk.encode_batch([d['q']])\n"
        "e=enc[0]; ids=e.ids[:512]; mask=[1]*len(ids)\n"
        "ids=ids+[0]*(512-len(ids)); mask=mask+[0]*(512-len(mask))\n"
        "s=ort.InferenceSession('__MODEL__',providers=['CPUExecutionProvider'])\n"
        "o=s.run(None,{'input_ids':np.array([ids],dtype=np.int64),"
        "'attention_mask':np.array([mask],dtype=np.int64),"
        "'token_type_ids':np.array([[0]*512],dtype=np.int64)})[0]\n"
        "q=o[0,0,:].astype('float32'); qn=np.linalg.norm(q)\n"
        "V=np.asarray(d['v'],dtype='float32'); Vn=np.linalg.norm(V,axis=1)\n"
        "den=Vn*qn; den[den==0]=1\n"
        "sc=(V@q)/den\n"
        "sc=np.nan_to_num(sc,nan=0.0)\n"
        "order=np.argsort(-sc)[:__K__]\n"
        "print(json.dumps([[d['ids'][int(i)],float(sc[int(i)])] for i in order]))\n"
    ).replace("__TOK__", tok_path).replace("__MODEL__", model_path)
    try:
        p = subprocess.run([VENV_PY, "-c", code.replace("__K__", str(max(1, len(ids))))],
                           input=payload.encode("utf-8"), stdout=subprocess.PIPE,
                           stderr=subprocess.DEVNULL, timeout=120)
        if p.returncode != 0:
            return None
        out = json.loads(p.stdout.decode("utf-8"))
        if not isinstance(out, list):
            return None
        return [(str(r[0]), float(r[1])) for r in out if isinstance(r, list) and len(r) == 2]
    except Exception:
        return None


def ensure_index(items, force=False):
    if not env_ready():
        return False
    vectors = load_vectors()
    ids = {}
    for it in items:
        ids[it["id"]] = it
    missing = []
    for it in items:
        row = vectors.get(it["id"])
        if (force or row is None or row.get("hash") != item_hash(it)
                or row.get("dim") != EMBED_DIM or row.get("model") != EMBED_MODEL):
            missing.append(it)
    if not missing:
        return True
    ok_all = True
    fresh = {}
    for i in range(0, len(missing), 32):
        batch = missing[i:i + 32]
        vecs = embed_worker([item_text(it) for it in batch])
        if vecs is None:
            ok_all = False
            break
        for it, v in zip(batch, vecs):
            fresh[it["id"]] = {
                "id": it["id"], "hash": item_hash(it), "dim": EMBED_DIM,
                "model": EMBED_MODEL, "vec": v,
            }
    if ok_all:
        lfd = _lock_fd()
        try:
            fcntl.flock(lfd, fcntl.LOCK_EX)
            latest = load_vectors()
            for k, v in fresh.items():
                latest[k] = v
            if force:
                live = set(ids.keys())
                rows = [r for k, r in latest.items() if k in live]
            else:
                rows = list(latest.values())
            write_vectors(rows)
        finally:
            fcntl.flock(lfd, fcntl.LOCK_UN)
            os.close(lfd)
    return ok_all


def cosine(a, b):
    if not a or not b or len(a) != len(b):
        return 0.0
    s = sum(x * y for x, y in zip(a, b))
    na = sum(x * x for x in a) ** 0.5
    nb = sum(y * y for y in b) ** 0.5
    if na == 0 or nb == 0:
        return 0.0
    return s / (na * nb)


# ---------------- 命令 ----------------

def cmd_add(args):
    raw = read_stdin_json()
    if _when_missing(raw):
        notice("W001", "add 缺 when，已填充当下时刻（含设备偏移）")
    item = normalize(raw, fill_when=True)
    # v3.6 F1：supersedes 硬校验（dangling/cycle），先校验后落盘
    if item.get("supersedes"):
        _validate_supersedes(read_all(), item)
    warn_taxonomy(item)
    # v3.8 F8：附件引用查不到只报 W_attachment_missing（不阻断写入）
    if item.get("attachments"):
        _check_attachment_refs([item])
    append_one(item)
    print(item["id"])
    # 派生索引重建失败不得阻止写入成功
    try:
        rebuild_state()
    except Exception:
        pass
    try:
        ensure_index([item])
    except Exception:
        pass


def _mark_mode(mode):
    print("mnemo mode: " + mode, file=sys.stderr)


def _emit_explain(rows, recalled, filtered, hit):
    """v3.6 F2：分解分走 stderr 独立 JSONL，不污染正式结果行。hit_reason 闭合枚举。
    summary.hit = 命中数（经 k/limit 截断后的返回数）；returned 为其同义别名，避免误读为召回命中数。"""
    for r in rows:
        print("mnemo explain: " + json.dumps(r, ensure_ascii=False, separators=(",", ":")), file=sys.stderr)
    print("mnemo explain summary: " + json.dumps(
        {"recalled": recalled, "filtered": filtered, "hit": hit, "returned": hit},
        ensure_ascii=False, separators=(",", ":")), file=sys.stderr)


def cmd_search(args):
    tax = load_taxonomy()
    # 结构条件解析：位置 token + --dim + --cat/--people（旧参数纳入条件）+ --f/--t（时间区间）
    pos_tokens = args.positional or []
    dim_args = args.dim or []
    conditions, keywords, has_filter = parse_query_tokens(pos_tokens, dim_args)

    if args.people:
        conditions.setdefault("people", [])
        for p in args.people:
            pv = tax.alias_of(p)
            if pv not in conditions["people"]:
                conditions["people"].append(pv)
    if args.cat:
        conditions.setdefault("cat", [])
        for c in str(args.cat).split("|"):
            cv = tax.alias_of(c.strip())
            if cv and cv not in conditions["cat"]:
                conditions["cat"].append(cv)
    if args.f or args.t:
        whens = []
        if args.f:
            whens.append(">=" + args.f)
        if args.t:
            whens.append("<=" + args.t)
        conditions["when"] = whens
    has_filter = bool(conditions)

    # v3.6 F1：失效链索引（默认排除被取代条；--include-superseded 放行）
    active_sup = _active_superseded()
    include_sup = bool(getattr(args, "include_superseded", False))
    explain = bool(getattr(args, "explain", False))
    # v3.8 F7/F8：墓碑条默认排除；--attached 按附件类型过滤
    tomb = _active_tombstoned()
    attached_filter = getattr(args, "attached", None)

    all_items = read_all()
    # 全库模式扫描池：按 created 写入序取最新 max_scan 条（4.12 null 事件按 created 参与不沉底）
    if not has_filter:
        pool = sorted(all_items, key=lambda x: x.get("created") or "")[-args.max_scan:]
        if len(all_items) > args.max_scan:
            notice("W009", "全库模式命中扫描池上限 {}，仅扫描最新 {} 条".format(args.max_scan, args.max_scan))
    else:
        pool = all_items

    # 结构过滤（坐标模式）
    candidates = []
    for it in pool:
        if it.get("archived") and not args.include_archived:
            continue
        # v3.6 F1：被取代条默认不进候选
        if it.get("id") in active_sup and not include_sup:
            continue
        # v3.8 F7：墓碑条（被 merge 合并）默认不进候选
        if it.get("id") in tomb:
            continue
        # v3.8 F8：--attached 过滤（有任一该类型附件才命中）
        if attached_filter and not any(
                isinstance(a, dict) and a.get("type") == attached_filter
                for a in (it.get("attachments") or [])):
            continue
        if has_filter:
            ok, hit = match_dimensions(it, conditions, tax)
            if not ok:
                continue
        else:
            hit = 0
        # --tags 旧语义：普通/自由标签匹配，不解析冒号、不做结构过滤
        if args.tags and not all(t in it.get("tags", []) for t in args.tags):
            continue
        candidates.append((it, hit))

    if has_filter and not candidates:
        notice("EMPTY_FILTERED", "坐标条件无命中；可移除坐标进入全库模式", "info")
        flush_notices()
        _mark_mode("keyword")
        if explain:
            _emit_explain([], 0, 0, 0)
        return

    # 关键词切词：显式 --q + 解析出的关键词 token
    needles = tokenize_query(args.q) + [k for tok in keywords for k in tokenize_query(tok)]

    semantic_ok = False
    scored = []  # (score, item, hit_axes, detail)
    explain_rows = []
    recalled = 0
    filtered = 0
    # 4.10：显式 --mode keyword 强制关键词；--mode semantic / --semantic 走语义（环境缺失自动退关键词）
    force_keyword = (args.mode == "keyword")
    want_semantic = bool((args.semantic or args.mode == "semantic") and needles and env_ready()
                         and not force_keyword)
    if want_semantic:
        vectors = load_vectors()
        pairs = [(it["id"], vectors[it["id"]]["vec"])
                 for it, _ in candidates
                 if it["id"] in vectors and vectors[it["id"]].get("vec")]
        sm = score_worker(args.q or " ".join(needles), pairs) if pairs else None
        if sm:
            smap = dict(sm)
            for it, hit in candidates:
                sc = smap.get(it["id"])
                if sc is None:
                    continue
                recalled += 1
                blob = (json.dumps(it, ensure_ascii=False) + " " + _attachment_alt_text(it)).lower()
                kw_hits = sum(1 for n in needles if n.lower() in blob)
                lexical = min(0.2, 0.1 * kw_hits)
                # S6：总分 clamp 到 [0,1]，与 --min 0.42 阈值口径一致
                raw_cos = min(1.0, max(0.0, sc))
                score = min(1.0, raw_cos + lexical)
                if it.get("archived"):
                    score *= 0.9
                r = min(1.0, max(0.0, getattr(args, "recency", 0.45)))
                recency_factor = _recency_factor(it)
                sort_score = score
                if r:
                    sort_score = score * (1.0 - r + r * recency_factor)
                detail = {
                    "id": it.get("id"), "raw_cos": round(raw_cos, 6),
                    "lexical": round(lexical, 6), "recency_factor": recency_factor,
                    "sort_score": round(sort_score, 6), "hit_reason": "semantic",
                }
                # S1 两段式：召回集合由 raw 分（与 r 无关）过阈值决定；recency 只重排。
                if score >= args.min:
                    scored.append((sort_score, it, hit, detail))
                else:
                    filtered += 1
                    detail["filtered"] = True
                    detail["hit_reason"] = "filtered_by_min"
                    explain_rows.append(detail)
            semantic_ok = bool(scored)

    if not semantic_ok:
        # 关键词模式：score = 命中查询词数 / 查询词数（4.10）
        scored = []
        for it, hit in candidates:
            blob = (json.dumps(it, ensure_ascii=False) + " " + _attachment_alt_text(it)).lower()
            kw_hits = sum(1 for n in needles if n.lower() in blob)
            if needles and kw_hits == 0:
                continue
            recalled += 1
            score = (kw_hits / len(needles)) if needles else 0.0
            if it.get("archived"):
                score *= 0.9
            r = min(1.0, max(0.0, getattr(args, "recency", 0.45)))
            recency_factor = _recency_factor(it)
            sort_score = score * (1.0 - r + r * recency_factor) if r else score
            reason = "keyword" if needles else "fallback"
            detail = {
                "id": it.get("id"), "raw_cos": 0.0, "lexical": round(score, 6),
                "recency_factor": recency_factor, "sort_score": round(sort_score, 6),
                "hit_reason": reason,
            }
            scored.append((sort_score, it, hit, detail))

    contract_sort(scored)
    # explain：命中行也进 explain（stderr），正式结果行字段集不变
    if explain:
        for _, it, _, detail in scored:
            explain_rows.append(detail)
    out = [it for _, it, _, _ in scored]
    if args.k and args.k > 0:
        out = out[:args.k]
    if args.limit and args.limit > 0:
        out = out[:args.limit]
    mode = "semantic" if semantic_ok else "keyword"
    _mark_mode(mode)
    # v3.6 F1：--include-superseded 的输出项带 superseded_by（用副本，不改库对象）
    if include_sup and active_sup:
        decorated = []
        for it in out:
            sid = active_sup.get(it.get("id"))
            if sid:
                it = dict(it)
                it["superseded_by"] = sid
            decorated.append(it)
        out = decorated
    if getattr(args, "alias_display", False):
        amap = display_alias_map(load_taxonomy())
        out = [apply_alias_display(it, amap) for it in out] if amap else out
    emit(out)
    if explain:
        _emit_explain(explain_rows, recalled, filtered, len(out))
    flush_notices()


def cmd_get(args):
    _, it = find_by_id(read_all(), args.id)
    if it is None:
        err("未找到 id: " + args.id)
    # v3.6 F1：被取代条额外发 SUPERSEDED notice（含接任 id），不影响 JSONL 结果行
    active = _active_superseded()
    if args.id in active and active[args.id]:
        notice("SUPERSEDED", "已被 " + str(active[args.id]) + " 取代", "info")
    # v3.8 F7：墓碑条 get 可见，发 TOMBSTONED notice 指明归并到的 keep id
    tomb = _active_tombstoned()
    if args.id in tomb and tomb[args.id]:
        notice("TOMBSTONED", "已合并入 " + str(tomb[args.id]), "info")
    emit([it])


def cmd_update(args):
    raw = read_stdin_json()
    items = read_all()
    idx, old = find_by_id(items, args.id)
    if old is None:
        err("未找到 id: " + args.id)
    merged = dict(old)
    for key in BUSINESS_FIELDS:
        if key in raw:
            merged[key] = raw[key]
    if "archived" in raw:
        merged["archived"] = raw["archived"]
    # v3.6 F1：supersedes 单独合并（非 BUSINESS_FIELDS，避免触发词表重算），仍走 normalize 透传
    if "supersedes" in raw:
        merged["supersedes"] = raw["supersedes"]
    # v3.8 F8：attachments 单独合并（非 BUSINESS_FIELDS，不触发词表重算）
    if "attachments" in raw:
        merged["attachments"] = raw["attachments"]
    # 4.1：--when 修正不触发重算/注册/护栏/别名（normalize 对已有 when 不动，保持）
    items[idx] = normalize(merged, for_update=True)
    # v3.6 F1：update 若带 supersedes，硬校验（dangling/cycle），先校验后落盘
    if items[idx].get("supersedes"):
        _validate_supersedes(items, items[idx])
    # C1：软校验（含别名归一）必须在落盘前完成，与 add 的「先校验后落盘」对齐；
    # 否则 warn_taxonomy 只改内存副本、不回写，库内残留别名脏值。
    # 4.1：--when / archived 修正不触发注册/同义/护栏/别名重算；
    # 业务字段（tags/people/event/quotes/source）变化时才跑词表软校验。
    business_touched = any(k in raw for k in ("tags", "people", "event", "quotes", "source"))
    if business_touched:
        warn_taxonomy(items[idx])
    atomic_write_all(items)
    print("updated " + args.id)
    try:
        rebuild_state()
    except Exception:
        pass
    try:
        ensure_index([items[idx]])
    except Exception:
        pass


def cmd_delete(args):
    items = read_all()
    idx, _ = find_by_id(items, args.id)
    if idx < 0:
        err("未找到 id: " + args.id)
    ident = items[idx]["id"]
    del items[idx]
    atomic_write_all(items, replace_all=True)
    print("deleted " + args.id)
    try:
        lfd = _lock_fd()
        try:
            fcntl.flock(lfd, fcntl.LOCK_EX)
            vectors = load_vectors()
            vectors.pop(ident, None)
            write_vectors(list(vectors.values()))
        finally:
            fcntl.flock(lfd, fcntl.LOCK_UN)
            os.close(lfd)
    except Exception:
        pass


def cmd_merge(args):
    """v3.8 F7：mnemo merge <keep> <drops...> [--yes]
    把 drop 的 quotes/tags/links 归拢到 keep，drop 不物理删除、记 tombstoned_by 墓碑。
    --yes 必填（防误操作）；方向校验 W_merge_direction；幂等（已合并 drop 不重复吸收）。"""
    if not getattr(args, "yes", False):
        err("merge 需显式 --yes 确认；用法: mnemo merge <keep> <drops...> --yes")
    keep_id = args.keep
    drop_ids = list(args.drops or [])
    if not drop_ids:
        err("merge 至少需要一个 drop id")
    items = read_all()
    idx_keep, keep = find_by_id(items, keep_id)
    if keep is None:
        err("未找到 keep id: " + keep_id)
    state = ensure_state()
    tomb = _active_tombstoned(state)
    active_sup = _active_superseded(state)

    # 解析 drops（去重、排除 keep 自身、排除已被合并的幂等场景）
    seen, drops = set(), []
    for did in drop_ids:
        if did == keep_id or did in seen:
            continue
        seen.add(did)
        di, d = find_by_id(items, did)
        if d is None:
            err("未找到 drop id: " + did)
        if tomb.get(did) == keep_id:
            continue      # 幂等：已经合并进 keep，跳过
        drops.append((di, d))

    # 方向校验：drop 曾 supersedes keep（是 keep 的接任新条）→ 只报 W 并跳过
    bad = _merge_direction_issue(keep, [d for _, d in drops], items)
    for bid in bad:
        notice("W_merge_direction",
               "拒绝反向合并: {} 曾取代 keep({})".format(bid, keep_id), "warn")
    drops = [(di, d) for di, d in drops if d.get("id") not in bad]

    # 归拢 quotes/tags/links（去重保序）
    def absorb(dst_key):
        acc = list(keep.get(dst_key) or [])
        for _, d in drops:
            for v in (d.get(dst_key) or []):
                if v not in acc:
                    acc.append(v)
        keep[dst_key] = acc

    for k in ("quotes", "tags", "links"):
        absorb(k)
    # 墓碑：drop 不删行，标记归 keep
    for di, d in drops:
        items[di] = dict(d)
        items[di]["tombstoned_by"] = keep_id

    atomic_write_all(items)
    print("merged {} drops into {}: {}".format(len(drops), keep_id,
                                                ",".join(d.get("id") for _, d in drops)))
    try:
        rebuild_state()
    except Exception:
        pass
    flush_notices()


def cmd_recent(args):
    items = [it for it in read_all() if not it.get("archived")]
    items.reverse()
    emit(items[:args.n])


# ---------------- v3.6 F3 stats / F4 todos（D5：同源判定，禁止两份口径）----------------

def _tag_values(item, dim):
    """取某维度 tag 的值集合：cat 走 cat:；其余走 `维度:值`。"""
    out = []
    for t in item.get("tags", []) or []:
        if not isinstance(t, str) or ":" not in t:
            continue
        d, _, v = t.partition(":")
        v = v.strip()
        if not v:
            continue
        if dim == "cat" and d == "cat":
            out.append(v)
        elif dim != "cat" and d == dim:
            out.append(v)
    return out


def _is_open_todo(item, active_sup):
    """D5 唯一待办判定：含 #待办、不含 #已办、未归档、且未被新条通过 supersedes 取代。
    tags 与 event 文本两处都查（兼容历史写法）；一处修双消（stats.todo_open 复用本函数）。"""
    if item.get("archived"):
        return False
    tags = item.get("tags", []) or []
    event_text = str(item.get("event") or "")
    blob = tags if isinstance(tags, list) else []
    # 含 #待办（tag 或 event 文本任一）
    has_todo = ("#待办" in blob) or ("#待办" in event_text)
    if not has_todo:
        return False
    # v3.6 验收 P0-1：同条或 event 文本带 #已办 即视为已完成，排除
    has_done = ("#已办" in blob) or ("#已办" in event_text)
    if has_done:
        return False
    iid = item.get("id")
    if iid in active_sup:                 # 已被某新条取代 → 不再现役待办
        return False
    return True


def _collect_open_todos(items=None, active_sup=None):
    """F4/F3 共用的取数：返回按 when 升序（缺 when 落尾）的现役待办列表。"""
    items = items if items is not None else read_all()
    active_sup = active_sup if active_sup is not None else _active_superseded()
    tomb = _active_tombstoned()
    # v3.8 F7：墓碑条（被 merge 合并）不作为现役待办（D5 同源：stats.todo_open 与 todos 一致）
    todos = [it for it in items if it.get("id") not in tomb and _is_open_todo(it, active_sup)]
    # when 升序；缺 when（None/空）落尾，用 created 兜底仍视为缺 → 落尾
    todos.sort(key=lambda it: (
        1 if (it.get("when") is None or (isinstance(it.get("when"), str) and not it.get("when").strip())) else 0,
        _sort_time_value(it),
    ))
    return todos


def cmd_todos(args):
    """F4：列 #待办 且未被取代的条目，when 升序，行格式与 search 同构（emit）。"""
    todos = _collect_open_todos()
    tax = load_taxonomy()
    # 复用 search 的结构过滤参数（--cat/--people/--since）
    conditions = {}
    if getattr(args, "cat", None):
        conditions["cat"] = [tax.alias_of(c.strip()) for c in str(args.cat).split("|")]
    if getattr(args, "people", None):
        conditions["people"] = [tax.alias_of(p) for p in args.people]
    if getattr(args, "since", None):
        conditions["when"] = [">=" + args.since]
    if conditions:
        kept = []
        for it in todos:
            ok, _ = match_dimensions(it, conditions, tax)
            if ok:
                kept.append(it)
        todos = kept
    emit(todos)
    flush_notices()


def _age_bucket(when_or_created, today):
    """返回距今天数；无有效日期返回 None。"""
    raw = when_or_created
    if not raw:
        return None
    try:
        d = date.fromisoformat(str(raw)[:10])
    except Exception:
        return None
    return (today - d).days


def cmd_stats(args):
    """F3：纯本地聚合，不读向量不联网，输出固定 key 的单个 JSON（D5：todo_open 同源 todos）。"""
    items = read_all()
    tax = load_taxonomy()
    today = datetime.now(timezone.utc).date()
    state = ensure_state()
    # v3.8 F7：常规统计排除墓碑条（被 merge 合并的不计入）
    tomb = _active_tombstoned(state)
    items = [it for it in items if it.get("id") not in tomb]

    by_cat = {}
    by_dim = {}          # 维度 -> {值: 数量}
    people_count = {}
    earliest, latest = None, None
    last_7d = last_30d = 0
    for it in items:
        # cat
        for c in _all_cats(it) or ([_first_cat(it)] if _first_cat(it) else []):
            by_cat[c] = by_cat.get(c, 0) + 1
        # 其余维度：tags 里的 `维度:值`
        for t in it.get("tags", []) or []:
            if isinstance(t, str) and ":" in t:
                d, _, v = t.partition(":")
                v = v.strip()
                if d and v and d != "cat":
                    by_dim.setdefault(d, {})
                    by_dim[d][v] = by_dim[d].get(v, 0) + 1
        # people
        for p in (it.get("people", []) or []):
            pv = tax.alias_of(p) if isinstance(p, str) else p
            people_count[pv] = people_count.get(pv, 0) + 1
        # 时间：earliest/latest 用 when（缺回落 created）
        tv = _sort_time_value(it)
        if tv:
            day = str(tv)[:10]
            if earliest is None or day < earliest:
                earliest = day
            if latest is None or day > latest:
                latest = day
        # 写入量：按 created 统计近 7/30 天
        age = _age_bucket(it.get("created"), today)
        if age is not None:
            if 0 <= age <= 7:
                last_7d += 1
            if 0 <= age <= 30:
                last_30d += 1

    people_top10 = sorted(people_count.items(), key=lambda x: (-x[1], str(x[0])))[:10]
    result = {
        "total": len(items),
        "by_cat": by_cat,
        "by_dim": by_dim,
        "people_top10": [{"people": p, "count": c} for p, c in people_top10],
        "last_7d": last_7d,
        "last_30d": last_30d,
        "earliest_when": earliest,
        "latest_when": latest,
        "superseded_count": len(state.get("superseded") or {}),
        "todo_open": len(_collect_open_todos(items, _active_superseded(state))),
    }
    print(json.dumps(result, ensure_ascii=False, separators=(",", ":")))
    flush_notices()


# ---------------- v3.7 F5 brief / F6 timeline ----------------

def _brief_pool(days, today=None):
    """取近 days 天事件池（when 缺回落 created），排除归档/被取代/墓碑。
    返回 (pool, skipped_future, all_items)；越界（未来日期）不进池。"""
    today = today or datetime.now(timezone.utc).date()
    all_items = read_all()
    state = ensure_state()
    active_sup = _active_superseded(state)
    tomb = _active_tombstoned(state)
    pool = []
    for it in all_items:
        if it.get("archived"):
            continue
        if it.get("id") in active_sup or it.get("id") in tomb:
            continue
        raw = it.get("when") or it.get("created")
        if not raw:
            # 缺 when 且无 created 的时间无法定位窗口，brief 不纳入（timeline 才落尾）
            continue
        try:
            d = date.fromisoformat(str(raw)[:10])
        except Exception:
            continue
        age = (today - d).days
        if age < 0 or age > days:
            continue
        pool.append(it)
    return pool


def cmd_brief(args):
    """F5 主动召回：近 days 天事件按 语义相关+近因+未办待办 加权，输出 k 条 JSONL。
    无模型/空 query 退化 mode brief:keyword（近因+待办，不生成自然语言）。
    默认路径（无 --q）与 --q 路径区分力由验收 fixture 比对。"""
    days = max(1, int(getattr(args, "days", 7)))
    k = max(1, int(getattr(args, "k", 5)))
    q = getattr(args, "q", "") or ""
    today = datetime.now(timezone.utc).date()
    pool = _brief_pool(days, today)
    state = ensure_state()
    active_sup = _active_superseded(state)
    open_todo_ids = {it.get("id") for it in _collect_open_todos(pool, active_sup)}

    # 语义路径：仅在有 query 且环境就绪时尝试
    semantic_scores = {}
    use_semantic = False
    if q and env_ready() and pool:
        vectors = load_vectors()
        pairs = [(it["id"], vectors[it["id"]]["vec"])
                 for it in pool if it["id"] in vectors and vectors[it["id"]].get("vec")]
        if pairs:
            sm = score_worker(q, pairs)
            if sm:
                semantic_scores = {sid: min(1.0, max(0.0, sc)) for sid, sc in sm}
                use_semantic = True

    scored = []
    TODO_W = 0.15   # 待办加成固定权重（单计；开放问题先用固定次权重，实测后再调）
    for it in pool:
        recency = _recency_factor(it, today)
        is_todo = 1.0 if it.get("id") in open_todo_ids else 0.0
        if use_semantic:
            cos = semantic_scores.get(it.get("id"))
            if cos is None:
                continue  # 语义召回只排有向量的候选
            relevance = cos
            # v3.7 验收 B1 修复：待办加成只计一次（原 0.15 变量 + 0.15 布尔项双计为 0.30）
            score = 0.55 * relevance + 0.30 * recency + TODO_W * is_todo
            reason = "semantic"
        else:
            # 退化：纯近因 + 待办（无语义相关维度），同样单计
            score = 0.85 * recency + TODO_W * is_todo
            reason = "keyword"
        scored.append((score, it, reason, bool(is_todo)))

    # 排序：分数降序；同分用 when/created 降序、id 降序（复用 contract_sort 的次要键口径）
    scored.sort(key=lambda x: x[1].get("id") or "", reverse=True)
    scored.sort(key=lambda x: _sort_time_value(x[1]), reverse=True)
    scored.sort(key=lambda x: round(x[0], 6), reverse=True)

    if use_semantic:
        _mark_mode("brief:semantic")
    else:
        _mark_mode("brief:keyword")

    emit([x[1] for x in scored[:k]])
    # v3.7 验收 B2 修复：汇总行走 stderr，不污染 stdout 的 JSONL 结果行
    print("mnemo brief summary: " + json.dumps({
        "mode": "brief:semantic" if use_semantic else "brief:keyword",
        "days": days, "pool": len(pool), "recalled": len(scored), "returned": min(k, len(scored)),
        "todo_weight": TODO_W, "weights": {
            "semantic": 0.55, "recency": 0.30, "todo": TODO_W,
        } if use_semantic else {"recency": 0.85, "todo": TODO_W},
    }, ensure_ascii=False, separators=(",", ":")), file=sys.stderr)
    flush_notices()


def cmd_timeline(args):
    """F6 时间线：--from/--to 过滤，按 D3 每日一行 JSON 输出。
    缺 when 落尾并标 when_inferred；被取代/墓碑/归档条不出现。"""
    f = getattr(args, "f", None)
    t = getattr(args, "t", None)
    items = read_all()
    state = ensure_state()
    active_sup = _active_superseded(state)
    tomb = _active_tombstoned(state)
    tax = load_taxonomy()

    dated, inferred = [], []
    for it in items:
        if it.get("archived"):
            continue
        if it.get("id") in active_sup or it.get("id") in tomb:
            continue
        raw = it.get("when")
        missing = _when_missing(it)
        if missing:
            day = None
        else:
            day = str(raw)[:10]
        if not missing:
            if f and day < str(f)[:10]:
                continue
            if t and day > str(t)[:10]:
                continue
        elif f or t:
            # 有区间过滤时，缺 when 的条目不参与（无法判定归属）
            continue
        row = {
            "id": it.get("id"), "when": it.get("when"),
            "event": it.get("event"), "cat": _first_cat(it) or "",
            "people": list(it.get("people", []) or []),
        }
        if missing:
            row["when_inferred"] = True
            inferred.append((day, row))
        else:
            dated.append((day, row))

    # 有日期：按 day 升序，日内按 when 完整值升序、id 升序
    dated.sort(key=lambda x: (x[0], str(x[1].get("when") or ""), str(x[1].get("id") or "")))
    groups = {}          # date -> [rows]，保持首次出现顺序
    for day, row in dated:
        groups.setdefault(day, []).append(row)

    for day in sorted(groups.keys()):
        print(json.dumps({"date": day, "items": groups[day]}, ensure_ascii=False, separators=(",", ":")))
    # 缺 when 落尾：单列一行，date 用 "null" 标识（D3 不输出空日；这是专用尾桶）
    if inferred:
        inferred.sort(key=lambda x: str(x[1].get("id") or ""))
        print(json.dumps({"date": "null", "items": [r for _, r in inferred], "when_inferred": True},
                         ensure_ascii=False, separators=(",", ":")))
    flush_notices()


def cmd_embed(args):
    if not env_ready():
        err("语义环境未就绪（venv/模型缺失），请在 App 记忆页安装")
    items = read_all()
    if not items:
        print("embed: 空库，无需处理")
        return
    ok = ensure_index(items, force=bool(args.rebuild))
    print("embed: {} 条，{}".format(len(items), "完成" if ok else "部分失败（已保留旧索引）"))


def cmd_similar(args):
    items = read_all()
    _, seed = find_by_id(items, args.id)
    if seed is None:
        err("未找到 id: " + args.id)
    if not env_ready():
        err("语义环境未就绪")
    vectors = load_vectors()
    seed_row = vectors.get(args.id)
    if not seed_row or not seed_row.get("vec"):
        err("种子条目无向量，请先 embed --rebuild")
    pairs = [(it["id"], vectors[it["id"]]["vec"])
             for it in items if it["id"] != args.id
             and it["id"] in vectors and vectors[it["id"]].get("vec")]
    scored = score_worker(item_text(seed), pairs) if pairs else []
    by_id = {it["id"]: it for it in items}
    out = [by_id[k] for k, _ in (scored or []) if k in by_id and not by_id[k].get("archived")]
    _mark_mode("semantic" if scored else "keyword")
    emit(out[:args.k])


# ============================================================
# v3.9 P3-a：pending 候选池 + 消息审核 CLI
# ============================================================

def _read_jsonl(path):
    out = []
    if not os.path.isfile(path):
        return out
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                out.append(json.loads(line))
            except Exception:
                continue
    return out


def _append_jsonl(path, obj):
    os.makedirs(DATA_DIR, exist_ok=True)
    with open(path, "a", encoding="utf-8") as f:
        f.write(json.dumps(obj, ensure_ascii=False, separators=(",", ":")) + "\n")


def _pending_state():
    if not os.path.isfile(PENDING_STATE):
        return {"last_push_error": None, "batches": {}, "generated_at": None}
    try:
        with open(PENDING_STATE, "r", encoding="utf-8") as f:
            s = json.load(f)
        if not isinstance(s, dict):
            raise ValueError
        s.setdefault("last_push_error", None)
        s.setdefault("batches", {})
        s.setdefault("generated_at", None)
        return s
    except Exception:
        return {"last_push_error": None, "batches": {}, "generated_at": None}


def _save_pending_state(s):
    s["generated_at"] = now_iso()
    os.makedirs(DATA_DIR, exist_ok=True)
    tmp = PENDING_STATE + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(s, f, ensure_ascii=False, separators=(",", ":"))
    os.replace(tmp, PENDING_STATE)


def _pending_scope_review(raw, strict=False):
    """v4.0：从候选输入提取 scope / review_if，供顶层与 payload 双写（同一 helper 不分叉）。
    strict=True 用于 pending add：非法 scope 报 E_pending_bad_scope 拒执行；
    strict=False 用于读取旧行：归默认 unset / ""（fail-open）。"""
    raw = raw if isinstance(raw, dict) else {}
    scope = raw.get("scope")
    if scope is None or scope == "":
        scope = "unset"  # 可选字段缺省：不传等于 unset（含旧输入）
    elif scope not in SCOPE_ENUM:
        if strict:
            err("E_pending_bad_scope: scope 必须是 situated|standing|unset 之一（当前: {}）".format(scope),
                "E_pending_bad_scope")
        scope = "unset"
    review = raw.get("review_if")
    if not isinstance(review, str):
        if strict and review is not None:
            err("E_pending_bad_review_if: review_if 必须是字符串", "E_pending_bad_review_if")
        review = ""
    return scope, review


def _pending_all():
    """每行是一条候选记录；状态机以最后一次出现的 status 为准。"""
    latest = {}
    for row in _read_jsonl(PENDING):
        pid = row.get("id")
        if pid:
            latest[pid] = row
    return list(latest.values())


def _pending_active():
    """当前 pending 状态的候选，按写入序（created）稳定排序。"""
    rows = [r for r in _pending_all() if r.get("status") == "pending"]
    rows.sort(key=lambda r: (str(r.get("created") or ""), str(r.get("id") or "")))
    return rows


def _batch_code(existing_codes):
    alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    while True:
        code = "".join(random.choice(alphabet) for _ in range(4))
        if code not in existing_codes:
            return code


def _pending_audit(action, batch, ids, src, cmd, result, reason="", reason_note=""):
    rec = {"ts": now_iso(), "action": action, "batch": batch,
           "ids": list(ids or []), "src": src, "cmd": str(cmd or ""),
           "result": result, "reason": str(reason or "")}
    if reason_note:
        rec["reason_note"] = str(reason_note)
    try:
        _append_jsonl(PENDING_AUDIT, rec)
    except Exception:
        pass  # 审计失败不吞主操作结果


def _check_src(args):
    """D-P3-2 硬闸 1：来源白名单。返回归一后的 src；否则拒执行。"""
    src = str(getattr(args, "src", "") or "").strip().lower()
    if src not in PENDING_SRC_ALLOW:
        _pending_audit("refuse", getattr(args, "code", None), [], src or None,
                       getattr(args, "cmdline", "pending"), "refused",
                       "src_not_allowed")
        err("E_pending_src_denied: --src 必须是 origin|weixin_home 之一（当前: {}）".format(src or "缺失"),
            "E_pending_src_denied")
    return src


def _mark_pending(pids, status):
    """追加状态新行（状态机 append-only，不改历史行）。"""
    by_id = {r.get("id"): r for r in _pending_all()}
    for pid in pids:
        row = dict(by_id.get(pid, {"id": pid}))
        row["status"] = status
        row["resolved_at"] = now_iso()
        _append_jsonl(PENDING, row)


def _skip_batch(batch, src, cmdline, reason_note=""):
    active = [r for r in _pending_active() if str(r.get("batch") or "") == batch]
    pids = [r["id"] for r in active if r.get("id")]
    note = str(reason_note or "")
    for r in active:
        rej = {"id": r.get("id"), "batch": batch, "reason": "skip", "created": now_iso()}
        if note:
            rej["reason_note"] = note
        _append_jsonl(PENDING_REJECTED, rej)
    _mark_pending(pids, "rejected")
    _pending_audit("reject", batch, pids, src, cmdline, "ok", reason_note=note)
    _close_batch(batch)
    print(json.dumps({"skipped": len(pids), "batch": batch}, ensure_ascii=False))


def _close_batch(batch):
    s = _pending_state()
    b = s["batches"].get(batch)
    if isinstance(b, dict):
        b["closed"] = True
        _save_pending_state(s)


def _auto_close_empty_batches():
    """v3.9 验收 P1-1 方案 A：批内已无 pending 条目的未关闭批次自动关批。
    在 accept/expire/skip 改变状态后调用，避免已 notified 批持续吸纳新候选导致触发链死锁。"""
    s = _pending_state()
    active_batches = {str(r.get("batch") or "") for r in _pending_active()}
    changed = False
    for code, meta in s.get("batches", {}).items():
        if isinstance(meta, dict) and not meta.get("closed") and code not in active_batches:
            meta["closed"] = True
            changed = True
    if changed:
        _save_pending_state(s)


def cmd_pending_check(args):
    """触发检测：pending 是否 ≥5、是否有未通知的新批；输出摘要 JSON 并置位 notified。"""
    active = _pending_active()
    s = _pending_state()
    open_batches = {}
    for r in active:
        code = str(r.get("batch") or "")
        open_batches.setdefault(code, []).append(r)
    # 新批（有 pending 且未 closed 且未 notified）
    new_batches = {}
    for code, rows in open_batches.items():
        meta = s["batches"].get(code, {})
        if not meta.get("closed") and not meta.get("notified"):
            new_batches[code] = rows
    # 触发判定：累计 pending ≥5 且有未通知批次
    triggered = len(active) >= 5 and bool(new_batches)
    result = {"pending_count": len(active), "open_batches": sorted(open_batches.keys()),
              "new_batches": sorted(new_batches.keys()), "triggered": triggered,
              "last_push_error": s.get("last_push_error")}
    if triggered and getattr(args, "emit_summary", False):
        # 每批一条摘要：首行批次码 + 编号列表（最多 10 条）
        for code, rows in new_batches.items():
            summary = {"batch": code, "items": []}
            for i, r in enumerate(rows[:10], 1):
                summary["items"].append({"n": i, "id": r.get("id"),
                                         "text": str(r.get("raw") or r.get("payload", {}).get("event") or "")})
            print(json.dumps(summary, ensure_ascii=False))
        # 防同批重复推送
        for code in new_batches:
            meta = s["batches"].setdefault(code, {"created": now_iso(), "size": 0,
                                                   "notified": False, "closed": False})
            meta["notified"] = True
        _save_pending_state(s)
    print(json.dumps(result, ensure_ascii=False))


def cmd_pending_expire(args):
    """14 天 TTL：created 距今 >14 天的 pending → rejected(reason=ttl)。"""
    now = datetime.now(timezone.utc)
    expired = []
    for r in _pending_active():
        c = str(r.get("created") or "")
        try:
            dt = datetime.fromisoformat(c.replace("Z", "+00:00"))
            if dt.tzinfo is None:
                dt = dt.replace(tzinfo=timezone.utc)
        except Exception:
            continue
        if (now - dt).days >= PENDING_TTL_DAYS:
            expired.append(r)
    for r in expired:
        _append_jsonl(PENDING_REJECTED, {"id": r.get("id"), "batch": r.get("batch"),
                                         "reason": "ttl", "reason_note": "", "created": now_iso()})
    if expired:
        _mark_pending([r["id"] for r in expired if r.get("id")], "expired")
        _auto_close_empty_batches()  # P1-1：TTL 清空批同步关批（回执 P2-3）
        _pending_audit("expire", None, [r.get("id") for r in expired], None,
                       "pending expire", "ok", "ttl")
        notice("PENDING_TTL", "{} 条候选因超过 {} 天 TTL 进 rejected".format(len(expired), PENDING_TTL_DAYS))
    print(json.dumps({"expired": len(expired)}, ensure_ascii=False))


def cmd_pending_list(args):
    rows = _pending_all() if getattr(args, "all", False) else _pending_active()
    for r in rows:
        # 展示序号按 active 序；已处理条目 n 为 null
        obj = dict(r)
        obj["n"] = None
        if r.get("status") == "pending":
            active = _pending_active()
            for i, a in enumerate(active, 1):
                if a.get("id") == r.get("id"):
                    obj["n"] = i
                    break
        emit_row = json.dumps(obj, ensure_ascii=False, separators=(",", ":"))
        print(emit_row)


def _resolve_code(args, open_batches):
    """批次防呆码：多批必须带码；单批免码。返回目标 batch。"""
    code = str(getattr(args, "code", "") or "").strip().upper()
    if len(open_batches) > 1:
        if not code:
            notice("W_pending_batch_multi", "存在 {} 个未处理批次，回复需带批次码前缀".format(len(open_batches)))
            _pending_audit("refuse", None, [], getattr(args, "src", None),
                           getattr(args, "cmdline", "pending"), "refused", "code_missing_multi_batch")
            err("E_pending_code_missing: 多批场景必须带批次码", "E_pending_code_missing")
        if code not in open_batches:
            _pending_audit("refuse", code, [], getattr(args, "src", None),
                           getattr(args, "cmdline", "pending"), "refused", "batch_unknown")
            err("E_pending_batch_unknown: 批次码 {} 不存在或已关闭".format(code), "E_pending_batch_unknown")
        return code
    if code and code not in open_batches:
        err("E_pending_batch_unknown: 批次码 {} 不存在或已关闭".format(code), "E_pending_batch_unknown")
    return code or (next(iter(open_batches)) if open_batches else "")


def _parse_reply(text):
    """解析 收 n m / 收 all / 跳。返回 (op, nums) 或 (None, None)。"""
    t = str(text or "").strip()
    if t == "跳":
        return ("skip", [])
    if t.startswith("收"):
        rest = t[1:].strip()
        if rest == "all":
            return ("all", [])
        nums = []
        for tok in rest.replace("，", " ").replace(",", " ").split():
            if tok.isdigit():
                nums.append(int(tok))
        if nums:
            return ("take", nums)
    return (None, None)


def cmd_pending_apply(args):
    """解析回复原文并执行；来源白名单 + 审计 + 批次码三闸全走。"""
    _check_src(args)
    reply = str(getattr(args, "reply", "") or "").strip()
    # 批次码可前缀在回复里（K7Q2 收 1）：先剥离，供 _resolve_code 校验
    m = re.match(r"^([A-Z0-9]{4})\s+(.+)$", reply)
    if m:
        if not getattr(args, "code", None):
            args.code = m.group(1).upper()
        reply = m.group(2).strip()
    op, nums = _parse_reply(reply)
    if op is None:
        err("E_pending_bad_reply: 无法解析回复（应为 收 n m / 收 all / 跳）", "E_pending_bad_reply")
    active = _pending_active()
    open_batches = {}
    for r in active:
        open_batches.setdefault(str(r.get("batch") or ""), []).append(r)
    batch = _resolve_code(args, open_batches)
    rows = open_batches.get(batch, [])
    cmdline = "pending apply --reply {}".format(getattr(args, "reply", ""))
    if op == "skip":
        _skip_batch(batch, getattr(args, "src"), cmdline,
                    getattr(args, "reason", "") or "")
        return
    if op == "all":
        pids = [r["id"] for r in rows if r.get("id")]
    else:
        pids = []
        for n in nums:
            if n < 1 or n > len(rows):
                err("E_pending_bad_spec: 序号 {} 越界（本批 {} 条）".format(n, len(rows)), "E_pending_bad_spec")
            pids.append(rows[n - 1]["id"])
    if not pids:
        err("E_pending_bad_spec: 未选中任何候选", "E_pending_bad_spec")
    _accept_by_ids(pids, batch, getattr(args, "src"), cmdline)


def _accept_by_ids(pids, batch, src, cmdline):
    """按 id 收候选：复用 add 校验链落库，再标 accepted + 审计。"""
    by_id = {r.get("id"): r for r in _pending_active()}
    accepted = []
    for pid in pids:
        r = by_id.get(pid)
        if not r:
            continue
        payload = dict(r.get("payload") or {})
        if _when_missing(payload):
            notice("W001", "pending 候选 {} 缺 when，add 时填充当下时刻".format(pid))
        item = normalize(payload, fill_when=True)
        if item.get("supersedes"):
            _validate_supersedes(read_all(), item)
        warn_taxonomy(item)
        if item.get("attachments"):
            _check_attachment_refs([item])
        append_one(item)
        accepted.append(item["id"])
    _mark_pending(pids, "accepted")
    _auto_close_empty_batches()  # P1-1：收空即关批，解除触发链死锁
    _pending_audit("accept", batch, pids, src, cmdline, "ok")
    try:
        rebuild_state()
    except Exception:
        pass
    try:
        ensure_index([r for r in read_all() if r.get("id") in accepted])
    except Exception:
        pass
    for eid in accepted:
        print(eid)
    print(json.dumps({"accepted": len(accepted), "batch": batch}, ensure_ascii=False))


def cmd_pending(args):
    sub = getattr(args, "pending_cmd", None)
    # P2-1：审计 cmd 记命令原文（含子命令），不再只记 "pending"
    args.cmdline = " ".join(sys.argv[1:])
    if sub == "list":
        cmd_pending_list(args)
    elif sub == "accept":
        _check_src(args)
        active = _pending_active()
        batch = _resolve_code(args, {str(r.get("batch") or "") for r in active})
        rows = [r for r in active if str(r.get("batch") or "") == batch]
        pids = []
        for spec in getattr(args, "specs", []) or []:
            if spec == "all":
                pids = [r["id"] for r in rows if r.get("id")]
                break
            if not spec.isdigit():
                err("E_pending_bad_spec: 非法序号 {}".format(spec), "E_pending_bad_spec")
            n = int(spec)
            if n < 1 or n > len(rows):
                err("E_pending_bad_spec: 序号 {} 越界".format(n), "E_pending_bad_spec")
            pids.append(rows[n - 1]["id"])
        if not pids:
            err("E_pending_bad_spec: 未选中任何候选", "E_pending_bad_spec")
        _accept_by_ids(pids, batch, getattr(args, "src"), "pending accept " + " ".join(getattr(args, "specs", []) or []))
    elif sub == "skip":
        _check_src(args)
        active = _pending_active()
        batch = _resolve_code(args, {str(r.get("batch") or "") for r in active})
        _skip_batch(batch, getattr(args, "src"), "pending skip",
                    getattr(args, "reason", "") or "")
    elif sub == "expire":
        cmd_pending_expire(args)
    elif sub == "apply":
        cmd_pending_apply(args)
    elif sub == "check":
        cmd_pending_check(args)
    elif sub == "add":
        # 供生成器/P3-b 注入候选（本期提供接口，生成链不在本期）
        # 归入当前未关闭批次（取最新关闭批次）；无则新建批次——候选按批积累，≥5 触发一次
        state = _pending_state()
        # P1-1 方案 A：只归入未关闭且未 notified 的批；已通知批不再吸纳新候选，
        # 否则处理完一批后新候选落回旧批、notified 定格 true，触发链死锁。
        open_codes = [c for c, m in state.get("batches", {}).items()
                      if isinstance(m, dict) and not m.get("closed") and not m.get("notified")]
        if open_codes:
            open_codes.sort(key=lambda c: str(state["batches"][c].get("created") or ""))
            code = open_codes[-1]
        else:
            code = _batch_code(set(state.get("batches", {}).keys()))
        raw = read_stdin_json()
        payload = dict(raw.get("payload")) if isinstance(raw, dict) and isinstance(raw.get("payload"), dict) else dict(raw)
        # v4.0：scope/review_if 顶层优先、回退 payload；同一 helper 校验后双写，不分叉
        merged = dict(payload)
        for k in ("scope", "review_if"):
            if isinstance(raw, dict) and k in raw:
                merged[k] = raw[k]
        scope, review = _pending_scope_review(merged, strict=True)
        payload["scope"] = scope
        payload["review_if"] = review
        rec = {"id": "p-{}".format(uuid.uuid4().hex[:12]), "batch": code,
               "raw": str(raw.get("raw") or payload.get("event") or ""),
               "payload": payload, "scope": scope, "review_if": review,
               "created": now_iso(), "status": "pending",
               "batch_created": str(state["batches"].get(code, {}).get("created") or now_iso())}
        _append_jsonl(PENDING, rec)
        meta = state["batches"].setdefault(code, {"created": now_iso(), "size": 0,
                                                   "notified": False, "closed": False})
        meta["size"] = int(meta.get("size", 0)) + 1
        _save_pending_state(state)
        print(rec["id"])
    else:
        err("E_pending_bad_sub: 未知 pending 子命令: " + str(sub))


def cmd_status(args):
    ready = env_ready()
    semantic = False
    if ready:
        probe = embed_worker(["今天的天气很好适合出门散步", "量子力学的不确定性原理非常抽象"])
        semantic = bool(probe and len(probe) == 2
                        and all(len(v) == EMBED_DIM for v in probe)
                        and cosine(probe[0], probe[1]) < 0.99)
    vectors = load_vectors()
    items = read_all()
    have = sum(1 for it in items if it["id"] in vectors
               and vectors[it["id"]].get("hash") == item_hash(it)
               and vectors[it["id"]].get("model") == EMBED_MODEL)
    pstate = _pending_state()
    active = _pending_active()
    print(json.dumps({
        "semantic": semantic,
        "model": EMBED_MODEL if semantic else None,
        "dim": EMBED_DIM if semantic else None,
        "indexed": have,
        "total": len(items),
        "vectors_file": os.path.isfile(VECTORS),
        "mode": "semantic" if semantic else "keyword",
        "pending": {
            "count": len(active),
            "open_batches": sorted({str(r.get("batch") or "") for r in active}),
            "last_push_error": pstate.get("last_push_error"),
        },
    }, ensure_ascii=False))


def cmd_export(args):
    if not os.path.isfile(EVENTS):
        err("没有可导出的事件库")
    with open(EVENTS, "rb") as f:
        data = f.read()
    digest = hashlib.sha256(data).hexdigest()
    items = read_all()
    stamp = _tz_offset_stamp()
    if getattr(args, "out", None):
        path = os.path.abspath(os.path.expanduser(args.out))
        os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    else:
        os.makedirs(BACKUP_DIR, exist_ok=True)
        path = os.path.join(BACKUP_DIR, "mnemo-backup-{}.zip".format(stamp))
    manifest = {
        "version": 2,
        "exported_at": now_iso(),
        "count": len(items),
        "sha256": digest,
    }
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("events.jsonl", data)
        z.writestr("manifest.json", json.dumps(manifest, ensure_ascii=False))
        if os.path.isfile(TAXONOMY):
            with open(TAXONOMY, "rb") as tf:
                z.writestr("taxonomy.yml", tf.read())
    print(path)


def cmd_import(args):
    if not os.path.isfile(args.zip):
        err("未找到备份: " + args.zip)
    existing = read_all()
    if existing and not args.force:
        err("库非空（{} 条），拒绝覆盖；确认请加 --force".format(len(existing)))
    with zipfile.ZipFile(args.zip, "r") as z:
        manifest = json.loads(z.read("manifest.json").decode("utf-8"))
        data = z.read("events.jsonl")
        taxonomy_data = z.read("taxonomy.yml") if "taxonomy.yml" in z.namelist() else None
    digest = hashlib.sha256(data).hexdigest()
    if manifest.get("sha256") != digest:
        err("SHA256 校验失败，备份可能损坏")
    lines = [ln for ln in data.decode("utf-8").splitlines() if ln.strip()]
    parsed = []
    for ln in lines:
        raw = json.loads(ln)
        item = normalize_import(raw)
        cats = _all_cats(item)
        if len(cats) >= 2:
            notice("W010", "存量多纲事件原样导入，检索时按首纲归位: " + ", ".join(cats))
        parsed.append(item)
    atomic_write_all(parsed, replace_all=True)
    if taxonomy_data is not None:
        os.makedirs(DATA_DIR, exist_ok=True)
        with open(TAXONOMY, "wb") as tf:
            tf.write(taxonomy_data)
    print("imported {} entries".format(len(parsed)))
    # S3：import 后自动重建语义索引，避免"看起来正常、实际静默退关键词"
    if env_ready():
        ok = ensure_index(parsed)
        ncov = len([1 for it in parsed if it["id"] in load_vectors()])
        print("semantic index rebuilt: {}/{} (ok={})".format(ncov, len(parsed), ok))
        if not ok:
            print("提示：部分向量生成失败，请运行 mnemo embed 补全（检索将暂退关键词）")
    else:
        print("提示：语义环境未就绪，当前为关键词检索；如需语义请在 App 记忆页安装语义检索环境")
    flush_notices()


def cmd_gen_fixture(args):
    """验收 8 用：程序化构造规模集（N 条，含 when:null 与多值样本）。"""
    n = max(1, int(args.n))
    out = []
    base = datetime(2026, 1, 1, tzinfo=timezone.utc)
    for i in range(n):
        when = None if i % 50 == 0 else (base + __import__("datetime").timedelta(minutes=i)).isoformat()
        out.append({
            "id": "fixture-{:06d}".format(i),
            "when": when,
            "created": (base + __import__("datetime").timedelta(minutes=i)).isoformat(),
            "people": ["主人"] if i % 2 == 0 else [],
            "event": "规模集事件 {}".format(i),
            "tags": ["cat:项目"] if i % 3 == 0 else ["地点:重庆", "场景:验收"],
            "quotes": [],
            "source": "fixture",
            "links": [],
            "archived": False,
        })
    emit(out)


def build_parser():
    p = argparse.ArgumentParser(prog="mnemo")
    sub = p.add_subparsers(dest="cmd")

    sub.add_parser("add", help="从 stdin 读一条 JSON 写入")

    s = sub.add_parser("search", help="查询（JSONL 输出）")
    s.add_argument("positional", nargs="*", help="位置 token：维度:值，值1|值2 维内 OR")
    s.add_argument("--q", default="")
    s.add_argument("--semantic", action="store_true", help="语义检索（环境缺失自动退关键词）")
    s.add_argument("--mode", choices=["semantic", "keyword"], default=None, help="显式检索通道")
    s.add_argument("--k", type=int, default=5)
    s.add_argument("--min", type=float, default=0.42)
    s.add_argument("--recency", type=float, default=0.45,
                   help="语义排序时间权重 0..1（默认0.45；0=关闭=纯相似度）")
    s.add_argument("--people", nargs="*", default=[])
    s.add_argument("--from", "--f", dest="f", default=None)
    s.add_argument("--to", "--t", dest="t", default=None)
    s.add_argument("--cat", default=None)
    s.add_argument("--tags", nargs="*", default=[])
    s.add_argument("--dim", action="append", default=[], help="维度条件 维度:值，可重复")
    s.add_argument("--max-scan", dest="max_scan", type=int, default=MAX_SCAN_DEFAULT)
    s.add_argument("--limit", type=int, default=0)
    s.add_argument("--include-archived", action="store_true", dest="include_archived")
    s.add_argument("--include-superseded", action="store_true", dest="include_superseded",
                   help="v3.6：返回已被取代的条目并标 superseded_by（默认排除）")
    s.add_argument("--explain", action="store_true", dest="explain",
                   help="v3.6：分解分走 stderr（raw_cos/lexical/recency_factor/sort_score/hit_reason）")
    s.add_argument("--alias-display", action="store_true", dest="alias_display",
                   help="输出按 alias 展示 canonical（4.11 S3，默认关闭不改 P1 契约）")
    s.add_argument("--attached", choices=["image", "audio", "file"], default=None,
                   help="v3.8 F8：只返回含该类型附件的条目")

    g = sub.add_parser("get", help="按 id 取一条")
    g.add_argument("id")

    u = sub.add_parser("update", help="按 id 改（stdin 读 JSON）")
    u.add_argument("id")

    d = sub.add_parser("delete", help="按 id 删")
    d.add_argument("id")

    mg = sub.add_parser("merge", help="v3.8 F7：合并多条到 keep（drop 记墓碑，不物理删除）")
    mg.add_argument("keep")
    mg.add_argument("drops", nargs="+")
    mg.add_argument("--yes", action="store_true", help="显式确认，必填")

    # v3.9 P3-a：pending 候选池 + 消息审核 CLI
    pend = sub.add_parser("pending", help="v3.9：候选池与消息审核")
    psub = pend.add_subparsers(dest="pending_cmd")
    pl = psub.add_parser("list", help="列出候选（JSONL）")
    pl.add_argument("--all", action="store_true", help="含已处理项")
    pa = psub.add_parser("accept", help="收指定序号/批次")
    pa.add_argument("specs", nargs="*", help="序号 1..n 或 all")
    pa.add_argument("--src", default=None, help="来源：origin|weixin_home（必填白名单）")
    pa.add_argument("--code", default=None, help="批次码（多批必填）")
    pk = psub.add_parser("skip", help="本批全跳")
    pk.add_argument("--src", default=None)
    pk.add_argument("--code", default=None)
    pk.add_argument("--reason", default="", help="v4.0：人写驳回理由，写入 pending_rejected.jsonl.reason_note 与审计")
    pe = psub.add_parser("expire", help="14 天 TTL 过期扫描")
    papp = psub.add_parser("apply", help="解析回复原文并执行")
    papp.add_argument("--reply", required=True, help="回复原文，如 收 3 5 / 收 all / 跳 / K7Q2 收 1")
    papp.add_argument("--src", default=None)
    papp.add_argument("--code", default=None, help="批次码（多批必填；也可含在 --reply 前缀）")
    papp.add_argument("--reason", default="", help="v4.0：驳回理由（仅『跳』路径使用），写入 reason_note 与审计")
    pck = psub.add_parser("check", help="触发检测（≥5 且有新批）；--emit-summary 输出摘要")
    pck.add_argument("--emit-summary", action="store_true", dest="emit_summary")
    pad = psub.add_parser("add", help="注入一条候选（stdin JSON；生成侧接口，P3-b 用）")

    r = sub.add_parser("recent", help="最近 N 条（JSONL 输出）")
    r.add_argument("n", type=int, nargs="?", default=20)

    # v3.6 F3/F4
    st = sub.add_parser("stats", help="本地聚合统计（单个 JSON，不读向量）")
    td = sub.add_parser("todos", help="列现役待办（JSONL，与 search 同构）")
    td.add_argument("--since", default=None, help="只列 when >= 该日期的待办")
    td.add_argument("--cat", default=None)
    td.add_argument("--people", nargs="*", default=[])

    # v3.7 F5/F6
    br = sub.add_parser("brief", help="v3.7：主动召回近 N 天（语义相关+近因+待办加权，JSONL）")
    br.add_argument("--q", default="", help="话题；缺省走近因+待办退化路径")
    br.add_argument("--k", type=int, default=5)
    br.add_argument("--days", type=int, default=7)
    tl = sub.add_parser("timeline", help="v3.7：按日分组时间线（D3 每日一行 JSON）")
    tl.add_argument("--from", "--f", dest="f", default=None)
    tl.add_argument("--to", "--t", dest="t", default=None)

    e = sub.add_parser("embed", help="补缺嵌入 / 全量重建索引")
    e.add_argument("--rebuild", action="store_true")

    sim = sub.add_parser("similar", help="以某条为种子找相近")
    sim.add_argument("id")
    sim.add_argument("--k", type=int, default=5)

    sub.add_parser("status", help="语义环境/索引健康自检")

    lt = sub.add_parser("lint", help="体检：只报不动（--fix 仅修安全项）")
    lt.add_argument("--fix", action="store_true", help="仅修别名归一/首尾空格/大小写，其余只报")

    ex = sub.add_parser("export", help="导出备份 zip")
    ex.add_argument("--out", default=None, help="指定输出 zip 路径（不指定则用默认下载目录）")

    i = sub.add_parser("import", help="从备份恢复")
    i.add_argument("zip")
    i.add_argument("--force", action="store_true")

    gf = sub.add_parser("gen-fixture", help="程序化构造规模集（验收 8）")
    gf.add_argument("n", type=int)

    return p


def main():
    parser = build_parser()
    argv = list(sys.argv[1:])
    # 方案写法 `--gen-fixture N` 归一为 argparse 子命令 `gen-fixture N`
    if argv and argv[0] == "--gen-fixture":
        argv[0] = "gen-fixture"
    args = parser.parse_args(argv)
    if not args.cmd:
        parser.print_help()
        return
    dispatch = {
        "add": cmd_add,
        "search": cmd_search,
        "get": cmd_get,
        "update": cmd_update,
        "delete": cmd_delete,
        "merge": cmd_merge,
        "pending": cmd_pending,
        "recent": cmd_recent,
        "stats": cmd_stats,
        "todos": cmd_todos,
        "brief": cmd_brief,
        "timeline": cmd_timeline,
        "embed": cmd_embed,
        "similar": cmd_similar,
        "status": cmd_status,
        "lint": cmd_lint,
        "export": cmd_export,
        "import": cmd_import,
        "gen-fixture": cmd_gen_fixture,
    }
    dispatch[args.cmd](args)
    # 所有命令的 notice 统一在出口冲刷到 stderr（重复 flush 无害：flush 会清空缓冲）
    flush_notices()


if __name__ == "__main__":
    main()
