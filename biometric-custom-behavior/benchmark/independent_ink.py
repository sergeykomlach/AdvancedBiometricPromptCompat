"""Offline paired evaluation of Kotlin handwriting signals and unmodified SigStat verifiers."""
import argparse
import hashlib
import io
import math
import subprocess
from collections import Counter, defaultdict
from pathlib import Path
from zipfile import ZipFile

from handwriting import PLUCOLL, plucoll, write_capture

ARCHIVES = {
    'plucoll-2001.tgz': PLUCOLL,
    'Task1.zip': '719761a64707c3d56188a3c01db18a9b8aeec0ee63fed36a961218637f1e93f5',
    'Task2.zip': '121c6c375c61de76348a598a3988122f61b65cea29d10d39a56394a00cbdf23f',
    'pendigits.zip': '1e02bea023613c2b11c9492f6f34caf975420455934f3527d270cee9a1f03b64',
}


def signature(raw, task, *, pressure=False, axes=False):
    if (pressure or axes) and task != 2:
        raise ValueError("Pen pressure requires SVC Task 2")
    lines = raw.splitlines()
    if int(lines[0]) != len(lines) - 1:
        raise ValueError("Unexpected SVC point count")
    points = []
    previous = None
    down = False
    stroke = -1
    for line in lines[1:]:
        values = list(map(int, line.split()))
        if len(values) != (4 if task == 1 else 7):
            raise ValueError("Unexpected SVC record")
        x, y, time, button = values[:4]
        if previous is not None and time < previous:
            return None
        previous = time
        if button not in range(6):
            raise ValueError("Unknown button state")
        if not button & 1:
            down = False
            continue
        if not down:
            stroke += 1
            down = True
        if not points:
            start = time
        capture = (x, y, time - start, stroke)
        if pressure or axes:
            if not 0 <= values[6] <= 1023:
                raise ValueError("Invalid pen pressure")
            capture += (values[6] / 1023.0,)
        if axes:
            azimuth, altitude = values[4:6]
            if not (0 <= azimuth <= 3600 and 0 <= altitude <= 900):
                raise ValueError("Invalid pen orientation")
            capture += (math.radians((900 - altitude) / 10),
                        math.radians(((azimuth + 1800) % 3600 - 1800) / 10))
        points.append(capture)
    return points or None


def svc(archive, task, *, pressure=False, axes=False, sample=False):
    for owner in range(1, 6 if sample else 41):
        for number in [1, 2, 3, 4, *range(11, 41)]:
            role = 'ref' if number <= 4 else 'probe' if number <= 20 else 'imitation'
            name = f'USER{owner}_{number}.txt' if sample else f'Task{task}/U{owner}S{number}.TXT'
            points = signature(archive.read(name), task, pressure=pressure, axes=axes)
            # Preserve failed slots, even when the first three could not enroll.
            yield owner, 0, role, points or []


def digit(raw):
    lines = raw.strip().splitlines()
    label, writer, order = map(int, lines[1].split()[1:])
    if not lines[1].startswith(b'.COMMENT ') or int(lines[0].split()[-1].strip(b'"')) != label:
        raise ValueError("Inconsistent digit metadata")
    if lines.count(b'.PEN_DOWN') != 1:
        return None
    if lines[2].strip() != b'.PEN_DOWN' or lines[-2:] != [b'.PEN_UP', b'.DT 100']:
        raise ValueError("Unexpected timing or stroke")
    points = []
    for i, line in enumerate(lines[3:-2]):
        x, y = map(int, line.split())
        points.append((x, y, 100 * i, 0))
    return writer, label, order, points


def digits(archive, partition, gzip):
    compressed = archive.read(f'pendigits-orig.{partition}.Z')
    raw = subprocess.run([gzip, '-dc'], input=compressed, capture_output=True, check=True).stdout
    groups = defaultdict(dict)
    segments = raw.split(b'.SEGMENT DIGIT')[1:]
    if len(segments) != {'tra': 7494, 'tes': 3498}[partition]:
        raise ValueError("Incomplete digit archive")
    for segment in segments:
        item = digit(segment)
        if item is None:
            continue
        owner, prompt, order, points = item
        if order in groups[owner, prompt]:
            raise ValueError("Repeated sample index")
        groups[owner, prompt][order] = points
    writers = sorted({owner for owner, _ in groups})
    if len(writers) != (30 if partition == 'tra' else 14):
        raise ValueError("Unexpected digit cohort")
    for owner in writers:
        for prompt in range(10):
            attempts = sorted(groups[owner, prompt].items())
            for slot in range(3):
                yield owner, prompt, 'ref', attempts[slot][1] if slot < len(attempts) else []
            for _, points in attempts[3:]:
                yield owner, prompt, 'probe', points


