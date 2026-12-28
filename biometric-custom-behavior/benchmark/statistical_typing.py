"""Offline statistical continuous typing. No training, text features or model files."""
import argparse
from collections import defaultdict
from pathlib import Path

import numpy as np

from aalto_typing import MIN_KEYS, comparison, fragments, monitor_union
from continuous_typing import read_timings
from feature_stability import (WEIGHTS, accumulate, compare_extended, distances, guarded,
                               personalized_distance, stability_weights)
from multisession_typing import read_laser, visits
from sequential_typing import KEYS, keyrecs_rows, mit_rows, tappy_rows
from siamese_typing import calibrate, read_study

# Milliseconds. Hold, down-down, signed flight and signed up-up.
KNOTS = np.array([
    [10, 35, 50, 60, 70, 80, 90, 100, 115, 135, 165, 220, 400],
    [0, 40, 70, 90, 110, 130, 150, 175, 210, 250, 320, 500, 1000],
    [-250, -100, -60, -35, -15, 0, 20, 45, 75, 110, 165, 250, 650],
    [-200, -50, 0, 40, 75, 100, 125, 150, 180, 220, 280, 400, 900],
])
TEMPO = (140, 220)
SHAPE = (len(TEMPO) + 1, *KNOTS.shape)


def histogram(run):
    """Accumulate soft timing bins separately for each local tempo."""
    if len(run) < MIN_KEYS:
        raise ValueError("Incomplete typing run")
    down, up = run.T
    press = np.diff(down)
    # Use four consecutive intervals including this one. Shift inward at the ends.
    windows = np.lib.stride_tricks.sliding_window_view(press, 4)
    local = np.median(windows, axis=1)[(np.arange(len(press)) - 1).clip(0, len(windows) - 1)]
    mode = np.searchsorted(TEMPO, local, side="right")
    values = ((up - down)[1:], press, down[1:] - up[:-1], np.diff(up))
    counts = np.zeros(SHAPE)
    for channel, (times, knots) in enumerate(zip(values, KNOTS, strict=True)):
        position = np.interp(times, knots, np.arange(len(knots)))
        low = position.astype(int).clip(max=len(knots) - 2)
        fraction = position - low
        np.add.at(counts[:, channel], (mode, low), 1. - fraction)
        np.add.at(counts[:, channel], (mode, low + 1), fraction)
    return counts


def timing_counts(block):
    """Only real transitions within qualifying runs contribute, with no padding."""
    counts = np.zeros(SHAPE)
    lengths = []
    for start, end in fragments(block):
        if end - start >= MIN_KEYS:
            counts += histogram(block[start:end])
            lengths.append(end - start)
    return counts, lengths


def trial_scores(jar, rows, *, between_only=False, stability=False):
    study = read_study(jar, rows, 30, scores=True)
    flat = np.zeros((len(rows), *SHAPE))
    segmented = np.zeros_like(flat)
    lengths = []
    for i in study.valid:
        block = np.asarray(rows[i][2]).reshape(2, KEYS).T
        segmented[i], sizes = timing_counts(block)
        lengths.extend(sizes)
        flat[i] = segmented[i] if sizes == [KEYS] else histogram(block)
    print("valid blocks", len(study.valid), "retained runs", len(lengths),
          "shorter than 50", sum(n < KEYS for n in lengths),
          "usable transitions", sum(lengths) - len(lengths), flush=True)
    for name, (refs, probes, own, controls) in study.protocols.items():
        if between_only and not name.endswith("between"):
            continue
        if name.endswith("between"):
            sessions = np.array([row[1] for row in rows])
            if not (sessions[refs] == 1).all() or not (sessions[probes] == 2).all():
                raise ValueError("Mixed enrollment and evaluation sessions")
        scores = {}
        for counts, single, multiple in ((flat, "pooled", "modes"), (segmented, "runs", "both")):
            reference, probe = accumulate(counts, refs), accumulate(counts, probes)
            scores[single], scores[multiple] = distances(reference, probe)
            if stability and counts is segmented:
                weights = stability_weights(counts, refs)
                scores["personal"] = personalized_distance(reference, probe, weights)
        yield name, own, controls[:, 0], study.scores[name], study.sequential[name], scores


