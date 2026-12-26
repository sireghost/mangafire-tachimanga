"""Regression checks for adding and independently upgrading sources in one store."""
import contextlib
import gzip
import io
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
from update_repo import ROOT, load_schema, matches
from verify_repo import entries_by_package, verify_upgrade


class StoreUpdateTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.schema = load_schema()
        cls.payload = gzip.decompress((ROOT / "index.pb").read_bytes())

    def setUp(self):
        self.before = self.schema.Index.FromString(self.payload)
        self.after = self.schema.Index.FromString(self.payload)
        self.entries = self.after.extensionList.extensions
        self.original = next(e for e in self.entries if e.packageName.endswith(".mangafireweb"))
        self.english = next(e for e in self.entries if e.packageName.endswith(".comixweb"))

    def check_update(self):
        with contextlib.redirect_stdout(io.StringIO()):
            verify_upgrade(self.before, self.after)

    def test_add_english_sources_and_leave_multilingual_release_intact(self):
        self.before.extensionList.ClearField("extensions")
        self.before.extensionList.extensions.add().CopyFrom(self.original)
        self.assertEqual(len(self.original.sources), 7)
        self.check_update()

    def test_update_one_extension_and_reorder_store(self):
        self.english.versionCode += 1
        self.english.versionName = "1.6.999"
        self.entries.reverse()
        self.check_update()

    def test_reject_removal(self):
        self.entries.remove(self.english)
        with self.assertRaisesRegex(ValueError, "extension disappeared"):
            self.check_update()

    def test_reject_dropped_language(self):
        del self.original.sources[-1]
        with self.assertRaisesRegex(ValueError, "Source ID changed"):
            self.check_update()

    def test_reject_changed_source_even_during_upgrade(self):
        self.english.versionCode += 1
        self.english.sources[0].id += 1
        with self.assertRaisesRegex(ValueError, "Source ID changed"):
            self.check_update()

    def test_reject_duplicate_id(self):
        self.english.sources[0].id = self.original.sources[0].id
        with self.assertRaisesRegex(ValueError, "duplicate source ID"):
            entries_by_package(self.after)

    def test_reject_duplicate_package(self):
        self.entries.add().CopyFrom(self.english)
        with self.assertRaisesRegex(ValueError, "repeated package"):
            entries_by_package(self.after)

    def test_reject_same_version_replacement(self):
        self.english.resources.jarUrl += ".changed"
        with self.assertRaisesRegex(ValueError, "without a version bump"):
            self.check_update()

    def test_reject_downgrade(self):
        self.english.versionCode -= 1
        with self.assertRaisesRegex(ValueError, "downgrade"):
            self.check_update()

    def test_reject_changed_signer(self):
        self.after.signingKey = "other"
        with self.assertRaisesRegex(ValueError, "signing identity"):
            self.check_update()

    def test_reject_unchanged_version_label(self):
        self.english.versionCode += 1
        with self.assertRaisesRegex(ValueError, "Version name did not change"):
            self.check_update()

    def test_compare_payload_across_gzip_implementations(self):
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "index.pb"
            expected = gzip.compress(self.payload, mtime=0)
            path.write_bytes(gzip.compress(self.payload, compresslevel=1, mtime=123))
            self.assertTrue(matches(path, expected))
            path.write_bytes(gzip.compress(self.payload[:-1]))
            self.assertFalse(matches(path, expected))
            path.write_bytes(expected[:20])
            self.assertFalse(matches(path, expected))


if __name__ == "__main__":
    unittest.main()
