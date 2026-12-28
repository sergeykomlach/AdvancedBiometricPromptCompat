"""Regression checks for the packaged Release payload. No SDK or APK is required."""
import hashlib
import io
import unittest
from zipfile import ZipFile, ZIP_DEFLATED

from mobile_payload import verify_payload


class PayloadTest(unittest.TestCase):
    def setUp(self):
        self.contract = {
            "arm": ["arm64-v8a"], "additionalSherpaAbis": ["x86"],
            "faceDir": "assets/tf_bio/", "retiredFace": ["old.tflite"],
            "faceAssets": {"face.tflite": hashlib.sha256(b"face").hexdigest()},
            "sherpaModel": "sherpa-onnx/speaker-embedding.onnx",
            "sherpa": ["libonnxruntime.so", "libsherpa-onnx-jni.so"],
            "zkfinger": ["libzkfinger10.so", "libzksensorcore.so"],
        }
        self.files = {
            "assets/tf_bio/face.tflite": b"face",
            "assets/sherpa-onnx/speaker-embedding.onnx": b"voice",
            "assets/sherpa-onnx/NOTICE.txt": b"notice",
            "lib/arm64-v8a/libabpc_hookprobe.so": b"core",
            "lib/arm64-v8a/libonnxruntime.so": b"onnx",
            "lib/arm64-v8a/libsherpa-onnx-jni.so": b"jni",
            "lib/arm64-v8a/libzkfinger10.so": b"zk",
            "lib/arm64-v8a/libzksensorcore.so": b"sensor",
            "lib/x86/libabpc_hookprobe.so": b"core",
            "lib/x86/libonnxruntime.so": b"onnx",
            "lib/x86/libsherpa-onnx-jni.so": b"jni",
        }
        self.portable = {k: v for k, v in self.files.items() if k.endswith(("face.tflite", "hookprobe.so"))}
        self.arm_only = {k: v for k, v in self.files.items() if "/x86/" not in k}

    def check(self, files, vendor=True, compressed=False, expected_abis=None, react_demo=False, extract=False):
        with ZipFile(io.BytesIO(), "w", compression=ZIP_DEFLATED if compressed else 0) as archive:
            for path, data in files.items():
                archive.writestr(path, data, compress_type=ZIP_DEFLATED if extract and path.endswith(".so") else None)
            verify_payload(archive, vendor, hashlib.sha256(b"voice").hexdigest(), self.contract,
                           expected_abis=expected_abis, react_demo=react_demo)

    def test_arm_react_demo_requires_extracted_jni_for_translation(self):
        files = dict(self.arm_only)
        for lib in ("reactnative", "hermesvm", "appmodules", "fbjni", "jsi"):
            files[f"lib/arm64-v8a/lib{lib}.so"] = b"native"
        with self.assertRaisesRegex(ValueError, "extraction"):
            self.check(files, react_demo=True)
        self.check(files, react_demo=True, extract=True)
        self.check(self.arm_only)  # Other clients can use direct APK loading.

    def test_react_demo_requires_runtime_in_each_target_abi(self):
        files = dict(self.portable)
        for abi in ("arm64-v8a", "x86"):
            for lib in ("reactnative", "hermesvm", "appmodules", "fbjni", "jsi"):
                files[f"lib/{abi}/lib{lib}.so"] = b"native"
        self.check(files, vendor=False, react_demo=True, extract=True)
        del files["lib/x86/libreactnative.so"]
        with self.assertRaisesRegex(ValueError, "x86/libreactnative.so"):
            self.check(files, vendor=False, react_demo=True, extract=True)

    def test_requires_every_target_abi_even_when_all_its_files_are_missing(self):
        targets = ["x86", "arm64-v8a"]
        self.check(self.files, expected_abis=targets)
        with self.assertRaisesRegex(ValueError, "missing.*x86"):
            self.check(self.arm_only, expected_abis=targets)
        self.check(self.arm_only, expected_abis=["arm64-v8a"])

    def test_rejects_complete_but_wrong_arm_payload(self):
        self.contract["arm"].append("armeabi-v7a")
        arm32 = {k.replace("arm64-v8a", "armeabi-v7a"): v for k, v in self.arm_only.items()}
        self.check(arm32, expected_abis=["armeabi-v7a"])
        with self.assertRaisesRegex(ValueError, "missing.*arm64-v8a.*unexpected.*armeabi-v7a"):
            self.check(arm32, expected_abis=["arm64-v8a"])

    def test_portable_rejects_extra_abi_and_empty_target_list(self):
        self.check(self.portable, vendor=False, expected_abis=["arm64-v8a", "x86"])
        for targets in (["arm64-v8a"], []):
            with self.subTest(targets=targets), self.assertRaisesRegex(ValueError, "unexpected.*x86"):
                self.check(self.portable, vendor=False, expected_abis=targets)

    def test_matching_targets_do_not_override_provider_constraints(self):
        x86_only = {k: v for k, v in self.files.items() if "/arm64-v8a/" not in k}
        with self.assertRaisesRegex(ValueError, "Unexpected APK ABI set"):
            self.check(x86_only, expected_abis=["x86"])
        unknown = {k.replace("/x86/", "/unknown/"): v for k, v in self.portable.items()}
        with self.assertRaisesRegex(ValueError, "Unexpected APK ABI set"):
            self.check(unknown, vendor=False, expected_abis=["arm64-v8a", "unknown"])

    def test_missing_companions_and_wrong_assets(self):
        self.check(self.files)
        for path in self.files:
            with self.subTest(path=path), self.assertRaises(ValueError):
                self.check({k: v for k, v in self.files.items() if k != path})
        for path in ["assets/tf_bio/face.tflite", "assets/sherpa-onnx/speaker-embedding.onnx"]:
            with self.assertRaises(ValueError):
                self.check({**self.files, path: b"wrong"})
        with self.assertRaises(ValueError):
            self.check(self.files, compressed=True)

    def test_portable_and_filtered_abis(self):
        self.check(self.arm_only)
        self.check(self.portable, vendor=False)
        with self.assertRaises(ValueError):
            self.check({**self.portable, "lib/x86/libonnxruntime.so": b"leftover"}, vendor=False)


if __name__ == "__main__":
    unittest.main()
