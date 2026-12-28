"""Offline multi-session typing with an external, one-shot enrollment source."""
import argparse
from collections import Counter
from dataclasses import dataclass
from itertools import combinations
from pathlib import Path

import numpy as np

from aalto_typing import comparison
from continuous_typing import read_timings
from feature_stability import (BASE, _components, accumulate, distances, drift_weights,
                               personalized_distance, stability_weights, variants)
from multisession_typing import read_laser
from sequential_typing import KEYS, keyrecs_rows, tappy_days
from siamese_typing import PROBE, REFERENCE, read_study
from statistical_typing import SHAPE, cutoffs, timing_counts

VISITS = 3
MAX_TRANSITIONS = REFERENCE * (KEYS - 1)


class TrustedProfile:
    """Single-threaded experiment. Only the independent source supplies enrollment evidence."""

    def __init__(self, owner, consume):
        self._owner = owner
        self._consume = consume
        self._last = 0
        self._sessions = []

    def enroll(self, visit):
        """Request one approved session. No score, probe or caller-supplied sample is accepted."""
        if type(visit) is not int or not self._last < visit <= VISITS:
            return False
        self._last = visit
        approved = self._consume((self._owner, visit))
        if not isinstance(approved, np.ndarray) or approved.dtype.kind not in "fiu":
            return False
        counts = np.array(approved, dtype=float, copy=True)
        if (counts.shape != SHAPE or not np.isfinite(counts).all() or (counts < 0).any()
                or (counts > MAX_TRANSITIONS).any()):
            return False
        mass = counts.sum(axis=(0, 2))
        size = round(mass[0])
        if (not MAX_TRANSITIONS // 2 <= size <= MAX_TRANSITIONS
                or not np.allclose(mass, size, rtol=0., atol=1e-8)
                or any(np.array_equal(counts, other) for other in self._sessions)):
            return False
        self._sessions.append(counts)
        return True

    def snapshot(self):
        """Equal weight per visit, independent of valid transitions within that visit."""
        if len(self._sessions) < 2:
            return None
        pairs = [_components(a[None], b[None], paired=True)
                 for a, b in combinations(self._sessions, 2)]
        drift = np.median(pairs, axis=0)
        weights = drift_weights(drift)[0]
        threshold = (weights * drift[0]).sum() + 1. / (PROBE * (KEYS - 1))
        pooled = np.mean([s / s.sum(axis=(0, 2), keepdims=True) for s in self._sessions], axis=0)
        return pooled, weights, threshold


def candidates(preserve, original, scores, thresholds, ready, limits):
    """Freeze the first control. Require all requested approvals for extra decisions."""
    first = preserve[0]
    close = original < 8.
    cap = np.minimum(thresholds, limits["personal"])[:, None]
    pooled = ready[:, None] & close.any(0) & (scores < cap)
    any_match = preserve.any(0)
    corroborated = ready[:, None] & (close.sum(0) >= 2) & any_match
    return {"pooled": first | pooled,
            "corroborated": first | corroborated,
            "combined": first | pooled | corroborated,
            "any": first | (ready[:, None] & any_match)}


def compare(own, before, after):
    control = np.column_stack(((own & ~before).sum(1), (~own & before).sum(1)))
    counts, passed = comparison(after, own, control)
    return counts, (~own & ~before & after).sum(), (own & before & ~after).sum(), passed


def _aligned(studies, name, writers, boundary, enrolled):
    # All JVM calls start with exactly the same final visit rows. Later rows are references.
    common = None
    for study, ids in zip(studies, writers, strict=True):
        if name not in study.protocols:
            return
        refs = study.protocols[name][0]
        owners = set(ids[refs[:, 0]])
        common = owners if common is None else common & owners
    cohort = sorted(owner for owner in common if owner < enrolled)
    if len(cohort) < 2:
        return
    test_writers = sorted(common)
    previous = None
    for study, ids in zip(studies, writers, strict=True):
        refs, probes, own, _ = study.protocols[name]
        selected = np.isin(ids[refs[:, 0]], cohort)
        trials = np.isin(ids[probes[:, 0]], test_writers)
        refs, probes = refs[selected], probes[trials]
        if ((refs < boundary).any() or (probes >= boundary).any()
                or not np.array_equal(ids[refs[:, 0]], cohort)
                or (previous is not None and not np.array_equal(previous, probes))):
            raise ValueError("Mismatched enrollment or held-out visit")
        previous = probes
        index = np.ix_(selected, trials)
        yield refs, probes, own[index], study.scores[name][index], study.sequential[name][index]


