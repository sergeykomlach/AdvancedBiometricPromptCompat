"""Timing-only pair scoring for the KVC desktop protocol. No authentication decisions."""
import io
from pathlib import Path
import struct
import subprocess

import numpy as np

import fusion_typing as fusion
import rhythm_typing as rhythm
from sequential_typing import KEYS
from statistical_typing import MIN_KEYS, SHAPE, timing_counts

# KVC-onGoing, Table II. Each count applies separately to both genders.
QUOTAS = np.repeat([1085, 1861, 1861, 1861, 536, 296], 2)
OWNERS = int(QUOTAS.sum())
SESSIONS = 15
ENROLL = 5
PROBES = SESSIONS - ENROLL
N_PAIRS = OWNERS * PROBES * 3 * ENROLL
TARGETS = (.001, .01, .1)


def trials(cells, seed=57):
    """Local labelled trial order only. Never infer identities from the official pair list."""
    if np.any((cells < 0) | (cells >= 12)) or cells.ndim != 1:
        raise ValueError("Invalid cohort")
    rng = np.random.default_rng(seed)
    n = len(cells)
    starts = np.arange(n) * SESSIONS
    probes = np.empty((n, 3 * PROBES), dtype=np.int32)
    probes[:, :PROBES] = starts[:, None] + np.arange(ENROLL, SESSIONS)
    for cell in range(12):
        peers = np.flatnonzero(cells == cell)
        others = np.flatnonzero((cells // 2 != cell // 2) & (cells % 2 != cell % 2))
        if len(peers) <= PROBES or len(others) < PROBES:
            raise ValueError("Insufficient independent writers")
        for j, i in enumerate(peers):
            same = rng.choice(len(peers) - 1, PROBES, replace=False)
            outsiders = np.r_[peers[same + (same >= j)], rng.choice(others, PROBES, replace=False)]
            probes[i, PROBES:] = starts[outsiders] + rng.integers(ENROLL, SESSIONS, 2 * PROBES)
    result = np.empty((n, 3 * PROBES, ENROLL, 2), dtype=np.int32)
    result[..., 0] = starts[:, None, None] + np.arange(ENROLL)
    result[..., 1] = probes[:, :, None]
    return result


def metrics(positive, scores):
    """KVC metrics.py uses the first nearest point of sklearn's simplified ROC."""
    if (scores.ndim != 1 or scores.shape != positive.shape or positive.dtype != bool
            or not positive.any() or positive.all() or not np.isfinite(scores).all()):
        raise ValueError("Invalid labelled scores")
    order = np.argsort(-scores.astype(float), kind="stable")
    end = np.r_[np.flatnonzero(np.diff(scores[order].astype(float))), len(scores) - 1]
    tp = np.cumsum(positive[order])[end]
    fp = end + 1 - tp
    if len(tp) > 2:
        keep = np.r_[True, (np.diff(tp, 2) != 0) | (np.diff(fp, 2) != 0), True]
        tp, fp = tp[keep], fp[keep]
    fmr = np.r_[0., fp / fp[-1]]
    fnmr = np.r_[1., 1. - tp / tp[-1]]
    i = np.argmin(np.abs(fmr - fnmr))
    auc = np.sum(np.diff(fmr) * (2. - fnmr[1:] - fnmr[:-1]) / 2)
    return auc, (fmr[i] + fnmr[i]) / 2, [
        (fmr[j], fnmr[j]) for j in (np.argmin(abs(fmr - target)) for target in TARGETS)
    ]


def sentence(values):
    """Keep paired releases in stable press order and take up to 50 actual keystrokes."""
    x = np.asarray(values)
    if x.ndim != 2 or x.shape[1] != 2 or x.dtype.kind not in "fiu" or len(x) > 4096:
        raise ValueError("Invalid timing matrix")
    if not np.isfinite(x).all() or (x < 0).any() or (x > 2**52).any():
        raise ValueError("Invalid timestamp")
    x = np.rint(x).astype(np.int64)
    x = x[np.argsort(x[:, 0], kind="stable")[:KEYS]]
    if len(x) >= MIN_KEYS:
        x -= x[0, 0]
        if (x[:, 1] > x[:, 0]).all() and x[:, 1].max() < 30000:
            return x
    return np.empty((0, 2), dtype=np.int64)


def _families(sessions):
    absolute = np.zeros((len(sessions), *SHAPE))
    extra = np.zeros((len(sessions), 2, 3, 9))
    for i, block in enumerate(sessions):
        if len(block) < MIN_KEYS + 1:
            continue
        counts, _ = timing_counts(block)
        motifs = rhythm.rhythm_counts(block)
        if (2 * counts[:, 0].sum() >= len(block) - 1 and
                (2 * motifs.sum(-1).min(-1) >= len(block) - np.array([4, 5])).all() and
                (motifs.sum(-1) > 0).all()):
            absolute[i] = counts
            extra[i] = motifs
    return rhythm._absolute(absolute), *np.moveaxis(rhythm._normalize(extra), 1, 0)


def backgrounds(sessions):
    """One enrollment sentence per separate background writer, in fixed writer order."""
    refs = _families(sessions)
    eligible = np.flatnonzero(np.logical_and.reduce([v.sum(-1).min(-1) > 0 for v in refs]))
    if len(eligible) < 48:
        raise ValueError("Insufficient background")
    groups = fusion.background_groups(refs, np.arange(len(sessions)), eligible[:48])
    return tuple(bank for _, bank in groups)


def compare(jar: Path, sessions, pairs, banks):
    """Score the listed pairs in order. Unsupported comparisons remain in the output."""
    if (pairs.ndim != 2 or pairs.shape[1] != 2 or pairs.dtype.kind not in "iu"
            or not 0 < len(pairs) <= N_PAIRS or not 0 < len(sessions) <= OWNERS * SESSIONS
            or (pairs < 0).any() or (pairs >= len(sessions)).any()
            or (pairs[:, 0] == pairs[:, 1]).any()):
        raise ValueError("Invalid session pair")
    payload = io.BytesIO()
    payload.write(struct.pack(">II", 0x4B564301, len(sessions)))
    for block in sessions:
        payload.write(struct.pack(">I", len(block)))
        payload.write(block.T.astype(">i4").tobytes())
    payload.write(struct.pack(">I", len(pairs)))
    payload.write(pairs.astype(">i4").tobytes())
    result = subprocess.run(["java", "-Xmx512m", "-jar", str(jar)], input=payload.getvalue(),
                            stdout=subprocess.PIPE, check=True, timeout=300)
    if len(result.stdout) != 24 * len(pairs):
        raise ValueError("Invalid JVM reply")
    kotlin, l1, l2 = np.frombuffer(result.stdout, dtype=">f8").reshape(-1, 3).T
    payload.close()
    features = _families(sessions)
    cross = np.full(len(pairs), np.inf)
    for start in range(0, len(pairs), 4096):
        chunk = slice(start, start + 4096)
        a, b = pairs[chunk].T
        cross[chunk] = fusion.paired_cross(tuple(p[a] for p in features),
                                           tuple(p[b] for p in features), banks)
    output = {}
    for name, distance in (("Kotlin", kotlin), ("Cross", cross), ("L1", l1), ("L2", l2)):
        supported = np.isfinite(distance)
        if not supported.any() or np.isnan(distance).any() or (distance < 0.).any():
            raise ValueError("Invalid distance output")
        # KVC's affine mapping leaves the mean of five distances rank-equivalent.
        maximum = distance[supported].max()
        output[name] = np.where(supported, 1. - distance / (maximum or 1.), 0.)
        print(name, "unsupported pairs", (~supported).sum(), "of", len(distance), flush=True)
    return output
