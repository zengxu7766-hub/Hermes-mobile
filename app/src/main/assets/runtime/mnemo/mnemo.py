#!/usr/bin/env python3
"""mnemo — 外接记忆事件流水 CLI（仅 python3 标准库）。

一行一条 JSON，存于 ~/.hermes/mnemo/events.jsonl（append-only）。
命令：add/search/get/update/delete/recent/export/import
约定：add/update 从 stdin 读 JSON；search/get/recent 输出 JSONL；错误走 stderr。
"""
import sys
import os
import json
import hashlib
import tempfile
import zipfile
import argparse
from datetime import datetime, timezone, timedelta

HOME = os.environ.get("HOME", "/root")
DATA_DIR = os.path.join(HOME, ".hermes", "mnemo")
EVENTS = os.path.join(DATA_DIR, "events.jsonl")
BACKUP_DIR = "/sdcard/Download/DSH-Go"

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
    tz = timezone(timedelta(hours=8))
    return datetime.now(tz).isoformat(timespec="seconds")


def make_id(when_value):
    # evt-<when 日期>-<毫秒时间戳后 6 位>-<3 位随机>
    date_part = ""
    try:
        date_part = datetime.fromisoformat(when_value).strftime("%Y%m%d")
    except Exception:
        date_part = datetime.now().strftime("%Y%m%d")
    ms = int(datetime.now().timestamp() * 1000) % 1000000
    rnd = os.urandom(2).hex()[:3]
    return "evt-{}-{}-{}".format(date_part, "%06d" % ms, rnd)


def normalize(raw, for_update=False):
    """把输入 dict 规整为完整条目；缺字段填默认值（向后兼容）。"""
    if not isinstance(raw, dict):
        err("条目必须是 JSON 对象")
    item = {}
    for key, default in DEFAULTS.items():
        val = raw.get(key, default)
        item[key] = val
    # 类型兜底，避免老数据/手写 JSON 的类型错误影响搜索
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
                # 跳过损坏行，不让一条坏数据毁掉整个库
                continue
    return out


def append_one(item):
    os.makedirs(DATA_DIR, exist_ok=True)
    line = json.dumps(item, ensure_ascii=False, separators=(",", ":")) + "\n"
    fd = os.open(EVENTS, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o644)
    try:
        os.write(fd, line.encode("utf-8"))
        os.fsync(fd)
    finally:
        os.close(fd)


def atomic_write_all(items):
    """删除/更新用：临时文件 → fsync → rename，禁止原地截断。"""
    os.makedirs(DATA_DIR, exist_ok=True)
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


def cmd_add(args):
    raw = read_stdin_json()
    # 只取业务字段 + 允许显式 id/when/created（一般不需要）
    item = normalize(raw)
    append_one(item)
    print(item["id"])


def cmd_search(args):
    needles = (args.q or "").split()
    items = read_all()
    result = []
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
        if needles:
            blob = json.dumps(it, ensure_ascii=False)
            if not all(n.lower() in blob.lower() for n in needles):
                continue
        result.append(it)
    if args.limit and args.limit > 0:
        result = result[:args.limit]
    emit(result)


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
    items[idx] = normalize(merged, for_update=True)
    atomic_write_all(items)
    print("updated " + args.id)


def cmd_delete(args):
    items = read_all()
    idx, _ = find_by_id(items, args.id)
    if idx < 0:
        err("未找到 id: " + args.id)
    del items[idx]
    atomic_write_all(items)
    print("deleted " + args.id)


def cmd_recent(args):
    items = read_all()
    items = [it for it in items if not it.get("archived")]
    items.reverse()
    emit(items[:args.n])


def cmd_export(args):
    if not os.path.isfile(EVENTS):
        err("没有可导出的事件库")
    with open(EVENTS, "rb") as f:
        data = f.read()
    digest = hashlib.sha256(data).hexdigest()
    items = read_all()
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    os.makedirs(BACKUP_DIR, exist_ok=True)
    path = os.path.join(BACKUP_DIR, "mnemo-backup-{}.zip".format(stamp))
    manifest = {
        "version": 1,
        "exported_at": now_iso(),
        "count": len(items),
        "sha256": digest,
    }
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("events.jsonl", data)
        z.writestr("manifest.json", json.dumps(manifest, ensure_ascii=False))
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
    digest = hashlib.sha256(data).hexdigest()
    if manifest.get("sha256") != digest:
        err("SHA256 校验失败，备份可能损坏")
    # 逐行校验合法后再写入
    lines = [ln for ln in data.decode("utf-8").splitlines() if ln.strip()]
    parsed = [normalize(json.loads(ln)) for ln in lines]
    atomic_write_all(parsed)
    print("imported {} entries".format(len(parsed)))


def build_parser():
    p = argparse.ArgumentParser(prog="mnemo")
    sub = p.add_subparsers(dest="cmd")

    sub.add_parser("add", help="从 stdin 读一条 JSON 写入")

    s = sub.add_parser("search", help="查询（JSONL 输出）")
    s.add_argument("--q", default="")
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

    sub.add_parser("export", help="导出备份 zip")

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
        "export": cmd_export,
        "import": cmd_import,
    }
    dispatch[args.cmd](args)


if __name__ == "__main__":
    main()