@dataclass(frozen=True, repr=False)
class ProbeEvidence:
    """In-memory 300-key trials. Writer IDs delimit consecutive probes, including outsiders."""
    writers: np.ndarray
    own: np.ndarray
    probes: np.ndarray
    reference: np.ndarray
    weights: np.ndarray
    thresholds: np.ndarray
    original: np.ndarray
    baseline: np.ndarray
    ceiling: float
    extra_refs: tuple = ()
    extra_probes: np.ndarray | None = None
    parts: tuple = ()


def histograms(blocks, indices):
    return np.stack([timing_counts(np.asarray(blocks[i][2]).reshape(2, KEYS).T)[0]
                     for i in indices.ravel()])


def preserve_trial(counts, groups, ref, probe, original, sequential, limits):
    weights = stability_weights(counts, groups)
    stats = {"both": distances(ref, probe)[1],
             "personal": personalized_distance(ref, probe, weights)}
    return variants(original, sequential, stats, limits)[1]["preserve"], weights


def _evaluate_visits(aligned, references, final, writers, limits, extract, split):
    probes = aligned[0][1]
    counts = histograms(final, probes)
    probe = accumulate(counts, np.arange(len(counts)).reshape(probes.shape))
    owners = writers[0][aligned[0][0][:, 0]]
    # The public replay simulates independent authorization from enrollment labels alone.
    # Each grant holds the exact aggregate and can be consumed only once by its writer.
    approved = {}
    profiles = [TrustedProfile(owner, lambda key: approved.pop(key, None)) for owner in owners]
    ready = np.ones(len(owners), dtype=bool)
    extra_probes = extract(final, probes) if extract else None
    extra_refs, parts = [], []
    preserve, original = [], []
    for visit, (blocks, trial) in enumerate(zip(references, aligned, strict=True), 1):
        refs, _, own, distances_kotlin, sequential = trial
        counts = histograms(blocks, refs - len(final))
        groups = np.arange(len(counts)).reshape(refs.shape)
        ref = accumulate(counts, groups)
        for owner, values in zip(writers[visit - 1][refs[:, 0]], ref, strict=True):
            approved[owner, visit] = values
        for i, profile in enumerate(profiles):
            if not profile.enroll(visit):
                ready[i] = False

        if extract:
            features = extract(blocks, refs - len(final))
            features[~ready] = 0.
            extra_refs.append(features)
        if split:
            halves = split(blocks, refs - len(final), counts)
            for family in halves:
                family[~ready] = 0.
            parts.append(halves)

        # Reuse Preserve unchanged for the single-session controls.
        single, _ = preserve_trial(counts, groups, ref, probe, distances_kotlin, sequential, limits)
        preserve.append(single)
        original.append(distances_kotlin)
        if visit == 1:
            continue
        pooled = np.zeros_like(ref)
        weights = np.tile(BASE, (len(owners), 1, 1))
        thresholds = np.zeros(len(owners))
        for i in np.flatnonzero(ready):
            pooled[i], weights[i], thresholds[i] = profiles[i].snapshot()
        scores = personalized_distance(pooled, probe, weights)
        guards = np.stack(original)
        rules = candidates(np.stack(preserve), guards, scores, thresholds, ready, limits)
        print("visits", visit, "approved with sufficient evidence", ready.sum(), "of", len(ready))
        evidence = ProbeEvidence(writers[0][probes[:, 0]], own, probe, pooled, weights, thresholds,
                                 guards, rules["combined"], limits["personal"],
                                 tuple(extra_refs), extra_probes, tuple(parts))
        yield visit, {"first": preserve[0], "latest": preserve[-1]}, rules, evidence


