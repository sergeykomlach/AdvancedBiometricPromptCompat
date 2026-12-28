"""Stream pinned public pen traces to the local Kotlin matcher. No extraction or network."""
import argparse
import hashlib
import re
import subprocess
import tarfile
from datetime import datetime
from pathlib import Path
from zipfile import ZipFile

from evaluate import signeeg

PLUCOLL = "a8c1e741f96de79ed8a700c92a200ffb4ee00a3c5bb82b0c8668ace0e8f67f0e"
MOBISIG = "1596c210a25bd75e2987ebee5dbab6e6c86a95f6e9066c723f659b931542655b"


def words(stream):
    """UNIPEN 100 Hz, 50 units/mm. Keep air time, discard air position."""
    records = {}
    day = None
    hz = None
    word = None
    down = False
    for line in stream:
        if line.startswith(b'.DATE '):
            day = datetime.strptime(b' '.join(line.split()[1:]).decode('ascii'), '%m %d %y').date()
        elif line.startswith(b'.POINTS_PER_SECOND '):
            hz = int(line.split()[-1])
        elif line.startswith(b'.SEGMENT WORD '):
            word = line.split()[-1].strip(b'"')
            if word in records:
                raise ValueError("Duplicate word")
            records[word] = []
            time, stroke, down = 0, -1, False
        elif word is not None and line.startswith(b'.PEN_'):
            down = line.startswith(b'.PEN_DOWN')
            if down:
                stroke += 1
        elif word is not None and not line.startswith(b'.') and line.strip():
            if down:
                x, y = map(int, line.split())
                records[word].append((x / 10, y / 10, time, stroke))
            time += 10
    if hz != 100 or day is None:
        raise ValueError("Expected dated 100 Hz capture")
    return day, records


def prompt_split(vocabulary, n, holdout):
    fixed = vocabulary[::21]
    other = [item for item in vocabulary if item not in fixed]
    if holdout:
        fixed = other[180::2]
    if n <= 3:
        start = 12 * (n - 1)
        return fixed + other[start:start + 12]
    size = 24 if holdout else 48
    start = (132 if holdout else 36) + size * (n - 5)
    return fixed + other[start:start + size]


def comparison_prompts(vocabulary, n):
    first = prompt_split(vocabulary, n, False)
    second = prompt_split(vocabulary, n, True)
    # The other ten words in the tail were never in either fixed or continuous trials.
    fixed = first[:10] + second[:10] + vocabulary[191::2]
    return fixed, first[10:] + (second[10:] if n > 3 else [])


def fixed_prompts(vocabulary, study):
    previous, _ = comparison_prompts(vocabulary, 1)
    if study == 'fixed-development':
        return previous
    return [item for item in vocabulary if item not in previous]


def extra_available(sets, last, later):
    return 4 in sets and last <= sets[4][0] < min(sets[i][0] for i in later)


def additional_references(sets):
    # Reserve writers excluded by the original 1,2,3 protocol. Never backfill from 5 or 6.
    early = [i for i in (1, 2) if i in sets]
    late = [i for i in (3, 4) if i in sets]
    refs = early + late
    if len(refs) != 3 or 4 not in refs:
        return []
    first = {sets[i][0] for i in early}
    second = {sets[i][0] for i in late}
    if len(first) != 1 or len(second) != 1 or max(first) >= min(second):
        return []
    return refs if any(i in sets and sets[i][0] > max(second) for i in (5, 6)) else []


def plucoll(path, holdout=False, study=None, *, sessions=False):
    # Use the same prompt positions for everyone. Never use test.dat (can repeat a set).
    groups = {}
    vocabulary = None
    fixed_only = study in ('fixed-development', 'fixed', 'additional')
    with tarfile.open(path, 'r|gz') as archive:
        for member in archive:
            match = re.fullmatch(r'(?:\./)?plucoll/([^/]+)/set([1-6])\.dat', member.name)
            if not match or not member.isfile():
                continue
            n = int(match[2])
            if n == 4 and not fixed_only:
                continue
            if member.size > 8_000_000:
                raise ValueError("Oversized set")
            day, records = words(archive.extractfile(member))
            if len(records) != 210:
                continue
            if vocabulary is None:
                vocabulary = sorted(records)
            if sorted(records) != vocabulary:
                raise ValueError("Unexpected prompt vocabulary")
            owner = groups.setdefault(match[1], {})
            if study == 'additional':
                prompts = vocabulary
            elif fixed_only:
                prompts = fixed_prompts(vocabulary, study)
            elif study:
                fixed, continuous = comparison_prompts(vocabulary, n)
                prompts = (fixed if study == 'parity' else []) + continuous
            else:
                prompts = prompt_split(vocabulary, n, holdout)
            owner[n] = day, [records[item] for item in prompts]
    enrolled = 0
    for owner, sets in enumerate(groups.values()):
        references = additional_references(sets) if study == 'additional' else [1, 2, 3]
        if not references or not set(references) <= sets.keys():
            continue
        last = max(sets[i][0] for i in references)
        later = [i for i in (5, 6) if i in sets and sets[i][0] > last]
        if not later:
            continue
        if study == 'development' and enrolled >= 12:
            break
        enrolled += 1
        if fixed_only and 4 not in references and extra_available(sets, last, later):
            references.append(4)
        if sessions:
            if not fixed_only or sorted({sets[i][0] for i in references}) != [sets[references[0]][0], last]:
                raise ValueError("Expected two enrollment days")
            if any((i <= 2) == (sets[i][0] == last) for i in references):
                raise ValueError("Unexpected session order")
        fixed_count = len(sets[references[0]][1]) if fixed_only else {None: 10, 'parity': 30, 'development': 0}[study]
        for i in references + later:
            role = 'ref' if i in references else 'probe'
            if sessions and role == 'ref' and sets[i][0] == last:
                role = 'later'
            for index, points in enumerate(sets[i][1]):
                yield owner, index if index < fixed_count else -1, role, points


