"""The core owns display changes, including in ordinary apps without configChanges."""
import unittest
from pathlib import Path
from xml.etree import ElementTree


class DemoDisplayHostsTest(unittest.TestCase):
    def test_only_private_host_requires_display_changes(self):
        root = Path(__file__).resolve().parents[2]
        android = "{http://schemas.android.com/apk/res/android}"
        required = {"screenLayout", "screenSize", "smallestScreenSize", "orientation", "density"}
        core = ElementTree.parse(root / "biometric/src/main/AndroidManifest.xml")
        host, = [a for a in core.findall("application/activity")
                 if a.get(android + "name", "").endswith(".CompatPromptActivity")]
        self.assertEqual("false", host.get(android + "exported"))
        self.assertIsNone(host.find("intent-filter"))
        self.assertFalse(required - set(host.get(android + "configChanges", "").split("|")))
        for module in ("app", "app-compose", "app-flutter/android/app", "app-react/android/app"):
            with self.subTest(module=module):
                manifest = ElementTree.parse(root / module / "src/main/AndroidManifest.xml")
                launchers = [
                    activity for activity in manifest.findall("application/activity")
                    if any(category.get(android + "name") == "android.intent.category.LAUNCHER"
                           for category in activity.findall("intent-filter/category"))
                ]
                self.assertEqual(1, len(launchers))
                changes = set(launchers[0].get(android + "configChanges", "").split("|"))
                if module in ("app", "app-compose"):
                    self.assertFalse(required & changes, "Demo masks a consumer Activity restart")
                else:
                    self.assertFalse(required - changes, "Keep the framework's own configuration handling")
