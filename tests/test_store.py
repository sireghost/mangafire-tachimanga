"""Regression checks for adding and independently upgrading sources in one store."""
import contextlib
from dataclasses import replace
import gzip
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools"))
from update_repo import (
    ROOT, Package, assign_release, check_tag, load_schema, matches, obsolete_packages, release_group,
)
from verify_repo import check_download, entries_by_package, verify_upgrade


class ReleaseLayoutTest(unittest.TestCase):
    def setUp(self):
        self.tag = "store-2026.12.27"
        self.package = Package("comixweb", "Comix Web", "1.6.7", "https://comix.li", {"en": "1"})
        self.record = dict(version="1.6.7", tag=self.tag, jar="a" * 64, apk="b" * 64)

    def test_only_new_versions_use_build_directory(self):
        current = assign_release(self.package, self.record, "store-2026.12.28")
        next_release = replace(self.package, version="1.6.8")
        updated = assign_release(next_release, self.record, "store-2026.12.28")
        self.assertEqual(current, assign_release(self.package, self.record, None))
        self.assertEqual(current.tag, self.tag)
        self.assertEqual(current.digests["jar"], self.record["jar"])
        self.assertEqual(updated.tag, "store-2026.12.28")
        self.assertIsNone(updated.digests)
        for kind in ("apk", "jar"):
            self.assertEqual(current.input_file(kind), current.file(kind))
            self.assertEqual(updated.input_file(kind), Path("dist") / updated.file(kind).name)

    def test_retire_only_recognized_generated_files(self):
        old = "tachiyomi-en.comixweb-v1.6.6"
        active = self.package.stem
        retired = [old + ".jar", f"apk/{old}.apk", f"dist/{old}.jar", f"dist/{active}.apk",
                   f"jar/{old}.jar", "dist/comixweb-SHA256SUMS.txt", active + ".apk"]
        keep = [f"apk/{active}.apk", f"jar/{active}.jar", "dist/local.jar", "archive/" + old + ".jar",
                "other.jar", "dist/notes.txt", "tachiyomi-en.otherweb-v1.6.4.apk", old + ".jar.old"]
        self.assertEqual(obsolete_packages(keep + retired, [self.package]), sorted(retired))

    def test_reject_invalid_tags(self):
        for tag in ("", "store-2026.12.28/other", "store-2026.02.29", "store-2026.12.27-0", "../old"):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                check_tag(tag)
        check_tag("store-2028.02.29-2")

    def test_empty_group_rejected_before_render(self):
        with self.assertRaisesRegex(ValueError, "No version changes"):
            release_group([assign_release(self.package, self.record, None)], "store-2026.12.28")

    @patch("update_repo.subprocess.check_output")
    def test_no_reuse_of_tag_or_version(self, git):
        pkg = assign_release(self.package, self.record, self.tag)
        git.return_value = self.tag.encode()
        with self.assertRaisesRegex(ValueError, "already exists"):
            release_group([pkg], self.tag)
        git.side_effect = [b"", json.dumps([pkg.listing()]).encode()]
        with self.assertRaisesRegex(ValueError, "Increment the version"):
            release_group([pkg], self.tag)
        git.side_effect = [b"", json.dumps([replace(pkg, version="1.6.6").listing()]).encode()]
        self.assertEqual(release_group([pkg], self.tag), [pkg])

    @patch("verify_repo.urllib.request.urlopen")
    def test_checksums_for_still_current_part_of_a_group(self, open_url):
        url = "https://example.org/SHA256SUMS.txt"
        response = open_url.return_value.__enter__.return_value
        response.status, response.url = 200, url
        expected = {"a" * 64 + "  book.jar", "b" * 64 + "  book.apk"}
        valid = "\n".join(sorted(expected)) + "\n"
        response.read.return_value = (valid + "c" * 64 + "  earlier.jar\n").encode()
        check_download((url, expected))
        for invalid in (valid * 2, valid.splitlines()[0], valid.replace("book.jar", "other.jar"),
                        valid + "c" * 64 + "  book.jar\n", valid + "bad row\n"):
            response.read.return_value = invalid.encode()
            with self.assertRaisesRegex(ValueError, "Incorrect release checksums"):
                check_download((url, expected))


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
