"""Assess enrollment selection on the unchanged matcher, without adapting to probes."""
from collections import Counter, defaultdict
import json

from verdicts import Comparison


DIGITS = '6ca70cbd81ad1c8cfa95d6dcb6b76a31cd0da5a4ede2ec6ab3b2f622487cb7d8'


def digit_records(archive, fixed):
    """One index-finger set per author. Never use another finger/device as an impostor."""
    folders = {f'user_{i}': i for i in range(1, 17)}
    folders.update({f'user_{i}_device_1': i for i in range(17, 20)})
    folders['user_20_device_2'] = 20
    records = {}
    for path in archive.namelist():
        if not path.endswith('.json'):
            continue
        folder, digit, name = path.split('/')[-3:]
        if folder not in folders:
            continue
        key = (folders[folder], int(digit), int(name[:-5]))
        if key in records:
            raise ValueError('Duplicate digit recording')
        records[key] = path
    if len(records) != 40000:
        raise ValueError('Incomplete primary digit cohort')
    for digit in range(10):
        for writer in range(1, 21):
            for index in range(200):
                path = records[writer, digit, index]
                if fixed and 6 <= index < 185:
                    continue
                row = json.loads(archive.read(path))
                if int(row['digit']) != digit or row['canvas'] != {'width': 256, 'height': 256}:
                    raise ValueError('Mislabeled digit')
                points = []
                for stroke, segment in enumerate(row['segments']):
                    for point in segment:
                        if not points:
                            start = point['time']
                        points.append((point['x'], point['y'], point['time'] - start, stroke, point['force']))
                # For style, Kotlin pools both roles within each digit before splitting by digit.
                yield writer, digit, 'ref' if index < 6 else 'probe', points


class SuitabilityStudy:
    """Separate conditional error rates from the cost of sending owners to another factor."""
    def __init__(self, *, fixed=True, imitations=False):
        groups = ('single', 'pair', 'shift') if fixed else ('style',)
        self.status = {}
        self.groups = {name: Comparison(imitations) for name in groups}
        self.retained = {name: Comparison(imitations) for name in groups}
        self.by_profile = defaultdict(Counter)

    def enroll(self, owner, status):
        if owner in self.status or status not in ('REPEATABLE', 'UNSTABLE', 'INSUFFICIENT_DATA'):
            raise ValueError('Invalid enrollment status')
        self.status[owner] = status

    def add(self, owner, kind, old, verdict, before, after):
        attack, group = kind[0], kind[1:] or 'style'
        if (owner not in self.status or group not in self.groups or before or after
                or verdict not in ('M', 'R', 'X') or old != (verdict == 'M')):
            raise ValueError('Expected the frozen matcher without diagnostic recoveries')
        keep = self.status[owner] == 'REPEATABLE'
        # Count primary fallback as no biometric acceptance on the original denominator.
        routed = 'R' if not keep and old else verdict
        self.groups[group].add(owner, attack, old, routed, before, after)
        if keep:
            self.retained[group].add(owner, attack, old, verdict, before, after)
        counts = self.by_profile[owner, group]
        if verdict == 'X':
            counts[attack + '_invalid'] += 1
        else:
            counts[attack + '_trials'] += 1
            counts[attack + '_errors'] += int(old != (attack == 'g'))

    def passes(self, enrolled):
        return self.status.keys() == set(enrolled) and all(s.passes(enrolled) for s in self.groups.values())

    def report(self, enrolled, *, scores=False):
        if self.status.keys() != set(enrolled):
            raise ValueError('Missing suitability assessment')
        print('enrollment', dict(Counter(self.status.values())))
        for group, study in self.groups.items():
            print(group, 'all and routed, retained only')
            for kind in ('g', 'r', 'i'):
                if not study.rows[kind] and not study.invalid[kind]:
                    continue
                print(kind, study.counts(kind)[:3], self.retained[group].counts(kind)[:2],
                      'invalid', study.invalid[kind])
                if kind != 'g':
                    print('higher FAR', study.worse(kind), 'new matches', study.new[kind])
            print('lost genuine', study.lost, 'gate', study.passes(enrolled))
