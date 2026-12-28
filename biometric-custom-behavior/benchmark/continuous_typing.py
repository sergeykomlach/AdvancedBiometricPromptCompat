"""Reproduce the offline continuous typing study. No network, text output or persisted samples."""
import argparse
import csv
import hashlib
import io
from pathlib import Path
import subprocess
import sys

import numpy as np

from evaluate import checked


def read_timings(fixed_path, source):
    # Use the same pseudonymous ordering as the earlier KeyRecs study, without retaining labels.
    fixed = checked(fixed_path, "d4943e94c6c05ec871bd1d1e9fb424ea36c9063058a36930e3700d0683bd89e9")
    rows = csv.reader(io.StringIO(fixed.decode("utf-8-sig")))
    next(rows)
    owners = {key: i for i, key in enumerate(sorted({row[0] for row in rows}))}
    raw = source.read(25_402_939)
    if hashlib.sha256(raw).hexdigest() != "e38362914461c73a7ae6f25ac59304801f1324363d00ca00e059ac36e922c196":
        raise ValueError("Unexpected KeyRecs free-text file")
    rows = csv.reader(io.TextIOWrapper(io.BytesIO(raw), encoding="utf-8-sig", newline=""))
    next(rows)
    timings = {}
    for row in rows:
        if len(row) != 10 or row[1] not in ("1", "2"):
            raise ValueError("Unexpected trial format")
        # Neither key column is used. The last row per session has no successor.
        try:
            hold = float(row[4])
        except ValueError:
            hold = np.nan
        try:
            interval = float(row[5])
        except ValueError:
            interval = np.nan
        timings.setdefault((owners[row[0]], int(row[1])), []).append((hold, interval))
    return {key: np.asarray(values) for key, values in timings.items()}


def windows(values):
    for start in range(0, len(values) - 49, 50):
        block = values[start:start + 50]
        if not np.isfinite(block[:, 0]).all() or not np.isfinite(block[:-1, 1]).all():
            continue
        down = np.rint(1000 * np.r_[0., np.cumsum(block[:-1, 1])]).astype(int)
        up = down + np.rint(1000 * block[:, 0]).astype(int)
        # Digraphs can appear in release order. Keep each hold with its own press.
        order = np.argsort(down, kind="stable")
        yield [*(down[order] - down.min()), *(up[order] - down.min())]


def study(jar, data, fit, within=False):
    if set(data) != {(i, s) for i in range(99) for s in (1, 2)} or sum(map(len, data.values())) != 562583:
        raise ValueError("Incomplete corpus")
    development = set(np.random.default_rng(57).permutation(99)[:49])
    lines = []
    skipped = 0
    for (owner, session), series in sorted(data.items()):
        if (owner in development) != fit or (within and session == 1):
            continue
        count = 0
        for row in windows(series):
            lines.append(" ".join(map(str, [owner, session, *row])))
            count += 1
        skipped += len(series) // 50 - count
    print("Input windows", len(lines), "missing timings", skipped, flush=True)
    option = "--fit" if fit else "--within" if within else "--compare"
    result = subprocess.run(["java", "-Xmx512m", "-jar", str(jar), option],
                            input="\n".join(lines) + "\n", text=True,
                            stdout=subprocess.PIPE if fit else None, check=True)
    if fit:
        verify_calibration(np.loadtxt(io.StringIO(result.stdout)))


def verify_calibration(rows):
    # Only development writers. Use the first six verification windows in each disjoint group of 12.
    references, probes, labels = [], [], []
    for owner in np.unique(rows[:, 0]):
        values = rows[rows[:, 0] == owner]
        first = values[values[:, 1] == 1, 2:]
        later = values[values[:, 1] == 2, 2:]
        if min(len(first), len(later)) >= 12:
            references.append(first[:12].mean(0))
            for offset in range(0, len(later) - 11, 12):
                labels.append(len(references) - 1)
                probes.append(later[offset:offset + 6])
    reference = np.asarray(references)
    blocks = np.asarray(probes)
    differences = reference[labels] - blocks.mean(axis=1)
    scale = np.std(differences, axis=0)
    covariance = np.cov((differences / scale).T) + 0.2 * np.eye(18)
    factor = np.linalg.cholesky(np.linalg.inv(covariance) / np.outer(scale, scale))
    file = (Path(__file__).resolve().parents[1] / "src/main/java/dev/skomlach/biometric/compat"
            / "engine/internal/behavior/ContinuousTypingProfile.kt")
    values = file.read_text(encoding="utf-8").split("val whitening = doubleArrayOf(")[1].split(")")[0]
    np.testing.assert_allclose(factor[np.tril_indices(18)], np.fromstring(values, sep=","), atol=1e-7)
    other = np.arange(len(reference))[:, None] != labels
    for count, cutoff in ((1, 7), (6, 4)):
        delta = reference[:, None, :] - blocks[:, :count].mean(axis=1)
        distance = np.square(delta @ factor).sum(axis=2)
        minimum = distance[other].min()
        if int(minimum) != cutoff:
            raise ValueError("Calibration cutoff changed")
        print("Windows", count, "minimum development impostor distance", round(minimum, 4))
    print("Calibration verified on", len(differences), "development differences")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("fixed", type=Path)
    parser.add_argument("free", nargs="?", type=Path, help="Read from standard input if omitted")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--fit", action="store_true", help="Verify calibration on the development subset only")
    mode.add_argument("--within", action="store_true", help="Reserve the initial windows of session 2 for enrollment")
    args = parser.parse_args()
    if args.free:
        with args.free.open("rb") as source:
            data = read_timings(args.fixed, source)
    else:
        data = read_timings(args.fixed, sys.stdin.buffer)
    study(args.jar, data, args.fit, args.within)
