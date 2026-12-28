"""In-memory adapter for the organizer's trusted Desktop data loader. Never uploads."""
from itertools import islice
import json
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile

import numpy as np

from kvc_typing import N_PAIRS, OWNERS, SESSIONS, backgrounds, compare, sentence


def _timing(recording):
    data = np.asarray(recording)
    if data.ndim != 2 or data.shape[1] < 2:
        raise ValueError("Expected press and release columns")
    return sentence(data[:, :2])


def _indices(ids, comparisons):
    result = np.empty((len(comparisons), 2), dtype=np.int32)
    positions = {key: i for i, key in enumerate(ids)}
    for i, pair in enumerate(comparisons):
        if (isinstance(pair, (str, bytes)) or len(pair) != 2 or pair[0] == pair[1]
                or any(key not in positions for key in pair)):
            raise ValueError("Unknown or repeated session in comparison")
        result[i] = positions[pair[0]], positions[pair[1]]
    encoded = result[:, 0].astype(np.int64) * len(ids) + result[:, 1]
    if len(np.unique(encoded)) != len(result) or not np.bincount(
            result.ravel(), minlength=len(ids)).all():
        raise ValueError("Repeated pair or unreferenced evaluation session")
    return result


def _archive(target, scores):
    # External KeyRecs whitening is already present in the Kotlin matcher.
    name = "desktop_unconstrained_predictions.txt"
    if (scores.shape != (N_PAIRS,) or not np.isfinite(scores).all() or
            (scores < 0.).any() or (scores > 1.).any()):
        raise ValueError("Invalid KVC score vector")
    with ZipFile(target, "x", compression=ZIP_DEFLATED) as archive:
        with archive.open(name, "w") as stream:
            stream.write(b"[")
            for offset in range(0, len(scores), 8192):
                if offset:
                    stream.write(b", ")
                data = json.dumps(scores[offset:offset + 8192].tolist(), allow_nan=False)
                stream.write(data[1:-1].encode("ascii"))
            stream.write(b"]")


def submissions(jar, development, evaluation, comparisons, destination):
    """Use the organizer's mappings and comparison list in their original order.

    Development maps writers to their session dictionaries. Evaluation maps opaque
    session IDs to recordings. Neither text nor key codes are passed to the scorers.
    """
    if (len(evaluation) != OWNERS * SESSIONS or len(comparisons) != N_PAIRS
            or len(development) < 96):
        raise ValueError("Expected the complete KVC desktop evaluation")
    destination = Path(destination)
    targets = {name: destination / (name + ".zip") for name in ("Kotlin", "Cross")}
    if not destination.is_dir() or any(path.exists() for path in targets.values()):
        raise ValueError("Need a directory with unused output names")
    references = []
    for recordings in islice(development.values(), 96):
        if not recordings:
            raise ValueError("Empty development record")
        references.append(_timing(next(iter(recordings.values()))))
    banks = backgrounds(references)
    pairs = _indices(evaluation, comparisons)
    sessions = [_timing(data) for data in evaluation.values()]
    scores = compare(Path(jar), sessions, pairs, banks)
    for name, path in targets.items():
        _archive(path, scores[name])
    return list(targets.values())
