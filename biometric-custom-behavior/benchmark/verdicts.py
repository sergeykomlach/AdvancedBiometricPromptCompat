"""Paired offline evaluation. No recording, identifier or per-person score is written to disk."""
import argparse
import csv
from collections import Counter, defaultdict
import hashlib
import io
import math
from pathlib import Path
import subprocess

import numpy as np

from continuous_typing import read_timings, windows
from evaluate import cmu_sessions
from handwriting import MOBISIG, mobile, stylus, write_capture
from independent_ink import load_captures
from keyboard_study import keyrecs_sessions
from kvc_typing import metrics


def roc(genuine, other):
    if not len(genuine) or not len(other):
        return None
    scores = np.concatenate((genuine, other))
    auc, eer, _ = metrics(np.arange(len(scores)) < len(genuine), scores)
    return float(eer), float(auc)


class Comparison:
    """One record contains both outcomes for the identical claimed profile and probe."""
    def __init__(self, require_imitations=False):
        self.require_imitations = require_imitations
        self.rows = defaultdict(list)
        self.invalid = Counter()
        self.new = Counter()
        self.delta = Counter()
        self.lost = 0

    def add(self, owner, kind, old, verdict, before, after):
        if kind not in ('g', 'r', 'i') or verdict not in ('M', 'R', 'U', 'X'):
            raise ValueError('Unexpected outcome')
        if verdict == 'X':
            if old:
                raise ValueError('Cannot exclude an accepted trial')
            self.invalid[kind] += 1
            return
        if not all(map(math.isfinite, (before, after))):
            raise ValueError('Non-finite score')
        match = verdict == 'M'
        self.new[kind] += int(match and not old)
        self.rows[kind].append((old, match, verdict == 'U', before, after))
        self.delta[owner, kind] += int(match) - int(old)
        self.lost += int(kind == 'g' and old and not match)

    def worse(self, kind):
        return sum(change > 0 for (_, attack), change in self.delta.items() if attack == kind)

    def counts(self, kind):
        rows = self.rows[kind]
        old, new = (sum(row[i] for row in rows) for i in (0, 1))
        if kind == 'g':
            old, new = len(rows) - old, len(rows) - new
        return len(rows), old, new, sum(row[2] for row in rows)

    def passes(self, enrolled=None):
        owners = set(enrolled) if enrolled is not None else {owner for owner, _ in self.delta}
        attacks = ('r', 'i') if self.require_imitations or self.rows['i'] or self.invalid['i'] else ('r',)
        if not owners or any((owner, kind) not in self.delta for owner in owners for kind in attacks):
            return False
        _, old, new, _ = self.counts('g')
        return bool(old and self.rows['r'] and 5 * new <= 4 * old and not self.lost
                    and not self.new['r'] and not self.new['i'])

    def report(self, enrolled, *, scores=True):
        for kind in ('g', 'r', 'i'):
            if not self.rows[kind] and not self.invalid[kind]:
                continue
            n, old, new, uncertain = self.counts(kind)
            print(kind, 'eligible/errors-before/after/uncertain', n, old, new, uncertain,
                  'invalid', self.invalid[kind], 'coverage', round(1 - uncertain / n, 5) if n else '-')
            if kind != 'g':
                print('higher FAR', self.worse(kind), 'new matches', self.new[kind])
                if scores:
                    rates = [roc([t[i] for t in self.rows['g']], [t[i] for t in self.rows[kind]]) for i in (3, 4)]
                    print('EER/AUC', *rates)
        print('lost genuine', self.lost, 'improved profiles', self.worse('g'), 'gate', self.passes(enrolled))


def combine(rows):
    """Synthetic repeated-phrase proxy. No pauses between recorded attempts are available."""
    if len(rows) != 3 or any(len(x) != 20 for x in rows):
        raise ValueError('Expected three ten-key recordings')
    down, up = [], []
    for times in rows:
        offset = max(up, default=0)
        down.extend(t + offset for t in times[:10])
        up.extend(t + offset for t in times[10:])
    return down + up


