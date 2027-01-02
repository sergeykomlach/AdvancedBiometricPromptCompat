"""Read-only release gates. Only the protected workflow jobs can publish."""
import hashlib
import json
import os
import re
import runpy
import subprocess
import sys
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, Request, build_opener

ROOT = Path(__file__).resolve().parents[1]
CENTRAL = "https://repo.maven.apache.org/maven2/"
MODULES = json.loads((ROOT / "scripts/tests/mobile-payload.json").read_text(encoding="utf8"))["mavenDependencies"]
NPM = "react-native-advanced-biometric-prompt"
PUB = "advanced_biometric_prompt"


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


HTTP = build_opener(NoRedirect)


def versions():
    android_version = runpy.run_path(str(ROOT / "scripts/sync-mobile-bindings.py"))["android_version"]
    android = android_version((ROOT / "build.gradle").read_text(encoding="utf8"))
    package = json.loads((ROOT / "bindings/react-native/package.json").read_text(encoding="utf8"))
    pub = (ROOT / "bindings/flutter/pubspec.yaml").read_text(encoding="utf8")
    mobile = package["version"]
    if package["name"] != NPM or not re.search(rf"^name: {PUB}$", pub, re.M):
        raise SystemExit("Unexpected mobile package identity")
    if not re.fullmatch(r"\d+\.\d+\.(?:\d+|rc-\d+)", android):
        raise SystemExit("Expected a stable or RC Maven version")
    if not re.fullmatch(r"\d+\.\d+\.\d+(?:-rc\.\d+)?", mobile) or f"version: {mobile}" not in pub.splitlines():
        raise SystemExit("Expected matching stable or RC mobile versions")
    return android, mobile


def plan(android, mobile, event, ref, target, confirmation, rights):
    if event == "push" and ref == f"refs/tags/flutter-v{mobile}":
        return "flutter"
    if event != "workflow_dispatch" or ref != "refs/heads/main":
        raise SystemExit("Use main or the exact Flutter release tag")
    if target in ("check", "maven-check", "verify-central"):
        return target
    if target == "maven" and rights and confirmation == android:
        return target
    if target == "npm" and confirmation == mobile:
        return target
    raise SystemExit("Invalid target, version confirmation or distribution rights")


def coordinates(version):
    return {f"dev/skomlach/{name}/{version}/{name}-{version}{suffix}"
            for name in MODULES for suffix in (".aar", ".pom", "-sources.jar", "-javadoc.jar")}


def available(url, digest=None):
    request = Request(url, method="HEAD" if url.startswith(CENTRAL) and not digest else "GET")
    try:
        with HTTP.open(request, timeout=30) as response:
            if response.status != 200:
                raise SystemExit(f"Unexpected HTTP {response.status} for {url}")
            if digest and hashlib.file_digest(response, "sha256").hexdigest() != digest:
                raise SystemExit(f"Published bytes differ from candidate at {url}")
            return True
    except HTTPError as error:
        error.close()
        if error.code != 404:
            raise
        return False


def check_central(version, published):
    for path in sorted(coordinates(version)):
        if available(CENTRAL + path) != published:
            reason = "Missing public file" if published else "Already visible, inspect Central before retrying"
            raise SystemExit(f"{reason}: {path}")


def verify_deployment(version, candidate):
    manifest = json.loads((candidate / "candidate-integrity.json").read_text(encoding="utf8"))
    pending = manifest["sha256"]
    if (manifest["format"] != 2 or manifest["candidate"] != candidate.name
            or manifest["version"] != version or set(pending) != coordinates(version) or not all(
                re.fullmatch("[0-9a-f]{64}", value) for value in pending.values())):
        raise SystemExit("Unexpected release manifest")
    # Wait only for propagation. Never retry a signing, upload or transfer operation.
    for attempt in range(21):
        for path in sorted(pending):
            if not available(CENTRAL + path, pending[path]):
                break
            del pending[path]
        if not pending:
            print(f"All {len(coordinates(version))} public files match the candidate")
            return
        if attempt < 20:
            time.sleep(45)
    raise SystemExit("Central is still propagating. Inspect the deployment, do not upload again.")


def check_plugin(target, version):
    if target == "npm":
        package = f"https://registry.npmjs.org/{NPM}"
        specific = f"{package}/{version}"
    elif target == "flutter":
        package = f"https://pub.dev/api/packages/{PUB}"
        specific = f"{package}/versions/{version}"
    else:
        raise SystemExit("Unknown registry")
    if not available(package):
        raise SystemExit(f"Bootstrap {package} manually before configuring trusted publishing")
    if available(specific):
        raise SystemExit(f"Already published: {specific}")


def check_approval():
    sha = os.environ["GITHUB_SHA"]
    if not re.fullmatch("[0-9a-f]{40}", sha) or os.environ.get("APPROVED_SHA") != sha:
        raise SystemExit("Set the protected environment APPROVED_SHA to this release commit")
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    current = subprocess.check_output(
        ["git", "ls-remote", "--exit-code", "origin", "refs/heads/main"], text=True, timeout=30
    ).split()
    if head != sha or current != [sha, "refs/heads/main"]:
        raise SystemExit("Release commit must be the checked-out main tip")
    subprocess.run(["git", "diff", "--quiet", "HEAD", "--"], check=True)


def main():
    android, mobile = versions()
    command = sys.argv[1]
    if command == "plan":
        target = plan(android, mobile, os.environ["GITHUB_EVENT_NAME"], os.environ["GITHUB_REF"],
                      os.environ["TARGET"], os.environ["CONFIRM"], os.environ["RIGHTS"] == "true")
        print(f"{target} | Android {android} | Flutter and React Native {mobile}")
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf8") as output:
            print(f"target={target}\nandroid={android}\nmobile={mobile}", file=output)
    elif command == "approved":
        check_approval()
    elif command == "before-maven":
        check_central(android, False)
    elif command == "after-maven":
        verify_deployment(android, Path(sys.argv[2]))
    elif command in ("npm", "flutter", "verify-central"):
        check_central(android, True)
        if command != "verify-central":
            check_plugin(command, mobile)
    else:
        raise SystemExit("Unknown release check")


if __name__ == "__main__":
    main()
