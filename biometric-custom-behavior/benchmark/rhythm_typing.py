"""Compare model-free timing features against the calibrated duration control."""
import argparse
from pathlib import Path

import numpy as np

from aalto_typing import fragments
from continuous_typing import read_timings
from duration_typing import (MAX_PROBES, PRESS_COUNT, extend, length_limits, prefix_groups,
                             single_trials, slices)
from sequential_typing import KEYS, keyrecs_rows, mit_rows
from statistical_typing import cutoffs
from trusted_typing import VISITS, compare, datasets, evidence_trials

METHODS = ("relative", "micro", "llr", "micro_llr", "fusion")
STEPS = range(1, MAX_PROBES + 1)
EDGES = (
    (.4, .6, .8, .95, 1.05, 1.25, 1.6, 2.5),
    (.15, .25, .35, .45, .55, .70, 1., 1.5),
    (-.6, -.4, -.2, -.05, .05, .2, .4, .6),
)


def rhythm_counts(block):
    """Two families, each with three channels and nine bins. No key labels."""
    result = np.zeros((2, 3, 9))
    for start, end in fragments(block):
        if end - start < 5:
            continue
        down, up = block[start:end].T
        gaps = np.diff(down)
        windows = np.lib.stride_tricks.sliding_window_view(gaps, 4)
        tempo = np.median(windows, axis=1)
        previous, current = windows[:, -2:].T
        valid = (tempo > 0) & (previous + current > 0)
        local = tempo[valid]
        a, b = previous[valid], current[valid]
        ratios = (b / local, (up - down)[4:][valid] / local, (b - a) / (b + a))
        for channel, (values, edges) in enumerate(zip(ratios, EDGES, strict=True)):
            bins = np.searchsorted(edges, values, side="right")
            result[0, channel] += np.bincount(bins, minlength=9)

        # Each motif has three states. Count directed transitions between adjacent motifs.
        overlap = (up[:-1] > down[1:]).astype(int)
        early, late = windows[:, :2].sum(1), windows[:, 2:].sum(1)
        motifs = (overlap[:-1] + overlap[1:],
                  np.lib.stride_tricks.sliding_window_view(gaps, 3).argmax(1),
                  np.where(4 * late < 3 * early, 0, np.where(3 * late > 4 * early, 2, 1)))
        for channel, states in enumerate(motifs):
            result[1, channel] += np.bincount(3 * states[:-1] + states[1:], minlength=9)
    return result


def aggregate(rows, groups):
    counts = np.zeros((len(groups), 2, 3, 9))
    for result, indices in zip(counts, groups, strict=True):
        for i in indices:
            result += rhythm_counts(np.asarray(rows[i][2]).reshape(2, KEYS).T)
    # Half the possible observations in the shortest channel, per family.
    possible = groups.shape[1] * np.array([KEYS - 4, KEYS - 5])
    counts[2 * counts.sum(-1).min(-1) < possible] = 0.
    return counts


def _normalize(counts):
    if not np.isfinite(counts).all() or (counts < 0.).any():
        raise ValueError("Invalid histogram")
    mass = counts.sum(-1, keepdims=True)
    return np.divide(counts, mass, out=np.zeros_like(counts, dtype=float), where=mass > 0.)


def _absolute(counts):
    return _normalize(counts.swapaxes(1, 2).reshape(len(counts), counts.shape[2], -1))


def families(item):
    """The trusted absolute distribution already gives equal mass to each visit."""
    visits = _normalize(np.stack(item.extra_refs))
    average = visits.mean(0)
    average[(visits.sum(-1) == 0.).any(axis=(0, 3))] = 0.
    return _absolute(item.reference), average[:, 0], average[:, 1]


def _owners(item):
    if not item.own.any(1).all():
        raise ValueError("Missing writer in calibration")
    return item.writers[item.own.argmax(1)]


def population(item, size=16):
    """A single anonymous prior per channel, solely from development enrollment."""
    profiles = families(item)
    owners = _owners(item)
    usable = np.logical_and.reduce([p.sum(-1).min(-1) > 0. for p in profiles])
    indices = np.flatnonzero(usable)
    selected = indices[np.argsort(owners[indices])[:size]]
    if size < 2 or len(np.unique(owners[selected])) != size:
        raise ValueError("Insufficient independent background writers")
    return tuple(p[selected].mean(0) for p in profiles), owners[selected]


def smooth(values):
    """One percent uniform mass after counting and normalizing the whole distribution."""
    return .99 * values + .01 / values.shape[-1]


def distances(refs, probes, prior):
    """Lower is closer. Negative LLR equals KL(probe||owner) minus KL(probe||prior)."""
    result = {}
    numerator, denominator = 0., 0.
    for key, ref, probe, bg in zip(("absolute", "relative", "micro"), refs, probes, prior,
                                   strict=True):
        valid = (ref.sum(-1).min(-1) > 0.)[:, None] & (probe.sum(-1).min(-1) > 0.)
        # Smooth each categorical distribution once, after all eligible counts are pooled.
        ref, probe, bg = map(smooth, (ref, probe, bg))
        width = ref.shape[1]
        if key != "absolute":
            affinity = np.einsum("ick,jck->ij", np.sqrt(ref), np.sqrt(probe)) / width
            result[key] = np.where(valid, np.maximum(1. - affinity, 0.), np.inf)
        log_probe = np.log(probe)
        entropy = (probe * log_probe).sum((1, 2))
        owner = (entropy - np.einsum("jck,ick->ij", probe, np.log(ref))) / width
        other = (probe * (log_probe - np.log(bg))).sum((1, 2)) / width
        if key != "relative":
            label = "llr" if key == "absolute" else "micro_llr"
            result[label] = np.where(valid, owner - other, np.inf)
        numerator += np.where(valid, np.maximum(owner, 0.), np.inf)
        denominator += np.maximum(other, 0.)
    result["fusion"] = np.divide(numerator, denominator, out=np.full_like(numerator, np.inf),
                                 where=denominator > 1e-12)
    return result