def mobile_points(rows):
    points = []
    stroke = 0
    for line in rows:
        x, y, time, pressure, size = line.split(b',')[:5]
        if not points:
            start = int(time)
        elapsed = int(time) - start
        if points:
            gap = elapsed - points[-1][2]
            if gap < 0:
                raise ValueError("Clock regression")
            if gap > 100:
                stroke += 1
        points.append((float(x), float(y), elapsed, stroke, float(pressure), float(size)))
    return points


def mobile(path, *, early=False):
    def select(order, forged):
        if forged:
            return 'imitation'
        if order <= 6:
            return 'ref'
        return 'probe' if (order <= 15) == early else None
    yield from mobile_records(path, select)


def mobile_records(path, select, *, group_imitations=False, decode=mobile_points):
    with ZipFile(path) as archive:
        for name in sorted(archive.namelist(), key=lambda s: s.rsplit('_', 1)[-1].zfill(10)):
            m = re.fullmatch(r'USER(\d+)/SIGN_(GEN|FOR)_USER(\d+)_USER(\d+)_(\d+)\.csv', name, re.I)
            if not m:
                continue
            if m[1] != m[3] or (m[3] == m[4]) != (m[2] == 'GEN'):
                raise ValueError("Invalid signature label")
            order, forged = int(m[5]), m[2] == 'FOR'
            role = select(order, forged)
            if role is None:
                continue
            group = imitation_group(int(m[4]), order) if group_imitations and forged else 0
            yield int(m[1]), group, role, decode(archive.read(name).splitlines()[1:])


def imitation_group(actor, order):
    if actor < 0 or not 1 <= order <= 20:
        raise ValueError('Invalid MOBISIG actor or visit')
    return 1 + 2 * actor + (order - 1) // 10


def stylus(path):
    count = {}
    for owner, kind, row in signeeg(path):
        role = 'imitation'
        if not kind.startswith('imitation'):
            count[owner] = count.get(owner, 0) + 1
            role = 'ref' if count[owner] <= 6 else 'probe'
        yield owner, 0, role, [(x, y, t, s, p) for x, y, t, p, s in zip(*[iter(row)] * 5)]


def write_capture(stream, owner, prompt, role, points):
    print(owner, prompt, role, len(points[0]) if points else 4,
          *(item for point in points for item in point), file=stream)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('dataset', choices=('plucoll', 'mobisig', 'signeeg'))
    parser.add_argument('file', type=Path)
    protocol = parser.add_mutually_exclusive_group()
    protocol.add_argument('--holdout', action='store_true', help='Use reserved PluColl prompts')
    protocol.add_argument('--study', choices=('development', 'parity', 'fixed-development', 'fixed'))
    args = parser.parse_args()
    if (args.holdout or args.study) and args.dataset != 'plucoll':
        parser.error("Additional protocols are available only for PluColl")
    if args.dataset != 'signeeg':
        with args.file.open('rb') as stream:
            if hashlib.file_digest(stream, 'sha256').hexdigest() != dict(plucoll=PLUCOLL, mobisig=MOBISIG)[args.dataset]:
                raise ValueError("Unexpected corpus version")
    reader = dict(plucoll=plucoll, mobisig=mobile, signeeg=stylus)[args.dataset]
    entry = 'HandwritingParityKt' if args.study else 'HandwritingStudyKt'
    if args.study in ('fixed-development', 'fixed'):
        entry = 'FixedWordStudyKt'
    command = ['java', '-Xmx1500m', '-cp', str(args.jar),
               'dev.skomlach.biometric.compat.engine.internal.behavior.' + entry, args.study or args.dataset]
    with subprocess.Popen(command, text=True, stdin=subprocess.PIPE) as proc:
        with proc.stdin as stream:
            samples = plucoll(args.file, args.holdout, args.study) if args.dataset == 'plucoll' else reader(args.file)
            for sample in samples:
                write_capture(stream, *sample)
            print('end', file=stream)
    if proc.returncode:
        raise SystemExit(proc.returncode)


if __name__ == '__main__':
    main()
