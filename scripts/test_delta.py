#!/usr/bin/env python3
"""اختبار توليد/تطبيق دلتا التحديث واختيار الإصدار السابق.

يشغَّل بـ: pip install bsdiff4 ثم python3 -m unittest scripts.test_delta
أو مباشرة: python3 scripts/test_delta.py
"""
import hashlib
import importlib.util
import json
import os
import pathlib
import re
import stat
import subprocess
import tempfile
import unittest

HERE = pathlib.Path(__file__).parent


def load(name, filename):
    spec = importlib.util.spec_from_file_location(name, HERE / filename)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


make_delta = load("make_delta", "make-delta.py")
select_prev = load("select_prev", "select-prev-release.py")


class DeltaTest(unittest.TestCase):
    def test_patch_reconstructs_new_bytes_exactly(self):
        import bsdiff4
        old = (b"ABM-OLD-" * 5000) + bytes(range(256)) * 40
        new = (b"ABM-OLD-" * 4990) + b"CHANGED!" * 100 + bytes(range(256)) * 40
        patch = make_delta.transcode_gzip(bsdiff4.diff(old, new))
        rebuilt = make_delta.reconstruct(old, patch)
        self.assertEqual(rebuilt, new)
        self.assertEqual(
            hashlib.sha256(rebuilt).hexdigest(),
            hashlib.sha256(new).hexdigest(),
        )

    def test_select_prev_picks_highest_below_target(self):
        releases = [
            {"tag_name": "v0.3.71", "draft": False, "prerelease": False},
            {"tag_name": "v0.3.69", "draft": False, "prerelease": False},
            {"tag_name": "v0.3.70", "draft": False, "prerelease": False},
            {"tag_name": "v0.3.72", "draft": True, "prerelease": False},
        ]
        self.assertEqual(select_prev.select_prev("0.3.71", releases), "v0.3.70")
        self.assertEqual(select_prev.select_prev("0.3.69", releases), "")


class DownloadReleaseApkTest(unittest.TestCase):
    """حالتا عيب كونان 2490 بـ gh وهمي: APK الجديد يظهر بعد محاولات
    فيُنتظر (في v0.3.72 فشل السير 51357377219 بـ no assets to download
    قبل اكتمال رفع APK)، وغياب APK السابق فشل صريح exit 1 لا exit 0
    صامت. معيار القبول: دلتا أو سير أحمر، لا أخضر بلا دلتا."""

    def run_downloader(self, succeed_on_attempt, attempts):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = pathlib.Path(tmp)
            counter = tmp / "calls"
            stub = tmp / "gh"
            stub.write_text(
                "#!/bin/bash\n"
                f'count=$(cat "{counter}" 2>/dev/null || echo 0)\n'
                "count=$((count + 1))\n"
                f'echo "$count" > "{counter}"\n'
                f'if [ "$count" -lt {succeed_on_attempt} ]; then exit 1; fi\n'
                'while [ $# -gt 0 ]; do\n'
                '  if [ "$1" = "--output" ]; then printf "APK-BYTES" > "$2"; fi\n'
                "  shift\n"
                "done\n"
                "exit 0\n"
            )
            stub.chmod(stub.stat().st_mode | stat.S_IEXEC)
            out = tmp / "new.apk"
            env = dict(os.environ, PATH=f"{tmp}:{os.environ['PATH']}")
            proc = subprocess.run(
                ["bash", str(HERE / "download-release-apk.sh"),
                 "v0.3.72", "video-hunter-*-arm64.apk", str(out),
                 str(attempts), "0"],
                capture_output=True, text=True, env=env,
            )
            calls = int(counter.read_text()) if counter.exists() else 0
            content = out.read_bytes() if out.exists() else b""
            return proc, calls, content

    def test_new_apk_appearing_late_is_waited_for(self):
        # APK الجديد غير مرفق أول محاولتين ثم يظهر في الثالثة.
        proc, calls, content = self.run_downloader(succeed_on_attempt=3, attempts=5)
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertEqual(calls, 3)
        self.assertEqual(content, b"APK-BYTES")

    def test_missing_previous_apk_fails_explicitly_not_silently(self):
        # APK السابق غائب دائمًا: exit 1 صريح بعد استنفاد المحاولات.
        proc, calls, content = self.run_downloader(succeed_on_attempt=99, attempts=2)
        self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
        self.assertEqual(calls, 2)
        self.assertEqual(content, b"")

    def test_workflow_has_no_silent_green_path(self):
        workflow = (HERE.parent / ".github" / "workflows"
                    / "delta-release.yml").read_text(encoding="utf-8")
        self.assertNotIn("exit 0", workflow)
        self.assertIn('download-release-apk.sh "$TAG"', workflow)
        self.assertIn('download-release-apk.sh "$PREV_TAG"', workflow)


class WorkflowPinningTest(unittest.TestCase):
    """عيب كونان 2515: سير الدلتا بصلاحية contents:write كان ينفّذ
    كودًا غير مثبّت (actions/checkout@v4 وsetup-python@v5 بوسوم
    قابلة للتحرك وpip install bsdiff4 دون إصدار أو بصمة). التثبيت:
    SHA كامل لكل فعل، وbsdiff4 بإصدار وبصمات SHA-256 في requirements
    تُثبَّت بـ--require-hashes، مع بقاء توليد الدلتا ورفعها كما هما."""

    def workflow(self):
        return (HERE.parent / ".github" / "workflows"
                / "delta-release.yml").read_text(encoding="utf-8")

    def test_actions_pinned_by_full_sha_not_movable_tag(self):
        uses = re.findall(r"uses:\s*(\S+)", self.workflow())
        self.assertEqual(len(uses), 2, uses)
        for ref in uses:
            self.assertRegex(
                ref, r"^actions/(checkout|setup-python)@[0-9a-f]{40}$", ref)
        self.assertNotIn("actions/checkout@v", self.workflow())
        self.assertNotIn("actions/setup-python@v", self.workflow())

    def test_bsdiff4_pinned_by_version_and_hashes(self):
        workflow = self.workflow()
        self.assertIn(
            "pip install --quiet --require-hashes "
            "-r scripts/requirements-delta.txt", workflow)
        self.assertNotRegex(workflow, r"pip install[^\n]*\bbsdiff4\b")
        requirements = (HERE / "requirements-delta.txt").read_text(
            encoding="utf-8")
        self.assertRegex(requirements, r"(?m)^bsdiff4==\d+\.\d+\.\d+")
        hashes = re.findall(r"--hash=sha256:([0-9a-f]{64})", requirements)
        # بصمة لكل ملف cp312 على الأقل بصمة عجلة manylinux x86_64
        # التي يثبّتها مشغّل ubuntu وبصمة الـsdist.
        self.assertGreaterEqual(len(hashes), 2)
        self.assertIn(
            "61ef68db8fb42c084850aeedb8331b247dba60eccf3dfdc26295d6d622b2296d",
            hashes)
        self.assertIn(
            "8fccc83b422385cc0227acb0ad2c3d86f8d32668c7c75752bff5b56700aaf28f",
            hashes)

    def test_delta_generation_and_upload_unchanged(self):
        workflow = self.workflow()
        self.assertIn("python3 scripts/make-delta.py", workflow)
        self.assertIn('gh release upload "$TAG" "update-from-$FROM.delta"',
                      workflow)
        self.assertIn("contents: write", workflow)


if __name__ == "__main__":
    unittest.main(verbosity=2)
