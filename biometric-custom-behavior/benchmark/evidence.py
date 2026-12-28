"""Offline paired studies for stylus axes, finger controls and trusted typing."""
import argparse
import hashlib
import io
from pathlib import Path
from zipfile import ZipFile

from handwriting import MOBISIG, mobile, write_capture
from independent_ink import ARCHIVES, svc
from multisession_typing import read_laser
from sequential_typing import tappy_days
from verdicts import replay, typing_windows

SAMPLE = '9d5d3e361bcbb59d2d520378dca05564378ffd1223d50ce149101465e9d0706c'
PACKAGE = 'dev.skomlach.biometric.compat.engine.internal.behavior.'


def run(jar, name, stream, *args, imitation=False, finger=False, study=None):
    main = 'VerdictStudyKt' if finger else 'EvidenceStudyKt'
    command = ['java', '-Xmx1g', '-cp', str(jar), PACKAGE + main, *args]
    return replay(command, stream, name, imitation=imitation, risk=finger, scores=False, study=study)


def stylus(jar, source, sample=False, *, study=None):
    if hashlib.file_digest(source, 'sha256').hexdigest() != (SAMPLE if sample else ARCHIVES['Task2.zip']):
        raise ValueError('Unexpected SVC release')
    source.seek(0)
    streams = io.StringIO(), io.StringIO()
    with ZipFile(source) as archive:
        for owner, _, role, points in svc(archive, 2, axes=True, sample=sample):
            # A vertical pen makes the orientation term exactly zero. Keep the same pressure DTW.
            pressure = [(*point[:5], 0, 0) for point in points]
            for stream, trace in zip(streams, (pressure, points)):
                print(owner, role, 7, *(v for point in trace for v in point), file=stream)
    label = 'SVC sample' if sample else 'SVC Task 2'
    for stream in streams:
        print('end', file=stream)
    if study is None:
        run(jar, label + ' pressure ablation', streams[0], 'pen', imitation=True)
    return run(jar, label + ' all axes', streams[1], 'pen', imitation=True, study=study)


def finger_control(jar, path):
    with path.open('rb') as source:
        if hashlib.file_digest(source, 'sha256').hexdigest() != MOBISIG:
            raise ValueError('Unexpected MOBISIG release')
    stream = io.StringIO()
    for capture in mobile(path, early=True):
        write_capture(stream, *capture)
    print('end', file=stream)
    return run(jar, 'MOBISIG 7-15', stream, 'finger', 'risk', imitation=True, finger=True)


def four_visits(sessions, start):
    """Reserve exactly the fourth visit. Keep other writers with insufficient enrollment."""
    for owner, visits in enumerate(sessions):
        block = visits[start:start + 4]
        if len(block) != 4:
            continue
        for index, visit in enumerate(block, 1):
            for window in visit:
                yield owner, index, window


def external_probes(fixed, free):
    stream = io.StringIO()
    typing_windows(stream, fixed, free)
    for line in stream.getvalue().splitlines():
        owner, visit, *window = map(int, line.split())
        if visit == 2:
            yield 10000 + owner, 4, window


def keyboard(jar, name, rows, extra=()):
    stream = io.StringIO()
    for owner, visit, window in rows:
        if not 0 <= owner < 10000:
            raise ValueError('Unexpected owner')
        print(owner, visit, *window, file=stream)
    for owner, visit, window in extra:
        if owner < 10000 or visit != 4:
            raise ValueError('External enrollment is prohibited')
        print(owner, visit, *window, file=stream)
    passed = True
    for count in (2, 3):
        for limit, shifted in ((1, False), (2, False), (2, True), (4, False), (4, True)):
            label = f'{name} visits={count} keys={limit*300} shifted={shifted}'
            passed &= run(jar, label, stream, 'keys', str(count), str(limit), str(shifted).lower())
    return passed


def sessions(jar, laser, tappy, fixed, free):
    records = read_laser(laser)
    if any(set(writer) != {1, 2, 3, 4} for writer in records):
        raise ValueError('Expected four LASER sessions')
    composition = [[v[i][1] for i in range(1, 5)] for v in records]
    days = list(tappy_days(tappy, 8))
    extra = list(external_probes(fixed, free))
    passed = True
    for label, data, start in [('LASER', composition, 0), ('Tappy first', days, 0), ('Tappy later', days, 4)]:
        for other in (False, True):
            passed &= keyboard(jar, label + ('+KeyRecs' if other else ''), four_visits(data, start),
                               extra if other else ())
    return passed


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('ink', type=Path)
    parser.add_argument('--sample', type=Path)
    parser.add_argument('--finger', action='store_true')
    parser.add_argument('--keys', nargs=4, type=Path, metavar=('LASER', 'TAPPY', 'FIXED', 'FREE'))
    args = parser.parse_args()
    with (args.ink / 'Task2.zip').open('rb') as source:
        passed = stylus(args.jar, source)
    if args.sample:
        with args.sample.open('rb') as source:
            passed &= stylus(args.jar, source, sample=True)
    if args.finger:
        passed &= finger_control(args.jar, args.ink / 'MOBISIG.ZIP')
    if args.keys:
        a, b, fixed, free = args.keys
        with a.open('rb') as laser, b.open('rb') as tappy:
            passed &= sessions(args.jar, laser, tappy, fixed, free)
    raise SystemExit(0 if passed else 1)
