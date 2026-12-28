"""Offline paired tests for repeated finger marks and different-content writing."""
import argparse
from collections import Counter
import hashlib
import io
from pathlib import Path
import subprocess
from zipfile import ZipFile

from finger import MMG, finger_letters, mobile_visit
from finger_distinctiveness import DistinctivenessStudy
from finger_suitability import DIGITS, SuitabilityStudy, digit_records
from handwriting import MOBISIG, PLUCOLL, mobile_records, plucoll, write_capture
from verdicts import Comparison, replay

MAIN = 'dev.skomlach.biometric.compat.engine.internal.behavior.FingerSequenceStudyKt'


class SequenceStudy:
    def __init__(self, imitations=True, *, reselect=False):
        self.groups = {name: Comparison(imitations) for name in ('single', 'pair', 'shift')}
        self.flat = {} if reselect else {name: Comparison(imitations) for name in ('pair', 'shift')}
        self.selection = {} if reselect else None

    def enroll(self, owner, status):
        if self.selection is None or owner in self.selection or status not in ('ORIGINAL', 'RESELECTED'):
            raise ValueError('Unexpected reference selection')
        self.selection[owner] = status

    def add(self, owner, kind, old, verdict, flat, unused):
        attack, group = kind[0], kind[1:]
        if self.selection is not None:
            if (owner not in self.selection or group not in self.groups or flat or unused or verdict not in ('M', 'R', 'X')
                    or self.selection[owner] == 'ORIGINAL' and old != (verdict == 'M')):
                raise ValueError('Invalid reference comparison')
        elif (group not in self.groups or flat not in (0, 1) or unused or old and verdict != 'M'
                or flat and (verdict == 'X' or group == 'single')):
            raise ValueError('Invalid comparison')
        self.groups[group].add(owner, attack, old, verdict, 0, 0)
        if group in self.flat:
            control = 'X' if verdict == 'X' else 'M' if old or flat else 'R'
            self.flat[group].add(owner, attack, old, control, 0, 0)

    def report(self, enrolled, *, scores=False):
        if self.selection is not None:
            if self.selection.keys() != set(enrolled):
                raise ValueError('Missing reference selection')
            print('references', dict(Counter(self.selection.values())))
        for group, study in self.groups.items():
            if group in self.flat:
                print(group, 'uniform')
                self.flat[group].report(enrolled, scores=False)
            print(group, 'reselection' if self.selection is not None else 'personal')
            study.report(enrolled, scores=False)

    def passes(self, enrolled):
        return ((self.selection is None or self.selection.keys() == set(enrolled))
                and all(study.passes(enrolled) for study in self.groups.values()))


ARCHIVES = {'mmg': MMG, 'mmg-fixed': MMG, 'plucoll': PLUCOLL, 'plucoll-transfer': PLUCOLL,
            'mobisig': MOBISIG, 'digits': DIGITS, 'digits-fixed': DIGITS}


def evaluate(jar, source, corpus, *, suitability=False, reselect=False, distinctiveness=False, population=False,
             export_reference=False):
    expected = ARCHIVES[corpus]
    fixed = corpus in ('mobisig', 'mmg-fixed', 'digits-fixed')
    if sum((suitability, reselect, distinctiveness, population, export_reference)) > 1:
        raise ValueError('Choose a single study')
    if export_reference and corpus not in ('mobisig', 'digits'):
        raise ValueError('Expected the signature or digit style reference')
    if reselect and not fixed:
        raise ValueError('Reselection requires a separate repeated-mark comparison')
    stream = io.StringIO()
    counts = Counter()

    def write(rows):
        for row in rows:
            counts[row[2]] += 1
            write_capture(stream, *row)

    with (source.open('rb') if isinstance(source, Path) else source) as archive:
        if hashlib.file_digest(archive, 'sha256').hexdigest() != expected:
            raise ValueError('Unexpected archive')
        archive.seek(0)
        if corpus == 'mobisig':
            write(mobile_records(archive, lambda n, forged: mobile_visit(n, forged, False),
                                 group_imitations=True))
            if counts != Counter(ref=498, later=249, probe=1245, imitation=1660):
                raise ValueError('Incomplete signature cohort')
        if corpus.startswith('mmg'):
            with ZipFile(archive) as data:
                write(finger_letters(data))
            if counts != Counter(ref=1260, probe=840):
                raise ValueError('Incomplete letter cohort')
        if corpus.startswith('digits'):
            with ZipFile(archive) as data:
                write(digit_records(data, fixed))
            if counts != Counter(ref=1200, probe=3000 if fixed else 38800):
                raise ValueError('Incomplete digit cohort')
    protocol = corpus
    if corpus.startswith('plucoll'):
        protocol = 'plucoll'
        reserved = corpus == 'plucoll'
        write(row for row in plucoll(source, holdout=reserved) if row[1] == -1)
        if counts != Counter(ref=864, probe=744 if reserved else 1488):
            raise ValueError('Incomplete word cohort')
    print('captures', dict(counts), flush=True)
    print('end', file=stream)
    command = ['java', '-Xmx1g', '-cp', str(jar), MAIN, protocol]
    if export_reference:
        command.insert(1, '-Dfinger.exportReference=true')
        reference = subprocess.run(command + ['--population'], input=stream.getvalue(), text=True,
                                   stdout=subprocess.PIPE, check=True, timeout=300).stdout.strip()
        if len(reference) != 80 or len(bytes.fromhex(reference)) != 40:
            raise ValueError('Unexpected reference format')
        print('reference', corpus, reference)
        return True
    if distinctiveness or population:
        command.append('--population' if population else '--distinctiveness')
        study = DistinctivenessStudy(fixed=fixed, imitations=corpus == 'mobisig', population=population)
    elif suitability:
        command.append('--suitability')
        study = SuitabilityStudy(fixed=fixed, imitations=corpus == 'mobisig')
    elif reselect:
        command.append('--reselect')
        study = SequenceStudy(corpus == 'mobisig', reselect=True)
    else:
        study = SequenceStudy(corpus == 'mobisig') if fixed else Comparison()
    return replay(command, stream, corpus, study=study, scores=False)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('dataset', choices=ARCHIVES)
    parser.add_argument('archive', type=Path)
    parser.add_argument('--suitability', action='store_true')
    parser.add_argument('--reselect', action='store_true')
    parser.add_argument('--distinctiveness', action='store_true')
    parser.add_argument('--population', action='store_true')
    parser.add_argument('--export-reference', action='store_true')
    args = parser.parse_args()
    passed = evaluate(args.jar, args.archive, args.dataset, suitability=args.suitability, reselect=args.reselect,
                      distinctiveness=args.distinctiveness, population=args.population,
                      export_reference=args.export_reference)
    raise SystemExit(0 if passed else 1)
