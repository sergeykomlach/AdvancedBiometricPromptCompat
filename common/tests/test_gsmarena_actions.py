import io
import json
import os
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import Mock, patch

from cryptography.fernet import Fernet, InvalidToken

from test_gsmarena import SPEC_HTML, SPEC_URL, response
import gsmarena_actions as actions
from gsmarena_http import ScrapeError
from gsmarena_io import save_json


class ActionsTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.asset = self.root / actions.ASSET
        self.asset.parent.mkdir(parents=True)
        self.second = "https://www.gsmarena.com/other-22345.php"
        save_json([{"phone_name": "Old", "Features": {"Sensors": "Old"},
                    "_metadata": {"review_url": url + "-review", "spec_url": url}}
                   for url in (SPEC_URL, self.second)], self.asset)
        self.baseline = self.asset.read_bytes()
        self.key = Fernet.generate_key()
        self.session = Mock(headers={})
        self.start = 1800000000
        for context in (
            patch.dict(os.environ, {"GSMARENA_ARTIFACT_KEY": self.key.decode()}, clear=True),
            patch("gsmarena_http.requests.Session", return_value=self.session),
            patch("gsmarena_http.time.sleep"),
        ):
            context.start()
            self.addCleanup(context.stop)

    def step(self, previous=None, elapsed=0, manual=False):
        self.asset.write_bytes(self.baseline)
        journal = self.root / actions.JOURNAL
        if journal.exists():
            journal.unlink()
        with patch("time.time", return_value=self.start + elapsed):
            return actions.refresh(self.root, previous, manual)

    def test_scrape_does_not_inherit_artifact_key_tokens_or_runner_commands(self):
        previous = actions.PROGRESS, {"started": 1}, b"checkpoint\n\x00"
        result = actions.RESULT, {"started": 1}, b"[]"
        with (patch.dict(os.environ, {"GH_TOKEN": "test-token", "GITHUB_OUTPUT": "runner-file"}),
              patch("subprocess.run", return_value=Mock(returncode=0, stdout=actions.transfer_bytes(result))) as run):
            self.assertEqual(result, actions.isolated_refresh(previous, True))
        options = run.call_args.kwargs
        self.assertEqual({"GSMARENA_SPECS_ONLY": "1", "GSMARENA_MANUAL": "1"}, options["env"])
        self.assertEqual(previous, actions.read_transfer(options["input"]))
        self.assertNotIn(self.key, options["input"])
        self.assertIsNone(actions.read_transfer(actions.transfer_bytes(None)))
        with self.assertRaises(ScrapeError):
            actions.read_transfer(b'["invalid", {}]\ncontent')

    def test_resume_after_rate_limit_then_download_only_completed_result(self):
        self.session.get.side_effect = [
            response(body=SPEC_HTML), response(429, **{"Retry-After": "36000"}),
            response(body=SPEC_HTML.replace(SPEC_URL.encode(), self.second.encode()))]
        progress = self.step()
        self.assertEqual(actions.PROGRESS, progress[0])
        self.assertIsNone(self.step(progress, 6 * 3600, manual=True))
        self.assertEqual(2, self.session.get.call_count)
        result = self.step(progress, 12 * 3600)
        self.assertEqual(actions.RESULT, result[0])
        self.assertEqual([SPEC_URL, self.second, self.second],
                         [call.args[0] for call in self.session.get.call_args_list])
        week = 7 * 86400
        self.assertIsNone(self.step(result, week - 1))
        with self.assertRaises(ScrapeError):
            actions.install(self.root, progress, actions.MAX_ASSET)
        self.assertEqual(self.baseline, self.asset.read_bytes())
        actions.install(self.root, result, actions.MAX_ASSET)
        self.assertEqual(["Phone", "Phone"], [row["phone_name"] for row in json.loads(self.asset.read_bytes())])
        self.assertEqual(self.asset.read_bytes(), (self.root / "gsmarena_device_specifications.json").read_bytes())
        self.session.get.side_effect = [response(403)]
        paused = self.step(result, week)
        self.assertIsNotNone(paused)
        self.assertTrue(paused[1]["paused"])
        self.assertIsNone(self.step(paused, week + 86400))

    def test_time_slice_and_failed_import_keep_previous_asset(self):
        self.session.get.side_effect = [response(body=SPEC_HTML),
                                        response(body=SPEC_HTML.replace(SPEC_URL.encode(), self.second.encode()))]
        with patch("gsmarena_actions.time.monotonic", side_effect=[0, 0, 18001]):
            progress = self.step()
        self.assertEqual(actions.PROGRESS, progress[0])
        self.assertEqual(1, self.session.get.call_count)
        result = self.step(progress, 6 * 3600)
        self.asset.write_bytes(self.baseline)
        with self.assertRaises(ScrapeError):
            actions.install(self.root, result, 1)
        self.assertEqual(self.baseline, self.asset.read_bytes())
        self.asset.write_bytes(b"local edits")
        with self.assertRaises(ScrapeError):
            actions.install(self.root, result, actions.MAX_ASSET)
        self.assertEqual(b"local edits", self.asset.read_bytes())

    def test_encrypted_bundle_is_bound_to_its_run_and_kind(self):
        bundle = (actions.RESULT, {"started": self.start}, self.baseline)
        encrypted = actions.pack(bundle, 123)
        self.assertNotIn(b"phone_name", encrypted)
        self.assertEqual(bundle, actions.unpack(encrypted, 123, actions.RESULT))
        with self.assertRaises(InvalidToken):
            actions.unpack(encrypted[:-8] + b"AAAAAAAA", 123, actions.RESULT)
        for run, kind in ((234, actions.RESULT), (123, actions.PROGRESS)):
            with self.assertRaises(ScrapeError):
                actions.unpack(encrypted, run, kind)

    def test_download_keeps_api_credentials_off_blob_host(self):
        archive = io.BytesIO()
        with zipfile.ZipFile(archive, "w") as output:
            output.writestr("bundle.bin", b"encrypted")
        redirect = response(302, Location="https://storage.example.test/temporary")
        blob = response()
        blob.raw = io.BytesIO(archive.getvalue())
        with patch("gsmarena_actions.requests.get", side_effect=[redirect, blob]) as get:
            self.assertEqual(b"encrypted", actions.download(32, "test-token"))
        self.assertFalse(get.call_args_list[0].kwargs["allow_redirects"])
        self.assertNotIn("test-token", str(get.call_args_list[1]))

    def test_downloader_ignores_forks_expired_artifacts_and_progress(self):
        run = dict(id=10, head_repository_id=1, repository_id=1, head_branch="main")
        good = dict(id=11, workflow_run=run, name=actions.RESULT, expired=False, created_at="2026-12-15T12:00:00Z")
        items = [good, dict(good, id=12, name=actions.PROGRESS), dict(good, id=13, expired=True),
                 dict(good, id=14, workflow_run=dict(run, head_repository_id=2)),
                 dict(good, id=15, workflow_run=dict(run, head_branch="feature"))]
        bundle = (actions.RESULT, {"started": self.start}, self.baseline)
        with (patch.dict(os.environ, {"GH_TOKEN": "test-token"}),
              patch("gsmarena_actions.requests.get", return_value=response(body=json.dumps({"artifacts": items}).encode())),
              patch("gsmarena_actions.download", return_value=actions.pack(bundle, 10)) as fetch):
            self.assertEqual(bundle, actions.latest(False))
        fetch.assert_called_once_with(11, "test-token")

    def test_repeated_downloads_accept_newer_cycle_without_overwriting_edits(self):
        self.session.get.side_effect = [response(body=SPEC_HTML),
                                        response(body=SPEC_HTML.replace(SPEC_URL.encode(), self.second.encode()))]
        first = self.step()
        self.asset.write_bytes(self.baseline)
        actions.install(self.root, first, actions.MAX_ASSET)
        newer = (actions.RESULT, dict(first[1], started=self.start + 7 * 86400), first[2].replace(b"GSM", b"LTE"))
        actions.install(self.root, newer, actions.MAX_ASSET)
        with self.assertRaises(ScrapeError):
            actions.install(self.root, first, actions.MAX_ASSET)
        self.assertEqual(newer[2], self.asset.read_bytes())
        with self.assertRaises(ScrapeError):
            actions.install(self.root, (actions.RESULT, first[1], b"[{}]"), actions.MAX_ASSET)
        self.assertEqual(newer[2], self.asset.read_bytes())
