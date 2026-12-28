"""Offline hardware keyboard comparisons. Keep paired rows in memory and report aggregates only."""
import argparse
from dataclasses import dataclass
from pathlib import Path
import subprocess

import numpy as np

from keyboard_study import cmu_sessions, encode, keyrecs_sessions, parse_report


@dataclass
class Panel:
    owners: np.ndarray
    refs: np.ndarray
    writers: np.ndarray
    probes: np.ndarray
    baseline: np.ndarray

    @property
    def genuine(self):
        return self.owners[:, None] == self.writers


def panel(encoded, screening, trials, pairs):
    # Kotlin supplies the exact selected positions and decisions in this same chronological order.
    rows = np.fromstring(encoded, sep=" ", dtype=np.int64).reshape(-1, 22)
    available = rows[rows[:, 1] > 1]
    if len(screening) != len(available) or set(screening) - set("01"):
        raise ValueError("Screening mismatch")
    held = available[np.frombuffer(screening.encode(), dtype=np.uint8) == ord("1")]
    enrollment = rows[rows[:, 1] == 1]
    owners, selected, baseline = [], [], []
    for line in pairs:
        _, owner, offsets, mask = line.split()
        indices = [int(x) for x in offsets.split(",")]
        if (owner not in trials or int(owner) in owners or len(indices) != 3 or
                len(set(indices)) != 3 or min(indices) < 0 or max(indices) >= 6 or
                len(mask) != len(held) or set(mask) - set("01")):
            raise ValueError("Invalid paired trials")
        own = held[:, 0] == int(owner)
        matches = np.frombuffer(mask.encode(), dtype=np.uint8) == ord("1")
        if trials[owner] != (own.sum(), matches[own].sum(), matches[~own].sum()):
            raise ValueError("Baseline mismatch")
        captures = enrollment[enrollment[:, 0] == int(owner)]
        if max(indices) >= len(captures):
            raise ValueError("Missing reference")
        owners.append(int(owner))
        selected.append(captures[indices])
        baseline.append(matches)
    if len(owners) != len(trials) or not owners:
        raise ValueError("Incomplete paired trials")

    def timings(data):
        down = data[..., 2:12]
        durations = np.concatenate([data[..., 12:] - down, np.diff(down, axis=-1)], axis=-1)
        if (durations < 0).any():
            raise ValueError("Invalid key timing")
        return np.log1p(durations)

    return Panel(np.array(owners), timings(np.stack(selected)), held[:, 0], timings(held), np.stack(baseline))


def load(jar, dataset, path):
    data = encode((cmu_sessions if dataset == "cmu" else keyrecs_sessions)(path))
    return replay_panel(jar, dataset, data)[0]


def replay_panel(jar, dataset, data):
    main = "dev.skomlach.biometric.compat.engine.internal.behavior.BenchmarkKt"
    result = subprocess.run(["java", "-Xmx1g", "-cp", str(jar), main, "HARDWARE", "--transfer-" + dataset],
                            input=data, text=True, stdout=subprocess.PIPE, check=True, timeout=1800)
    pairs, report = [], []
    for line in result.stdout.splitlines():
        (pairs if line.startswith("paired ") else report).append(line)
    screening, _, trials, _ = parse_report("\n".join(report), dataset, extended=True)
    return panel(data, screening, trials["extended"], pairs), screening


def split(data):
    # Keep the authors of calibration probes out of the entire fit, including negative pairs.
    held = np.random.default_rng(57).permutation(data.owners)[::3]

    def part(calibration):
        users = np.isin(data.owners, held) == calibration
        probes = np.isin(data.writers, data.owners[users])
        return Panel(data.owners[users], data.refs[users], data.writers[probes],
                     data.probes[probes], data.baseline[np.ix_(users, probes)])

    return part(False), part(True)


CHANNELS = (slice(0, 10), slice(10, 19))


def ordinal(refs, probes):
    """Kendall-style comparison. Each trial votes on the ordering of every pair of positions."""
    def order(x):
        left, right = np.triu_indices(x.shape[-1], 1)
        return np.sign(x[..., left] - x[..., right])

    votes = [order(refs[..., s]).mean(axis=1) for s in CHANNELS]
    return sum(v @ order(probes[:, s]).T for v, s in zip(votes, CHANNELS)) / sum(v.shape[1] for v in votes)


def regularized(covariance, owners):
    # Give one diagonal pseudo-observation per dimension. Avoid singular constant features.
    diagonal = np.diag(np.maximum(np.diag(covariance), 1e-8))
    dimensions = len(covariance)
    return (owners * covariance + dimensions * diagonal) / (owners + dimensions)


def gaussian(fit):
    """Predict later log durations from the enrollment vector using a joint Gaussian."""
    x = fit.refs.mean(axis=1)
    y = fit.probes
    by_writer = fit.genuine.astype(float)
    by_writer /= by_writer.sum(axis=1, keepdims=True)
    n, d = x.shape
    x0, y0 = x.mean(axis=0), by_writer.mean(axis=0) @ y
    a, b = x - x0, y - y0
    cross = a.T @ (by_writer @ b) / n
    covariance = np.block([[a.T @ a / n, cross],
                           [cross.T, (b.T * by_writer.mean(axis=0)) @ b]])
    joint = regularized(covariance, n)
    prediction = np.linalg.solve(joint[:d, :d], joint[:d, d:])
    marginal = joint[d:, d:]
    conditional = marginal - joint[d:, :d] @ prediction

    def score(refs, probes):
        # Log density ratio up to a constant shared by all trials and calibration.
        means = (refs.mean(axis=1) - x0) @ prediction
        centered = probes - y0
        scaled = np.linalg.solve(conditional, centered.T)
        background = np.linalg.solve(marginal, centered.T)
        bias = (means * np.linalg.solve(conditional, means.T).T).sum(axis=1)
        return 2 * means @ scaled - bias[:, None] + (centered.T * (background - scaled)).sum(axis=0)

    return score