def probe_families(item):
    for n, starts, groups, close in prefix_groups(item, first=1):
        absolute = item.probes[groups]
        extra = item.extra_probes[groups]
        summed = absolute.sum(axis=1)
        summed[(absolute.sum((2, 4)) == 0.).any((1, 2))] = 0.
        total = extra.sum(axis=1)
        total[(extra.sum(-1) == 0.).any((1, 3))] = 0.
        relative, micro = np.moveaxis(_normalize(total), 1, 0)
        yield n, starts, close, (_absolute(summed), relative, micro)


def _scores(item, prior):
    refs = families(item)
    for n, starts, close, probes in probe_families(item):
        yield n, starts, close, distances(refs, probes, prior)


def cuts(scores, own, writers, excluded, owners):
    """Remove background authors from both axes before choosing any operating point."""
    keep = ~np.isin(owners, excluded)[:, None] & ~np.isin(writers, excluded)
    impostors = keep & ~own
    limits = {}
    for name, values in scores.items():
        eligible = values[impostors & np.isfinite(values)]
        if not len(eligible):
            raise ValueError("Missing calibration impostors")
        best = eligible.min()
        if name in ("llr", "micro_llr"):
            limits[name] = 1.25 * min(best, 0.)
        else:
            limits[name] = .8 * min(best, 1.)
    return limits


def calibrate(development, prior, excluded):
    limits = {}
    for name in ("usable within", "usable between"):
        item = development[name]
        seen = set()
        for n, starts, _, values in _scores(item, prior):
            seen.add(n)
            row = cuts(values, item.own[:, starts], item.writers[starts], excluded, _owners(item))
            if n in limits:
                row = {m: min(row[m], limits[n][m]) for m in METHODS}
            limits[n] = row
        if seen != set(STEPS):
            raise ValueError("Incomplete calibration")
    return limits


def supplements(item, prior, limits):
    """Only new evidence. The caller keeps all previous duration decisions."""
    decisions = {m: np.zeros_like(item.own) for m in METHODS}
    checkpoints = {}
    for n, starts, close, values in _scores(item, prior):
        guard = (item.thresholds[:, None] > 0.) & (close > 0)
        for name, matches in decisions.items():
            cutoff = limits[n][name]
            if not np.isfinite(cutoff) or (cutoff > 0. if "llr" in name else not 0. <= cutoff <= .8):
                raise ValueError("Invalid feature cutoff")
            matches[:, starts] |= guard & (values[name] < cutoff)
        checkpoints[n] = {m: v.copy() for m, v in decisions.items()}
    return {n: checkpoints.get(n, decisions) for n in STEPS}


def report(label, name, item, caps, prior, limits):
    previous = {1: item.baseline}
    previous.update({n: methods["calibrated"] for n, methods in extend(item, caps).items()})
    additions = supplements(item, prior, limits)
    for mode, index, _ in slices(item.writers):
        own = item.own[:, index]
        external = ~own.any(0)
        print(label, name, mode, "profiles G I external-I", len(own), own.sum(), (~own).sum(),
              external.sum() * len(own))
        for n, matches in previous.items():
            before = matches[:, index]
            fields = [n * PRESS_COUNT, (own & ~before).sum(), (~own & before).sum()]
            for rule in METHODS:
                after = before | additions[n][rule][:, index]
                counts, added, lost, passed = compare(own, before, after)
                outside = (~before[:, external] & after[:, external]).sum()
                fields.append("/".join(map(str, (*counts, added, outside, lost, int(passed)))))
            print(*fields, flush=True)


def evaluate_single(label, jar, rows, original, caps, prior, limits):
    for name, item in single_trials(jar, rows, original, extract=aggregate):
        if name.endswith("between"):
            report(label, name, item, caps, prior, limits)


def study(jar, data, laser, tappy, *, mit=None):
    original = cutoffs(jar, data, stability=True)
    rows = list(keyrecs_rows(data, development=True))
    development = dict(single_trials(jar, rows, original, extract=aggregate))
    caps = length_limits(development, original["personal"])
    prior, excluded = population(development["usable between"])
    limits = calibrate(development, prior, excluded)
    print("background writers", len(excluded), "duration caps", caps)
    print("feature caps", limits, flush=True)
    print("presses control-FR control-FA", *METHODS,
          "each FR/FA/FR-down/FR-up/FA-up/new-FA/external-new-FA/lost-G/pass")
    for name, item in development.items():
        if name.startswith("usable "):
            report("Development", name, item, caps, prior, limits)
    held_out = list(keyrecs_rows(data, development=False))
    evaluate_single("KeyRecs", jar, held_out, original, caps, prior, limits)
    if mit is not None:
        with mit.open("rb") as stream:
            evaluate_single("MIT", jar, list(mit_rows(stream)), original, caps, prior, limits)
    for label, sessions in datasets(laser, tappy):
        trials = evidence_trials(jar, sessions, original, extra=held_out, extract=aggregate)
        for name, visit, _, _, item in trials:
            if visit == VISITS:
                report(label, name, item, caps, prior, limits)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mit", type=Path, help="Additional MIT-CSXPD transfer check")
    for key in ("jar", "fixed", "free", "laser", "tappy"):
        parser.add_argument(key, type=Path)
    args = parser.parse_args()
    with args.free.open("rb") as stream:
        data = read_timings(args.fixed, stream)
    with args.laser.open("rb") as laser, args.tappy.open("rb") as tappy:
        study(args.jar, data, laser, tappy, mit=args.mit)
