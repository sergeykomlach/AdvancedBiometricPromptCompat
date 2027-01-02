"""Check the shipped ZKFinger and Flutter AOT ELF files, including stripped binaries."""
import hashlib
from pathlib import Path
import struct

from mobile_payload import PAYLOAD

ROOT = Path(__file__).resolve().parents[2]


def _dynamic(data, abi):
    wide = abi in ("arm64-v8a", "x86_64")
    header = struct.Struct("<16sHHIQQQIHHHHHH" if wide else "<16sHHIIIIIHHHHHH")
    segment = struct.Struct("<IIQQQQQQ" if wide else "<IIIIIIII")
    entry = struct.Struct("<QQ" if wide else "<II")
    machine = {"arm64-v8a": 183, "armeabi-v7a": 40, "x86_64": 62, "x86": 3}
    if len(data) < header.size:
        raise ValueError("Truncated ELF")
    ident, kind, cpu, _, _, pos, _, _, size, step, count, *_ = header.unpack_from(data)
    if (ident[:7] != b"\x7fELF" + bytes((2 if wide else 1, 1, 1)) or kind != 3 or cpu != machine[abi]
            or size != header.size or step != segment.size or pos < size or pos + count * step > len(data)):
        raise ValueError("Invalid ELF header or ABI")
    relro = []
    dynamic = None
    for index in range(count):
        fields = segment.unpack_from(data, pos + index * step)
        if wide:
            tag, _, offset, address, _, length, memory, _ = fields
        else:
            tag, offset, address, _, length, memory, _, _ = fields
        if tag == 0x6474E552 and memory:  # PT_GNU_RELRO
            relro.append(range(address, address + memory))
        if tag == 2:  # PT_DYNAMIC
            if dynamic is not None or offset + length > len(data) or length % entry.size:
                raise ValueError("Invalid ELF dynamic segment")
            dynamic = memoryview(data)[offset:offset + length]
    if dynamic is not None:
        tags = {}
        for tag, value in entry.iter_unpack(dynamic):
            if tag == 0:
                return relro, tags
            tags[tag] = value
    raise ValueError("Missing or unterminated ELF dynamic table")


def _verify_elf(data, abi, *, dart=False):
    relro, tags = _dynamic(data, abi)
    # Flutter's gen_snapshot uses only hash, string and symbol metadata, no GOT/PLT.
    # Reject any new tag (including Android packed relocations) pending review.
    if not relro:
        metadata = {5, 6, 10, 11}  # STRTAB, SYMTAB, STRSZ, SYMENT
        hashes = {4, 0x6FFFFEF5}  # HASH, GNU_HASH
        if dart and metadata < tags.keys() <= (metadata | hashes):
            return
        raise ValueError("Missing GNU RELRO")
    if 3 in tags or not dart:  # DT_PLTGOT, DT_BIND_NOW, DF_BIND_NOW or DF_1_NOW
        if not any(tags.get(3) in region for region in relro):
            raise ValueError("GOT outside GNU RELRO")
        if not (24 in tags or tags.get(30, 0) & 8 or tags.get(0x6FFFFFFB, 0) & 1):
            raise ValueError("Missing immediate binding")


def verify_native_protection(archive, abis, flutter, zk_runtime):
    names = archive.namelist()
    for abi in abis:
        vendor = zk_runtime and abi in PAYLOAD["arm"]
        fork = zk_runtime == "fork16k" and abi == "arm64-v8a"
        if vendor:
            source = "biometric-zkfinger/zkfinger10_16kb.properties" if fork else "scripts/vendor-sdk-checksums.properties"
            pins = dict(line.split("=", 1) for line in (ROOT / source).read_text().splitlines()
                        if line.startswith("jniLibs/"))
        for name in (PAYLOAD["zkfinger"] if vendor else []) + (["libapp.so"] if flutter else []):
            path = f"lib/{abi}/{name}"
            if names.count(path) != 1:
                raise ValueError(f"Expected exactly one {path}")
            data = archive.read(path)
            dart = name == "libapp.so"
            if not dart:
                if hashlib.sha256(data).hexdigest() != pins.get(f"jniLibs/{abi}/{name}"):
                    raise ValueError(f"Wrong ZKFinger runtime for {path}")
                if fork:
                    continue  # Only the four explicitly pinned ARM64 hashes qualify.
            try:
                _verify_elf(data, abi, dart=dart)
            except ValueError as error:
                raise ValueError(f"{path}: {error}") from error
