"""Local paired experiments. The statistical candidate cannot affect Android decisions."""
import argparse
from collections import defaultdict
import io
from pathlib import Path
import struct
import subprocess

from ouhd_writer import documents, promotion
from independent_ink import report
import numpy as np

ENTRY = 'dev.skomlach.biometric.compat.engine.internal.behavior.WriterFactorsKt'
FACTORS = ('PenTurns', 'Pause cuts', 'Double resolution', '10 ms sampling', 'Scale corrected')


def packet(writers):
    stream = io.BytesIO()
    stream.write(struct.pack('>i', len(writers)))
    for owner, sides in writers.items():
        stream.write(struct.pack('>i', owner))
        for words in sides:
            stream.write(struct.pack('>i', len(words)))
            for word in words:
                # Preserve the slot even if the capture exceeds the Android bound.
                n = len(word) if len(word) <= 2048 else 0
                stream.write(struct.pack('>i', n))
                if n:
                    rows = np.empty((n, 4), dtype='>i4')
                    rows[:, :2] = word[:, :2].astype('>f4').view('>i4')
                    rows[:, 2:] = word[:, 2:4]
                    stream.write(rows.tobytes())
    return stream.getvalue()


def replay(jar, writers, *, controls=True):
    protocol = 'factors' if controls else 'baseline'
    proc = subprocess.run(['java', '-Xmx1500m', '-cp', str(jar), ENTRY, protocol],
                          input=packet(writers), stdout=subprocess.PIPE, check=True)
    lines = proc.stdout.decode('ascii').splitlines()
    end, changed = lines.pop().split()
    if end != 'end':
        raise ValueError('Incomplete replay')
    print('Changed adjacent cuts', int(changed), flush=True)
    selected, decisions = defaultdict(list), {}
    for line in lines:
        kind, owner, *rest = line.split()
        owner = int(owner)
        if kind == 'T':
            actor, i, outcomes = rest
            key = owner, int(actor), int(i)
            if (key in decisions or len(outcomes) != (len(FACTORS) if controls else 1) or outcomes[0] == '-'
                    or not set(outcomes) <= set('01-')):
                raise ValueError('Invalid trial')
            if controls and outcomes[0] != outcomes[-1]:
                raise ValueError('Scale round trip changed a decision')
            decisions[key] = outcomes
        else:
            indices = list(map(int, rest))
            if kind not in ('E', 'P') or len(indices) != 12:
                raise ValueError('Invalid window')
            selected[owner, kind].append(indices)
    for (owner, kind), windows in selected.items():
        ids = sum(windows, [])
        if (ids != sorted(set(ids)) or ids[0] < 0 or ids[-1] >= len(writers[owner][kind == 'P'])
                or (len(windows) != 3 if kind == 'E' else len(windows) % 2)):
            raise ValueError('Incomplete or reused slots')
    refs = [i for i, k in selected if k == 'E']
    attempts = [(j, n) for (j, k), v in selected.items() if k == 'P' for n in range(len(v)//2)]
    if not refs or set(decisions) != {(i, j, n) for i in refs for j, n in attempts}:
        raise ValueError('Unpaired trial matrix')
    print('Enrolled', len(refs), 'attempts', len(attempts), flush=True)
    return selected, decisions


def effects(trials):
    for column, name in enumerate(FACTORS):
        paired = [(i, 'g' if i == j else 'r', row[0] == '1', row[column] == '1')
                  for (i, j, _), row in trials.items() if row[column] != '-']
        print('Unavailable', len(trials) - len(paired), flush=True)
        report('Matched control', [(i, k, a, a) for i, k, a, _ in paired])
        report(name, paired)


def summary(values):
    return np.r_[np.mean(values), np.std(values), np.quantile(values, [.1, .25, .5, .75, .9])]


def features(words, lags=(5, 10)):
    # Pool pen-down increments only. Exclude absolute location, hover and line order.
    data = np.concatenate(words).astype(np.float64)
    ends = np.cumsum([len(w) for w in words])
    segments = np.diff(data[:, 3]) != 0
    segments[ends[:-1] - 1] = True
    groups = np.r_[0, segments.cumsum()]
    # Differences are measured over sample offsets, with speed using actual elapsed time.
    motion = []
    for lag in lags:
        valid = (groups[:-lag] == groups[lag:]) & (data[lag:, 2] > data[:-lag, 2])
        delta = (data[lag:] - data[:-lag])[valid]
        length = np.hypot(*delta[:, :2].T)
        speed = length / delta[:, 2]
        angle = np.arctan2(delta[:, 1], delta[:, 0])
        motion.extend(summary(np.log1p(speed)))
        motion.append(np.mean(length == 0))
        for order in range(1, 7):
            motion.extend([np.mean(np.sin(order * angle)), np.mean(np.cos(order * angle))])
        pairs = (groups[:-2*lag] == groups[2*lag:]) & valid[:-lag] & valid[lag:]
        a = np.flatnonzero(pairs)
        before = data[a + lag, :2] - data[a, :2]
        after = data[a + 2*lag, :2] - data[a + lag, :2]
        turn = np.arctan2(*after[:, ::-1].T) - np.arctan2(*before[:, ::-1].T)
        motion.extend(summary(np.cos(turn)))
        motion.extend(summary(np.sin(turn)))
    channels = [np.asarray(motion)]
    for index in (4, 5, 6):
        values = data[:, index]
        slope = delta[:, index] / delta[:, 2]
        center = values[lag:][valid]
        unit = (center - center.mean()) / max(center.std(), 1.)
        channels.append(np.r_[summary(values), summary(np.abs(slope)),
                              np.mean(unit * np.sin(angle)), np.mean(unit * np.cos(angle)),
                              np.mean(unit * np.log1p(speed))])
    # Conditional sensor means describe the grip during different movements.
    # Center within the window so stationary pen offsets are not repeated.
    vectors = np.column_stack([np.log1p(speed), data[lag:, 4:7][valid]])
    vectors -= vectors.mean(axis=0)
    for direction in np.arange(8) * np.pi / 4:
        weight = np.maximum(np.cos(angle - direction), 0)**4
        channels.append((weight @ vectors) / (weight.sum() + 1))
    result = np.concatenate(channels)
    if not np.isfinite(result).all():
        raise ValueError('Invalid summary')
    return result


def projection(enrollment):
    # Whiten within-writer noise on development references only. Favor directions
    # whose between-writer variation exceeds the variance of a single observation.
    if len(enrollment) < 3 or any(len(x) != 3 for x in enrollment):
        raise ValueError('Need complete development profiles')
    data = np.stack(enrollment)
    if not np.isfinite(data).all():
        raise ValueError('Invalid development features')
    sigma = data.reshape(-1, data.shape[-1]).std(0)
    x = data / np.maximum(sigma, 1e-6)
    centers = x.mean(1)
    residuals = (x - centers[:, None]).reshape(-1, x.shape[-1])
    within = residuals.T @ residuals / (2 * len(x))
    noise, axes = np.linalg.eigh(within + .15 * np.eye(x.shape[-1]))
    whiten = axes / np.sqrt(noise)
    signal, directions = np.linalg.eigh(np.cov((centers @ whiten).T))
    keep = signal > 1
    if not keep.any():
        raise ValueError('No stable directions')
    axes = (whiten @ directions[:, keep]) / np.maximum(sigma[:, None], 1e-6)
    return axes, signal[keep]


def distances(samples, keys, development, width):
    train = [v[:, :width] for (i, kind), v in samples.items() if kind == 'E' and i in development]
    axes, signal = projection(train)
    weights = axes * np.sqrt(1 - 1 / signal)
    mapped = {key: value[:, :width] @ weights for key, value in samples.items()}
    centers = {i: x.mean(0) for (i, k), x in mapped.items() if k == 'E'}
    probes = {i: x.reshape(-1, 2, x.shape[-1]) for (i, k), x in mapped.items() if k == 'P'}
    refs = np.stack([centers[i] for i, _, _ in keys])
    tests = np.stack([probes[j][n] for _, j, n in keys])
    return np.sum((refs[:, None] - tests)**2, axis=2).max(1)


def likelihood(samples, keys, development, *, other_script=None):
    """Regularized Gaussian same-writer vs population log likelihood ratio."""
    enrollment = [v for (i, k), v in samples.items() if k == 'E' and i in development]
    axes, _ = projection(enrollment)
    origin = np.mean(enrollment, axis=(0, 1))
    projected = {k: (v - origin) @ axes for k, v in samples.items()}
    centers = {i: v.mean(0) for (i, k), v in projected.items() if k == 'E'}
    pairs = {i: v.reshape(-1, 2, axes.shape[1]) for (i, k), v in projected.items() if k == 'P'}
    # Use development probes to estimate the correlation on each axis. Axes
    # that only separated enrollment examples receive no credit for transfer.
    owners = sorted(development.intersection(centers, pairs))
    if len(owners) < 3:
        raise ValueError('Missing development pairs')
    refs = np.stack([centers[i] for i in owners])
    probes = np.stack([pairs[i][0] for i in owners])
    ref_scale = np.maximum(np.sqrt((refs**2).mean(0)), 1e-6)
    probe_scale = np.maximum(np.sqrt((probes**2).mean((0, 1))), 1e-6)
    rho = ((refs[:, None] * probes).mean((0, 1)) / (ref_scale * probe_scale)).clip(0, .95)
    # Evaluate both windows against the same reference. No cohort containing
    # test writers is needed at inference time.
    if other_script is not None:
        pairs = {i: ((v - origin) @ axes).reshape(-1, 2, axes.shape[1])
                 for (i, k), v in other_script.items() if k == 'P'}
    x = np.stack([centers[i] for i, _, _ in keys])[:, None] / ref_scale
    y = np.stack([pairs[j][n] for _, j, n in keys]) / probe_scale
    ratio = (2 * rho * x * y - rho**2 * (x*x + y*y)) / (1 - rho**2)
    scores = (.5 * (ratio - np.log1p(-rho**2))).sum(2).min(1)
    if not np.isfinite(scores).all():
        raise ValueError('Invalid likelihood')
    return scores


def development_negatives(keys, scores, development):
    if len(keys) != len(scores) or not np.isfinite(scores).all():
        raise ValueError('Invalid scores')
    negatives = [s for (i, j, _), s in zip(keys, scores) if i != j and i in development and j in development]
    if not negatives:
        raise ValueError('Missing development negatives')
    return negatives


def likelihood_gate(keys, scores, development):
    return max(0., max(development_negatives(keys, scores, development))) + 2.


def cutoff(keys, scores, development):
    negatives = development_negatives(keys, scores, development)
    if min(negatives) <= 0:
        raise ValueError('Insufficient calibration')
    return .70 * min(negatives)


def summaries(writers, selected, lags):
    return {(i, k): np.stack([features([writers[i][k == 'P'][s] for s in slots], lags) for slots in windows])
            for (i, k), windows in selected.items()}


def assess(name, baseline, keys, matches, development):
    if set(keys) != set(baseline) or len(keys) != len(baseline):
        raise ValueError('Unpaired comparison')
    result = []
    for group in ('development', 'held', 'all'):
        rows = []
        for (i, j, n), match in zip(keys, matches, strict=True):
            if group == 'development' and not (i in development and j in development):
                continue
            if group == 'held' and (i in development or j in development):
                continue
            old = baseline[i, j, n]
            rows.append((i, 'g' if i == j else 'r', old, old or bool(match)))
        report(group + ' baseline', [(i, k, a, a) for i, k, a, _ in rows])
        report(group + ' ' + name, rows)
        result.append(promotion(rows))
    print('Pass by split', result, flush=True)
    return all(result)


def study(jar, writers):
    selected, decisions = replay(jar, writers)
    effects(decisions)
    samples = summaries(writers, selected, (5, 10))
    keys = list(decisions)
    if (len(writers), len(keys), sum(i == j for i, j, _ in keys),
            sum(r[0] == '1' for (i, j, _), r in decisions.items() if i == j),
            sum(r[0] == '1' for (i, j, _), r in decisions.items() if i != j)) != (311, 98050, 274, 5, 32):
        raise ValueError('Mismatch with the pinned PenTurns replay')
    development = set(range(104))
    baseline = {key: value[0] == '1' for key, value in decisions.items()}
    passed = False
    for name, width in [('Motion', 68), ('Pressure', 85), ('Tilt', 119), ('Likelihood', None)]:
        if width is None:
            scores = likelihood(samples, keys, development)
            limit = likelihood_gate(keys, scores, development)
            matches = scores >= limit
        else:
            scores = distances(samples, keys, development, width)
            limit = cutoff(keys, scores, development)
            matches = scores <= limit
        print(name, 'limit', float(limit))
        # Diagnostic only. Never feed this retrospective bound back into a decision.
        positives = np.array([i == j for i, j, _ in keys])
        quality = scores if width is None else -scores
        print('Genuine above best other', np.sum(quality[positives] > quality[~positives].max()))
        passed |= assess(name, baseline, keys, matches, development)
    if not passed:
        raise SystemExit('No candidate passed all gates')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('archive', type=Path)
    args = parser.parse_args()
    study(args.jar, dict(documents(args.archive, sensors=True)))
