"""Paired offline keyboard studies. Print aggregates only, never per-person timings or IDs."""
import argparse
import csv
import io
import subprocess
from pathlib import Path

from evaluate import checked, cmu_sessions, keystrokes


def keyrecs_sessions(path):
    data = checked(path, "d4943e94c6c05ec871bd1d1e9fb424ea36c9063058a36930e3700d0683bd89e9")
    rows = csv.reader(io.StringIO(data.decode("utf-8-sig")))
    expected = ["participant", "session", "repetition"] + ["DU", "DD", "DU", "UD", "UU"] * 9
    if [name.partition(".")[0] for name in next(rows)] != expected + ["DU", "total time"]:
        raise ValueError("Unexpected fixed-text columns")
    for owner, session, repetition, *features in rows:
        # Single-key DU and successive press DD in seconds. Skip pair DU, UD, UU and total.
        times = [float(x) * 1000 for x in features[:-1]]
        yield owner, int(session), int(repetition), keystrokes(times[::5], times[1::5], range(10))


def encode(rows):
    owners = {}
    previous = None
    lines = []
    for owner, session, repetition, times in sorted(rows):
        key = owner, session, repetition
        if key == previous:
            raise ValueError("Duplicate trial")
        previous = key
        lines.append(" ".join(map(str, [owners.setdefault(owner, len(owners)), session, *times])))
    return "\n".join(lines) + "\n"


def run(jar, dataset, data):
    result = subprocess.run(["java", "-Xmx1g", "-jar", str(jar), "HARDWARE", "--study-" + dataset],
                            input=data, text=True, stdout=subprocess.PIPE, check=True)
    return parse_report(result.stdout, dataset)


def parse_report(report, dataset, *, extended=False):
    cmu = dataset == "cmu"
    expected = ["first", "across", "later", "stable"] if cmu and not extended else ["extended"]
    owners = set(map(str, range(51 if cmu else 99)))
    trials = {name: {} for name in expected}
    skipped, errors = {}, {}
    screening = None
    for line in report.splitlines():
        kind, *fields = line.split()
        if kind == "trial":
            owner, name, count, genuine, random = fields
            if owner in trials[name]:
                raise ValueError("Duplicate owner result")
            trials[name][owner] = (int(count), int(genuine), int(random))
        elif kind == "skip":
            owner, mask = fields
            if (owner not in owners or owner in skipped or len(mask) != len(expected)
                    or "0" not in mask or set(mask) - set("01")):
                raise ValueError("Invalid enrollment record")
            skipped[owner] = mask
        elif kind == "errors":
            name, genuine_errors, random_errors = fields
            if name in errors:
                raise ValueError("Duplicate diagnostic")
            errors[name] = (genuine_errors, random_errors)
        elif kind == "screening" and screening is None:
            screening, = fields
        else:
            raise ValueError("Unexpected study output")
    held_out = (17850 if extended else 12750) if cmu else 9894
    if not screening or len(screening) != held_out or set(screening) - set("01"):
        raise ValueError("Invalid screening population")
    paired = owners - skipped.keys()
    total = screening.count("1")
    if not paired or errors.keys() != trials.keys() or any(t.keys() != paired for t in trials.values()):
        raise ValueError("Incomplete study")
    for values in trials.values():
        for count, genuine, random in values.values():
            if not (0 < count < total and 0 <= genuine <= count and 0 <= random <= total - count):
                raise ValueError("Invalid trial counts")
    return screening, skipped, trials, errors


def compare(label, before, after):
    if before.keys() != after.keys() or any(before[i][0] != after[i][0] for i in before):
        raise ValueError("Mismatched owners or probes")
    gains = [after[i][1] - before[i][1] for i in before]
    added = [after[i][2] - before[i][2] for i in before]
    print(label, "owners with lower/higher FRR", sum(g > 0 for g in gains), sum(g < 0 for g in gains),
          "lower/higher FAR", sum(a < 0 for a in added), sum(a > 0 for a in added))
    return min(gains) >= 0 and max(added) <= 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("dataset", choices=("cmu", "keyrecs"))
    parser.add_argument("file", type=Path)
    parser.add_argument("--baseline", type=Path, help="Previous matcher with the same study harness")
    args = parser.parse_args()
    cmu = args.dataset == "cmu"
    data = encode((cmu_sessions if cmu else keyrecs_sessions)(args.file))
    screening, skipped, trials, errors = run(args.jar, args.dataset, data)
    total = screening.count("1")
    baseline = None
    if args.baseline:
        previous, excluded, baseline, _ = run(args.baseline, args.dataset, data)
        if previous != screening or excluded != skipped:
            raise ValueError("Study populations changed")
    print("Held out, usable", len(screening), total, "owners outside paired set", len(skipped))
    print("Mean absolute log errors on false rejects and accepts (hold shift, gap shift, hold shape, gap shape)")
    passed = True
    for index, (name, values) in enumerate(trials.items()):
        n, genuine, random = map(sum, zip(*values.values()))
        other = len(values) * total - n
        failed = sum(mask[index] == "0" for mask in skipped.values())
        print(f"{name} failed enrollments {failed}, paired {len(values)}, "
              f"FRR {n - genuine}/{n} ({1 - genuine/n:.3%}), FAR {random}/{other} ({random/other:.4%})")
        print("Errors", *errors[name])
        if baseline is not None:
            passed &= compare(name + " vs baseline", baseline[name], values)
        if cmu and name != "first":
            compare(name + " vs first", trials["first"], values)
    if not passed:
        raise SystemExit("Per-owner matcher regression")


if __name__ == "__main__":
    main()
