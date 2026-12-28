"""CMU LASER 2012. Offline, paired evaluation of both Kotlin monitors without a model."""
import argparse
from collections import defaultdict
import hashlib
import io
import math
from pathlib import Path
from zipfile import ZipFile

import numpy as np

from aalto_typing import PAUSE_MS, active_window, comparison, idle_gaps, monitor_union
from sequential_typing import KEYS, paired_blocks
from siamese_typing import PROBE, REFERENCE, read_study

LASER_SHA256 = "70689fd0b21918855ec96705d129ef5cabd58a1fd01523ecda122be80cd6f019"


def screen_blocks(holds, intervals):
    """Check each endpoint in memory, including the unused edge between screens."""
    if len(holds) != len(intervals) + 1:
        raise ValueError("Incomplete digraph sequence")
    pairs = []
    previous = None
    down = 0.
    for i, (screen, index, key, duration) in enumerate(holds):
        hold = float(duration)
        if int(index) != i + 1 or not math.isfinite(hold) or hold <= 0:
            raise ValueError("Invalid hold")
        if previous != screen:
            if previous is not None:
                if int(screen) != int(previous) + 1:
                    raise ValueError("Invalid screen order")
                yield from paired_blocks(pairs)
            previous, pairs, down = screen, [], 0.
        pairs.append((down, down + hold))
        if i < len(intervals):
            page, position, first, second, delta = intervals[i]
            gap = float(delta)
            if ((page, position, first, second) != (screen, index, key, holds[i + 1][2])
                    or not math.isfinite(gap) or gap < 0):
                raise ValueError("Unpaired digraph")
            down += gap
    yield from paired_blocks(pairs)


def read_laser(source):
    """Return only anonymous within-screen timing blocks and session roles."""
    raw = source.read(2422996)
    if hashlib.sha256(raw).hexdigest() != LASER_SHA256:
        raise ValueError("Expected CMU LASER 2012 DSL-Free-vs-Transcribed.zip")
    with ZipFile(io.BytesIO(raw)) as archive:
        def table(name, header):
            columns = header.split()
            groups = defaultdict(list)
            with archive.open(f"data/{name}.txt") as stream:
                if stream.readline().split() != columns:
                    raise ValueError("Unexpected LASER columns")
                for line in stream:
                    owner, session, *values = line.split(maxsplit=len(columns) - 1)
                    if len(values) != len(columns) - 2:
                        raise ValueError("Malformed LASER row")
                    groups[owner, int(session)].append(values)
            return groups

        holds = table("TimingFeatures-Hold", b"subject sessionIndex screenIndex index key time")
        delays = table("TimingFeatures-DD", b"subject sessionIndex screenIndex index key1 key2 time")
        tasks = table("SessionMap", b"user sessionIndex key value")
        if len(tasks) != 80 or tasks.keys() != holds.keys() or tasks.keys() != delays.keys():
            raise ValueError("Mismatched LASER tables")
        records = defaultdict(dict)
        for (owner, session), entries in tasks.items():
            if len(entries) != 1 or entries[0][0] != b"session.id":
                raise ValueError("Ambiguous LASER task")
            task = entries[0][1].strip().rstrip(b'"').split()[-1].decode("ascii")
            blocks = list(screen_blocks(holds[owner, session], delays[owner, session]))
            if not blocks or task not in ("Trans", "Free"):
                raise ValueError("Missing LASER task or blocks")
            records[owner][session] = task, blocks
    if len(records) != 20:
        raise ValueError("Incomplete LASER cohort")
    return list(records.values())


def visits(records, task):
    for owner, sessions in enumerate(records):
        ordered = [blocks for _, (label, blocks) in sorted(sessions.items()) if task == label]
        if set(sessions) != {1, 2, 3, 4} or len(ordered) != 2:
            raise ValueError("Expected two separate visits per task")
        for visit, blocks in enumerate(ordered, 1):
            for block in blocks:
                yield owner, visit, block


def pause_limit(blocks):
    """Use only prior within-block down-down intervals, never the claimed probe."""
    if not len(blocks):
        return PAUSE_MS
    intervals = np.diff(np.asarray(blocks)[:, :, 0], axis=1)
    return int(np.clip(6 * np.median(intervals), 750, 2500))


def _pairs(rows):
    return np.asarray([row[2] for row in rows]).reshape(-1, 2, KEYS).transpose(0, 2, 1)


