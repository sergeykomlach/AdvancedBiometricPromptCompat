"""Offline follow-up to the three-visit study. No probe can update enrollment."""
import argparse
from pathlib import Path

import numpy as np

from continuous_typing import read_timings
from feature_stability import accumulate, personalized_distance
from sequential_typing import KEYS, keyrecs_rows
from siamese_typing import PROBE, calibrate, read_study
from statistical_typing import cutoffs
from trusted_typing import (VISITS, ProbeEvidence, compare, datasets, evidence_trials,
                            histograms, preserve_trial)

MAX_PROBES = 4
LENGTHS = range(2, MAX_PROBES + 1)
PRESS_COUNT = KEYS * PROBE


def attempts(writers):
    """One held-out visit per writer. Keep short tails and distinguish external writers."""
    if (writers.ndim != 1 or not len(writers) or not np.issubdtype(writers.dtype, np.integer)
            or (writers < 0).any() or (writers[1:] < writers[:-1]).any()):
        raise ValueError("Invalid visit order")
    edges = np.r_[0, np.flatnonzero(writers[1:] != writers[:-1]) + 1, len(writers)]
    starts = np.concatenate([np.arange(a, b, MAX_PROBES) for a, b in zip(edges, edges[1:])])
    remaining = np.repeat(edges[1:], np.diff(edges)) - np.arange(len(writers))
    return starts, np.minimum(remaining, MAX_PROBES)


def single_trials(jar, rows, limits, *, extract=None, split=None):
    """KeyRecs single-visit calibration and separate held-out Preserve control."""
    study = read_study(jar, rows, 30, scores=True)
    writers = np.array([row[0] for row in rows])
    visits = np.array([row[1] for row in rows])
    for name, (refs, probes, own, _) in study.protocols.items():
        enrollment = 1 if name.endswith("between") else 2
        if not (visits[refs] == enrollment).all() or not (visits[probes] == 2).all():
            raise ValueError("Wrong KeyRecs visit")
        counts = histograms(rows, refs)
        groups = np.arange(len(counts)).reshape(refs.shape)
        reference = accumulate(counts, groups)
        probe = accumulate(histograms(rows, probes), np.arange(probes.size).reshape(probes.shape))
        original = study.scores[name]
        baseline, weights = preserve_trial(counts, groups, reference, probe, original,
                                          study.sequential[name], limits)
        yield name, ProbeEvidence(writers[probes[:, 0]], own, probe, reference, weights,
                                  np.full(len(own), limits["personal"]), original[None],
                                  baseline, limits["personal"],
                                  (extract(rows, refs),) if extract else (),
                                  extract(rows, probes) if extract else None,
                                  (split(rows, refs, counts),) if split else ())


def prefix_groups(item, first=2):
    """Compute all starts once. Do not join transitions across 50-key window boundaries."""
    _, available = attempts(item.writers)
    if item.probes.shape[0] != len(available) or item.original.shape[1:] != item.own.shape:
        raise ValueError("Mismatched probe axes")
    for n in range(first, MAX_PROBES + 1):
        starts = np.flatnonzero(available >= n)
        if not len(starts):
            continue
        groups = starts[:, None] + np.arange(n)
        close = (item.original[:, :, groups].mean(axis=-1) < 8.).sum(axis=0)
        yield n, starts, groups, close


def _prefixes(item):
    supported = item.probes.sum(axis=(1, 3)).min(axis=1) > 0.
    for n, starts, groups, close in prefix_groups(item):
        counts = item.probes[groups].sum(axis=1)
        # A well-supported block cannot cover up an unsupported neighbor.
        counts[~supported[groups].all(axis=1)] = 0.
        scores = personalized_distance(item.reference, counts, item.weights)
        yield n, starts, scores, close