def compare(rows):
    delta = defaultdict(Counter)
    for profile, kind, before, after in rows:
        delta[profile][kind] += int(after) - int(before)
    return (sum(d['g'] > 0 for d in delta.values()), sum(d['g'] < 0 for d in delta.values()),
            sum(d['r'] > 0 for d in delta.values()), sum(d['f'] > 0 for d in delta.values()))


def audit(rows):
    better, worse, random, skilled = compare(rows)
    profiles = {row[0] for row in rows}
    required = 'rf' if any(row[1] == 'f' for row in rows) else 'r'
    covered = all({row[0] for row in rows if row[1] == kind} == profiles for kind in required)
    return better > 0 and covered and not (worse or random or skilled)


def genuine_ceiling(rows, scores):
    """Hindsight bound for one threshold subject to separate false budgets per profile and kind."""
    budgets = Counter()
    negatives = defaultdict(list)
    genuine = []
    for (profile, kind, before, _), score in zip(rows, scores, strict=True):
        if kind == 'g':
            genuine.append(score)
        else:
            budgets[profile, kind] += int(before)
            negatives[profile, kind].append(score)
    # With budget b we must reject the (b+1)th highest score and every tie.
    # A single threshold has to satisfy the most restrictive such observation.
    blocked = max((sorted(values, reverse=True)[budgets[key]]
                   for key, values in negatives.items() if budgets[key] < len(values)), default=-1.0)
    return sum(score > blocked for score in genuine)


def agreement(rows, scores):
    # Exploratory only. A native DTW confidence of 0.75 requires a mean
    # distance no greater than half the reference threshold.
    return [(profile, kind, old, adaptive or (dtw >= 0.75 and neighbor == 1.0))
            for (profile, kind, old, adaptive), (dtw, neighbor) in zip(rows, scores, strict=True)]


def check_reference(output, expected):
    scores = []
    for line, key in zip(output.splitlines(), expected, strict=True):
        owner, probe, dtw, neighbor = line.split()
        pair = float(dtw), float(neighbor)
        if (int(owner), int(probe)) != key or not all(0 <= score <= 1 for score in pair):
            raise ValueError("Invalid reference result")
        scores.append(pair)
    return scores


def kotlin(jar, captures):
    stream = io.StringIO()
    slots = defaultdict(list)
    for idx, (owner, prompt, role, points) in enumerate(captures):
        slots[prompt, owner, role].append(idx)
        write_capture(stream, owner, prompt, role, points)
    print('end', file=stream)
    run = subprocess.run(['java', '-Xmx1500m', '-cp', str(jar),
                          'dev.skomlach.biometric.compat.engine.internal.behavior.IndependentInkKt'],
                         input=stream.getvalue(), text=True, stdout=subprocess.PIPE, check=True)
    statuses = {}
    profile = None
    trials = defaultdict(list)
    lines = run.stdout.splitlines()
    if not lines or lines[-1] != 'end':
        raise ValueError("Incomplete Kotlin report")
    for line in lines[:-1]:
        tag, *fields = line.split()
        if tag in ('profile', 'skip'):
            prompt, owner, requested = fields
            profile = int(prompt), int(owner)
            if profile in statuses or requested not in ('true', 'false'):
                raise ValueError("Invalid profile header")
            statuses[profile] = tag, requested == 'true'
        else:
            actor, index, before, after = map(int, fields)
            if (profile is None or statuses[profile][0] != 'profile' or index < 0 or
                    before not in (0, 1) or after not in (0, 1)):
                raise ValueError("Invalid Kotlin decision")
            role = 'imitation' if tag == 'f' else 'probe'
            identity = slots[profile[0], actor, role][index]
            if tag not in ('g', 'r', 'f') or ((actor == profile[1]) != (tag != 'r')):
                raise ValueError("Mismatched trial")
            trials[profile].append((identity, tag, before, after))
    if set(statuses) != {(prompt, owner) for prompt, owner, role in slots if role == 'ref'}:
        raise ValueError("Unreported enrollment")
    print('profiles', len(statuses), 'enrolled', sum(t == 'profile' and not r for t, r in statuses.values()),
          'requested', sum(r for _, r in statuses.values()),
          'recovered', sum(t == 'profile' and r for t, r in statuses.values()))
    return slots, statuses, trials


