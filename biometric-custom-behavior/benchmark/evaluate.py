"""Feed fixed public research corpora to Benchmark.kt. No network, Android runtime or data export."""
import argparse
import csv
import hashlib
import io
import subprocess
import xml.etree.ElementTree as ET
from itertools import accumulate
from pathlib import Path
from zipfile import ZipFile


def checked(path, digest):
    if path.stat().st_size > 10_000_000:
        raise ValueError("Unexpected file size")
    data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError("Unexpected corpus version")
    return data


def keystrokes(holds, intervals, indices):
    down = list(accumulate(intervals, initial=0))
    return [round(down[i]) for i in indices] + [round(down[i] + holds[i]) for i in indices]


def cmu_sessions(path):
    data = checked(path, "b11d23538b1865fa6ecf4e8b78567caa312e9c1027604bb022fcc6ad7eaa7a33")
    rows = csv.reader(io.StringIO(data.decode("ascii")))
    next(rows)
    for subject, session, repetition, *features in rows:
        values = [float(x) * 1000 for x in features]
        yield int(subject[1:]), int(session), int(repetition), keystrokes(
            values[::3], values[1::3], range(10))


def cmu(path, start=1, adaptive=False, extended=False):
    if adaptive and extended:
        raise ValueError("Choose one enrollment policy")
    reserve = 6 if extended else 4 if adaptive else 3
    if not 1 <= start <= 51 - reserve:
        raise ValueError("All enrollment attempts must fit in session 1")
    for subject, session, repetition, times in cmu_sessions(path):
        # Never reuse the enrollment session for verification, including practice comparisons.
        if session == 1 and not start <= repetition < start + reserve:
            continue
        yield subject, "reference" if session == 1 else "genuine", times


def meu(path):
    data = checked(path, "27bb82954ce4bfa304d02c3ccd7aee4126dbfe463df7fd22b2d018567377bc5d")
    with ZipFile(io.BytesIO(data)) as archive:
        workbook = archive.read(archive.namelist()[0])
    with ZipFile(io.BytesIO(workbook)) as book:
        sheet = ET.fromstring(book.read("xl/worksheets/sheet1.xml"))
    counts = {}
    for row in sheet.findall(".//{*}row")[4:]:
        cells = row.findall("{*}c")
        if len(cells) != 72:  # separator rows
            continue
        subject, *features = [int(cell.findtext("{*}v")) for cell in cells[:28]]
        counts[subject] = counts.get(subject, 0) + 1
        # Reconstruct the complete time axis before dropping Shift, Caps and Enter.
        yield subject, "reference" if counts[subject] <= 3 else "genuine", keystrokes(
            features[:14], features[14:], (0, 1, 2, 3, 5, 8, 9, 10, 11, 12))


def signeeg(path):
    with ZipFile(path) as archive:
        entries = sorted((e for e in archive.infolist() if e.filename.endswith(".csv")
                          and len(e.filename.split("/")) == 4), key=lambda e: e.filename)
        if len(entries) != 2047 or any(e.file_size > 500_000 or e.compress_size > 500_000 for e in entries):
            raise ValueError("Expected the SignEEG v1.0 signature files")
        digest = hashlib.sha256()
        for entry in entries:
            digest.update(entry.filename.encode())
            digest.update(hashlib.sha256(archive.read(entry)).digest())
        if digest.hexdigest() != "dbb744ba658f0958e4eabff0154eae3bbfe67fc58a300a135f588a821cf0bb1f":
            raise ValueError("Unexpected signature corpus version")
        ordered = sorted(entries, key=lambda e: int(Path(e.filename).stem.split("_")[-1]))
        owners = {}
        for entry in ordered:
            _, owner, kind, name = entry.filename.split("/")
            if kind not in ("Genuine", "Forged") or not name.startswith(f"{owner}_{kind}_"):
                raise ValueError("Unexpected signature label")
            owners.setdefault(owner, len(owners))
        seen = set()
        counts = {}
        for entry in ordered:
            _, owner, kind, _ = entry.filename.split("/")
            subject = owners[owner]
            points = []
            start = None
            for line in archive.read(entry).splitlines()[2:]:
                if not line.strip():
                    continue
                _, stroke, button, x, y, t, pressure, _, _ = line.split(b",")
                if int(button) == 0:  # pen in the air
                    continue
                if start is None:
                    start = int(t)
                points.extend((int(x) / 10, int(y) / 10, int(t) - start,
                               int(pressure) / 32767, int(stroke.split()[0])))
            # Some repetitions are identical, including across the enrollment boundary.
            key = hashlib.sha256(repr(points).encode("ascii")).digest()
            if key in seen:
                continue
            seen.add(key)
            if kind == "Genuine":
                counts[subject] = counts.get(subject, 0) + 1
                role = "reference" if counts[subject] <= 3 else "genuine"
            else:
                signer = Path(entry.filename).stem.split("_")[2]
                role = f"imitation:{owners.get(signer, -1)}"
            yield subject, role, points
        if len(seen) != 2027:
            raise ValueError("Unexpected number of distinct signatures")


def corpus(dataset):
    return {"cmu": ("HARDWARE", cmu), "meu": ("KEYS", meu), "signeeg": ("STYLUS", signeeg)}[dataset]


def write_samples(stream, read, path):
    with stream:
        for subject, role, fields in read(path):
            print(subject, role, *fields, file=stream)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("dataset", choices=("cmu", "meu", "signeeg"))
    parser.add_argument("file", type=Path)
    parser.add_argument("--all-pairs", action="store_true",
                        help="Use rolling enrollment and every eligible cross-writer trial")
    parser.add_argument("--cmu-start", type=int, choices=range(1, 49), metavar="1..48",
                        help="First of three consecutive CMU enrollment attempts in session 1")
    practice = parser.add_mutually_exclusive_group()
    practice.add_argument("--adaptive", action="store_true", help="Reserve a fourth CMU enrollment attempt")
    practice.add_argument("--extended", action="store_true", help="Reserve up to six CMU enrollment attempts")
    parser.add_argument("--check-owners", action="store_true", help="Compare each CMU owner to pinned limits")
    args = parser.parse_args()
    source, read = corpus(args.dataset)
    if args.cmu_start is not None or args.adaptive or args.extended:
        if args.dataset != "cmu":
            parser.error("Practice options require the CMU corpus")
        start = args.cmu_start or 1
        if args.adaptive and start > 47:
            parser.error("The fourth reference must be in session 1")
        if args.extended and start > 45:
            parser.error("All six references must be in session 1")
        read = lambda path: cmu(path, start, args.adaptive, args.extended)
    command = ["java", "-Xmx1g", "-jar", str(args.jar), source]
    if args.check_owners:
        if args.dataset != "cmu" or not args.all_pairs or args.cmu_start not in (None, 1):
            parser.error("Owner limits require CMU --all-pairs starting at attempt 1")
        command.append("--check-owners")
    if args.adaptive:
        command.append("--adaptive")
    if args.extended:
        command.append("--extended")
    if args.all_pairs:
        command.append("--all-pairs")
    with subprocess.Popen(command,
                          text=True, stdin=subprocess.PIPE) as process:
        write_samples(process.stdin, read, args.file)
    if process.returncode:
        raise SystemExit(process.returncode)


if __name__ == "__main__":
    main()
