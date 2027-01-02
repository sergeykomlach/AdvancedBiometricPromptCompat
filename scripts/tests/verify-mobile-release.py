"""Validate the APK, its obfuscated provider registry and the effective consumer rules."""
import argparse
import hashlib
import re
import struct
from pathlib import Path
from zipfile import ZipFile

from mobile_payload import PAYLOAD, supported_abis, verify_payload
from native_relro import verify_native_protection


def dex_definitions(data):
    """Class definitions only. A descriptor referenced by another class is insufficient."""
    def word(offset):
        return struct.unpack_from("<I", data, offset)[0]

    strings, types = word(60), word(68)
    count, classes = word(96), word(100)
    for index in range(count):
        type_id = word(classes + 32 * index)
        string_id = word(types + 4 * type_id)
        pos = word(strings + 4 * string_id)
        # Skip the variable-length UTF-16 length before the descriptor.
        while data[pos] & 0x80:
            pos += 1
        yield data[pos + 1:data.index(b"\x00", pos + 1)]


def verify(name, build, vendor, model_hash, expected_abis, *, standalone=False, zk_runtime="official"):
    outputs = build / "outputs"
    mapping = outputs / "mapping/release"
    apk = outputs / "apk/release" / ("app-compose-release.apk" if name == "compose" else "app-release.apk")
    service = "dev.skomlach.biometric.compat.custom.SoftwareBiometricProvider"
    package = "dev.skomlach.biometric.compat.engine.internal."
    providers = ["behavior.BehaviorProvider", "face.tensorflow.TensorFlowProvider", "voice.VoiceProvider"]
    if vendor:
        providers += ["sherpaonnx.SherpaOnnxProvider", "fingerprint.zk.ZkFingerProvider"]
    expected = {package + provider for provider in providers}
    # A kept name can be absent from the mapping. Verify it against the actual APK below.
    names = {item: item for item in expected | {service}}
    with (mapping / "mapping.txt").open(encoding="utf-8") as lines:
        for line in lines:
            if line.startswith("dev.skomlach."):
                original, _, renamed = line.rstrip().rstrip(":").partition(" -> ")
                if original in expected or original == service:
                    names[original] = renamed
    with ZipFile(apk) as archive:
        path = "META-INF/services/" + names[service]
        if path not in archive.namelist():
            raise ValueError(f"{name}: missing {path}")
        registry = archive.read(path).decode().splitlines()
        if sorted(registry) != sorted(names[item] for item in expected):
            raise ValueError(f"{name}: unexpected provider list {registry}")
        missing = {("L" + item.replace(".", "/") + ";").encode() for item in names.values()}
        for entry in archive.namelist():
            if entry.startswith("classes") and entry.endswith(".dex") and "/" not in entry:
                missing.difference_update(dex_definitions(archive.read(entry)))
        if missing:
            raise ValueError(f"{name}: missing DEX definitions {sorted(missing)}")
        try:
            verify_payload(archive, vendor, model_hash, expected_abis=expected_abis,
                           react_demo=name == "react" and not standalone)
            verify_native_protection(archive, expected_abis, name == "flutter",
                                     zk_runtime if vendor else None)
        except ValueError as error:
            raise ValueError(f"{name}: {error}") from error
    rules = (mapping / "configuration.txt").read_text(encoding="utf-8")
    required = ["androidx.work.impl.WorkDatabase_Impl", "com.google.mlkit.** implements com.google.firebase.components.ComponentRegistrar"]
    if name == "react":
        required.append("com.facebook.react.devsupport.CxxInspectorPackagerConnection")
    for rule in required:
        if not re.search(r"^-keep(?:classmembers)?(?:,[\w,]+)?\s+class\s+" + re.escape(rule) + r"\s*\{", rules, re.M):
            raise ValueError(f"{name}: missing consumer rule {rule}")
    digest = hashlib.sha256()
    with apk.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    print(name, digest.hexdigest(), sorted(providers), sorted(set(expected_abis)))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--vendor", action="store_true")
    parser.add_argument("--zk-runtime", choices=("official", "fork16k"), default="official",
                        help="Require the exact ZKFinger build inputs (default: official with RELRO)")
    # Match the demo and standalone build commands independently of the APK contents.
    abis = sorted(supported_abis())
    scope = parser.add_mutually_exclusive_group()
    scope.add_argument("--hosts", type=Path, help="Check only the standalone Flutter and React Native hosts")
    scope.add_argument("--native-abis", nargs="+", choices=abis, default=abis,
                       help="Expected XML and Compose ABIs (default: all supported)")
    for host in ("flutter", "react"):
        parser.add_argument(f"--{host}-abis", nargs="+", choices=abis, default=["arm64-v8a"],
                            help=f"Expected {host} ABIs (default: arm64-v8a)")
    parser.add_argument("--sherpa-model", type=Path,
                        default=Path("biometric-sherpa-onnx/vendor-sdk/assets") / PAYLOAD["sherpaModel"])
    args = parser.parse_args()
    if args.zk_runtime == "fork16k":
        if not args.vendor:
            parser.error("--zk-runtime fork16k requires --vendor")
        print("WARNING: explicitly selected ZKFinger ARM64 fork without GNU RELRO")
    model_hash = hashlib.sha256(args.sherpa_model.read_bytes()).hexdigest() if args.vendor else None
    if args.hosts:
        builds = {"flutter": args.hosts / "fl/build/app", "react": args.hosts / "package/template/android/app/build"}
    else:
        builds = {"xml": Path("app/build"), "compose": Path("app-compose/build"),
                  "flutter": Path("app-flutter/build/app"), "react": Path("app-react/android/app/build")}
    targets = {"xml": args.native_abis, "compose": args.native_abis,
               "flutter": args.flutter_abis, "react": args.react_abis}
    for client, directory in builds.items():
        verify(client, directory, args.vendor, model_hash, targets[client],
               standalone=args.hosts is not None, zk_runtime=args.zk_runtime)