def reference(dll, captures, slots, statuses, trials):
    # Give both classifiers the very same three samples. A recovered profile
    # costs four captures and is outside the equal-budget comparison.
    requests, expected, mapping = [], [], {}
    for profile, rows in trials.items():
        if statuses[profile][1]:
            continue
        ids = slots[*profile, 'ref'][:3] + [row[0] for row in rows]
        request = [mapping.setdefault(i, len(mapping)) for i in ids]
        requests.append(request)
        expected.extend((request[0], i) for i in request[3:])
    stream = io.StringIO()
    print(len(mapping), file=stream)
    for idx in mapping:
        print(*(v for point in captures[idx][3] for v in point[:3]), file=stream)
    for request in requests:
        print(*request, file=stream)
    run = subprocess.run(['dotnet', str(dll)], input=stream.getvalue(), text=True,
                         stdout=subprocess.PIPE, check=True)
    return check_reference(run.stdout, expected)


def report(name, rows):
    result = []
    for key in ('g', 'r', 'f'):
        column = [after for _, kind, _, after in rows if kind == key]
        result.append(f'{key} {sum(column)}/{len(column)}')
    print(name, *result, 'profiles (+g,-g,+r,+f)', compare(rows), flush=True)


def paired_subset(captures, statuses, trials):
    # Preserve all genuine and imitation attempts. Use one other writer
    # per profile, cycling by writer ID without inspecting any decisions.
    result = {}
    for profile, attempts in trials.items():
        if statuses[profile][1]:
            continue
        actors = {captures[i][0] for i, kind, *_ in attempts if kind == 'r'}
        other = min(actors, key=lambda a: (a <= profile[1], a)) if actors else None
        result[profile] = [row for row in attempts if row[1] != 'r' or captures[row[0]][0] == other]
    return result


def load_captures(archive_path, partition, gzip, study='fixed-development', *, sessions=False, pressure=False):
    filename = archive_path.name
    if pressure and filename != 'Task2.zip':
        raise ValueError('Pressure study requires Task2.zip')
    with archive_path.open('rb') as stream:
        if hashlib.file_digest(stream, 'sha256').hexdigest() != ARCHIVES.get(filename):
            raise ValueError("Unknown archive or digest")
        if filename == 'plucoll-2001.tgz':
            return list(plucoll(archive_path, study=study, sessions=sessions))
        stream.seek(0)
        with ZipFile(stream) as archive:
            return list(digits(archive, partition, gzip) if filename == 'pendigits.zip'
                        else svc(archive, int(filename[4]), pressure=pressure))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('dll', type=Path)
    parser.add_argument('archive', type=Path)
    parser.add_argument('--partition', choices=['tra', 'tes'], default='tes')
    parser.add_argument('--gzip', default='gzip')
    parser.add_argument('--kumar', type=Path, help='Include the original Python verifier on a paired subset')
    args = parser.parse_args()
    filename = args.archive.name
    captures = load_captures(args.archive, args.partition, args.gzip)
    slots, statuses, trials = kotlin(args.jar, captures)
    rows = []
    extra = []
    for profile, attempts in trials.items():
        target = extra if statuses[profile][1] else rows
        target.extend((profile, kind, before, after) for _, kind, before, after in attempts)
    required = 'grf' if filename.startswith('Task') else 'gr'
    if not all(any(r[1] == k for r in rows) for k in required):
        raise ValueError("Missing trials")
    report("Existing", [(p, k, a, a) for p, k, a, _ in rows])
    report("Adaptive", rows)
    report("Recovered", extra)
    if args.kumar:
        from kumar_reference import evaluate
        trials = paired_subset(captures, statuses, trials)
        subset = [(p, k, a, d) for p, attempts in trials.items() for _, k, a, d in attempts]
        votes = evaluate(args.kumar, captures, slots, trials)
        print("Paired subset", flush=True)
        report("Existing", [(p, k, a, a) for p, k, a, _ in subset])
        report("Adaptive", subset)
        report("Kumar", [(p, k, a, v) for (p, k, a, _), v in zip(subset, votes, strict=True)])
    else:
        subset = rows
    scores = reference(args.dll, captures, slots, statuses, trials)
    for method, values in zip(('DTW', 'OC-JKNN'), zip(*scores, strict=True), strict=True):
        report(method, [(p, k, a, s >= 0.5) for (p, k, a, _), s in zip(subset, values, strict=True)])
        if not args.kumar:
            print(method, "genuine ceiling at per-profile false budgets", genuine_ceiling(rows, values))
    if not args.kumar:
        combined = agreement(rows, scores)
        report("Exploratory agreement", combined)
        print("Agreement meets criterion", audit(combined))
    if any(compare(rows)[1:]) or any(compare(extra)[2:]):
        raise SystemExit("Regression in at least one profile")
    print("Adaptive improvement" if audit(rows) else "No paired improvement")


if __name__ == '__main__':
    main()
