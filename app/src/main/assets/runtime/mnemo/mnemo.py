#!/usr/bin/env python3
"""mnemo — 外接记忆事件流水 CLI（基础功能仅 python3 标准库；语义检索可选）。

一行一条 JSON，存于 ~/.hermes/mnemo/events.jsonl（append-only）。
命令：add/search/get/update/delete/recent/export/import/embed/similar/status
约定：add/update 从 stdin 读 JSON；search/get/recent 输出 JSONL；错误走 stderr。
语义检索：依赖独立 venv（~/.hermes/mnemo/venv/bin/python），缺失时静默退关键词，
         任何向量环节失败都不阻止写入。
"""
import sys
import os
import json
import hashlib
import tempfile
import zipfile
import argparse
import subprocess
from datetime import datetime
import time
import fcntl

HOME = os.environ.get("HOME", "/root")
DATA_DIR = os.path.join(HOME, ".hermes", "mnemo")
EVENTS = os.path.join(DATA_DIR, "events.jsonl")
VECTORS = os.path.join(DATA_DIR, "vectors.jsonl")
TAXONOMY = os.path.join(DATA_DIR, "taxonomy.yml")
MODELS = os.path.join(DATA_DIR, "models")
VENV_PY = os.path.join(DATA_DIR, "venv", "bin", "python")
EMBED_MODEL = "bge-small-zh-int8"
EMBED_DIM = 512
# 导出默认目录：优先环境变量，其次 XDG 下载目录，最后 HOME/Download；不再写死上游项目名。
BACKUP_DIR = os.environ.get("MNEMO_BACKUP_DIR") or os.environ.get("XDG_DOWNLOAD_DIR") or os.path.join(HOME, "Download")

# 字段默认值（向后兼容：旧记录缺字段时用这些补齐，不让老数据报错）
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
}
BUSINESS_FIELDS = ("when", "people", "event", "tags", "quotes", "source")


def err(msg):
    print("mnemo: " + str(msg), file=sys.stderr)
    sys.exit(1)


def now_iso():
    """本地时区 ISO8601（带偏移），跟随设备/guest 时区，不再固定 +08。"""
    return datetime.now().astimezone().isoformat(timespec="seconds")


def _tz_offset_stamp():
    """导出文件名用的本地时间戳（带时区偏移紧凑串，避免无时区歧义）。"""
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


def normalize(raw, for_update=False):
    if not isinstance(raw, dict):
        err("条目必须是 JSON 对象")
    item = {}
    for key, default in DEFAULTS.items():
        val = raw.get(key, default)
        item[key] = val
    for key in ("people", "tags", "quotes", "links"):
        if not isinstance(item[key], list):
            item[key] = []
    if not isinstance(item["archived"], bool):
        item["archived"] = bool(item["archived"])
    if not item.get("event"):
        err("事件(event)不能为空")
    if not for_update:
        if not item.get("when"):
            item["when"] = now_iso()
        if not item.get("id"):
            item["id"] = make_id(item["when"])
        if not item.get("created"):
            item["created"] = now_iso()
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


def _lock_fd():
    """单写者锁文件句柄：与 events 同目录，跨进程 fcntl.flock 互斥。"""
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
        # 持锁期间重读最新全量，避免覆盖其它进程刚 append 的条目（写者串行化）。
        # import 恢复（replace_all=True）是显式全量替换，不合并现有条目。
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


def load_taxonomy():
    """读词表 cats/people 两个集合（taxonomy.yml 是极简 YAML：key: 后接 '  - value' 列表）。
    文件不存在或解析失败返回空词表 = 不校验。"""
    cats, people = set(), set()
    if not os.path.isfile(TAXONOMY):
        return cats, people
    try:
        section = None
        with open(TAXONOMY, "r", encoding="utf-8") as f:
            for line in f:
                raw = line.rstrip("\n")
                if not raw.strip() or raw.lstrip().startswith("#"):
                    continue
                stripped = raw.strip()
                if not raw.startswith((" ", "\t")):
                    section = None
                    if stripped == "cats:":
                        section = cats
                    elif stripped == "people:":
                        section = people
                    continue
                if section is not None and stripped.startswith("-"):
                    value = stripped.lstrip("-").strip()
                    value = value.split("#", 1)[0].strip()  # 剔除行内注释
                    if value.startswith("cat:"):  # 剥前缀，与 warn_taxonomy 的裸名口径一致
                        value = value[4:].strip()
                    if value:
                        section.add(value)
    except Exception:
        return set(), set()
    return cats, people