def cutoffs(jar, keyrecs, *, stability=False):
    trials = defaultdict(list)
    development = []
    rows = list(keyrecs_rows(keyrecs, development=True))
    for name, own, _, original, sequential, scores in trial_scores(jar, rows, stability=stability):
        if name.startswith("usable "):
            if stability:
                development.append((name, own, original, sequential, scores))
            for method, matrix in scores.items():
                if not np.any(matrix[~own] < 1.):
                    raise ValueError("Missing calibration evidence")
                trials[method].append((matrix, own))
    limits = {method: calibrate(values) for method, values in trials.items()}
    print("KeyRecs development cutoffs", limits, flush=True)
    # A fixed cutoff transferred to another weighting can admit calibration impostors.
    for name, own, original, sequential, scores in development:
        print("development", name, "owners G I", len(own), own.sum(), (~own).sum())
        fixed = decisions(original, sequential, scores, limits)["extended"]
        checks = compare_extended(original, sequential, scores, limits, own, fixed)
        for method, (counts, _, _) in checks.items():
            if counts[4]:
                print("development FAR increased", method, "owners", counts[4])
    return limits


def decisions(original, sequential, scores, limits):
    results = {"union": monitor_union(original, sequential)}
    # Compare the four representations behind exactly the same original-distance guard.
    supplemental = {}
    for name, matrix in scores.items():
        if (matrix.shape != original.shape or not 0. < limits[name] < 1.
                or not np.isfinite(matrix).all() or (matrix < 0.).any()):
            raise ValueError("Invalid score or cutoff")
        results[name] = matrix < limits[name]
        label = "guarded" if name == "both" else f"guarded_{name}"
        supplemental[label] = guarded(original, results[name])
    results.update(supplemental)
    results["confirmed"] = results["guarded"] & results["union"]
    results["extended"] = results["guarded"] | results["union"]
    return results


def evaluate(label, jar, rows, limits, *, between_only=False, stability=False):
    print("corpus", label, flush=True)
    report = {}
    for name, own, control, original, sequential, scores in trial_scores(
            jar, list(rows), between_only=between_only, stability=stability):
        print(name, "owners G I", len(own), own.sum(), (~own).sum(), "original FR FA", *control.sum(0),
              "insufficient G I", (own & (scores["both"] == 2.)).sum(),
              (~own & (scores["both"] == 2.)).sum())
        results = {}
        matches_by_method = decisions(original, sequential, scores, limits)
        for method, matches in matches_by_method.items():
            counts, passed = comparison(matches, own, control)
            new_false = (matches & ~own & (original >= 4.)).sum()
            results[method] = counts, new_false, passed
            print(method, "FR FA FR-down FR-up FA-up new-FA", *counts, new_false, "pass", passed)
        if stability:
            results.update(compare_extended(original, sequential, scores, limits, own,
                                            matches_by_method["extended"]))
        report[name] = results
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stability", action="store_true", help="Compare enrollment-only feature weights")
    for key in ("jar", "fixed", "free", "laser", "mit", "tappy"):
        parser.add_argument(key, type=Path)
    args = parser.parse_args()
    with args.free.open("rb") as stream:
        data = read_timings(args.fixed, stream)
    thresholds = cutoffs(args.jar, data, stability=args.stability)
    evaluate("KeyRecs", args.jar, keyrecs_rows(data, development=False), thresholds, stability=args.stability)
    with args.laser.open("rb") as stream:
        laser = read_laser(stream)
    for task in ("Free", "Trans"):
        evaluate(f"LASER-{task}", args.jar, visits(laser, task), thresholds,
                 between_only=True, stability=args.stability)
    for title, path, parse in (("MIT-CSXPD", args.mit, mit_rows), ("Tappy", args.tappy, tappy_rows)):
        with path.open("rb") as stream:
            evaluate(title, args.jar, parse(stream), thresholds, stability=args.stability)
