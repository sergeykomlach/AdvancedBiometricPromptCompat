"""Deterministic enrollment-only reliability for the statistical typing benchmark."""
import numpy as np

from aalto_typing import comparison, monitor_union
from sequential_typing import KEYS
from siamese_typing import PROBE, REFERENCE

WEIGHTS = np.array([2., 1., 2., 1.]) / 6
BASE = np.stack((WEIGHTS, WEIGHTS)) / 2
# Alternate groups of one, two, three and six blocks, including chronological halves.
SHIFTS = np.array([(np.arange(REFERENCE) // size) % 2 == 0 for size in (1, 2, 3, PROBE)])


def accumulate(counts, groups):
    """Apply the evidence floor once per complete reference or probe."""
    total = counts[groups].sum(axis=1)
    mass = total[:, :, 0].sum(axis=(1, 2))
    total[2 * np.rint(mass) < groups.shape[1] * (KEYS - 1)] = 0.
    return total


def _components(refs, probes, *, paired=False):
    """Squared Hellinger by representation and channel. Zero counts are missing."""
    def roots(counts):
        mass = counts.sum(axis=(1, 3), keepdims=True)
        probabilities = counts / np.maximum(mass, 1.)
        pooled = np.sqrt(probabilities.sum(axis=1))
        joint = np.sqrt(probabilities.swapaxes(1, 2)).reshape(pooled.shape[:2] + (-1,))
        return pooled, joint

    # During enrollment compare only halves of the very same owner.
    axes = "ick,ick->ic" if paired else "ick,jck->ijc"
    affinity = [np.einsum(axes, left, right)
                for left, right in zip(roots(refs), roots(probes), strict=True)]
    return np.clip(1. - np.stack(affinity, axis=-2), 0., 1.)


def _supported(counts):
    return counts.sum(axis=(1, 3)).min(axis=1) > 0


def distances(refs, probes):
    """Original fixed weights. Reserve 2 for missing evidence."""
    components = _components(refs, probes)
    supported = _supported(refs)[:, None] & _supported(probes)
    pooled, joint = np.moveaxis(components @ WEIGHTS, -1, 0)
    pooled[~supported] = joint[~supported] = 2.
    return pooled, (pooled + joint) / 2


def drift_weights(drift):
    """Bound reliability multipliers before normalizing the eight weights per profile."""
    if (drift.ndim != 3 or drift.shape[1:] != BASE.shape or not np.isfinite(drift).all()
            or (drift < 0.).any() or (drift > 1.).any()):
        raise ValueError("Invalid enrollment drift")
    smooth = drift + 1. / (PROBE * (KEYS - 1))
    center = np.median(smooth, axis=(1, 2), keepdims=True)
    weights = BASE * np.clip(center / smooth, .5, 2.)
    return weights / weights.sum(axis=(1, 2), keepdims=True)


def stability_weights(counts, refs):
    """Return one frozen profile per row, using only its 12 reference windows."""
    if (refs.ndim != 2 or refs.shape[1] != REFERENCE or not np.issubdtype(refs.dtype, np.integer)
            or (refs < 0).any() or (refs >= len(counts)).any()
            or (np.diff(np.sort(refs, axis=1), axis=1) == 0).any()):
        raise ValueError("Invalid enrollment indices")
    evidence = counts[refs]
    if not np.isfinite(evidence).all() or (evidence < 0.).any():
        raise ValueError("Invalid enrollment counts")
    valid = np.ones(len(refs), dtype=bool)
    differences = []
    for split in SHIFTS:
        a = accumulate(counts, refs[:, split])
        b = accumulate(counts, refs[:, ~split])
        valid &= _supported(a) & _supported(b)
        differences.append(_components(a, b, paired=True))
    weights = drift_weights(np.median(differences, axis=0))
    weights[~valid] = BASE
    return weights


def personalized_distance(refs, probes, weights):
    """Only the claimed owner determines the weights for an entire row of trials."""
    if (weights.shape != (len(refs), *BASE.shape) or not np.isfinite(weights).all()
            or (weights <= 0).any() or not np.allclose(weights.sum((1, 2)), 1.)):
        raise ValueError("Invalid feature weights")
    values = np.einsum("ijrc,irc->ij", _components(refs, probes), weights)
    values[~(_supported(refs)[:, None] & _supported(probes))] = 2.
    return values


def guarded(original, statistical):
    return monitor_union(original, (original < 8.) & statistical)


def variants(original, sequential, scores, limits):
    """Isolate changing the weights, the global cutoff, or both against Extended."""
    union = monitor_union(original, sequential)

    def extended(profile, cutoff):
        return union | guarded(original, scores[profile] < limits[cutoff])

    fixed = extended("both", "both")
    replace = extended("personal", "personal")
    return fixed, {
        "replace": replace,
        "preserve": fixed | replace,
        "prior_limit": extended("personal", "both"),
        "limit_only": extended("both", "personal"),
    }


def compare_extended(original, sequential, scores, limits, own, expected):
    fixed, candidates = variants(original, sequential, scores, limits)
    if not np.array_equal(fixed, expected):
        raise ValueError("Mismatched Extended control")
    control = np.column_stack(((own & ~fixed).sum(1), (~own & fixed).sum(1)))
    results = {}
    for name, matches in candidates.items():
        counts, passed = comparison(matches, own, control)
        new_false = (~fixed & matches & ~own).sum()
        results[name] = counts, new_false, passed
        print("vs Extended", name, "FR FA FR-down FR-up FA-up new-FA", *counts, new_false,
              "gained lost", (~fixed & matches & own).sum(), (fixed & ~matches & own).sum(),
              "pass", passed)
    return results