def warn_taxonomy(item):
    """P2-1 软校验：cat: 标签/人不在词表时提示一句，但仍照常写入（不拦截）。"""
    cats, people = load_taxonomy()
    if not cats and not people:
        return
    unknown_cats = []
    for t in item.get("tags", []) or []:
        if isinstance(t, str) and t.startswith("cat:"):
            name = t[4:].strip()
            if name and cats and name not in cats:
                unknown_cats.append(name)
    unknown_people = [p for p in (item.get("people", []) or []) if people and p not in people]
    tips = []
    if unknown_cats:
        tips.append("分类未在词表: " + ", ".join(unknown_cats))
    if unknown_people:
        tips.append("人物未在词表: " + ", ".join(str(p) for p in unknown_people))
    if tips:
        print("mnemo 提示（已照常写入）: " + "；".join(tips), file=sys.stderr)


# ---------------- 语义检索（可选，失败静默） ----------------

def item_text(it):
    """用于嵌入/关键词命中的正文：event + people + tags + quotes。"""
    parts = [it.get("event", "")]
    parts += list(it.get("people", []) or [])
    parts += list(it.get("tags", []) or [])
    parts += list(it.get("quotes", []) or [])
    return " ".join(str(p) for p in parts if p)


def item_hash(it):
    return hashlib.sha256(item_text(it).encode("utf-8")).hexdigest()


_ENV_READY = None  # 进程级缓存：一条 CLI 命令内只探测一次，避免每条记录 spawn venv python


# 中文高频虚词：长 query 里这些单字/二元噪声大，不作为检索词
_STOP_ZH = set("的了在是我你他她和与及有这那把被从对为以之其于上下中是个们")


def tokenize_query(q):
    """P0-5：有空格按空格切；无空格（中文）按整串 + 二元词切，避免整串子串匹配零结果。
    长 query 不保留独立单字（虚词噪声大），只有整条 query 本身≤2字时才用单字。"""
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
    # 保序去重；过滤纯虚词单元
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


def _recency_factor(when_value):
    """轻度时间衰减：30 天内 1.0，之后线性降到 0.85 底（叙事记忆近期更相关）。"""
    try:
        t = datetime.fromisoformat(when_value).timestamp()
    except Exception:
        return 1.0
    days = max(0.0, (time.time() - t) / 86400.0)
    return 1.0 if days <= 30 else max(0.85, 1.0 - (days - 30) * 0.001)