def comparisons(ref, probes):
    """Pair features with no absolute position or phrase identifier."""
    columns = []
    for s in CHANNELS:
        x, y = ref[:, s], probes[:, s]
        template = np.median(x, axis=0)
        difference = y - template
        shift = difference.mean(axis=1)
        shape = np.abs(difference - shift[:, None])
        outside = np.maximum(x.min(axis=0) - y, y - x.max(axis=0)).clip(min=0)
        columns.extend([np.abs(shift), shape.mean(axis=1), shape.max(axis=1),
                        outside.mean(axis=1), np.abs(difference).mean(axis=1)])
    return np.column_stack(columns)


def discriminant(fit):
    """Fit a balanced Fisher discriminant from genuine and other-writer comparisons."""
    pairs = np.stack([comparisons(ref, fit.probes) for ref in fit.refs])
    same = fit.genuine
    positive, negative = pairs[same], pairs[~same]
    pooled = (np.cov(positive.T) + np.cov(negative.T)) / 2
    weights = np.linalg.solve(regularized(pooled, len(fit.refs)), positive.mean(0) - negative.mean(0))

    def score(refs, probes):
        return np.stack([comparisons(ref, probes) @ weights for ref in refs])

    return score


def models(fit):
    return {"ordinal": ordinal, "gaussian": gaussian(fit), "discriminant": discriminant(fit)}


def cutoffs(scores, others, allowed):
    """Strict greater-than is essential when the first disallowed score has ties."""
    if (scores.shape != others.shape or len(allowed) != len(scores) or not np.isfinite(scores).all()
            or (allowed < 0).any() or (allowed > others.sum(axis=1)).any()):
        raise ValueError("Invalid calibration trials")
    result = []
    for row, mask, limit in zip(scores, others, allowed):
        negative = -row[mask]
        result.append(-np.partition(negative, limit)[limit] if limit < len(negative) else -np.inf)
    return np.array(result)


def operating_points(scores, calibration):
    others = ~calibration.genuine
    allowed = (calibration.baseline & others).sum(axis=1)
    strict = cutoffs(scores, others, allowed).max()
    pooled = cutoffs(scores.reshape(1, -1), others.reshape(1, -1), np.array([others.sum() // 100]))[0]
    return {"pooled-1%": pooled, "per-owner": strict}


def counts(matches, genuine):
    return (~matches & genuine).sum(axis=1), (matches & ~genuine).sum(axis=1)


def report(label, data, matches):
    own = data.genuine
    before, prior = counts(data.baseline, own)
    rejects, false = counts(matches, own)
    gained = (matches & ~data.baseline & ~own).sum()
    safe = not (false > prior).any() and not (rejects > before).any() and rejects.sum() < before.sum()
    print(f"{label:28s} FRR {rejects.sum()}/{own.sum()} ({rejects.sum()/own.sum():.3%}), "
          f"FAR {false.sum()}/{(~own).sum()} ({false.sum()/(~own).sum():.4%}), "
          f"lower/higher FRR {(rejects < before).sum()}/{(rejects > before).sum()}, "
          f"higher FAR {(false > prior).sum()}, new false accepts {gained}")
    return safe


def evaluate(source, target):
    fit, calibration = split(source)
    print(f"Fit {len(fit.refs)}, calibration {len(calibration.refs)}, test {len(target.refs)} owners")
    report("current extended", target, target.baseline)
    passed = []
    for name, model in models(fit).items():
        # Freeze both cutoffs before seeing target scores. Target labels are only used for reporting.
        limits = operating_points(model(calibration.refs, calibration.probes), calibration)
        scores = model(target.refs, target.probes)
        if scores.shape != target.baseline.shape or not np.isfinite(scores).all():
            raise ValueError("Invalid score matrix")
        for policy, limit in limits.items():
            label = f"{name} {policy}"
            if report(label, target, scores > limit):
                passed.append(label)
        # Diagnostic lower bound on FRR at the observed owner budgets. Never a deployable threshold.
        others = ~target.genuine
        allowed = (target.baseline & others).sum(axis=1)
        hindsight = cutoffs(scores, others, allowed)
        report(name + " hindsight only", target, scores > hindsight[:, None])
    return set(passed)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("cmu", type=Path)
    parser.add_argument("keyrecs", type=Path)
    parser.add_argument("--within", action="store_true",
                        help="Compare local and transferred calibration on identical held-out writers")
    args = parser.parse_args()
    cmu = load(args.jar, "cmu", args.cmu)
    keyrecs = load(args.jar, "keyrecs", args.keyrecs)
    if args.within:
        for name, local, other in (("CMU", cmu, keyrecs), ("KeyRecs", keyrecs, cmu)):
            # Reuse the same outer fold for both training sources, including all negative writers.
            development, test = split(local)
            print(f"{name} control, other corpus")
            evaluate(other, test)
            print(f"{name} control, same corpus")
            evaluate(development, test)
        return
    print("KeyRecs -> CMU")
    forward = evaluate(keyrecs, cmu)
    print("CMU -> KeyRecs")
    backward = evaluate(cmu, keyrecs)
    print("Lower FRR without any owner regression in both directions:", sorted(forward & backward))


if __name__ == "__main__":
    main()
