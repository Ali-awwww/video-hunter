#!/usr/bin/env python3
"""اختبار توليد/تطبيق دلتا التحديث واختيار الإصدار السابق.

يشغَّل بـ: pip install bsdiff4 ثم python3 -m unittest scripts.test_delta
أو مباشرة: python3 scripts/test_delta.py
"""
import hashlib
import importlib.util
import json
import pathlib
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


if __name__ == "__main__":
    unittest.main(verbosity=2)