def length_limits(development, ceiling):
    """Only KeyRecs development data, with the existing 20% impostor margin."""
    trials = {n: [] for n in LENGTHS}
    for name in ("usable within", "usable between"):
        item = development[name]
        for n, starts, scores, _ in _prefixes(item):
            own = item.own[:, starts]
            if not (scores[~own] < 1.).any():
                raise ValueError("Missing calibration evidence")
            trials[n].append((scores, own))
    if any(len(pairs) != 2 for pairs in trials.values()):
        raise ValueError("Incomplete duration calibration")
    return {n: min(ceiling, calibrate(pairs)) for n, pairs in trials.items()}


def extend(item, caps):
    """Evaluate each checkpoint in order. Earlier matches remain final."""
    if not 0. < item.ceiling < 1. or not all(0. < caps[n] <= item.ceiling for n in LENGTHS):
        raise ValueError("Invalid duration cutoff")
    methods = ["calibrated", "fixed"]
    if len(item.original) > 1:
        methods.append("two")
    decisions = {method: item.baseline.copy() for method in methods}
    results = {}
    for n, starts, scores, close in _prefixes(item):
        for method, matches in decisions.items():
            limit = item.ceiling if method == "fixed" else caps[n]
            threshold = np.minimum(item.thresholds, limit)[:, None]
            votes = 2 if method == "two" else 1
            matches[:, starts] |= (scores < threshold) & (close >= votes)
        results[n] = {method: matches.copy() for method, matches in decisions.items()}
    return {n: results.get(n, decisions) for n in LENGTHS}


def slices(writers):
    starts, available = attempts(writers)
    yield "disjoint", starts, available[starts]
    complete = starts[available[starts] == MAX_PROBES]
    yield "complete", complete, available[complete]
    yield "rolling", np.arange(len(available)), available


def report(label, name, item, caps):
    results = extend(item, caps)
    for mode, index, available in slices(item.writers):
        own = item.own[:, index]
        before = item.baseline[:, index]
        external = ~own.any(axis=0)
        print(label, name, mode, "profiles G I external-I FR FA", len(own), own.sum(), (~own).sum(),
              external.sum() * len(own), (own & ~before).sum(), (~own & before).sum(), flush=True)
        if not own.any():
            print("insufficient genuine attempts, retain any other-writer trials")
        for n in LENGTHS:
            eligible = own[:, available >= n]
            print(n * PRESS_COUNT, "profiles G I reaching length", eligible.any(1).sum(),
                  eligible.sum(), (~eligible).sum())
            for method, full in results[n].items():
                after = full[:, index]
                counts, added, lost, passed = compare(own, before, after)
                outside = (after[:, external] & ~before[:, external]).sum()
                print(method, "FR FA FR-down FR-up FA-up new-FA external-new-FA lost-G",
                      *counts, added, outside, lost, "pass", passed)


def study(jar, data, laser, tappy):
    limits = cutoffs(jar, data, stability=True)
    development = list(keyrecs_rows(data, development=True))
    calibration = dict(single_trials(jar, development, limits))
    caps = length_limits(calibration, limits["personal"])
    print("KeyRecs duration cutoffs", caps, flush=True)
    # Shifted starts can expose false matches hidden by disjoint development attempts.
    for name, item in calibration.items():
        if name.startswith("usable "):
            report("Development", name, item, caps)
    held_out = list(keyrecs_rows(data, development=False))
    for name, item in single_trials(jar, held_out, limits):
        if name.endswith("between"):
            report("KeyRecs", name, item, caps)
    for label, sessions in datasets(laser, tappy):
        for name, visit, _, _, item in evidence_trials(jar, sessions, limits, extra=held_out):
            if visit == VISITS:
                report(label, name, item, caps)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("jar", "fixed", "free", "laser", "tappy"):
        parser.add_argument(key, type=Path)
    args = parser.parse_args()
    with args.free.open("rb") as stream:
        data = read_timings(args.fixed, stream)
    with args.laser.open("rb") as laser, args.tappy.open("rb") as tappy:
        study(args.jar, data, laser, tappy)
