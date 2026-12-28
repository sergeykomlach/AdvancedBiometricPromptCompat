"""Offline MOBISIG paired study. Only aggregate counts leave this process."""
import argparse
from collections import Counter
import hashlib
import io
from pathlib import Path

import numpy as np

from finger import MAIN, mobile_visit
from handwriting import MOBISIG, mobile_points, mobile_records, write_capture
from verdicts import Comparison, replay


def decode(rows):
    # Coordinates, contact and both inertial readings come from the same timestamped rows.
    points = mobile_points(rows)
    axes = np.asarray([line.split(b',')[7:13] for line in rows], dtype=float)
    return points, features(axes)


def features(axes):
    if axes.shape[0] < 8 or axes.shape[1:] != (6,) or not np.isfinite(axes).all():
        return None
    # Rotation-invariant magnitude and change. Exclude stationary or missing sensors.
    changes = np.diff(axes, axis=0).reshape(-1, 2, 3)
    magnitudes = np.linalg.norm(changes, axis=2)
    if np.any(np.count_nonzero(magnitudes, axis=0) < 3):
        return None
    moved = np.quantile(magnitudes, [.75, .95], axis=0)
    rms = np.sqrt(np.mean(magnitudes ** 2, axis=0))
    values = np.log(np.maximum(np.vstack((moved, rms)), 1e-6))
    return values if np.isfinite(values).all() else None


def calibrate(refs):
    # No third-visit probes or imitations influence limits. Both visits must contribute.
    if len(refs) != 9 or any(x is None for x in refs):
        return None
    center = np.median(refs, axis=0)
    scale = np.maximum(1.4826 * np.median(np.abs(refs - center), axis=0), .15)
    return center, scale


def supports(model, probe):
    if model is None or probe is None:
        return False
    center, scale = model
    return bool(np.all(np.mean(((probe - center) / scale) ** 2, axis=0) <= 1.0))


class MotionStudy:
    def __init__(self, writers):
        self.writers = writers
        self.models = [calibrate(w['ref'] + w['later']) for w in writers]
        self.offset = Counter()
        self.contact = Comparison(True)
        self.with_motion = Comparison(True)
        self.usable = Counter()

    def add(self, owner, kind, old, verdict, first, supported, *extra):
        # FingerStudyKt iterates a LinkedHashMap in input order, then the owner's imitations.
        target = int(owner) - 1
        if not 0 <= target < len(self.writers):
            raise ValueError('Invalid target')
        pos = self.offset[target]
        self.offset[target] += 1
        if pos < 15 * len(self.writers):
            actor, index = divmod(pos, 15)
            expected = 'g' if actor == target else 'r'
            probe = self.writers[actor]['probe'][index]
        else:
            expected = 'i'
            probe = self.writers[target]['imitation'][pos - 15 * len(self.writers)]
        if kind != expected or verdict not in ('M', 'R', 'X') or old and verdict != 'M':
            raise ValueError('Misaligned trial')
        self.contact.add(owner, kind, old, verdict, first, supported)
        if verdict != 'X' and self.models[target] is not None and probe is not None:
            self.usable[kind] += 1
        # Compare with the same two-visit contact policy. The weaker one-visit signal
        # can suggest a recovery only with motion agreement on both sensors.
        recover = verdict == 'R' and first == 1 and supports(self.models[target], probe)
        self.with_motion.add(owner, kind, verdict == 'M', 'M' if recover else verdict, first, supported)

    def report(self, enrolled, **kwargs):
        if not enrolled or self.offset != Counter({int(o) - 1: len(self.writers) * 15 + 20 for o in enrolled}):
            raise ValueError('Incomplete paired trials')
        print('usable motion', dict(self.usable))
        for title, rule in [('ordinary vs contact', self.contact), ('contact vs contact + motion', self.with_motion)]:
            print(title)
            rule.report(enrolled, scores=False)

    def passes(self, enrolled):
        return self.with_motion.passes(enrolled)


def run(jar, archive):
    stream = io.StringIO()
    subjects = {}
    if hashlib.file_digest(archive, 'sha256').hexdigest() != MOBISIG:
        raise ValueError('Unexpected MOBISIG archive')
    archive.seek(0)
    for owner, prompt, role, (points, motion) in mobile_records(
            archive, lambda order, forged: mobile_visit(order, forged, False), decode=decode):
        writer = subjects.setdefault(owner, {k: [] for k in ('ref', 'later', 'probe', 'imitation')})
        writer[role].append(motion)
        write_capture(stream, owner, prompt, role, points)
    if len(subjects) != 83 or any(list(map(len, w.values())) != [6, 3, 15, 20] for w in subjects.values()):
        raise ValueError('Incomplete visits')
    print('end', file=stream)
    return replay(['java', '-Xmx1g', '-cp', str(jar), MAIN], stream, 'MOBISIG',
                  study=MotionStudy(list(subjects.values())), scores=False)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('archive', type=Path)
    args = parser.parse_args()
    with args.archive.open('rb') as archive:
        raise SystemExit(0 if run(args.jar, archive) else 1)
