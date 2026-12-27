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
    FORMATS, ROOT, Package, assign_release, check_package_paths, check_tag, load_schema, matches,
    obsolete_packages, release_group,
)
from verify_repo import BRANCHES, check_download, entries_by_package, verify_inventory, verify_upgrade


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

    def test_check_files_in_git_independently_of_local_copies(self):
        catalog = [self.package]
        paths = [self.package.file(kind).as_posix() for kind in FORMATS]
        check_package_paths(paths, catalog, "Test")
        for extra in (self.package.file("jar").name, "dist/tachiyomi-en.comixweb-v1.6.1.apk",
                      "apk/tachiyomi-en.comixweb-v1.6.2.apk", "dist/comixweb-SHA256SUMS.txt"):
            with self.subTest(extra=extra), self.assertRaisesRegex(ValueError, "obsolete"):
                check_package_paths(paths + [extra], catalog, "Test")
        with self.assertRaisesRegex(ValueError, "missing"):
            check_package_paths(paths[:1], catalog, "Test")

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


class PublicInventoryTest(unittest.TestCase):
    def setUp(self):
        self.catalog = [
            Package(slug, slug, "1.6.7", "https://example.org", {"en": str(day)},
                    f"store-2026.12.{day}", {"apk": "a" * 64, "jar": "b" * 64})
            for slug, day in (("comixweb", 27), ("toongodweb", 28))
        ]
        paths = [pkg.file(kind).as_posix() for pkg in self.catalog for kind in FORMATS]
        self.api = {
            f"git/trees/{branch}?recursive=1": dict(
                sha="abc", truncated=False, tree=[dict(path=name, type="blob") for name in paths]
            ) for branch in BRANCHES
        }
        self.api[""] = dict(default_branch="master")
        self.releases = self.api["releases?per_page=100&page=1"] = []
        self.tags = self.api["tags?per_page=100&page=1"] = []
        for pkg in self.catalog:
            assets = [dict(name=pkg.file(kind).name, state="uploaded", digest="sha256:" + pkg.digests[kind])
                      for kind in FORMATS]
            assets.append(dict(name="SHA256SUMS.txt", state="uploaded"))
            self.releases.append(dict(tag_name=pkg.tag, assets=assets))
            self.tags.append(dict(name=pkg.tag))

    def audit(self):
        with patch("verify_repo.github", side_effect=self.api.__getitem__), contextlib.redirect_stdout(io.StringIO()):
            verify_inventory(self.catalog)

    def test_keep_both_groups_when_only_one_source_updates(self):
        self.releases[0]["assets"].append(dict(name="tachiyomi-en.toongodweb-v1.6.6.apk", state="uploaded"))
        self.tags.append(dict(name="unrelated"))
        self.audit()

    def test_fail_if_old_installers_are_still_visible_on_a_mirror(self):
        self.api["git/trees/legacy?recursive=1"]["tree"].append(
            dict(path="tachiyomi-en.comixweb-v1.6.4.jar", type="blob"))
        with self.assertRaisesRegex(ValueError, "legacy.*obsolete"):
            self.audit()

    def test_refuse_incomplete_or_divergent_branch_listings(self):
        tree = self.api["git/trees/repo?recursive=1"]
        tree["truncated"] = True
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            self.audit()
        tree.update(truncated=False, sha="def")
        with self.assertRaisesRegex(ValueError, "branches differ"):
            self.audit()

    def test_check_default_code_page(self):
        self.api[""]["default_branch"] = "old-store"
        with self.assertRaisesRegex(ValueError, "outside the public store"):
            self.audit()

    def test_reject_two_versions_of_one_source_in_a_single_release(self):
        self.releases[0]["assets"].append(dict(name="tachiyomi-en.comixweb-v1.6.1.jar", state="uploaded"))
        with self.assertRaisesRegex(ValueError, "Multiple versions"):
            self.audit()

    def test_old_tags_on_the_second_page_are_still_detected(self):
        self.tags.extend(dict(name=f"other-{i}") for i in range(98))
        for tag in ("v1.6.10", "toongodweb-v1.6.1", "store-2026.12.26-2"):
            self.api["tags?per_page=100&page=2"] = [dict(name=tag)]
            with self.subTest(tag=tag), self.assertRaisesRegex(ValueError, "Superseded GitHub tags"):
                self.audit()

    def test_superseded_release_and_missing_active_tag(self):
        self.releases.append(dict(tag_name="store-2026.12.25"))
        with self.assertRaisesRegex(ValueError, "Superseded GitHub releases"):
            self.audit()
        self.releases.pop()
        self.tags.pop()
        with self.assertRaisesRegex(ValueError, "Missing GitHub tags"):
            self.audit()

    def test_asset_upload_and_digest(self):
        asset = self.releases[0]["assets"][0]
        asset["state"] = "new"
        with self.assertRaisesRegex(ValueError, "Missing release asset"):
            self.audit()
        asset.update(state="uploaded", digest="sha256:" + "0" * 64)
        with self.assertRaisesRegex(ValueError, "Wrong GitHub digest"):
            self.audit()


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
