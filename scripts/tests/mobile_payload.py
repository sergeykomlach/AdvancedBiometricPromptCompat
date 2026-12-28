"""Verify the same biometric payload contract used by Maven consumers."""
import hashlib
import json
from pathlib import Path
from zipfile import ZIP_STORED

PAYLOAD = json.loads(Path(__file__).with_name("mobile-payload.json").read_text(encoding="utf-8"))


def supported_abis(contract=PAYLOAD):
    return set(contract["arm"]) | set(contract["additionalSherpaAbis"])


def verify_payload(archive, vendor, model_hash, contract=PAYLOAD, *, expected_abis=None, react_demo=False):
    """Verify the exact build targets when supplied, then each ABI's required files."""
    if vendor and not model_hash:
        raise ValueError("Expected a reference Sherpa model digest")
    entries = archive.infolist()
    abis = {item.filename.split("/")[1] for item in entries
            if item.filename.startswith("lib/") and item.filename.endswith(".so")}
    if expected_abis is not None:
        targets = set(expected_abis)
        if abis != targets:
            raise ValueError(f"APK ABI mismatch: missing {sorted(targets - abis)}, "
                             f"unexpected {sorted(abis - targets)}")
    arm = set(contract["arm"])
    if not abis or abis - supported_abis(contract) or (vendor and not abis & arm):
        raise ValueError(f"Unexpected APK ABI set: {sorted(abis)}")
    model = "assets/" + contract["sherpaModel"]
    notice = "assets/sherpa-onnx/NOTICE.txt"
    expected = {contract["faceDir"] + key: digest for key, digest in contract["faceAssets"].items()}
    for abi in abis:
        expected[f"lib/{abi}/libabpc_hookprobe.so"] = None
        if react_demo:
            for lib in ("reactnative", "hermesvm", "appmodules", "fbjni", "jsi"):
                expected[f"lib/{abi}/lib{lib}.so"] = None
        if vendor:
            for lib in contract["sherpa"] + (contract["zkfinger"] if abi in arm else []):
                expected[f"lib/{abi}/{lib}"] = None
    if vendor:
        expected[model] = model_hash
        expected[notice] = None
    runtime = set(contract["sherpa"] + contract["zkfinger"])
    seen = set()
    for entry in entries:
        path = entry.filename
        name = path.rsplit("/", 1)[-1]
        if name.lower() in contract["retiredFace"]:
            raise ValueError(f"Retired FaceTF asset: {path}")
        if path not in expected:
            if path in (model, notice) or (path.startswith("lib/") and name in runtime):
                raise ValueError(f"Unexpected vendor file: {path}")
            continue
        if not entry.file_size or path in seen:
            raise ValueError(f"Empty or duplicate file: {path}")
        seen.add(path)
        if path.endswith(".tflite") and entry.compress_type != ZIP_STORED:
            raise ValueError(f"Compressed FaceTF model: {path}")
        if react_demo and path.endswith(".so") and entry.compress_type == ZIP_STORED:
            raise ValueError(f"React demo needs JNI extraction for ARM translation: {path}")
        if expected[path] and hashlib.sha256(archive.read(entry)).hexdigest() != expected[path]:
            raise ValueError(f"Incorrect model or asset: {path}")
    if missing := expected.keys() - seen:
        raise ValueError(f"Missing APK files: {sorted(missing)}")
