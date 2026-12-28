import runpy
import unittest
from pathlib import Path


android_version = runpy.run_path(str(Path(__file__).resolve().parents[1] / "sync-mobile-bindings.py"))["android_version"]


class MobileVersionTest(unittest.TestCase):
    def test_accepts_either_quote_and_ignores_commented_versions(self):
        build = """// ext.libsMajorVersion = 'obsolete'
            ext.libsMinorVersion = "rc-57"
            ext.libsMajorVersion = '2.4'
        """
        self.assertEqual("2.4.rc-57", android_version(build))

    def test_missing_ambiguous_and_malformed_versions_name_the_property(self):
        for line in ("", "ext.libsMinorVersion = ''", "ext.libsMinorVersion = 'rc-57\"",
                     "ext.libsMinorVersion = 'x'\next.libsMinorVersion = 'y'"):
            with self.subTest(line=line), self.assertRaisesRegex(SystemExit, r"build.gradle.*libsMinorVersion"):
                android_version("ext.libsMajorVersion = '2.4'\n" + line)


if __name__ == "__main__":
    unittest.main()
