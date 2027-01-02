"""Run a bounded GSMArena refresh on Actions or import its latest complete catalogue."""
import argparse
import contextlib
import gzip
import hashlib
import io
import json
import os
import subprocess
import sys
import time
import zipfile
from pathlib import Path
from urllib.parse import urlsplit

import requests
from cryptography.fernet import Fernet, InvalidToken

from gsmarena_http import DEFAULT_REQUEST_DELAY_SECONDS, PoliteHttpClient, ScrapeError
from gsmarena_io import atomic_write, exclusive_gsmarena_refresh, load_json, save_json
from gsmarena_scrape import run, validate_specs


ASSET = Path("src/main/assets/devices/specifications.json")
JOURNAL = "gsmarena_device_specs_state.sqlite3"
MAX_ASSET = 10 * 1024 * 1024
MAX_BUNDLE = 32 * 1024 * 1024
REFRESH_INTERVAL_DAYS = 7
PROGRESS = "gsmarena-progress"
RESULT = "gsmarena-result"
API = "https://api.github.com/repos/sergeykomlach/AdvancedBiometricPromptCompat/actions/artifacts"


class SliceFinished(Exception):
    pass


class WorkerHttp(PoliteHttpClient):
    def __init__(self):
        super().__init__(retry_base_delay=DEFAULT_REQUEST_DELAY_SECONDS)
        self.deadline = time.monotonic() + 5 * 3600
        self.retry_at = 0
        self.resume = False

    def get_with_retry(self, *args, **kwargs):
        # Finish a whole request and its bounded retries before yielding the runner.
        if time.monotonic() >= self.deadline:
            raise SliceFinished
        outcome = super().get_with_retry(*args, **kwargs)
        if outcome.error and outcome.retry_after_seconds is not None:
            self.retry_at = time.time() + outcome.retry_after_seconds
            self.resume = outcome.retryable and outcome.retry_after_seconds > self.max_delay
        return outcome


def refresh(root, previous, manual):
    now = time.time()
    started = now
    if previous:
        kind, state, payload = previous
        if kind == RESULT:
            if not manual and now < state["started"] + REFRESH_INTERVAL_DAYS * 86400:
                print(f"The next {REFRESH_INTERVAL_DAYS}-day cycle is not due yet.")
                return
        else:
            if now < state["retry_at"] or (state["paused"] and not manual):
                print("Waiting for Retry-After or a manual resume.")
                return
            # The scraper validates the exact baseline revision before reusing rows.
            (root / JOURNAL).write_bytes(payload)
            started = state["started"]

    asset = root / ASSET
    source = hashlib.sha256(asset.read_bytes()).hexdigest()
    with WorkerHttp() as client:
        try:
            run(root, client, asset_max_bytes=MAX_ASSET)
        except SliceFinished:
            print("Five-hour slice complete. Resume on the next schedule.")
        except ScrapeError as exc:
            print(f"Refresh stopped: {exc}", file=sys.stderr)
            if not (root / JOURNAL).is_file():
                raise
            return PROGRESS, dict(started=started, paused=not client.resume,
                                  retry_at=client.retry_at), (root / JOURNAL).read_bytes()
        else:
            return RESULT, dict(started=started, source=source), asset.read_bytes()
    return PROGRESS, dict(started=started, paused=False, retry_at=0), (root / JOURNAL).read_bytes()


