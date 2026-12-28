"""Offline cross-calibration of timing-only Fusion. No fitted model or text features."""
import argparse
from itertools import combinations
from pathlib import Path

import numpy as np

import rhythm_typing as rhythm
from continuous_typing import read_timings
from duration_typing import PRESS_COUNT, extend, length_limits, single_trials, slices
from feature_stability import accumulate
from sequential_typing import KEYS, keyrecs_rows, mit_rows
from siamese_typing import PROBE, REFERENCE
from statistical_typing import TEMPO, cutoffs
from trusted_typing import VISITS, compare, datasets, evidence_trials

FOLDS = 3
RULES = ("cross", "personal", "tempo", "combined")
OUTPUT = ("legacy", *RULES, "union")


def enrollment_parts(rows, indices, counts):
    """Only approved enrollment halves are retained by the trial driver."""
    if indices.shape[1] != REFERENCE or REFERENCE != 2 * PROBE:
        raise ValueError("Expected two disjoint enrollment halves")
    groups = np.arange(len(counts)).reshape(-1, PROBE)
    absolute = rhythm._absolute(accumulate(counts, groups))
    extra = rhythm._normalize(rhythm.aggregate(rows, indices.reshape(-1, PROBE)))
    return tuple(f.reshape(len(indices), 2, *f.shape[1:])
                 for f in (absolute, extra[:, 0], extra[:, 1]))


def _hellinger(a, b):
    return .5 * np.square(np.sqrt(a) - np.sqrt(b)).sum(-1)


def instability(parts):
    """One median drift per profile and channel across all pairs of half-visits."""
    halves = np.concatenate(parts, axis=1)
    pairs = [_hellinger(halves[:, a], halves[:, b])
             for a, b in combinations(range(halves.shape[1]), 2)]
    result = np.median(pairs, axis=0)
    result[(halves.sum(-1) == 0.).any(1)] = np.nan
    return result


def channel_weights(ref, prior, drift):
    if (drift.shape != ref.shape[:2] or not np.isfinite(drift).all() or (drift < 0.).any()):
        raise ValueError("Invalid within-writer drift")
    distinct = _hellinger(ref, prior)
    floor = 1. / (PROBE * (KEYS - 1))
    weights = np.clip(np.sqrt((distinct + floor) / (drift + floor)), .5, 2.)
    return weights / weights.sum(1, keepdims=True)


def backgrounds(item):
    """Build three independent banks solely from first-visit development enrollments."""
    refs = rhythm.families(item)
    owners = rhythm._owners(item)
    if len(np.unique(owners)) != len(owners):
        raise ValueError("Repeated population writer")
    usable = np.logical_and.reduce([p.sum(-1).min(-1) > 0. for p in refs])
    ids = np.flatnonzero(usable)
    return background_groups(refs, owners, ids)


def background_groups(refs, owners, ids):
    """Partition eligible enrollment authors, never grouping probes by identity."""
    bands = len(TEMPO) + 1
    if len(ids) < FOLDS * bands:
        raise ValueError("Incomplete background sample")
    # The absolute histogram is joint with the three existing local tempo bands.
    mass = refs[0][:, 1].reshape(len(owners), bands, -1).sum(-1)
    speed = mass @ np.arange(bands)
    result = []
    for fold in np.array_split(ids[np.argsort(owners[ids])], FOLDS):
        ordered = fold[np.argsort(speed[fold], kind="stable")]
        groups = [fold, *np.array_split(ordered, bands)]
        bank = tuple(np.stack([ref[group].mean(0) for group in groups]) for ref in refs)
        result.append((owners[fold], bank))
    return result


def disjoint_mask(owners, writers, members):
    return ~np.isin(owners, members)[:, None] & ~np.isin(writers, members)


def _kl(probe, target):
    """Per-channel KL, indexed by target, probe and channel."""
    expected = (probe * np.log(probe)).sum(-1)
    cross = np.einsum("jck,ick->ijc", probe, np.log(target))
    return np.maximum(expected - cross, 0.)


