"""Paired enrollment-only diagnostics. Keep unseen and all-writer attack counts separate."""
from collections import Counter, defaultdict

from verdicts import Comparison


class DistinctivenessStudy:
    def __init__(self, *, fixed, imitations=False, population=False):
        self.fixed = fixed
        self.labels = (('TYPICAL', 'BORDERLINE', 'UNCOMMON', 'INSUFFICIENT_DATA') if population else
                       ('OVERLAP', 'NEAR_MATCH', 'SEPARATED_IN_SAMPLE', 'INSUFFICIENT_DATA'))
        self.eligible = 'UNCOMMON' if population else 'SEPARATED_IN_SAMPLE'
        groups = ('single', 'pair', 'shift') if fixed else ('style',)
        self.held = {group: Comparison(imitations) for group in groups}
        self.all_writers = {group: Comparison(imitations) for group in groups}
        self.candidate_only = {group: Comparison(imitations) for group in groups} if fixed else {}
        self.status = {}
        self.by_profile = defaultdict(Counter)

    def enroll(self, owner, status):
        original, separator, candidate = status.partition('/')
        if (owner in self.status or original not in self.labels or self.fixed != bool(separator)
                or self.fixed and candidate not in (*self.labels, 'NONE')):
            raise ValueError('Invalid comparison group assessment')
        self.status[owner] = (original, candidate)

    def add(self, owner, kind, old, verdict, before, after):
        attack, group = kind[:1], kind[1:] or 'style'
        if (owner not in self.status or group not in self.held or attack not in ('g', 'r', 'c', 'i')
                or verdict not in ('M', 'R', 'X') or before or after or old and verdict != 'M'):
            raise ValueError('Invalid paired trial')
        original, candidate = self.status[owner]
        new = verdict == 'M' and not old
        if new and (candidate or original) != self.eligible:
            raise ValueError('Unexpected recovery')
        pooled = 'r' if attack == 'c' else attack
        if self.fixed:
            # The JVM scores the alternative once. Compare two enrollment policies
            # on that same trial, preserving all original matches in both.
            self.candidate_only[group].add(owner, pooled, old, verdict, before, after)
            if new and original != self.eligible:
                verdict = 'R'
                new = False
        # c is a disjoint recording of a comparison writer. Include it only in the stress test.
        if attack != 'c':
            self.held[group].add(owner, attack, old, verdict, before, after)
        self.all_writers[group].add(owner, pooled, old, verdict, before, after)
        counts = self.by_profile[owner, group]
        if verdict == 'X':
            counts[attack + '_invalid'] += 1
        else:
            counts[attack + '_trials'] += 1
            counts[attack + '_errors'] += int(old != (attack == 'g'))
            counts[attack + '_new'] += int(new)

    def passes(self, enrolled):
        return (self.status.keys() == set(enrolled) and
                all(s.passes(enrolled) for studies in (self.held, self.all_writers) for s in studies.values()))

    def report(self, enrolled, *, scores=False):
        if self.status.keys() != set(enrolled):
            raise ValueError('Incomplete enrollment assessment')
        print('original', dict(Counter(v[0] for v in self.status.values())))
        if self.fixed:
            print('alternative', dict(Counter(v[1] for v in self.status.values())))
        for group, study in self.held.items():
            if self.fixed:
                print(group, 'alternative alone screened, all writers')
                self.candidate_only[group].report(enrolled, scores=False)
            print(group, 'held out')
            study.report(enrolled, scores=False)
            full = self.all_writers[group]
            print('all other writers', full.counts('r')[:3], 'invalid', full.invalid['r'],
                  'higher FAR', full.worse('r'), 'new matches', full.new['r'])
