"""Deterministic ELF fixtures for the packaged ARM runtime and Dart AOT gate."""
import io
import struct
import unittest
from zipfile import ZipFile

from native_relro import _verify_elf, verify_native_protection


def elf(*tags, relro=False):
    # A stripped ARM64 image with only the program headers read by the verifier.
    dynamic = b"".join(struct.pack("<QQ", *tag) for tag in (*tags, (0, 0)))
    header = struct.pack("<16sHHIQQQIHHHHHH", b"\x7fELF\x02\x01\x01", 3, 183, 1, 0, 64, 0, 0,
                         64, 56, 2 if relro else 1, 0, 0, 0)
    table = struct.pack("<IIQQQQQQ", 2, 6, 176, 0, 0, len(dynamic), len(dynamic), 8)
    region = struct.pack("<IIQQQQQQ", 0x6474e552, 4, 0, 0x4000, 0, 0, 0x1000, 1)
    return header + table + region + dynamic


class NativeRelroTest(unittest.TestCase):
    def test_binding_must_be_immediate_and_got_inside_relro(self):
        for mode in [(24, 0), (30, 8), (0x6ffffffb, 1)]:
            _verify_elf(elf((3, 0x4000), mode, relro=True), "arm64-v8a")
        with self.assertRaisesRegex(ValueError, "outside"):
            _verify_elf(elf((3, 0x5000), (24, 0), relro=True), "arm64-v8a")
        with self.assertRaisesRegex(ValueError, "binding"):
            _verify_elf(elf((3, 0x4000), relro=True), "arm64-v8a")

    def test_only_metadata_only_flutter_snapshots_can_omit_relro(self):
        tags = [(4, 7), (5, 3), (6, 9), (10, 8), (11, 24)]
        _verify_elf(elf(*tags), "arm64-v8a", dart=True)
        _verify_elf(elf((0x6ffffef5, 7), *tags[1:]), "arm64-v8a", dart=True)
        with self.assertRaisesRegex(ValueError, "RELRO"):
            _verify_elf(elf(*tags[1:]), "arm64-v8a", dart=True)
        with self.assertRaisesRegex(ValueError, "RELRO"):
            _verify_elf(elf(*tags), "arm64-v8a")
        for tag in [3, 7, 17, 23, 36, 0x6000000f]:
            with self.subTest(tag=tag), self.assertRaisesRegex(ValueError, "RELRO"):
                _verify_elf(elf(*tags, (tag, 0)), "arm64-v8a", dart=True)
        for data in (b"", elf(), elf(*tags)[:-1]):
            with self.assertRaises(ValueError):
                _verify_elf(data, "arm64-v8a", dart=True)

    def test_fallback_is_not_a_blanket_exception(self):
        with ZipFile(io.BytesIO(), "w") as archive:
            archive.writestr("lib/arm64-v8a/libslkidcap.so", elf())
            for mode in ["official", "fork16k"]:
                with self.assertRaisesRegex(ValueError, "Wrong ZKFinger"):
                    verify_native_protection(archive, ["arm64-v8a"], False, mode)
            with self.assertRaisesRegex(ValueError, "libapp.so"):
                verify_native_protection(archive, ["x86_64"], True, None)


if __name__ == "__main__":
    unittest.main()
