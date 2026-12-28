"""Held-out OUHD-L transfer. No training, OCR, transcription or manual choice of trials."""
import argparse
from collections import defaultdict
import csv
import gzip
import hashlib
import io
from pathlib import Path
import re
import tarfile

from writer_study import evaluate, infer, windows
from writer_data import verify
from independent_ink import compare
import numpy as np

OUHD = '79e460c648ac942677146b0664abf8823d5dc52d6ee3deab2c39520978d00601'


def fragments(data, *, sensors=False, count=12):
    """Split a line at contact boundaries nearest equal shares of total ink samples."""
    if count not in (12, 20):
        raise ValueError('Unknown fragment protocol')
    if (data.ndim != 2 or data.shape[1] != (8 if sensors else 5) or not np.isfinite(data).all() or
            np.any(np.abs(data) > 2**31 - 1) or np.any(data != np.floor(data)) or
            not np.isin(data[:, 3], [0, 1]).all()):
        raise ValueError('Invalid pen data')
    contact = np.flatnonzero(data[:, 3])
    ink = np.delete(data[contact], 3, axis=1).astype(np.int64)
    dt = np.diff(ink[:, 2])
    ds = np.diff(ink[:, 3])
    if (dt < 0).any() or (ds < 0).any():
        raise ValueError('Time or stroke regression')
    # Do not interpolate over hover samples or gaps longer than 50 nominal samples.
    boundary = (np.diff(contact) > 1) | (ds > 0) | (dt > 100)
    edges = np.r_[0, np.flatnonzero(boundary) + 1, len(ink)]
    if len(edges) <= count:
        raise ValueError('Incomplete line')
    ink[1:, 3] = boundary.cumsum()
    ink[0, 3] = 0
    cuts = []
    left = 0
    for i in range(1, count + 1):
        stop = len(edges) - (count - i)
        choices = edges[left + 1:stop]
        right = left + 1 + int(np.argmin(np.abs(choices * count - i * len(ink))))
        chunk = ink[edges[left]:edges[right]]
        if not sensors:
            chunk[:, 2:] -= chunk[0, 2:].copy()
        cuts.append(chunk.astype(np.int32))
        left = right
    return cuts


def register(row, records, boards):
    path = row['csv']
    match = re.fullmatch(r'Dataset/Data_(\d+)/csv/csv_(\d{4})_(\d)\.csv', path)
    if not match:
        raise ValueError('Invalid board path')
    # File numbers restart within every series. The manifest id is global.
    owner, sheet = int(row['writer_id']), int(row['id'])
    series, local, line = map(int, match.groups())
    board = (series, local)
    if boards.setdefault(board, owner) != owner or boards.setdefault(sheet, owner) != owner:
        raise ValueError('Ambiguous board')
    paper = records.setdefault(owner, {})
    if line in paper or any(old != (sheet, board) for old, _ in paper.values()):
        raise ValueError('Duplicate line or conflicting writer')
    paper[line] = ((sheet, board), path)


def documents(path, *, sensors=False):
    verify(path, OUHD)
    samples, records, boards = {}, {}, {}
    # Streaming tar reader, no extraction. Keep only integer pen contacts.
    with gzip.open(path, 'rb') as data, tarfile.open(fileobj=data, mode='r|', bufsize=1024**2) as archive:
        for member in archive:
            key = member.name
            if not member.isfile() or not key.endswith('.csv'):
                continue
            if key in samples or member.size > 16_000_000:
                raise ValueError('Unexpected CSV')
            raw = archive.extractfile(member).read()
            if key in ('train.csv', 'test.csv', 'val.csv'):
                for row in csv.DictReader(io.StringIO(raw.decode('utf-8-sig'))):
                    register(row, records, boards)
            else:
                fields = raw.split(b'\n', 1)[0].strip().split(b',')
                columns = (0, 1, 7, 22, 23)
                if [fields[i] for i in columns] != [b'X cood.', b'Y cood.', b'Time', b'pen_down', b'stroke_id']:
                    raise ValueError('Unexpected input schema')
                if sensors:
                    if [fields[i] for i in (2, 4, 5)] != [b'Pressure', b'X tilt', b'Y tilt']:
                        raise ValueError('Unexpected sensor schema')
                    columns += (2, 4, 5)
                samples[key] = fragments(np.loadtxt(io.BytesIO(raw), delimiter=',', skiprows=1,
                                                   usecols=columns), sensors=sensors)
                if len(samples) % 500 == 0:
                    print('Parsed lines', len(samples), flush=True)
    if (len(samples) != 2403 or len(records) != 311 or
            sum(len(lines) == 8 for lines in records.values()) != 271 or
            {p for lines in records.values() for _, p in lines.values()} != set(samples)):
        raise ValueError('Incomplete OUHD-L release')
    for owner, lines in enumerate(records.values()):
        trace = [part if sensors else part.tolist()
                 for n in sorted(lines) for part in samples.pop(lines[n][1])]
        # Partial sheets are retained as additional impostors only.
        yield owner, (trace[:48], trace[48:]) if len(lines) == 8 else ([], trace)


def promotion(trials):
    genuine = {owner for owner, kind, *_ in trials if kind == 'g'}
    others = {owner for owner, kind, *_ in trials if kind == 'r'}
    misses = sum(not old for _, k, old, _ in trials if k == 'g')
    remaining = sum(not new for _, k, _, new in trials if k == 'g')
    return (misses > 0 and remaining * 5 <= misses * 4 and genuine == others
            and not any(compare(trials)[1:]))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('jar', 'archive', 'model'):
        parser.add_argument(name, type=Path)
    parser.add_argument('sha256', help='Frozen before reading OUHD-L')
    args = parser.parse_args()
    blob = args.model.read_bytes()
    if hashlib.sha256(blob).hexdigest() != args.sha256:
        raise ValueError('Model differs from frozen artifact')
    rows, batch = [], {}
    for owner, trials in documents(args.archive):
        batch[owner] = trials
        if len(batch) == 24:
            rows.extend(windows(args.jar, batch, temporal=True))
            batch.clear()
    if batch:
        rows.extend(windows(args.jar, batch, temporal=True))
    print('Probe writers', len({i for i, kind, _ in rows if kind == 'probe'}), flush=True)
    trials = []
    evaluate(args.jar, rows, infer(blob, rows, temporal=True), temporal=True, collect=trials)
    if not promotion(trials):
        raise SystemExit('Transfer gate failed. Preserve statistical decisions.')


if __name__ == '__main__':
    main()