def paired_cross(refs, probes, banks):
    """Cross on aligned pairs, without constructing an all-against-all matrix."""
    if len(banks) != FOLDS:
        raise ValueError("Incomplete background")
    owner = 0.
    denominators = [0.] * FOLDS
    valid = True
    for ref, probe, *groups in zip(refs, probes, *banks, strict=True):
        valid = valid & (ref.sum(-1).min(-1) > 0.) & (probe.sum(-1).min(-1) > 0.)
        q = rhythm.smooth(probe)
        log_q = np.log(q)

        def divergence(target):
            delta = (q * (log_q - np.log(rhythm.smooth(target)))).sum(-1)
            return np.maximum(delta, 0.).mean(-1)

        owner += divergence(ref)
        for index, group in enumerate(groups):
            denominators[index] += divergence(group[0])
    closest = np.minimum.reduce(denominators)
    return np.divide(owner, closest, out=np.full_like(owner, np.inf),
                     where=valid & (closest > 1e-12))


def scores(refs, probes, bank, drift):
    """Choose the closest complete background across all families, never per bin."""
    valid = True
    stable = True
    numerators = [0., 0.]
    denominators = [0., 0.]
    for ref, probe, bg, noise in zip(refs, probes, bank, drift, strict=True):
        valid = valid & (ref.sum(-1).min(-1) > 0.)[:, None] & (probe.sum(-1).min(-1) > 0.)
        stable = stable & np.isfinite(noise).all(1)[:, None]
        weights = channel_weights(ref, bg[0], np.where(np.isfinite(noise), noise, 0.))
        q = rhythm.smooth(probe)
        owner = _kl(q, rhythm.smooth(ref))
        population = _kl(q, rhythm.smooth(bg))
        numerators[0] += owner.mean(-1)
        numerators[1] += np.einsum("ijc,ic->ij", owner, weights)
        denominators[0] += population.mean(-1)[None]
        denominators[1] += np.einsum("bjc,ic->ibj", population, weights)
    result = {}
    for rule in RULES:
        personal = rule in ("personal", "combined")
        numerator = numerators[personal]
        choices = denominators[personal]
        denominator = choices.min(axis=1) if rule in ("tempo", "combined") else choices[:, 0]
        supported = (valid & stable if personal else valid) & (denominator > 1e-12)
        result[rule] = np.divide(numerator, denominator, out=np.full_like(numerator, np.inf),
                                 where=supported)
    return result


def _trials(item, banks):
    if len(banks) != FOLDS or len(item.parts) != len(item.original):
        raise ValueError("Missing background or enrollment")
    refs = rhythm.families(item)
    drift = tuple(instability(parts) for parts in zip(*item.parts, strict=True))
    for n, starts, close, probes in rhythm.probe_families(item):
        yield n, starts, close, [scores(refs, probes, bank, drift) for bank in banks]


def calibrate(development, folds):
    """Every impostor pair must occur outside at least one entire background fold."""
    members, banks = zip(*folds, strict=True)
    limits = {n: dict.fromkeys(RULES, .8) for n in rhythm.STEPS}
    for name in ("usable within", "usable between"):
        item = development[name]
        owners = rhythm._owners(item)
        masks = [disjoint_mask(owners, item.writers, ids) for ids in members]
        if not np.logical_or.reduce(masks).all():
            raise ValueError("Blind calibration pairs")
        seen = set()
        for n, starts, _, per_fold in _trials(item, banks):
            seen.add(n)
            for mask, methods in zip(masks, per_fold, strict=True):
                impostors = mask[:, starts] & ~item.own[:, starts]
                for rule, values in methods.items():
                    eligible = values[impostors & np.isfinite(values)]
                    if not eligible.size:
                        raise ValueError("No eligible calibration impostors")
                    limits[n][rule] = min(limits[n][rule], .8 * eligible.min())
        if seen != set(rhythm.STEPS):
            raise ValueError("Incomplete duration calibration")
    return limits