def paired_trials(jar, sessions, limits, *, extra=()):
    for name, visit, controls, rules, item in evidence_trials(jar, sessions, limits, extra=extra):
        yield name, visit, item.own, controls, rules


def evidence_trials(jar, sessions, limits, *, extra=(), extract=None, split=None):
    """Compare prefixes 1+2 and 1+2+3 against the same fourth visit on a common cohort."""
    if not all(0. < limits[name] < 1. for name in ("both", "personal")):
        raise ValueError("Invalid calibration")
    cohort = [visits for visits in sessions if len(visits) == VISITS + 1]
    print("four visits", len(cohort), "of", len(sessions), flush=True)
    if len(cohort) < 2:
        return

    def rows(index, role):
        return [(owner, role, block) for owner, visits in enumerate(cohort) for block in visits[index]]

    final = rows(VISITS, 2)
    references = [rows(i, 1) for i in range(VISITS)]
    # The paired JVM driver needs a first visit to delimit external writers' trials.
    # Give them disjoint IDs and discard their entire reference rows before enrollment.
    external = {1: [], 2: []}
    for owner, visit, block in extra:
        if type(owner) is not int or owner < 0 or visit not in external:
            raise ValueError("Invalid external writer or visit")
        external[visit].append((len(cohort) + owner, visit, block))
    final.extend(external[2])
    for ref in references:
        ref.extend(external[1])
    studies = [read_study(jar, final + ref, 30, scores=True) for ref in references]
    writers = [np.array([row[0] for row in final + ref]) for ref in references]
    for name in ("usable between", "uninterrupted between"):
        aligned = list(_aligned(studies, name, writers, len(final), len(cohort)))
        if not aligned:
            print(name, "insufficient common profiles")
            continue
        own = aligned[0][2]
        outside = (~own.any(0)).sum()
        print(name, "owners G I", len(own), own.sum(), (~own).sum(), "external probes", outside)
        for trial in _evaluate_visits(aligned, references, final, writers, limits, extract, split):
            yield name, *trial


def evaluate(label, jar, sessions, limits, extra):
    print(label, flush=True)
    for _, _, own, controls, rules in paired_trials(jar, sessions, limits, extra=extra):
        for control, before in controls.items():
            print(control, "FR FA", (own & ~before).sum(), (~own & before).sum())
            for method, after in rules.items():
                counts, added, lost, passed = compare(own, before, after)
                print(method, "FR FA FR-down FR-up FA-up new-FA lost-G", *counts, added, lost,
                      "pass", passed, flush=True)


def datasets(laser, tappy):
    records = read_laser(laser)
    if any(set(writer) != {1, 2, 3, 4} for writer in records):
        raise ValueError("Expected four indexed sessions")
    print("LASER task orders", Counter(tuple(v[i][0] for i in sorted(v)) for v in records))
    yield "LASER", [[v[i][1] for i in sorted(v)] for v in records]
    yield "Tappy", list(tappy_days(tappy, VISITS + 1))


def study(jar, laser, tappy, limits, *, extra=()):
    extra = list(extra)
    for label, sessions in datasets(laser, tappy):
        evaluate(label, jar, sessions, limits, extra)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--extra", action="store_true", help="Add held-out KeyRecs impostor probes")
    for key in ("jar", "fixed", "free", "laser", "tappy"):
        parser.add_argument(key, type=Path)
    args = parser.parse_args()
    with args.free.open("rb") as stream:
        data = read_timings(args.fixed, stream)
    thresholds = cutoffs(args.jar, data, stability=True)
    with args.laser.open("rb") as laser, args.tappy.open("rb") as tappy:
        study(args.jar, laser, tappy, thresholds,
              extra=keyrecs_rows(data, development=False) if args.extra else ())