def replay(jar, rows, base, name, *, adaptive):
    """Select six chronological clean enrollment blocks, never replace a probe."""
    refs, probes, own, _ = base.protocols[name]
    blocks = _pairs(rows)
    # A 50-key block is wholly inside a segment iff its maximum idle gap
    # is below this reference's cutoff. Compare all probes without rebuilding runs.
    gaps = np.array([idle_gaps(blocks[i]).max() for i in probes.flat]).reshape(probes.shape)
    mask = np.zeros_like(own)
    enrolled = changed = 0
    replay_rows = list(rows)
    for owner, ref in enumerate(refs):
        limit = pause_limit(blocks[ref]) if adaptive else PAUSE_MS
        clean = [i for i in ref if idle_gaps(blocks[i]).max() < limit]
        if len(clean) < PROBE:
            continue
        enrolled += 1
        chosen = clean[:PROBE]
        # Only these six blocks are consumed by the sequential enrollment.
        # Keep the remaining original windows for the JVM's 12-block control.
        if not np.array_equal(chosen, ref[:PROBE]):
            changed += 1
            order = chosen + [i for i in ref if i not in chosen]
            for dest, src in zip(ref, order, strict=True):
                replay_rows[dest] = rows[src]
        mask[owner] = (gaps < limit).sum(1) * 2 >= PROBE
    if not changed:
        return base.sequential[name], mask, enrolled, changed

    study = read_study(jar, replay_rows, 30, scores=True)
    replay_refs, replay_probes, replay_own, _ = study.protocols[name]
    if (not np.array_equal(refs, replay_refs) or not np.array_equal(probes, replay_probes)
            or not np.array_equal(own, replay_own)
            or not np.array_equal(base.scores[name] < 4., study.scores[name] < 4.)):
        raise ValueError("Replayed cohort or control changed")
    return study.sequential[name], mask, enrolled, changed

def acquisition(rows, base, jar60):
    """Coverage before the first invalid enrollment window. Never changes the paired trials."""
    valid30 = set(base.valid)
    valid60 = set(read_study(jar60, rows, 60, windows_only=True).valid)
    blocks = _pairs(rows)
    first = defaultdict(list)
    for index, (owner, visit, _) in enumerate(rows):
        if visit == 1:
            first[owner].append(index)
    counts = np.zeros(3, dtype=int)
    for indices in first.values():
        prefix = indices[:REFERENCE]
        if len(prefix) != REFERENCE or not valid60.issuperset(prefix):
            continue
        x = blocks[prefix]
        counts[0] += valid30.issuperset(prefix)
        counts[1] += all(map(active_window, x))
        counts[2] += all(active_window(block, pause_limit(x[:i])) for i, block in enumerate(x))
    print("enrollment prefixes", len(first), "standard fixed adaptive", *counts)
    return counts


def evaluate(rows, jar, jar60):
    rows = list(rows)
    base = read_study(jar, rows, 30, scores=True)
    acquisition(rows, base, jar60)
    report = {}
    for name in ("usable between", "uninterrupted between"):
        if name not in base.protocols:
            print(name, "insufficient paired owners")
            continue
        refs, probes, own, controls = base.protocols[name]
        visits_by_row = np.array([row[1] for row in rows])
        if not (visits_by_row[refs] == 1).all() or not (visits_by_row[probes] == 2).all():
            raise ValueError("Cross-session assignment changed")
        control = controls[:, 0]
        original = base.scores[name]
        seq = base.sequential[name]
        print(name, "owners G I", len(own), own.sum(), (~own).sum(), "original FR FA", *control.sum(0))
        methods = {"sequential": seq, "union": monitor_union(original, seq)}
        for method in ("fixed", "adaptive"):
            selected, mask, enrolled, changed = replay(jar, rows, base, name, adaptive=method == "adaptive")
            methods[method] = monitor_union(original, selected & mask)
            print(method, "enrolled", enrolled, "reselected", changed,
                  "eligible G I", (mask & own).sum(), (mask & ~own).sum())
        methods["confirmed"] = methods["union"] & methods["adaptive"]
        results = {"original": comparison(original < 4., own, control)}
        for method, matches in methods.items():
            counts, passed = comparison(matches, own, control)
            results[method] = counts, passed
            print(method, "FR FA FR-down FR-up FA-up", *counts, "pass", passed)
        report[name] = results
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("jar30", "jar60", "laser"):
        parser.add_argument(key, type=Path)
    args = parser.parse_args()
    with args.laser.open("rb") as stream:
        data = read_laser(stream)
    for task in ("Free", "Trans"):
        print(task, flush=True)
        evaluate(visits(data, task), args.jar30, args.jar60)
