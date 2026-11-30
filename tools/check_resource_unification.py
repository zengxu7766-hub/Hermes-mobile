#!/usr/bin/env python3
"""资源统一门禁（施工图 S0-R4：7 项检查 = 6 条诉求门禁 + 1 项 theme 校验）。

分阶段转硬：S0 阶段 ENFORCING 为基线可绿的 4 条；另外 3 条（硬编码中文、
浅色 Semantic 引用、固定白）是 S2/S3 的施工内容，本阶段 OBSERVE（报告欠账
但不阻塞），对应阶段清理后加入 ENFORCING 即转硬。
豁免：no_raw_color 的 TerminalPage.kt（S2-R1）、string key 的 component_hermes
（translatable=false 永久）、values-en 中文的 language_subtitle（S1-R5）。
"""
from __future__ import annotations

import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JAVA = ROOT / "app/src/main/java"
RES = ROOT / "app/src/main/res"
VALUES = RES / "values"
VALUES_EN = RES / "values-en"
UITOKENS = JAVA / "io/hermes/android/UiTokens.kt"
THEME_JSON = ROOT / "app/src/main/assets/terminal/theme.json"

# S0 阶段强制项：基线可绿的检查。其余 3 条（硬编码中文/语义引用/固定白）是 S2/S3 的
# 施工内容，本阶段设为 OBSERVE（报告欠账但不阻塞 CI），待对应阶段清理后加入 ENFORCING。
ENFORCING = {"no_raw_color", "string_keys_parity", "no_chinese_in_values_en", "terminal_theme_parity"}

# 永久/临时豁免（S0 结束前处理）：
EXEMPT = {
    "no_raw_color": {"TerminalPage.kt", "AppTheme.kt"},  # TerminalPage已归并;AppTheme是语义表登记点
    "string_keys_parity": {"component_hermes"},  # translatable=false，永久合理
    "no_chinese_in_values_en": {"language_subtitle"},  # S1-R5 修
    "terminal_theme_parity": set(),
}

results: list[tuple[str, bool, list[str], list[str]]] = []


def record(name: str, hits: list[str], exempt: set[str] | None = None) -> None:
    """hits 为违规条目（文件:行 或 key:值）；文件名/整条命中 exempt 则转 warn。"""
    exempt = exempt if exempt is not None else EXEMPT.get(name, set())
    errors, warns = [], []
    for hit in hits:
        parts = hit.split(":", 1)
        head = parts[0]
        filename = head.rsplit("/", 1)[-1]
        # string key 缺失类命中形如 "missing:component_hermes"，取冒号后的 key 判定豁免。
        key_value = parts[1] if len(parts) > 1 else ""
        matched = hit in exempt or head in exempt or filename in exempt or key_value in exempt
        (warns if matched else errors).append(hit)
    results.append((name, not errors, errors, warns))


# 门禁 1：除 UiTokens.kt / 豁免文件外，页面源码零物理色（覆盖 ComposeColor 别名）。
def check_no_raw_color() -> None:
    pattern = re.compile(r"(?:Color|ComposeColor)\s*\(\s*0x")
    hits: list[str] = []
    for path in JAVA.rglob("*.kt"):
        rel = path.relative_to(ROOT).as_posix()
        if path.resolve() == UITOKENS.resolve() or rel in EXEMPT["no_raw_color"]:
            continue
        for lineno, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            if pattern.search(line):
                hits.append(f"{rel}:{lineno}")
    record("no_raw_color", hits)


# 门禁 2：中文/英文 string key 集合一致。
def _string_keys(directory: Path) -> set[str]:
    keys: set[str] = set()
    for path in directory.glob("*.xml"):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        keys.update(e.get("name") for e in root if e.tag in ("string", "plural", "string-array") and e.get("name"))
    return keys


def check_string_keys_parity() -> None:
    zh, en = _string_keys(VALUES), _string_keys(VALUES_EN)
    hits = [f"missing:{k}" for k in sorted(zh - en)] + [f"extra:{k}" for k in sorted(en - zh)]
    record("string_keys_parity", hits)


# 门禁 3：values-en 无残留中文。
def check_no_chinese_in_values_en() -> None:
    han = re.compile(r"[\u4e00-\u9fff]")
    hits: list[str] = []
    for path in VALUES_EN.glob("*.xml"):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        for element in root.iter():
            if element.text and han.search(element.text):
                hits.append(element.get("name", path.name))
    record("no_chinese_in_values_en", hits)


