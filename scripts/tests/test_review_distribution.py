"""Release hygiene for the four demo applications and their CI inputs."""
import re
import subprocess
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
ANDROID = "{http://schemas.android.com/apk/res/android}"


class ReviewDistributionTest(unittest.TestCase):
    def test_no_prebuilt_apks_in_source(self):
        apks = subprocess.check_output(["git", "ls-files", "--", ":(icase)*.apk"], cwd=ROOT)
        self.assertEqual(b"", apks)
        subprocess.run(["git", "check-ignore", "--no-index", "-q", "app/app-debug.apk"],
                       cwd=ROOT, check=True)

    def test_all_demos_exclude_user_data_from_cloud_and_device_transfer(self):
        for module in ("app", "app-compose", "app-flutter/android/app", "app-react/android/app",
                       "biometric-custom-behavior/benchmark/android"):
            with self.subTest(module=module):
                app = ET.parse(ROOT / module / "src/main/AndroidManifest.xml").find("application")
                for key in ("allowBackup", "fullBackupContent", "usesCleartextTraffic"):
                    self.assertEqual("false", app.get(ANDROID + key))
                resource = app.get(ANDROID + "dataExtractionRules", "")
                self.assertRegex(resource, r"^@xml/\w+$")
                owner = module if module.endswith("benchmark/android") else "app"
                rules = ET.parse(ROOT / owner / "src/main/res" / (resource[1:] + ".xml"))
                for channel in ("cloud-backup", "device-transfer"):
                    excluded = {e.get("domain") for e in rules.findall(channel + "/exclude")
                                if e.get("path") == "."}
                    self.assertEqual({"root", "file", "database", "sharedpref", "external",
                                      "device_root", "device_file", "device_database", "device_sharedpref"},
                                     excluded, channel)

    def test_consumer_example_covers_current_and_legacy_behavior_data(self):
        guide = (ROOT / "docs/security/behavior-production-security.md").read_text(encoding="utf-8")
        example = guide.split("## Consumer backup contract")[1].split("```xml")[1].split("```")[0]
        rules = ET.fromstring("<rules>" + example + "</rules>")
        for domain in ("sharedpref", "device_sharedpref"):
            for name in ("behavior_templates", "behavior_lockout", "behavior.credential.v1"):
                self.assertIsNotNone(rules.find(f"exclude[@domain='{domain}'][@path='{name}.xml']"))
        for name in ("bio_key", "bio_hash", "bio_key_v2", "bio_hash_v2", "bio_material_v3"):
            self.assertIsNotNone(rules.find(f"exclude[@domain='root'][@path='{name}']"))

    def test_gsmarena_ci_uses_reviewed_wheels_and_matches_local_requirements(self):
        workflow = (ROOT / ".github/workflows/gsmarena.yml").read_text(encoding="utf-8")
        lock = "common/requirements-gsmarena-ci.txt"
        self.assertIn("pip install --require-hashes --only-binary=:all: -r " + lock, workflow)
        self.assertIn("/" + lock, workflow)
        pins = set()
        for line in (ROOT / lock).read_text().splitlines():
            if line and not line.startswith("#"):
                self.assertRegex(line, r"^[\w.-]+==[\w.]+ --hash=sha256:[0-9a-f]{64}$")
                pins.add(line.split()[0])
        for line in (ROOT / "common/requirements-gsmarena.txt").read_text().splitlines():
            if line and not line.startswith("#"):
                self.assertIn(line, pins)

    def test_mobile_actions_are_pinned(self):
        yaml = (ROOT / ".github/workflows/mobile-bindings.yml").read_text(encoding="utf-8")
        actions = re.findall(r"^\s*(?:-\s*)?uses:\s+(\S+)", yaml, re.MULTILINE)
        self.assertTrue(actions)
        for action in actions:
            self.assertRegex(action, r"^[\w./-]+@[0-9a-f]{40}$")

    def test_flutter_wrapper_matches_gradle_distribution(self):
        path = ROOT / "app-flutter/android/gradle/wrapper/gradle-wrapper.properties"
        props = dict(line.split("=", 1) for line in path.read_text().splitlines() if "=" in line)
        self.assertEqual(r"https\://services.gradle.org/distributions/gradle-9.6.0-bin.zip",
                         props["distributionUrl"])
        # https://gradle.org/release-checksums/ for 9.6.0, binary only.
        self.assertEqual("bbaeb2fef8710818cf0e261201dab964c572f92b942812df0c3620d62a529a01",
                         props.get("distributionSha256Sum"))


if __name__ == "__main__":
    unittest.main()
