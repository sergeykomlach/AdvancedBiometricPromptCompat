"""Compare two trusted local Kotlin study jars on identical, pinned public inputs."""
import argparse
from collections import defaultdict
import hashlib
from pathlib import Path

import numpy as np

from evidence import stylus
from keyboard_alternatives import replay_panel
from keyboard_study import cmu_sessions, encode, keyrecs_sessions
from verdicts import evaluate


def compare(before, after):
    """Strict equivalence gate for a refactor, including every rejected or invalid trial."""
    if not before or before.keys() != after.keys():
        return False
    for key, decisions in before.items():
        if not decisions or decisions != after[key]:
            return False
    return True


class Trace:
    def __init__(self):
        self.trials = defaultdict(bytearray)
        self.population = None

    def add(self, owner, kind, old, verdict, before, after, *extra):
        if kind not in ('g', 'r', 'i') or verdict not in ('M', 'U', 'R', 'X') or old and verdict == 'X':
            raise ValueError('Invalid trial')
        self.trials[owner, kind].append(ord('X' if verdict == 'X' else 'M' if old else 'R'))
        # The proposed operating point never changes the ordinary matcher statistics.
        self.trials[owner, kind + '-proposal'].append(ord(verdict))

    def coverage(self, enrolled, skipped, added, excluded):
        self.population = frozenset(enrolled), skipped, added, excluded

    def report(self, enrolled, **kwargs):
        if not enrolled or {o for o, k in self.trials} != enrolled:
            raise ValueError('Missing coverage')

    def passes(self, enrolled):
        return bool(self.trials)


def keyboard(jar, corpus, data):
    panel, mask = replay_panel(jar, corpus, data)
    trace = Trace()
    trace.population = (tuple(panel.owners), mask)
    genuine = panel.genuine
    for index, owner in enumerate(panel.owners):
        for k, keep in [('g', genuine[index]), ('r', ~genuine[index])]:
            trace.trials[owner, k] = bytes(np.where(panel.baseline[index, keep], 77, 82).astype('uint8'))
    return trace


def summarize(name, trace, imitation):
    for kind in ('g', 'r', 'i') if imitation else ('g', 'r'):
        rows = [trace.trials[o, kind] for o in trace.population[0]]
        eligible = sum(row.count(b'M') + row.count(b'R') for row in rows)
        errors = sum(row.count(b'R' if kind == 'g' else b'M') for row in rows)
        invalid = sum(row.count(b'X') for row in rows)
        if not eligible or kind != 'g' and any(not row.strip(b'X') for row in rows):
            raise ValueError('Missing attack or genuine coverage')
        print(name, kind, 'errors / trials', errors, eligible, 'invalid', invalid,
              'rate %.5f%%' % (100 * errors / eligible))


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def run(args):
    signatures = [digest(jar) for jar in (args.baseline, args.candidate)]
    if signatures[0] == signatures[1]:
        raise ValueError('Select distinct builds')
    print('baseline and candidate SHA-256', *signatures)
    passed = True
    for name in args.protocols:
        traces = []
        if name in ('cmu', 'keyrecs'):
            data = encode(cmu_sessions(args.cmu) if name == 'cmu' else keyrecs_sessions(args.fixed))
            traces = [keyboard(jar, name, data) for jar in (args.baseline, args.candidate)]
        else:
            path = {'signeeg': args.signatures, 'mobisig': args.ink / 'MOBISIG.ZIP',
                    'svc2': args.ink / 'Task2.zip', 'bahri': args.ink / 'Bahri-English.csv'}.get(name, args.fixed)
            for jar in (args.baseline, args.candidate):
                trace = Trace()
                if name == 'axes':
                    with (args.ink / 'Task2.zip').open('rb') as source:
                        stylus(jar, source, study=trace)
                else:
                    evaluate(jar, name, path, free=args.free, study=trace)
                traces.append(trace)
        a, b = traces
        same = a.population == b.population and compare(a.trials, b.trials)
        print(name, 'enrolled', len(b.population[0]), 'equivalent', same)
        summarize(name, b, name in ('signeeg', 'mobisig', 'svc2', 'axes'))
        passed &= same
    if signatures != [digest(jar) for jar in (args.baseline, args.candidate)]:
        raise ValueError('Artifact changed during replay')
    return passed


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('baseline', 'candidate', 'ink', 'cmu', 'fixed', 'free', 'signatures'):
        parser.add_argument(arg, type=Path)
    protocols = ['cmu', 'keyrecs', 'single', 'disjoint', 'shifted', 'bahri', 'svc2', 'axes', 'signeeg', 'mobisig']
    parser.add_argument('--protocols', choices=protocols, nargs='+', default=protocols)
    raise SystemExit(0 if run(parser.parse_args()) else 1)
