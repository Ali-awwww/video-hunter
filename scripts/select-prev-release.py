#!/usr/bin/env python3
"""اختيار وسم الإصدار السابق لدلتا التحديث.

يقرأ قائمة releases من GitHub API (JSON) من stdin، ويطبع وسم أعلى
إصدار مستقر أدنى تماماً من --version، بفرز رقمي للإصدارات لا بترتيب
قائمة API (الترتيب بتاريخ الإنشاء، وقد لا يطابق ترتيب الإصدارات —
عيب كونان 2026-12-16: دلتا 1.0.12 جاءت من 1.0.9 لا من 1.0.11).
يستثني draft وprerelease معاً. إن لم يوجد سابق مستقر يطبع لا شيء
ويخرج بـ 0، فتتخطى خطوة الدلتا دون كسر الإصدار.

الاستعمال:
  gh api "repos/OWNER/REPO/releases?per_page=100" \
    | python3 scripts/select-prev-release.py --version 1.0.12
"""
import argparse
import json
import re
import sys

# صيغة الوسوم الفعلية في هذا المستودع: v1.2.3
TAG_RE = re.compile(r"^v(\d+)\.(\d+)\.(\d+)$")
VERSION_RE = re.compile(r"^(\d+)\.(\d+)\.(\d+)$")


def parse_version(text):
    m = VERSION_RE.match(text.strip())
    if not m:
        raise SystemExit(f"إصدار غير صالح: {text!r} (المتوقع X.Y.Z)")
    return tuple(int(p) for p in m.groups())


def select_prev(version, releases):
    target = parse_version(version)
    best = None  # (tuple, tag)
    for rel in releases:
        if rel.get("draft") or rel.get("prerelease"):
            continue
        m = TAG_RE.match(rel.get("tag_name") or "")
        if not m:
            continue
        candidate = tuple(int(p) for p in m.groups())
        if candidate < target and (best is None or candidate > best[0]):
            best = (candidate, rel["tag_name"])
    return best[1] if best else ""


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--version", required=True, help="الإصدار الحالي X.Y.Z")
    args = ap.parse_args()
    releases = json.load(sys.stdin)
    tag = select_prev(args.version, releases)
    if tag:
        print(tag)


if __name__ == "__main__":
    main()
