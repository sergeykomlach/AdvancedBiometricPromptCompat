"""Research only. Aalto sentence pairs, pause-aware pooling and paired typing evaluation."""
import argparse
from collections import defaultdict
import hashlib
from pathlib import Path
import re
from zipfile import ZipFile

import numpy as np

from continuous_typing import read_timings
from sequential_typing import KEYS, keyrecs_rows, mit_rows, tappy_rows
from siamese_typing import (PROBE, REFERENCE, calibrate, channels, cosine_distance,
                            count_changes, pair_channels, read_study, train_encoder)

HEADER = (b"PARTICIPANT_ID\tTEST_SECTION_ID\tSENTENCE\tUSER_INPUT\tKEYSTROKE_ID\t"
          b"PRESS_TIME\tRELEASE_TIME\tLETTER\tKEYCODE")
PAUSE_MS = 1500
MIN_KEYS = 5
TRAIN_KEYS = 25
FILES = 6144
TIMING_SHA256 = "3aee8607f67a7deb7ae5b9c2b0d3b7131e508408725fef8b7348d614c93f0265"


def idle_gaps(pairs):
    """A pause can start only when the last held key is released."""
    down, up = pairs.T
    if (not np.isfinite(pairs).all() or (down < 0).any() or (up <= down).any()
            or (np.diff(down) < 0).any()):
        raise ValueError("Invalid timing pair")
    return down[1:] - np.maximum.accumulate(up)[:-1]


def fragments(pairs, pause_ms=PAUSE_MS):
    """Return half-open runs, excluding transitions across pauses."""
    if not 0 < pause_ms < 30000:
        raise ValueError("Invalid pause threshold")
    breaks = np.flatnonzero(idle_gaps(pairs) >= pause_ms) + 1
    starts = [0, *breaks, len(pairs)]
    return list(zip(starts, starts[1:]))


class InvalidRecording(ValueError):
    """The recording cannot be safely assigned to its expected author."""


def sentence_sections(source, writer):
    """Read only paired timestamps and preserve the location of damaged sections."""
    if source.readline().rstrip(b"\r\n") != HEADER:
        raise InvalidRecording("Unexpected Aalto columns")
    sections = defaultdict(list)
    damaged = set()
    for line in source:
        columns = line.rstrip(b"\r\n").split(b"\t")
        if len(columns) < 2:
            return None
        if columns[0] != writer:
            raise InvalidRecording("Mismatched Aalto writer")
        section = columns[1]
        if (len(columns) != 9 or not section.isdigit() or not columns[5].isdigit()
                or not columns[6].isdigit() or max(len(columns[5]), len(columns[6])) > 15):
            damaged.add(section)
            continue
        sections[section].append((int(columns[5]), int(columns[6])))

    return sections, damaged


def sentence_windows(source, writer):
    """At most one contiguous sample per sentence. Discard damaged sections in full."""
    parsed = sentence_sections(source, writer)
    if parsed is None:
        return None
    sections, damaged = parsed
    samples = []
    for section, entries in sections.items():
        if section in damaged or len(entries) < TRAIN_KEYS:
            continue
        # Input can be in release order. Keep the pair intact on a stable sort.
        pairs = np.asarray(sorted(entries, key=lambda item: item[0]), dtype=np.int64)
        if np.any(pairs[:, 1] <= pairs[:, 0]):
            continue
        for start, end in fragments(pairs):
            if end - start < TRAIN_KEYS:
                continue
            window = pairs[start:start + TRAIN_KEYS] - pairs[start, 0]
            if (window[:, 1].max() >= 15000 or window[:, 1].max() < 25 * TRAIN_KEYS
                    or not np.ptp(window[:, 1] - window[:, 0]) or not np.ptp(np.diff(window[:, 0]))):
                continue
            samples.append(window)
            break
        if len(samples) == 2 * PROBE:
            return np.asarray(samples, dtype=np.int32)
    return None


def training_pairs(size):
    # Alternate sentences between the two views. No repeated window, sentence or writer.
    return [(range(start, start + 2 * PROBE, 2), range(start + 1, start + 2 * PROBE, 2))
            for start in range(0, size * 2 * PROBE, 2 * PROBE)]


