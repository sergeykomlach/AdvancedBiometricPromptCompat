"""Compare both Android monitors offline. Only relative numeric timings go to the local JVM."""
import argparse
import csv
import hashlib
import io
import math
from pathlib import Path
import subprocess
import sys
from zipfile import ZipFile

KEYS = 50
MIT_SHA256 = "c13c920c6d728cfdc04d548ff166ca16145e1c0db2c7a53fbe6717d589fc883d"
TAPPY_SHA256 = "d5fb550625211deed5a712705316bb4c79593d752f8403d9dc25e58c8230e580"


def keyboard_blocks(source):
    # The original CSV is in release order. Keep each release paired with its press.
    pairs = []
    for label, hold, up, down in csv.reader(source):
        if label != "space" and not (len(label) == 1 and label.isprintable()):
            continue
        start, end = float(down), float(up)
        if not all(map(math.isfinite, (start, end, float(hold)))) or abs(end - start - float(hold)) > .002:
            raise ValueError("Invalid timing columns")
        pairs.append((start, end))
    yield from paired_blocks(pairs)


def paired_blocks(pairs):
    pairs.sort(key=lambda item: item[0])
    for index in range(0, len(pairs) - KEYS + 1, KEYS):
        group = pairs[index:index + KEYS]
        origin = round(group[0][0] * 1000)
        yield [round(pair[col] * 1000) - origin for col in (0, 1) for pair in group]


def mit_rows(source):
    # Pin before opening any member. Never extract files or execute the supplied scripts.
    raw = source.read(2_173_208)
    if hashlib.sha256(raw).hexdigest() != MIT_SHA256:
        raise ValueError("Expected PhysioNet neuroQWERTY.zip v1.0.0")
    seen = set()
    owner = 0
    with ZipFile(io.BytesIO(raw)) as archive:
        for cohort, size in ((1, 31), (2, 54)):
            base = f"MIT-CS{cohort}PD"
            meta = archive.read(f"{base}/GT_DataPD_{base}.csv")
            files = [(row["file_1"], row.get("file_2")) for row in csv.DictReader(io.StringIO(meta.decode()))]
            if len(files) != size:
                raise ValueError("Missing sessions")
            for first, second in files:
                owner += 1
                visits = ((1, first), (2, second)) if cohort == 1 else ((2, first),)
                for visit, name in visits:
                    member = f"{base}/data_{base}/{name}"
                    if not name or member in seen:
                        raise ValueError("Invalid visit mapping")
                    seen.add(member)
                    with archive.open(member) as stream:
                        count = 0
                        for block in keyboard_blocks(io.TextIOWrapper(stream, encoding="latin1", newline="")):
                            yield owner, visit, block
                            count += 1
                        if not count:
                            raise ValueError("Empty recording")


def tappy_pair(row):
    # Tappy wall-clock timestamps approximate release time. Reconstruct paired presses,
    # avoiding accumulated error across omissions in the reported latency column.
    clock = row[2]
    if len(clock) != 12 or clock[2:3] != b":" or clock[5:6] != b":" or clock[8:9] != b".":
        raise ValueError("Malformed clock")
    hour, minute, second = int(clock[:2]), int(clock[3:5]), int(clock[6:8])
    hold = float(row[4])
    if not (0 <= hour < 24 and 0 <= minute < 60 and 0 <= second < 60 and 0 < hold < 30000):
        raise ValueError("Invalid time")
    end = (hour * 3600 + minute * 60 + second) + int(clock[9:]) / 1000
    return end - hold / 1000, end


def tappy_days(source, limit):
    raw = source.read(89_176_394)
    if hashlib.sha256(raw).hexdigest() != TAPPY_SHA256:
        raise ValueError("Expected PhysioNet Archived-Data.zip v1.0.0")
    skipped = 0
    owners = {}
    with ZipFile(io.BytesIO(raw)) as archive:
        for member in sorted(archive.namelist()):
            if not member.endswith(".txt"):
                continue
            key = member.split("/")[-1][:10].encode("ascii")
            days = owners.setdefault(key, {})
            if len(days) >= limit:
                continue
            month = {}
            with archive.open(member) as stream:
                for line in stream:
                    row = line.split()
                    if len(row) != 8 or row[0] != key or len(row[1]) != 6 or not row[1].isdigit():
                        skipped += 1
                        continue
                    pairs = month.setdefault(row[1], [])
                    if len(pairs) >= 1800:
                        continue
                    try:
                        pairs.append(tappy_pair(row))
                    except ValueError:
                        skipped += 1
            for day, pairs in sorted(month.items()):
                if len(pairs) >= 900 and len(days) < limit:
                    days.setdefault(day, pairs)
    print("Tappy writers", len(owners), "malformed or unassigned rows skipped while reading", skipped, flush=True)
    for days in owners.values():
        yield [list(paired_blocks(days[day])) for day in sorted(days)]


def tappy_rows(source):
    for owner, sessions in enumerate(tappy_days(source, 2)):
        for visit, blocks in enumerate(sessions, start=3 - len(sessions)):
            for block in blocks:
                yield owner, visit, block


def keyrecs_rows(data, development):
    import numpy as np
    from continuous_typing import windows

    if set(data) != {(i, s) for i in range(99) for s in (1, 2)} or sum(map(len, data.values())) != 562583:
        raise ValueError("Incomplete KeyRecs data")
    training = set(np.random.default_rng(57).permutation(99)[:49])
    for (owner, visit), values in sorted(data.items()):
        if (owner in training) != development:
            continue
        for index in range(0, len(values) - KEYS + 1, KEYS):
            # Invalid placeholder keeps a missing block in its original position.
            yield owner, visit, next(windows(values[index:index + KEYS]), [0] * (2 * KEYS))


def compare(jar, rows):
    payload = "".join(" ".join(map(str, [owner, visit, *block])) + "\n" for owner, visit, block in rows)
    subprocess.run(["java", "-Xmx512m", "-jar", str(jar)], input=payload, text=True, check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--mit", metavar="ZIP", help="Original neuroQWERTY.zip or - for stdin")
    source.add_argument("--tappy", metavar="ZIP", help="Original Archived-Data.zip or - for stdin")
    source.add_argument("--keyrecs", nargs=2, type=Path, metavar=("FIXED", "FREE"))
    parser.add_argument("--development", action="store_true", help="Use the KeyRecs development split")
    args = parser.parse_args()
    if args.keyrecs is None:
        if args.development:
            parser.error("--development requires --keyrecs")
        path, rows = (args.mit, mit_rows) if args.mit is not None else (args.tappy, tappy_rows)
        if path == "-":
            compare(args.jar, rows(sys.stdin.buffer))
        else:
            with open(path, "rb") as stream:
                compare(args.jar, rows(stream))
    else:
        from continuous_typing import read_timings
        with args.keyrecs[1].open("rb") as stream:
            compare(args.jar, keyrecs_rows(read_timings(args.keyrecs[0], stream), args.development))
