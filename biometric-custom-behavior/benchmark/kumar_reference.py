"""Adapter for Himanshu Kumar's MIT single-template Python verifier."""
import hashlib
import os
import runpy
from concurrent.futures import ProcessPoolExecutor
from itertools import groupby

SOURCE = 'cfb330efc7dd49b7390461af54a90c6203c0cc2f9a0e23c3cfa118ca82a522ca'


def _load(path):
    # Upstream creates an empty sig_templates directory when imported. Work
    # beside the ignored research copy and never call template persistence.
    global implementation
    os.chdir(path.parent)
    if hashlib.sha256(path.read_bytes()).hexdigest() != SOURCE:
        raise ValueError("Unexpected Python verifier version")
    implementation = runpy.run_path(str(path))


def _features(points):
    # The upstream canvas defaults to 0.5 when pressure is unavailable.
    strokes = [[(x, y, t, 0.5) for x, y, t, _ in run]
               for _, run in groupby(points, key=lambda point: point[3])]
    return implementation['extract_features_from_strokes'](strokes)


def _verify(batch):
    enrolled, probes = batch
    templates = list(map(_features, enrolled))
    decisions = []
    for probe in probes:
        target = _features(probe)
        votes = 0
        for template in templates:
            score = implementation['compare_features'](template, target)['similarity']
            if not 0 <= score <= 1:
                raise ValueError("Invalid similarity")
            votes += int(score >= implementation['THRESHOLD'])
        decisions.append(votes >= 2)
    return decisions


def evaluate(path, captures, slots, trials):
    batches = [
        ([captures[i][3] for i in slots[*profile, 'ref'][:3]],
         [captures[i][3] for i, *_ in rows])
        for profile, rows in trials.items()
    ]
    with ProcessPoolExecutor(max_workers=6, initializer=_load, initargs=(path.resolve(),)) as pool:
        return [vote for decisions in pool.map(_verify, batches) for vote in decisions]