def install(root, bundle, max_bytes):
    kind, manifest, payload = bundle
    if kind != RESULT:
        raise ScrapeError("A partial refresh cannot be installed")
    validate_specs(payload, min(max_bytes, MAX_ASSET))
    with exclusive_gsmarena_refresh(root):
        asset = root / ASSET
        current = asset.read_bytes()
        if current == payload:
            print("Already up to date.")
            return
        receipt = root / "gsmarena_actions_import.json"
        current_sha = hashlib.sha256(current).hexdigest()
        if current_sha != manifest["source"]:
            # A later cycle may use the same checked-in source as the last download.
            last = load_json(receipt, dict)
            if (last.get("installed") != current_sha or last.get("source") != manifest["source"]
                    or last.get("started", 0) >= manifest["started"]):
                raise ScrapeError("Local catalogue differs from the workflow baseline. Preserve local edits first.")
        # The incremental review pipeline recognizes a device publication by this matching export.
        atomic_write(root / "gsmarena_device_specifications.json", lambda stream: stream.write(payload), mode="wb")
        atomic_write(asset, lambda stream: stream.write(payload), mode="wb")
        save_json(dict(manifest, installed=hashlib.sha256(payload).hexdigest()), receipt)
        print(f"Installed {len(payload)} bytes of validated specifications.")


def pack(bundle, run_id):
    kind, state, payload = bundle
    manifest = json.dumps(dict(run=run_id, kind=kind, state=state,
                               sha256=hashlib.sha256(payload).hexdigest())).encode()
    encrypted = Fernet(os.environ["GSMARENA_ARTIFACT_KEY"]).encrypt(manifest + b"\n" + gzip.compress(payload))
    if len(payload) > MAX_BUNDLE or len(encrypted) > MAX_BUNDLE:
        raise ScrapeError("Oversized Actions artifact")
    return encrypted


def unpack(encrypted, run_id, kind):
    plaintext = Fernet(os.environ["GSMARENA_ARTIFACT_KEY"]).decrypt(encrypted)
    header, compressed = plaintext.split(b"\n", 1)
    manifest = json.loads(header)
    if manifest["run"] != run_id or manifest["kind"] != kind:
        raise ScrapeError("Artifact does not match its GitHub run")
    with gzip.GzipFile(fileobj=io.BytesIO(compressed)) as stream:
        payload = stream.read(MAX_BUNDLE + 1)
    if len(payload) > MAX_BUNDLE or hashlib.sha256(payload).hexdigest() != manifest["sha256"]:
        raise ScrapeError("Invalid artifact payload")
    return kind, manifest["state"], payload


def download(artifact_id, token):
    redirect = requests.get(f"{API}/{int(artifact_id)}/zip", headers={"Authorization": f"Bearer {token}"},
                            allow_redirects=False, timeout=(10, 30))
    if redirect.status_code != 302 or urlsplit(redirect.headers["Location"]).scheme != "https":
        raise ScrapeError(f"Expected an HTTPS artifact redirect, got HTTP {redirect.status_code}")
    # Never forward the GitHub token or log the temporary signed download URL.
    data = io.BytesIO()
    with requests.get(redirect.headers["Location"], stream=True, allow_redirects=False, timeout=(10, 60)) as blob:
        if blob.status_code != 200:
            raise ScrapeError(f"Artifact download failed: HTTP {blob.status_code}")
        for chunk in blob.iter_content(65536):
            if data.tell() + len(chunk) > MAX_BUNDLE + 65536:
                raise ScrapeError("Oversized archive")
            data.write(chunk)
    with zipfile.ZipFile(data) as archive:
        if archive.namelist() != ["bundle.bin"] or archive.getinfo("bundle.bin").file_size > MAX_BUNDLE:
            raise ScrapeError("Unexpected artifact archive")
        return archive.read("bundle.bin")


def latest(worker):
    token = os.environ.get("GH_TOKEN") or os.environ["GITHUB_TOKEN"]
    candidates = []
    for name in (RESULT, PROGRESS) if worker else (RESULT,):
        response = requests.get(API, params={"name": name, "per_page": 100},
                                headers={"Authorization": f"Bearer {token}"}, timeout=(10, 30), allow_redirects=False)
        if response.status_code != 200:
            raise ScrapeError(f"Cannot list Actions artifacts: HTTP {response.status_code}")
        for item in response.json()["artifacts"]:
            workflow = item.get("workflow_run") or {}
            if (item["name"] == name and not item["expired"] and workflow.get("head_branch") == "main"
                    and workflow["head_repository_id"] == workflow["repository_id"]):
                candidates.append(item)
    if not candidates:
        return None
    newest = max(candidates, key=lambda item: (item["created_at"], item["id"]))
    return unpack(download(newest["id"], token), newest["workflow_run"]["id"], newest["name"])