def decisions(item, banks, limits):
    """The same rule must pass on all three backgrounds at the same checkpoint."""
    accepted = {rule: np.zeros_like(item.own) for rule in RULES}
    result = {}
    for n, starts, close, per_fold in _trials(item, banks):
        guard = (item.thresholds[:, None] > 0.) & (close > 0)
        for rule in RULES:
            cutoff = limits[n][rule]
            if not 0. <= cutoff <= .8:
                raise ValueError("Invalid Fusion cutoff")
            worst = np.maximum.reduce([d[rule] for d in per_fold])
            accepted[rule][:, starts] |= guard & (worst < cutoff)
        result[n] = {rule: matched.copy() for rule, matched in accepted.items()}
    for n in rhythm.STEPS:
        if n not in result:
            result[n] = accepted.copy()
        result[n]["union"] = np.logical_or.reduce([result[n][rule] for rule in RULES])
    return result


def summarize(own, before, old, matches):
    """Compare with Duration and explicitly account for swaps against the legacy Fusion."""
    counts, added, lost, passed = compare(own, before, matches)
    if lost:
        raise ValueError("Lost duration match")
    return (*counts, added, int(passed), (own & old & ~matches).sum(),
            (own & ~old & matches).sum(), (~own & old & ~matches).sum(),
            (~own & ~old & matches).sum())


def report(label, name, item, caps, prior, previous, banks, limits):
    controls = {1: item.baseline}
    controls.update({n: group["calibrated"] for n, group in extend(item, caps).items()})
    legacy = rhythm.supplements(item, prior, previous)
    new = decisions(item, banks, limits)
    for mode, index, _ in slices(item.writers):
        own = item.own[:, index]
        print(label, name, mode, "profiles G I external-I", len(own), own.sum(), (~own).sum(),
              (~own.any(0)).sum() * len(own))
        for n, base in controls.items():
            before = base[:, index]
            old = before | legacy[n]["fusion"][:, index]
            fields = [n * PRESS_COUNT, (own & ~before).sum(), (~own & before).sum()]
            for rule in OUTPUT:
                after = old if rule == "legacy" else before | new[n][rule][:, index]
                fields.append("/".join(map(str, summarize(own, before, old, after))))
            print(*fields, flush=True)


def study(jar, data, laser, tappy, mit):
    original = cutoffs(jar, data, stability=True)
    options = dict(extract=rhythm.aggregate, split=enrollment_parts)
    rows = list(keyrecs_rows(data, development=True))
    development = dict(single_trials(jar, rows, original, **options))
    caps = length_limits(development, original["personal"])
    prior, excluded = rhythm.population(development["usable between"])
    previous = rhythm.calibrate(development, prior, excluded)
    folds = backgrounds(development["usable between"])
    limits = calibrate(development, folds)
    banks = tuple(bank for _, bank in folds)
    print("background sizes", [len(members) for members, _ in folds], "limits", limits, flush=True)
    print("presses baseline-FR baseline-FA", *OUTPUT,
          "FR/FA/FR-down/FR-up/FA-up/new-FA/pass/lost-G/gained-G/removed-FA/added-FA")
    for name, item in development.items():
        if name.startswith("usable "):
            report("Development", name, item, caps, prior, previous, banks, limits)
    held_out = list(keyrecs_rows(data, development=False))
    for label, records in (("KeyRecs", held_out), ("MIT", list(mit_rows(mit)))):
        for name, item in single_trials(jar, records, original, **options):
            if name.endswith("between"):
                report(label, name, item, caps, prior, previous, banks, limits)
    for label, sessions in datasets(laser, tappy):
        trials = evidence_trials(jar, sessions, original, extra=held_out, **options)
        for name, visit, _, _, item in trials:
            if visit == VISITS:
                report(label, name, item, caps, prior, previous, banks, limits)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("jar", "fixed", "free", "laser", "tappy", "mit"):
        parser.add_argument(key, type=Path)
    args = parser.parse_args()
    with args.free.open("rb") as stream:
        data = read_timings(args.fixed, stream)
    with args.laser.open("rb") as laser, args.tappy.open("rb") as tappy, args.mit.open("rb") as mit:
        study(args.jar, data, laser, tappy, mit)