def phrases(stream, rows):
    sessions = defaultdict(dict)
    for writer, session, repetition, row in rows:
        group = sessions[writer, session]
        if repetition in group:
            raise ValueError('Duplicate sample')
        group[repetition] = row
    owners = {}
    for (writer, session), group in sorted(sessions.items()):
        owner = owners.setdefault(writer, len(owners))
        rows = [value for _, value in sorted(group.items())]
        if session == 1:
            rows = rows[:9]
        for i in range(0, len(rows) - 2, 3):
            print(owner, 'ref' if session == 1 else 'probe', *combine(rows[i:i + 3]), file=stream)


def touch_attempt(phrase, events):
    keys = []
    for event in sorted(events, key=lambda e: int(e['pressTime'])):
        kind = event['keyType']
        if kind == 'KeyTypes.backSpace' and keys:
            keys.pop()
        elif kind in ('KeyTypes.spaceKey', 'KeyTypes.textKey'):
            char = ' ' if kind == 'KeyTypes.spaceKey' else event['keyText']
            keys.append((char, int(event['pressTime']), int(event['releaseTime'])))
    if len(keys) != len(phrase) or ''.join(k[0] for k in keys) != phrase:
        return None
    if (any(up <= down for _, down, up in keys) or
            any(a[2] > b[2] for a, b in zip(keys, keys[1:])) or
            keys[-1][2] - keys[0][1] > 30000):
        return None
    return [k[i] - keys[0][1] for i in (1, 2) for k in keys]


def bahri(stream, path):
    with path.open('rb') as source:
        if hashlib.file_digest(source, 'sha256').hexdigest() != (
                '6c049276fed0f06f1f1fec51f3fdc8b0467fff7f9833f154bbf07a1f92a647f4'):
            raise ValueError('Unexpected BahriApp release')
        source.seek(0)
        groups = defaultdict(list)
        for row in csv.DictReader(io.TextIOWrapper(source, encoding='utf-8-sig')):
            if len(row['Sentence']) == 25:
                groups[int(row['id']), int(row['sessionId'])].append(row)
    if len({row['Sentence'] for group in groups.values() for row in group}) != 1:
        raise ValueError('Different public prompts')
    owners = {}
    count = Counter()
    for (writer, _), group in sorted(groups.items()):
        owner = owners.setdefault(writer, len(owners))
        times = touch_attempt(group[0]['Sentence'], group)
        if times is not None:
            count[owner] += 1
            print(owner, 'ref' if count[owner] <= 3 else 'probe', *times, file=stream)
    print('touch owners/raw/valid/with probes', len(owners), len(groups), sum(count.values()),
          sum(n > 3 for n in count.values()))


def typing_windows(stream, fixed, free, development=False):
    if free.suffix == '.npz':
        with free.open('rb') as source:
            if hashlib.file_digest(source, 'sha256').hexdigest() != (
                    '9b2545565f2eae0feddd68bc6938366f2cb8f2c67c5697b59c29feaad729632c'):
                raise ValueError('Unexpected cache')
        with np.load(free, allow_pickle=False) as cache:
            data = {(i, s): cache[f'{i}_{s}'][:, :2] for i in range(99) for s in (1, 2)}
    else:
        with free.open('rb') as source:
            data = read_timings(fixed, source)
    if len(data) != 198 or sum(map(len, data.values())) != 562583:
        raise ValueError('Incomplete KeyRecs')
    held = set(np.random.default_rng(57).permutation(99)[49:])
    for (owner, session), series in sorted(data.items()):
        if (owner in held) != development:
            for row in windows(series):
                print(owner, session, *row, file=stream)