def transfer_bytes(bundle):
    if bundle is None:
        return b""
    kind, state, payload = bundle
    if len(payload) > MAX_BUNDLE:
        raise ScrapeError("Oversized worker payload")
    return json.dumps([kind, state]).encode() + b"\n" + payload


def read_transfer(data):
    if not data:
        return None
    header, payload = data.split(b"\n", 1)
    kind, state = json.loads(header)
    if kind not in (PROGRESS, RESULT) or not isinstance(state, dict) or len(payload) > MAX_BUNDLE:
        raise ScrapeError("Invalid worker payload")
    return kind, state, payload


def isolated_refresh(previous, manual):
    # The scraper needs neither the artifact key nor GitHub credentials or runner command files.
    # Use the same pinned interpreter and communicate only the checkpoint over pipes.
    process = subprocess.run(
        [sys.executable, "-E", "-s", "-B", "-u", str(Path(__file__).resolve()), "scrape"],
        input=transfer_bytes(previous), stdout=subprocess.PIPE,
        env={"GSMARENA_SPECS_ONLY": "1", "GSMARENA_MANUAL": "1" if manual else "0"},
    )
    if process.returncode:
        raise ScrapeError("Isolated refresh failed")
    return read_transfer(process.stdout)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("download", "worker", "scrape"))
    parser.add_argument("--asset-max-bytes", type=int, default=MAX_ASSET)
    args = parser.parse_args()
    root = Path(__file__).resolve().parent
    worker = args.command == "worker"
    try:
        if args.command == "scrape":
            if os.environ.get("GSMARENA_SPECS_ONLY") != "1" or any(
                key in os.environ for key in ("GSMARENA_ARTIFACT_KEY", "GH_TOKEN", "GITHUB_TOKEN")
            ):
                raise ScrapeError("Expected an isolated scraper environment")
            previous = read_transfer(sys.stdin.buffer.read(MAX_BUNDLE + 65536))
            with contextlib.redirect_stdout(sys.stderr):
                result = refresh(root, previous, os.environ["GSMARENA_MANUAL"] == "1")
            sys.stdout.buffer.write(transfer_bytes(result))
            return 0
        Fernet(os.environ["GSMARENA_ARTIFACT_KEY"])  # Validate before making a request.
        if worker and (os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("GITHUB_REF") != "refs/heads/main"):
            raise ScrapeError("Run worker only on the main Actions runner")
        if worker and (root / JOURNAL).exists():
            raise ScrapeError("Worker requires a fresh checkout without a local checkpoint")
        previous = latest(worker)
        if not worker:
            if not previous:
                raise ScrapeError("No completed GSMArena artifact available")
            install(root, previous, args.asset_max_bytes)
            return 0
        bundle = isolated_refresh(previous, os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch")
        if bundle:
            destination = Path(os.environ["RUNNER_TEMP"]) / "bundle.bin"
            destination.write_bytes(pack(bundle, int(os.environ["GITHUB_RUN_ID"])))
            with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
                print(f"name={bundle[0]}", file=output)
            if bundle[1].get("paused"):
                print("Check the error and manually resume after resolving it.", file=sys.stderr)
                return 1
        return 0
    except (requests.RequestException, InvalidToken, zipfile.BadZipFile) as exc:
        print(f"Artifact transfer or authentication failed ({type(exc).__name__})", file=sys.stderr)
    except (ScrapeError, OSError, KeyError, ValueError) as exc:
        print(f"GSMArena Actions: {exc}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main())