# 门禁 4：Compose UI 层硬编码中文（排除首启引导页与 runtime/ 日志层）。
def check_no_hardcoded_chinese_in_ui() -> None:
    han = re.compile(r'"[^"]*[\u4e00-\u9fff][^"]*"')
    hits: list[str] = []
    for path in JAVA.rglob("*.kt"):
        rel = path.relative_to(ROOT).as_posix()
        if "HermesFirstLaunchGuide" in rel or "/runtime/" in rel:
            continue
        for lineno, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            stripped = line.strip()
            if stripped.startswith("//") or stripped.startswith("*") or stripped.startswith("/*"):
                continue
            if han.search(line):
                hits.append(f"{rel}:{lineno}")
    record("no_hardcoded_chinese_in_ui", hits)


# 门禁 5：UI 层不得直接引用 Palette 或浅色绑定 Semantic，且零固定白。
light_bound = {"WHITE", "HOME_CARD", "CARD_SURFACE", "HOME_CARD_SHADOW", "HOME_BG_TOP", "HOME_BG_BOTTOM"}


def check_no_raw_semantic_refs() -> None:
    pattern = re.compile(r"UiTokens\.(Palette|Semantic)\.([A-Z0-9_]+)")
    hits: list[str] = []
    for path in JAVA.rglob("*.kt"):
        rel = path.relative_to(ROOT).as_posix()
        if rel.endswith("UiTokens.kt"):
            continue
        for lineno, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            for match in pattern.finditer(line):
                layer, name = match.group(1), match.group(2)
                if layer == "Palette" or name in light_bound:
                    hits.append(f"{rel}:{lineno}")
    record("no_raw_semantic_refs", hits)


def check_no_fixed_white() -> None:
    pattern = re.compile(r"Color\.White|0xFFFFFFFF|#FFFFFF", re.IGNORECASE)
    hits: list[str] = []
    for path in JAVA.rglob("*.kt"):
        rel = path.relative_to(ROOT).as_posix()
        if "HermesFirstLaunchGuide" in rel or rel.endswith("UiTokens.kt"):
            continue
        for lineno, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            if pattern.search(line):
                hits.append(f"{rel}:{lineno}")
    record("no_fixed_white", hits)


# 门禁 6：明暗资源对齐——theme.json light/dark key 集合一致且良构。
def check_terminal_theme_parity() -> None:
    hits: list[str] = []
    if not THEME_JSON.exists():
        hits.append("theme.json:missing")
    else:
        try:
            data = json.loads(THEME_JSON.read_text(encoding="utf-8"))
            light, dark = set(data.get("light", {})), set(data.get("dark", {}))
            if not light or light != dark:
                hits.append(f"theme.json:light/dark key 不一致 ({len(light)}/{len(dark)})")
        except json.JSONDecodeError as exc:
            hits.append(f"theme.json:invalid ({exc})")
    record("terminal_theme_parity", hits)


def main() -> int:
    for check in (check_no_raw_color, check_string_keys_parity, check_no_chinese_in_values_en,
                  check_no_hardcoded_chinese_in_ui, check_no_raw_semantic_refs, check_no_fixed_white,
                  check_terminal_theme_parity):
        try:
            check()
        except Exception as exc:  # noqa: BLE001
            record(check.__name__, [f"检查异常:{exc}"])

    failed = False
    for name, ok, errors, warns in results:
        enforcing = name in ENFORCING
        if ok:
            mark = "PASS"
        elif enforcing:
            mark = "FAIL"
        else:
            mark = "WARN"
        detail = ""
        if errors:
            detail = f" 违规 {len(errors)} 处: {', '.join(errors[:6])}"
        if warns:
            detail += f" | 豁免 {len(warns)} 处: {', '.join(warns[:6])}"
        print(f"[{mark:4}] ({'ENFORCE' if enforcing else 'OBSERVE'}) {name}:{detail}")
        if not ok and enforcing:
            failed = True
    print(f"\n资源统一门禁：{len(ENFORCING)} 条 enforcing / {len(results) - len(ENFORCING)} 条 observe")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
