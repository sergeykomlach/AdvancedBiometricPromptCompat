"""Replay public fixed-text timings through the production Kotlin feature extractor."""
import argparse
from collections import defaultdict
from pathlib import Path
import subprocess

from evaluate import checked, cmu_sessions, meu
from keyboard_study import keyrecs_sessions


def trials(name, path):
    groups = defaultdict(list)
    if name == "meu":
        for owner, _, times in meu(path):
            groups[owner].append(times)
        if len(groups) != 56 or any(len(rows) != 51 for rows in groups.values()):
            raise ValueError("Unexpected MEU coverage")
        for rows in groups.values():
            yield rows[:6], rows[6:]
        return

    load = cmu_sessions if name == "cmu" else keyrecs_sessions
    for owner, visit, repetition, times in sorted(load(path)):
        groups[owner].append((visit, repetition, times))
    if len(groups) != (51 if name == "cmu" else 99):
        raise ValueError("Unexpected owner count")
    for rows in groups.values():
        if name == "cmu":
            enrollment = [next(t for v, _, t in rows if v == session) for session in range(1, 7)]
            checks = [t for v, _, t in rows if v > 6]
        else:
            enrollment = [t for v, _, t in rows if v == 1][:6]
            checks = [t for v, _, t in rows if v == 2]
        if len(enrollment) != 6 or not checks:
            raise ValueError("Missing reference or probe")
        yield enrollment, checks


def touch_trials(path, seven_zip):
    # Teh et al. Short_DG100 contains DG50. Never pool the two archives.
    digest = "bf7362c462adf00a8ad7c596edd686656651b5ef3fc9ef5b88b6a700deba6239"
    checked(path, digest)
    result = subprocess.run([seven_zip, "x", "-so", "-r", str(path.resolve()), "*.csv"],
                            stdout=subprocess.PIPE, check=True, timeout=30)
    checked(path, digest)
    rows = result.stdout.decode("ascii").splitlines()
    if len(rows) != 5000:
        raise ValueError("Unexpected DG100 row count")
    for start in range(0, len(rows), 50):
        samples = []
        for visit in range(10):
            offset = start + visit * 5
            events = [line.split(",") for line in rows[offset:offset + 5]]
            if any(len(row) != 7 or int(row[0]) != visit or row[1] != row[3] or
                   row[1] != "5560E"[i] or int(row[2]) >= int(row[4]) for i, row in enumerate(events)):
                raise ValueError("Unexpected DG100 event")
            # Android clicks occur on release. Omit Enter and never pass digits or coordinates.
            samples.append([round((int(row[4]) - int(events[0][4])) / 1e6) for row in events[:4]])
        yield samples[:6], samples[6:]


def run(jar, name, path, seven_zip="7z"):
    # No characters or corpus identities in the protocol. Do not persist timing rows.
    lines = []
    population = touch_trials(path, seven_zip) if name == "touch" else trials(name, path)
    for identity, groups in enumerate(population):
        for group, samples in enumerate(groups):
            for times in samples:
                if len(times) != (4 if name == "touch" else 20):
                    raise ValueError("Incomplete sample")
                lines.append(" ".join(map(str, [identity, group, *times])))
    result = subprocess.run(["java", "-jar", str(jar), name], input="\n".join(lines) + "\n",
                            text=True, stdout=subprocess.PIPE, check=True, timeout=180)
    print(result.stdout, end="")


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    for arg in ("jar", "meu", "cmu", "keyrecs"):
        args.add_argument(arg, type=Path)
    args.add_argument("--touch", type=Path)
    args.add_argument("--seven-zip", default="7z")
    config = args.parse_args()
    for dataset in ("meu", "cmu", "keyrecs"):
        run(config.jar, dataset, getattr(config, dataset))
    if config.touch:
        run(config.jar, "touch", config.touch, config.seven_zip)
