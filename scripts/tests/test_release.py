import hashlib
import io
import json
import sys
import unittest
from pathlib import Path
from unittest.mock import patch
from urllib.error import HTTPError

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import release


class ReleaseTest(unittest.TestCase):
    def test_confirmation_is_bound_to_event_ref_version_and_rights(self):
        args = ("2.4.rc-57", "0.1.0-rc.1")
        dispatch = ("workflow_dispatch", "refs/heads/main")
        for mode in ("check", "maven-check", "verify-central"):
            self.assertEqual(mode, release.plan(*args, *dispatch, mode, "", False))
        self.assertEqual("maven", release.plan(*args, *dispatch, "maven", args[0], True))
        self.assertEqual("npm", release.plan(*args, *dispatch, "npm", args[1], False))
        self.assertEqual("flutter", release.plan(*args, "push", "refs/tags/flutter-v" + args[1], "", "", False))
        for event in [
            (*dispatch, "maven", args[0], False), (*dispatch, "maven", args[1], True),
            (*dispatch, "npm", "", False), (*dispatch, "flutter", args[1], True),
            ("workflow_dispatch", "refs/heads/other", "maven", args[0], True),
            ("push", "refs/tags/flutter-v0.1.0", "", "", False),
            ("push", "refs/heads/main", "npm", args[1], True),
            ("pull_request", "refs/heads/main", "check", "", False),
        ]:
            with self.subTest(event=event), self.assertRaises(SystemExit):
                release.plan(*args, *event)

    def test_mobile_gate_covers_every_published_module_including_optional_sdks(self):
        files = release.coordinates("2.4.rc-57")
        self.assertEqual(44, len(files))
        for module in ("biometric-bridge", "biometric-api", "biometric-custom-behavior",
                       "biometric-sherpa-onnx", "biometric-zkfinger", "biometric-compose"):
            self.assertIn(f"dev/skomlach/{module}/2.4.rc-57/{module}-2.4.rc-57.aar", files)

    @patch.object(release.HTTP, "open")
    def test_only_404_means_missing(self, request):
        for status in (302, 401, 403, 404, 429, 503):
            request.side_effect = HTTPError("https://example.org", status, "response", {}, None)
            with self.subTest(status=status):
                if status == 404:
                    self.assertFalse(release.available("https://example.org"))
                else:
                    with self.assertRaises(HTTPError):
                        release.available("https://example.org")

    @patch.object(release.HTTP, "open")
    def test_central_bytes_must_match_the_validated_candidate(self, request):
        request.return_value = io.BytesIO(b"wrong")
        request.return_value.status = 200
        with self.assertRaises(SystemExit):
            release.available("https://example.org", hashlib.sha256(b"right").hexdigest())
        request.return_value = io.BytesIO(b"right")
        request.return_value.status = 200
        self.assertTrue(release.available("https://example.org", hashlib.sha256(b"right").hexdigest()))

    @patch.object(release, "available")
    def test_partial_deployment_blocks_both_upload_and_plugins(self, available):
        for published in (False, True):
            available.side_effect = [published, not published]
            with self.assertRaises(SystemExit):
                release.check_central("2.4.rc-57", published)

    @patch.dict(release.os.environ, {"GITHUB_SHA": "a" * 40}, clear=True)
    @patch.object(release.subprocess, "run")
    @patch.object(release.subprocess, "check_output")
    def test_approval_is_for_this_sha_on_main_only(self, git, diff):
        sha = "a" * 40
        with self.assertRaises(SystemExit):
            release.check_approval()
        git.assert_not_called()
        release.os.environ["APPROVED_SHA"] = sha
        git.side_effect = [sha, sha + "\trefs/heads/main\n"]
        release.check_approval()
        diff.assert_called_once_with(["git", "diff", "--quiet", "HEAD", "--"], check=True)
        for local, remote in [(sha, "b" * 40), ("b" * 40, sha)]:
            git.side_effect = [local, remote + "\trefs/heads/main"]
            with self.assertRaises(SystemExit):
                release.check_approval()

    @patch.object(release, "available")
    def test_plugins_require_bootstrap_and_an_unused_version(self, available):
        for registry in ("npm", "flutter"):
            for status in ([False], [True, True]):
                available.side_effect = status
                with self.assertRaises(SystemExit):
                    release.check_plugin(registry, "1.2.3")
            available.side_effect = [True, False]
            release.check_plugin(registry, "1.2.3")

    @patch.object(release.time, "sleep")
    @patch.object(release, "available")
    @patch.object(Path, "read_text")
    def test_after_transfer_waits_for_missing_files_and_checks_the_whole_manifest(self, read, fetch, sleep):
        version = "2.4.rc-57"
        candidate = Path("candidate-example")
        files = {path: "f" * 64 for path in release.coordinates(version)}
        manifest = dict(format=2, version=version, candidate=candidate.name, sha256=files)
        read.return_value = json.dumps(manifest)
        fetch.side_effect = [True, False] + [True] * 43
        with patch("sys.stdout", new=io.StringIO()):
            release.verify_deployment(version, candidate)
        self.assertEqual(45, fetch.call_count)
        sleep.assert_called_once()
        files.popitem()
        read.return_value = json.dumps(manifest)
        with self.assertRaises(SystemExit):
            release.verify_deployment(version, candidate)


if __name__ == "__main__":
    unittest.main()
