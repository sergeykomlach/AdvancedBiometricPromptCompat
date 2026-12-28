"""Local, pinned finger-writing study with a held-out third visit and independent letters."""
import argparse
from collections import Counter
import hashlib
import io
from pathlib import Path
import re
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from handwriting import MOBISIG, mobile_records, write_capture
from verdicts import Comparison, replay


MMG = 'b11d9dcebe5f2a1ce802d106f6fc20243fd42be18558459e34004a833bc5d6a6'
MAIN = 'dev.skomlach.biometric.compat.engine.internal.behavior.FingerStudyKt'


def mobile_visit(order, forged, dev):
    if forged:
        return 'imitation' if not dev or order <= 10 else None
    if order <= 6:
        return 'ref'
    if 16 <= order <= 18:
        return 'later'
    if (19 <= order <= 30 if dev else 31 <= order <= 45):
        return 'probe'
    return None


def finger_letters(archive):
    for name in sorted(archive.namelist()):
        m = re.fullmatch(r'(\d+)-finger-(FAST|MEDIUM|SLOW)/\1-finger-(fast|medium|slow)-([DHINPTX])-(\d+)\.xml', name)
        if not m:
            continue
        writer, speed, label, letter, order = m.groups()
        root = ET.fromstring(archive.read(name))
        if (root.get('Subject') != writer or root.get('InputType') != 'finger' or
                root.get('Speed') != speed or label.upper() != speed or root.get('Name') != letter + '~' + order):
            raise ValueError('Mislabeled MMG example')
        points = []
        for stroke, run in enumerate(root.findall('Stroke')):
            for p in run.findall('Point'):
                if float(p.get('Pressure')) != 128:
                    raise ValueError('Unexpected MMG pressure')
                time = int(p.get('T'))
                if not points:
                    start = time
                points.append((int(p.get('X')), int(p.get('Y')), time - start, stroke))
        if len(points) != int(root.get('NumPts')):
            raise ValueError('Incomplete MMG stroke')
        if any(a[2] > b[2] for a, b in zip(points, points[1:])):
            points = []
        # Same letter and speed. Speeds do not represent authenticated visits.
        prompt = ord(letter) * 3 + ('SLOW', 'MEDIUM', 'FAST').index(speed)
        yield int(writer), prompt, 'ref' if int(order) <= 6 else 'probe', points


class FingerStudy(Comparison):
    def __init__(self, corpus):
        super().__init__(corpus != 'mmg')
        self.first = Comparison(self.require_imitations)
        self.unguarded = Comparison(self.require_imitations)
        self.measured = Counter()
        self.development = corpus == 'dev'

    def add(self, owner, kind, old, verdict, first, supported, *extra):
        match = verdict
        if verdict != 'X':
            level, agreed = extra
            if level not in ('LOW', 'UNCERTAIN', 'ELEVATED') or agreed not in ('0', '1'):
                raise ValueError('Invalid contact level')
            if first not in (-1, 0, 1) or not (supported == -1 or 0 <= supported <= 1):
                raise ValueError('Invalid contact evidence')
            if ((old and verdict != 'M') or (agreed == '1' and (supported < 0 or first < 0)) or
                    (not old and verdict == 'M' and (first != 1 or agreed != '1' or level == 'ELEVATED'))):
                raise ValueError('Unexpected recovery decision')
            self.measured[kind] += int(supported >= 0)
            match = 'M' if old or agreed == '1' else 'R'
        self.unguarded.add(owner, kind, old, match, first, supported)
        super().add(owner, kind, old, verdict, first, supported)
        if verdict != 'X':
            verdict = 'M' if old or first == 1 else 'R'
        self.first.add(owner, kind, old, verdict, first, supported)

    def report(self, enrolled, *, scores=False):
        print('trials with two measured visits', dict(self.measured))
        print('two-visit contact signal without imitation guard')
        self.unguarded.report(enrolled, scores=False)
        print('original visit only with imitation guard')
        self.first.report(enrolled, scores=False)
        print('with trusted visit where available')
        super().report(enrolled, scores=False)
        if self.development:
            for kind, rows in self.rows.items():
                values = sorted(cost for old, _, _, _, cost in rows if not old and cost >= 0)
                if values:
                    print(kind, 'development min / p10 / p25 / median',
                          *(round(values[int(len(values)*q)], 5) for q in (0, .10, .25, .50)))


def evaluate(jar, source, corpus):
    if corpus not in ('dev', 'held', 'all', 'mmg'):
        raise ValueError('Unknown protocol')
    if hashlib.file_digest(source, 'sha256').hexdigest() != (MMG if corpus == 'mmg' else MOBISIG):
        raise ValueError('Unexpected archive')
    source.seek(0)
    stream = io.StringIO()
    counts = Counter()
    if corpus == 'mmg':
        with ZipFile(source) as archive:
            for row in finger_letters(archive):
                write_capture(stream, *row)
                counts[row[2]] += 1
        if counts != Counter(ref=1260, probe=840):
            raise ValueError('Incomplete MMG letter cohort')
    else:
        def select(order, forged):
            return mobile_visit(order, forged, corpus == 'dev')
        for row in mobile_records(source, select):
            if corpus != 'all' and (row[0] % 3 == 0) != (corpus == 'dev'):
                continue
            write_capture(stream, *row)
            counts[row[2]] += 1
    print('captures', dict(counts), flush=True)
    print('end', file=stream)
    return replay(['java', '-Xmx1g', '-cp', str(jar), MAIN], stream, corpus,
                  study=FingerStudy(corpus), scores=False)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('corpus', choices=('dev', 'held', 'all', 'mmg'))
    parser.add_argument('archive', type=Path)
    args = parser.parse_args()
    with args.archive.open('rb') as archive:
        passed = evaluate(args.jar, archive, args.corpus)
    raise SystemExit(0 if passed else 1)