def signatures(path, later, *, pressure=False):
    if path.name == 'MOBISIG.ZIP':
        with path.open('rb') as source:
            if hashlib.file_digest(source, 'sha256').hexdigest() != MOBISIG:
                raise ValueError('Unexpected MOBISIG release')
        yield from mobile(path)
        return
    if path.name == 'signatures.zip':
        yield from stylus(path)
        return
    reserve = Counter()
    for owner, prompt, role, points in load_captures(path, None, None, pressure=pressure):
        if role == 'ref':
            reserve[owner, prompt, role] += 1
            if reserve[owner, prompt, role] > 3:
                continue
        if later and role == 'probe':
            reserve[owner, prompt, role] += 1
            if reserve[owner, prompt, role] <= 3:
                role = 'later'
        yield owner, prompt, role, points


class RiskStudy:
    """Guard only additional ink matches. Keyboard uses the original 300-key checks as control."""
    def __init__(self, typing, imitation):
        self.typing = typing
        self.guarded = Comparison(require_imitations=imitation)
        self.control = Comparison(require_imitations=imitation)
        self.levels = Counter()

    def add(self, owner, kind, old, verdict, before, after, *extra):
        if verdict == 'X':
            for study in (self.guarded, self.control):
                study.add(owner, kind, old, verdict, before, after)
            return
        level, flat = extra
        if level not in ('LOW', 'UNCERTAIN', 'ELEVATED') or flat not in ('0', '1') or verdict not in ('M', 'U', 'R'):
            raise ValueError('Invalid risk record')
        self.levels[kind, level] += 1
        if old:
            self.levels[kind, 'legacy', level] += 1
        candidate = verdict == 'M'
        if candidate and not old:
            self.levels[kind, 'proposed', level] += 1
        extra_match = level == 'LOW' and (self.typing or candidate)
        control = flat == '1' if self.typing else candidate
        for study, recover in ((self.guarded, extra_match), (self.control, control)):
            outcome = 'M' if old or recover else 'U' if level == 'UNCERTAIN' else 'R'
            study.add(owner, kind, old, outcome, before, after)

    def report(self, enrolled):
        print('equal weights' if self.typing else 'unguarded', 'new g/r/i',
              *(self.control.new[k] for k in 'gri'))
        for kind in 'gri':
            if self.guarded.rows[kind]:
                for group in ((), ('legacy',), ('proposed',)):
                    print(kind, *group, 'low/uncertain/elevated',
                          *(self.levels[(kind, *group, level)] for level in ('LOW', 'UNCERTAIN', 'ELEVATED')))
        self.guarded.report(enrolled, scores=False)

    def passes(self, enrolled):
        return self.guarded.passes(enrolled)


def evaluate(jar, name, path, free=None, *, risk=False, rows=None, wide=False, study=None):
    stream = io.StringIO()
    continuous = name.endswith(('disjoint', 'shifted', 'single'))
    if continuous:
        mode = name.removeprefix('dev-')
        if rows is None:
            typing_windows(stream, path, free, name.startswith('dev-'))
        else:
            for owner, visit, block in rows:
                print(owner, visit, *block, file=stream)
    elif name in ('cmu', 'keyrecs'):
        mode = 'phrase'
        phrases(stream, (cmu_sessions if name == 'cmu' else keyrecs_sessions)(path))
    elif name == 'bahri':
        mode = 'touch'
        bahri(stream, path)
    else:
        mode = {'signeeg': 'rolling', 'mobisig': 'finger'}.get(name, 'ink')
        for row in signatures(path, name.endswith(('-later', '-control')), pressure=name == 'svc2-pressure'):
            if row[2] != 'later' or not name.endswith('-control'):
                write_capture(stream, *row)
        print('end', file=stream)
    command = ['java', '-Xmx1g', '-cp', str(jar),
               'dev.skomlach.biometric.compat.engine.internal.behavior.VerdictStudyKt', mode]
    if wide and not (risk and continuous):
        raise ValueError('Wide pooling applies only to continuous risk')
    if risk:
        if mode in ('touch', 'phrase'):
            raise ValueError('Personal risk requires continuous typing')
        command.append('wide' if wide else 'risk')
    return replay(command, stream, name, continuous=continuous, risk=risk, study=study,
                  imitation=name.startswith(('svc1', 'svc2')) or name in ('mobisig', 'signeeg'))