def training_data(source):
    writers = set()
    samples = []
    with ZipFile(source) as archive:
        for member in archive.infolist():
            match = re.fullmatch(r"Keystrokes/files/([0-9]+)_keystrokes\.txt", member.filename)
            if not match:
                continue
            writer = match[1].encode("ascii")
            if writer in writers or member.file_size > 2_000_000:
                raise ValueError("Duplicate or oversized Aalto recording")
            writers.add(writer)
            with archive.open(member) as stream:
                views = sentence_windows(stream, writer)
            if views is not None:
                samples.append(views)
            if len(writers) == FILES:
                break
    if len(writers) != FILES or not samples:
        raise ValueError("Missing Aalto data")
    data = np.stack(samples)
    print("Aalto files", FILES, "eligible", len(data), "timing digest",
          hashlib.sha256(data.tobytes()).hexdigest(), flush=True)
    return data


def segmented_vectors(blocks, encode):
    """Pool by the number of observed transitions, with no convolution across a pause."""
    groups = defaultdict(list)
    for i, block in enumerate(blocks):
        for start, end in fragments(block):
            if end - start >= MIN_KEYS:
                groups[end - start].append((i, block[start:end]))

    # Infer the embedding size from the first usable group.
    result = None
    weights = np.zeros(len(blocks))
    for size, group in groups.items():
        indices, runs = zip(*group)
        encoded = encode(pair_channels(np.stack(runs)))
        if result is None:
            result = np.zeros((len(blocks), encoded.shape[1]))
        np.add.at(result, list(indices), encoded * (size - 1))
        np.add.at(weights, list(indices), size - 1)
    if result is None:
        return np.full((len(blocks), 32), np.nan)
    # Never let a handful of transitions confirm the owner. Retain such trials as rejects.
    result[weights < KEYS // 2] = np.nan
    return result / np.maximum(weights[:, None], 1)


def active_window(pairs, pause_ms=PAUSE_MS):
    """Offline acquisition only. The caller first applies Kotlin's 60 s quality checks."""
    if len(pairs) != KEYS:
        return False
    runs = fragments(pairs, pause_ms)
    elapsed = pairs[:, 1].max() - pairs[0, 0]
    if elapsed >= 60000:
        return False
    active = 0
    for start, end in runs:
        release = pairs[start:end, 1].max()
        if end < len(pairs) and pairs[end, 0] - release >= 30000:
            return False
        active += release - pairs[start, 0]
    return active < 30000


def _distance(left, right):
    # Preserve all denominators. No positive comparison can rely on missing evidence.
    a = np.isfinite(left).all(axis=(1, 2))
    b = np.isfinite(right).all(axis=(1, 2))
    out = np.full((len(left), len(right)), 2.0)
    if a.any() and b.any():
        out[np.ix_(a, b)] = cosine_distance(left[a], right[b])
    return out


def _scores(original, flat, segmented, refs, probes):
    left, right = np.split(segmented[refs], 2, axis=1)
    full = segmented[probes]
    short = _distance(left, full)
    second = _distance(right, full)
    # Offline secondary score. Require support from both reference halves and
    # penalize disagreement with the original matcher. Never override acquisition.
    joint = np.maximum(short, second)
    penalty = np.maximum(1., original / 4.)
    combined = np.where(original < 8., np.minimum(joint * penalty, 2.), 2.)
    # A good average can hide conflicting halves. Veto only, at the same cutoff.
    split = combined.copy()
    for half in np.split(full, 2, axis=1):
        worst = np.maximum(_distance(left, half), _distance(right, half))
        split = np.maximum(split, np.minimum(worst * penalty, 2.))
    return {
        "flat600": _distance(flat[refs], flat[probes]),
        "pause600": _distance(segmented[refs], full),
        "pause300": short,
        "combined": combined,
        "split": split,
    }


def _study(jar, rows, encode):
    study = read_study(jar, rows, 30, scores=True)
    indices = study.valid
    blocks = np.asarray([rows[i][2] for i in indices])
    raw = encode(channels(blocks))
    flat = np.full((len(rows), raw.shape[1]), np.nan)
    segmented = np.full_like(flat, np.nan)
    flat[indices] = raw
    segmented[indices] = segmented_vectors(blocks.reshape(-1, 2, KEYS).transpose(0, 2, 1), encode)
    for name, (refs, probes, own, control) in study.protocols.items():
        original = study.scores[name]
        scores = _scores(original, flat, segmented, refs, probes)
        yield name, own, control[:, 0], original, scores, study.sequential[name]


def fit(samples, jar, keyrecs):
    digest = hashlib.sha256(samples.tobytes()).hexdigest()
    if samples.shape != (5605, 2 * PROBE, TRAIN_KEYS, 2) or digest != TIMING_SHA256:
        raise ValueError("Unexpected Aalto timing sample")
    encode = train_encoder(pair_channels(samples.reshape(-1, TRAIN_KEYS, 2)),
                           training_pairs(len(samples)), batch_writers=48, steps=1200)
    trials = defaultdict(list)
    rows = list(keyrecs_rows(keyrecs, development=True))
    for name, own, _, _, scores, _ in _study(jar, rows, encode):
        if name.startswith("usable "):
            for method, values in scores.items():
                if method != "split":
                    if not np.any(values[~own] < 2.):
                        raise ValueError("No usable calibration negatives")
                    trials[method].append((values, own))
    cutoffs = {method: calibrate(values) for method, values in trials.items()}
    cutoffs["split"] = cutoffs["combined"]
    print("development cutoffs", cutoffs, flush=True)
    return encode, cutoffs


def decisions(method, distances, cutoff, original):
    if not 0 < cutoff < 2 or not np.isfinite(distances).all():
        raise ValueError("Invalid scoring input")
    matches = distances < cutoff
    if method in ("combined", "split"):
        matches |= original < 4.
    return matches


def monitor_union(original, sequential):
    return (original < 4.) | sequential


def comparison(matches, own, control):
    counts = count_changes(matches, own, control)
    passed = counts[0] < control[:, 0].sum() and counts[4] == 0
    return counts, bool(passed)


def candidates(original, sequential, scores, limits):
    results = {method: decisions(method, values, limits[method], original)
               for method, values in scores.items()}
    # Compare against using both existing monitors without the Aalto veto.
    results["union"] = monitor_union(original, sequential)
    results["confirmed"] = results["union"] & results["combined"]
    return results


def _coverage(rows, jar60, encode, limits):
    # Keep these trials separate. Recovered windows are not paired with Android decisions.
    valid = set(read_study(jar60, rows, 60, windows_only=True).valid)
    last = defaultdict(list)
    for index, (writer, visit, _) in enumerate(rows):
        if visit == 2:
            last[writer].append(index)
    for count in (PROBE, REFERENCE):
        selected = []
        standard = 0
        for indices in last.values():
            first = indices[:count + PROBE]
            if len(first) != count + PROBE or not valid.issuperset(first):
                continue
            pairs = np.asarray([rows[i][2] for i in first]).reshape(-1, 2, KEYS).transpose(0, 2, 1)
            if np.all(pairs[:, :, 1].max(1) - pairs[:, 0, 0] < 30000):
                standard += 1
            if all(map(active_window, pairs)):
                selected.append(pairs)
        print("prefix", count * KEYS, "of", len(last), "standard", standard, "active", len(selected))
        if len(selected) >= 2:
            encoded = segmented_vectors(np.concatenate(selected), encode)
            z = encoded.reshape(len(selected), count + PROBE, -1)
            d = _distance(z[:, :count], z[:, count:])
            matches = d < limits[f"pause{count * KEYS}"]
            own = np.eye(len(selected), dtype=bool)
            print("prefix-only FR/G FA/I", (~matches & own).sum(), own.sum(),
                  (matches & ~own).sum(), (~own).sum())


def evaluate(name, rows, jars, encode, limits):
    rows = list(rows)
    jar, jar60 = jars
    print("corpus", name, flush=True)
    for protocol, own, control, original, scores, sequential in _study(jar, rows, encode):
        print(protocol, "owners", len(own), "G", own.sum(), "I", (~own).sum(),
              "original", *control.sum(0))
        for method, matches in candidates(original, sequential, scores, limits).items():
            errors, passed = comparison(matches, own, control)
            print(method, "FR FA", *errors[:2], "FR-down/up FA-up", *errors[2:], "pass", passed)
    _coverage(rows, jar60, encode, limits)
    print("done", name, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("jar30", "jar60", "aalto", "fixed", "free", "mit", "tappy"):
        parser.add_argument(key, type=Path)
    args = parser.parse_args()
    with args.free.open("rb") as stream:
        data = read_timings(args.fixed, stream)
    encoder, thresholds = fit(training_data(args.aalto), args.jar30, data)
    artifacts = args.jar30, args.jar60
    evaluate("KeyRecs", keyrecs_rows(data, development=False), artifacts, encoder, thresholds)
    for title, path, parse in (("MIT-CSXPD", args.mit, mit_rows), ("Tappy", args.tappy, tappy_rows)):
        with path.open("rb") as stream:
            evaluate(title, parse(stream), artifacts, encoder, thresholds)