def env_ready():
    """语义环境是否就绪：venv python + 模型文件 + onnxruntime/tokenizers/numpy 三依赖可 import。"""
    global _ENV_READY
    if _ENV_READY is not None:
        return _ENV_READY
    if not (os.path.isfile(VENV_PY) and
            os.path.isfile(os.path.join(MODELS, "embed-int8.onnx")) and
            os.path.isfile(os.path.join(MODELS, "tokenizer.json"))):
        _ENV_READY = False
        return False
    try:
        r = subprocess.run(
            [VENV_PY, "-c", "import onnxruntime, tokenizers, numpy"],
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
    """用独立 venv python 计算嵌入。输入文本列表，输出二维向量列表；失败返回 None。"""
    if not env_ready():
        return None
    payload = json.dumps(texts, ensure_ascii=False)
    tok_path = os.path.join(MODELS, "tokenizer.json")
    model_path = os.path.join(MODELS, "embed-int8.onnx")
    # 这段是发给 venv python 的源串，用 str.replace 注入路径（不用 % 格式化，避免路径中的 % 干扰）。
    # tokenizer 失败不再伪造 token id：脚本直接异常退出，主进程据此返回 None 回退关键词。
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
    """P0-2：一次 spawn venv python，numpy 批量算 query 与所有候选向量的余弦，
    只回传 [(id, score)] 的 TopK（不把 512×N 浮点序列化两次）。candidates=[(id, vec)]。
    失败返回 None，调用方回退关键词。"""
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
    """给缺向量的条目补嵌；返回是否全部成功。失败不影响写入主流程。"""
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
    fresh = {}   # 本次算出的新向量，锁外计算避免长时间持锁阻塞事件写入
    # 分批，避免一次塞太多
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
        # P2-1：向量读-改-写纳入与 events 同一把写锁。持锁后重读最新向量表再合并本次结果，
        # 避免并发 add 各自基于旧快照写回、互相覆盖导致丢行。embed 已在锁外算好，持锁期只做合并落盘。
        lfd = _lock_fd()
        try:
            fcntl.flock(lfd, fcntl.LOCK_EX)
            latest = load_vectors()
            for k, v in fresh.items():
                latest[k] = v
            # 只有全量重建（force）才按全体存活集裁剪，清掉已删除条目的向量。
            # 增量一律保留所有既有向量，只覆盖本次写入的（P0-3 索引自毁防护）。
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
    item = normalize(read_stdin_json())
    append_one(item)
    print(item["id"])
    warn_taxonomy(item)
    # 顺手补嵌（失败不影响写入）
    try:
        ensure_index([item])
    except Exception:
        pass


def _mark_mode(mode):
    """检索通道标记走 stderr，不污染 stdout 的 JSONL 数据契约。"""
    print("mnemo mode: " + mode, file=sys.stderr)


def cmd_search(args):
    needles = tokenize_query(args.q)
    items = read_all()
    # 先做结构化过滤（与检索通道无关）
    candidates = []
    for it in items:
        if it.get("archived") and not args.include_archived:
            continue
        if args.people and not all(p in it.get("people", []) for p in args.people):
            continue
        if args.cat and not any(t == "cat:" + args.cat or t == args.cat for t in it.get("tags", [])):
            continue
        if args.tags and not all(t in it.get("tags", []) for t in args.tags):
            continue
        when = it.get("when") or ""
        if args.f and when[:10] < args.f:
            continue
        if args.t and when[:10] > args.t:
            continue
        candidates.append(it)

    want_semantic = bool(args.semantic and needles and env_ready())
    results = []  # (score, item, via_semantic)
    semantic_ok = False
    if want_semantic:
        # P0-2：循环外一次载入索引，批量打分只 spawn 一次 venv python。
        vectors = load_vectors()
        pairs = [(it["id"], vectors[it["id"]]["vec"])
                 for it in candidates
                 if it["id"] in vectors and vectors[it["id"]].get("vec")]
        scored = score_worker(args.q, pairs) if pairs else None
        if scored:
            smap = dict(scored)
            for it in candidates:
                sc = smap.get(it["id"])
                if sc is None:
                    continue
                # 词面命中做加权（不直接相加），时间衰减、archived 降权
                blob = json.dumps(it, ensure_ascii=False).lower()
                hit = sum(1 for n in needles if n.lower() in blob)
                lexical = min(0.1, 0.02 * hit)
                score = (sc + lexical) * _recency_factor(it.get("when") or "")
                if it.get("archived"):
                    score *= 0.9
                if score >= args.min:
                    results.append((score, it, True))
            semantic_ok = bool(results)
        # 语义算出向量但零结果 → 回退关键词（P0-5）
    if not semantic_ok:
        results = []
        for it in candidates:
            blob = json.dumps(it, ensure_ascii=False).lower()
            hit = sum(1 for n in needles if n.lower() in blob)
            if needles and hit == 0:
                continue
            score = (hit / len(needles)) if needles else 0.0
            if it.get("archived"):
                score *= 0.9
            results.append((score, it, False))
        results.sort(key=lambda x: -x[0])

    results.sort(key=lambda x: -x[0])
    out = [it for _, it, _ in results]
    if args.k and args.k > 0:
        out = out[:args.k]
    if args.limit and args.limit > 0:
        out = out[:args.limit]
    _mark_mode("semantic" if semantic_ok else "keyword")
    emit(out)


def cmd_get(args):
    _, it = find_by_id(read_all(), args.id)
    if it is None:
        err("未找到 id: " + args.id)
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
    # P3-1：archived 不在 BUSINESS_FIELDS，但需允许 update 设置归档位，
    # 否则规范里"太碎条目 archived:true 沉底"在 CLI 层无路可走。
    # 不传 archived 时沿用旧值（merged 已含），只在显式给出时覆盖；normalize 负责 bool 转换。
    if "archived" in raw:
        merged["archived"] = raw["archived"]
    items[idx] = normalize(merged, for_update=True)
    atomic_write_all(items)
    print("updated " + args.id)
    warn_taxonomy(items[idx])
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
    # 显式删除：删后 items 即权威全量，必须 replace_all=True，否则合并分支会把刚删的条目从磁盘读回。
    atomic_write_all(items, replace_all=True)
    print("deleted " + args.id)
    try:
        # 与 ensure_index 同源：向量读-改-写纳入 .write.lock，避免并发 add/embed 互相覆盖。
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


def cmd_recent(args):
    items = [it for it in read_all() if not it.get("archived")]
    items.reverse()
    emit(items[:args.n])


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
    # 批量：一次 spawn，numpy 算 seed 与所有候选的余弦，只回传 TopK
    pairs = [(it["id"], vectors[it["id"]]["vec"])
             for it in items if it["id"] != args.id
             and it["id"] in vectors and vectors[it["id"]].get("vec")]
    scored = score_worker(item_text(seed), pairs) if pairs else []
    by_id = {it["id"]: it for it in items}
    out = [by_id[k] for k, _ in (scored or []) if k in by_id and not by_id[k].get("archived")]
    _mark_mode("semantic" if scored else "keyword")
    emit(out[:args.k])



def cmd_status(args):
    """轻量环境探针 + 语义可区分性自检；输出 model/dim/indexed/total/mode 供 UI 判断。"""
    ready = env_ready()
    semantic = False
    if ready:
        # 可区分性自检：两句语义不同的句子余弦应明显 < 0.99。
        # tokenizer 失败现在返回 None；此检查再挡一层"能出向量但无区分度"的坏环境。
        probe = embed_worker(["今天的天气很好适合出门散步", "量子力学的不确定性原理非常抽象"])
        semantic = bool(probe and len(probe) == 2
                        and all(len(v) == EMBED_DIM for v in probe)
                        and cosine(probe[0], probe[1]) < 0.99)
    vectors = load_vectors()
    items = read_all()
    have = sum(1 for it in items if it["id"] in vectors
               and vectors[it["id"]].get("hash") == item_hash(it)
               and vectors[it["id"]].get("model") == EMBED_MODEL)
    print(json.dumps({
        "semantic": semantic,
        "model": EMBED_MODEL if semantic else None,
        "dim": EMBED_DIM if semantic else None,
        "indexed": have,
        "total": len(items),
        "vectors_file": os.path.isfile(VECTORS),
        "mode": "semantic" if semantic else "keyword",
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
    parsed = [normalize(json.loads(ln)) for ln in lines]
    atomic_write_all(parsed, replace_all=True)
    if taxonomy_data is not None:
        os.makedirs(DATA_DIR, exist_ok=True)
        with open(TAXONOMY, "wb") as tf:
            tf.write(taxonomy_data)
    print("imported {} entries".format(len(parsed)))


def build_parser():
    p = argparse.ArgumentParser(prog="mnemo")
    sub = p.add_subparsers(dest="cmd")

    sub.add_parser("add", help="从 stdin 读一条 JSON 写入")

    s = sub.add_parser("search", help="查询（JSONL 输出）")
    s.add_argument("--q", default="")
    s.add_argument("--semantic", action="store_true", help="语义检索（环境缺失自动退关键词）")
    s.add_argument("--k", type=int, default=5)
    s.add_argument("--min", type=float, default=0.42)
    s.add_argument("--people", nargs="*", default=[])
    s.add_argument("--from", dest="f", default=None)
    s.add_argument("--to", dest="t", default=None)
    s.add_argument("--cat", default=None)
    s.add_argument("--tags", nargs="*", default=[])
    s.add_argument("--limit", type=int, default=0)
    s.add_argument("--include-archived", action="store_true", dest="include_archived")

    g = sub.add_parser("get", help="按 id 取一条")
    g.add_argument("id")

    u = sub.add_parser("update", help="按 id 改（stdin 读 JSON）")
    u.add_argument("id")

    d = sub.add_parser("delete", help="按 id 删")
    d.add_argument("id")

    r = sub.add_parser("recent", help="最近 N 条（JSONL 输出）")
    r.add_argument("n", type=int, nargs="?", default=20)

    e = sub.add_parser("embed", help="补缺嵌入 / 全量重建索引")
    e.add_argument("--rebuild", action="store_true")

    sim = sub.add_parser("similar", help="以某条为种子找相近")
    sim.add_argument("id")
    sim.add_argument("--k", type=int, default=5)

    sub.add_parser("status", help="语义环境/索引健康自检")

    ex = sub.add_parser("export", help="导出备份 zip")
    ex.add_argument("--out", default=None, help="指定输出 zip 路径（不指定则用默认下载目录）")

    i = sub.add_parser("import", help="从备份恢复")
    i.add_argument("zip")
    i.add_argument("--force", action="store_true")

    return p


def main():
    parser = build_parser()
    args = parser.parse_args()
    if not args.cmd:
        parser.print_help()
        return
    dispatch = {
        "add": cmd_add,
        "search": cmd_search,
        "get": cmd_get,
        "update": cmd_update,
        "delete": cmd_delete,
        "recent": cmd_recent,
        "embed": cmd_embed,
        "similar": cmd_similar,
        "status": cmd_status,
        "export": cmd_export,
        "import": cmd_import,
    }
    dispatch[args.cmd](args)


if __name__ == "__main__":
    main()