def replay(command, stream, name, *, continuous=False, risk=False, imitation=False, scores=True, study=None):
    result = subprocess.run(command,
                            input=stream.getvalue(), text=True, stdout=subprocess.PIPE, check=True, timeout=1800)
    lines = result.stdout.splitlines()
    if not lines or lines.pop() != 'end':
        raise ValueError('Incomplete run')
    if study is None:
        study = RiskStudy(continuous, imitation) if risk else Comparison(require_imitations=imitation)
    enrolled = set()
    skipped = added = excluded = 0
    for line in lines:
        fields = line.split()
        if fields[0] == 'skip':
            skipped += 1
        elif fields[0] == 'excluded':
            excluded += int(fields[1])
        elif fields[0] == 'minimum' and risk and continuous:
            print('minimum personal cost below cap / with D >= 4', *fields[1:])
        elif fields[0] == 'enrolled':
            if fields[1] in enrolled:
                raise ValueError('Duplicate enrollment')
            enrolled.add(fields[1])
            added += int(fields[2])
            if len(fields) == 4:
                study.enroll(fields[1], fields[3])
        else:
            owner, kind, old, verdict, before, after, *extra = fields
            if owner not in enrolled or old not in ('1', '0'):
                raise ValueError('Out-of-order trial')
            study.add(owner, kind, old == '1', verdict, float(before), float(after), *extra)
    print(name, 'enrolled/skipped/extended/excluded-windows', len(enrolled), skipped, added, excluded)
    if hasattr(study, 'coverage'):
        study.coverage(enrolled, skipped, added, excluded)
    if risk:
        study.report(enrolled)
    else:
        study.report(enrolled, scores=scores)
    return study.passes(enrolled)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('ink', type=Path)
    parser.add_argument('data', type=Path)
    parser.add_argument('fixed', type=Path)
    parser.add_argument('free', type=Path)
    parser.add_argument('--jar', type=Path)
    parser.add_argument('--only', nargs='+')
    parser.add_argument('--risk', action='store_true')
    parser.add_argument('--wide', action='store_true', help='Research control with unlimited adjacent spans up to the attempt budget')
    args = parser.parse_args()
    files = {'signeeg': args.data / 'signatures.zip', 'svc1': args.ink / 'Task1.zip',
             'mobisig': args.ink / 'MOBISIG.ZIP', 'svc1-control': args.ink / 'Task1.zip',
             'svc2-control': args.ink / 'Task2.zip',
             'svc2': args.ink / 'Task2.zip', 'svc1-later': args.ink / 'Task1.zip',
             'svc2-later': args.ink / 'Task2.zip', 'plucoll': args.ink / 'plucoll-2001.tgz',
             'cmu': args.data / 'cmu.csv', 'keyrecs': args.fixed, 'disjoint': args.fixed,
             'shifted': args.fixed, 'bahri': args.ink / 'Bahri-English.csv',
             'pool-disjoint': args.fixed, 'pool-shifted': args.fixed,
             'long-disjoint': args.fixed, 'long-shifted': args.fixed,
             'slide-disjoint': args.fixed, 'slide-shifted': args.fixed}
    if args.risk:
        files = {k: v for k, v in files.items() if k not in ('cmu', 'keyrecs', 'bahri', 'disjoint', 'shifted',
                                                            'slide-disjoint', 'slide-shifted')}
        files.update({'single': args.fixed, 'dev-long-shifted': args.fixed,
                      'svc2-pressure': args.ink / 'Task2.zip'})
    passed = True
    for tag in args.only or files:
        default = 'risk.jar' if args.risk else 'verdicts.jar'
        passed &= evaluate(args.jar or args.ink / default, tag, files[tag], args.free, risk=args.risk, wide=args.wide)
    raise SystemExit(0 if passed else 1)
