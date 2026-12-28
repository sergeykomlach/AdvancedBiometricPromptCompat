"""Offline shared-weight encoder for continuous typing. No text, model files or sample logs."""
import argparse
from dataclasses import dataclass
import hashlib
import os
from pathlib import Path
import subprocess

os.environ.setdefault("TF_CPP_MIN_LOG_LEVEL", "2")
os.environ.setdefault("TF_ENABLE_ONEDNN_OPTS", "0")
import numpy as np

from continuous_typing import read_timings
from sequential_typing import KEYS, keyrecs_rows, mit_rows, tappy_rows

SEED = 57
REFERENCE, PROBE = 12, 6


def development_split(owners):
    ordered = sorted(set(owners))
    if len(ordered) != 49:
        raise ValueError("Expected only the 49 KeyRecs development writers")
    split = np.random.default_rng(SEED).permutation(ordered)
    return set(split[:32]), set(split[32:])


def channels(blocks):
    """Bounded, relative durations in press order. Preserve the sign of overlaps."""
    values = np.asarray(blocks, dtype=np.float64)
    if values.ndim != 2 or values.shape[1] != 2 * KEYS or not np.isfinite(values).all():
        raise ValueError("Expected finite paired timings")
    return pair_channels(np.stack(np.split(values, 2, axis=1), axis=-1))


def pair_channels(pairs):
    """Encode a batch of equal-length runs without linking separate runs."""
    values = np.asarray(pairs, dtype=np.float64)
    if (values.ndim != 3 or values.shape[2] != 2 or values.shape[1] < 2
            or not np.isfinite(values).all()):
        raise ValueError("Expected paired runs")
    down, up = values[:, :, 0], values[:, :, 1]
    press = np.diff(down, axis=1)
    if (down < 0).any() or (press < 0).any() or (up <= down).any():
        raise ValueError("Invalid press/release pair")
    return np.stack((
        np.log((up - down)[:, 1:].clip(10, 400) / 90),
        np.log(press.clip(10, 1000) / 160),
        np.arcsinh(np.diff(up, axis=1).clip(-1000, 1000) / 100),
        np.arcsinh((down[:, 1:] - up[:, :-1]).clip(-1000, 1000) / 100)
    ), axis=-1).astype(np.float32)


def train_encoder(x, visits, steps=200, *, batch_writers=None):
    """Share weights between disjoint views. At most one positive pair per writer per update."""
    import tensorflow as tf

    size = len(visits) if batch_writers is None else batch_writers
    if (not 2 <= size <= len(visits) or steps < 1
            or any(min(len(a), len(b)) < PROBE for a, b in visits)):
        raise ValueError("Invalid writer batch or incomplete views")
    tf.keras.utils.set_random_seed(SEED)
    tf.config.experimental.enable_op_determinism()
    rng = np.random.default_rng(SEED)
    layers = tf.keras.layers
    inputs = layers.Input((None, 4))
    local = layers.Conv1D(24, 1, activation="relu")(inputs)
    sequence = layers.Conv1D(24, 3, activation="relu", padding="same")(local)
    temporal = layers.Conv1D(16, 3, activation="relu", padding="same")(sequence)
    pooled = layers.GlobalAveragePooling1D()(layers.Concatenate()([local, sequence, temporal]))
    model = tf.keras.Model(inputs, layers.Dense(32)(pooled))
    optimizer = tf.keras.optimizers.Adam(0.002)

    @tf.function
    def update(batch):
        with tf.GradientTape() as tape:
            encoded = model(batch, training=True)
            groups = tf.reshape(encoded, (size, 2, PROBE, -1))
            means = tf.math.l2_normalize(tf.reduce_mean(groups, axis=2), axis=-1)
            logits = tf.matmul(means[:, 0], means[:, 1], transpose_b=True) / 0.1
            labels = tf.range(size)
            loss = tf.reduce_mean([
                tf.nn.sparse_softmax_cross_entropy_with_logits(labels=labels, logits=matrix)
                for matrix in (logits, tf.transpose(logits))
            ])
        optimizer.apply_gradients(zip(tape.gradient(loss, model.trainable_variables), model.trainable_variables))
        return loss

    for _ in range(steps):
        batch = visits if size == len(visits) else [
            visits[i] for i in rng.choice(len(visits), size, replace=False)]
        indices = [rng.choice(visit, PROBE, replace=False) for pair in batch for visit in pair]
        loss = update(x[np.concatenate(indices)])
        if not np.isfinite(loss.numpy()):
            raise ValueError("Invalid training loss")

    def encode(blocks):
        return np.concatenate([model(blocks[i:i + 256], training=False).numpy()
                               for i in range(0, len(blocks), 256)])

    digest = hashlib.sha256()
    for weights in model.get_weights():
        digest.update(weights.tobytes())
    print("training writers", len(visits), "parameters", model.count_params(), "sha256", digest.hexdigest())
    return encode


def cosine_distance(reference, probes):
    def normalized(group):
        mean = group.mean(axis=1, dtype=np.float64)
        norm = np.linalg.norm(mean, axis=1, keepdims=True)
        if not np.isfinite(norm).all() or (norm < 1e-10).any():
            raise ValueError("Degenerate embedding")
        return mean / norm

    return np.clip(1 - normalized(reference) @ normalized(probes).T, 0., 2.)


def _closest_other(distances, own):
    if (distances.shape != own.shape or not np.isfinite(distances).all()
            or not own.any() or own.all()):
        raise ValueError("Incomplete trials")
    return distances[~own].min()


def calibrate(trials):
    """Reserve 20% of the smallest impostor distance across the two calibration protocols."""
    minima = [_closest_other(distances, own) for distances, own in trials]
    if not minima or min(minima) <= 0:
        raise ValueError("No positive operating point")
    return 0.8 * min(minima)


def separated_genuine(distances, own):
    """Post-hoc count only. A tie with any negative cannot be accepted at zero observed FAR."""
    return np.count_nonzero(distances[own] < _closest_other(distances, own))


def compare(distances, own, cutoff, control):
    if not np.isfinite(distances).all() or not 0 < cutoff <= 2:
        raise ValueError("Invalid comparison")
    return count_changes(distances < cutoff, own, control)


def count_changes(matches, own, control):
    rejected = (own & ~matches).sum(axis=1)
    accepted = (~own & matches).sum(axis=1)
    return (rejected.sum(), accepted.sum(), (rejected < control[:, 0]).sum(),
            (rejected > control[:, 0]).sum(), (accepted > control[:, 1]).sum())


@dataclass
class Study:
    valid: np.ndarray
    protocols: dict
    scores: dict
    sequential: dict


def read_study(jar, rows, seconds, windows_only=False, *, scores=False):
    """Keep the Kotlin session boundaries, trial ordering, replay checks and both controls."""
    payload = "".join(" ".join(map(str, [owner, visit, *block])) + "\n" for owner, visit, block in rows)
    option = "--windows" if windows_only else "--scores" if scores else "--pairs"
    result = subprocess.run(["java", "-Xmx512m", "-jar", str(jar), option], text=True, input=payload,
                            check=True, stdout=subprocess.PIPE, timeout=300)
    header, *lines = result.stdout.splitlines()
    tag, limit, size, *indices = header.split()
    valid = np.asarray(indices, dtype=int)
    if (tag != "windows" or int(limit) != seconds * 1000 or int(size) != len(rows)
            or not len(valid) or valid[0] < 0 or valid[-1] >= len(rows) or (np.diff(valid) <= 0).any()):
        raise ValueError("Wrong JVM or invalid quality mask")
    groups, matrices, signals, sequential = {}, {}, {}, {}
    stream = iter(lines)
    for line in stream:
        kind, visit, *values = line.split()
        name = f"{kind} {visit}"
        groups.setdefault(name, []).append(np.asarray(values, dtype=int))
        if scores:
            fields = next(stream, "").split()
            if not fields or fields[0] != "scores":
                raise ValueError("Missing control distances")
            matrices.setdefault(name, []).append(np.asarray(fields[1:], dtype=float))
            tag, before, after = next(stream, "").split()
            if tag != "matches" or set(before + after) - {"0", "1"}:
                raise ValueError("Invalid control decisions")
            signals.setdefault(name, []).append([list(before), list(after)])
    protocols = {}
    for name, records in groups.items():
        controls = np.stack([v[:4] for v in records]).reshape(-1, 2, 2)
        reference = np.stack([v[4:4 + REFERENCE] for v in records])
        blocks = [v[4 + REFERENCE:].reshape(-1, PROBE) for v in records]
        probes = np.concatenate(blocks)
        selected = np.concatenate([reference.ravel(), probes.ravel()])
        if len(np.unique(selected)) != len(selected) or not np.isin(selected, valid).all():
            raise ValueError("Reused or invalid trial window")
        writers = np.array([owner for owner, _, _ in rows])
        owners = writers[reference[:, 0]]
        if (len(np.unique(owners)) != len(owners) or not (writers[reference] == owners[:, None]).all()
                or any(not (writers[group] == owner).all() for group, owner in zip(blocks, owners))):
            raise ValueError("Wrong writer assignment")
        own = owners[:, None] == writers[probes[:, 0]]
        if scores:
            matrix = np.stack(matrices[name])
            matches = np.asarray(signals[name]) == "1"
            if matches.shape != (len(own), 2, own.shape[1]):
                raise ValueError("Wrong control decision count")
            if (matrix.shape != own.shape or not np.isfinite(matrix).all() or (matrix < 0).any()
                    or not np.array_equal(matrix < 4., matches[:, 0])
                    or not np.array_equal((~matches & own[:, None]).sum(2), controls[:, :, 0])
                    or not np.array_equal((matches & ~own[:, None]).sum(2), controls[:, :, 1])):
                raise ValueError("Control decisions disagree with JVM scores or counts")
            matrices[name] = matrix
            sequential[name] = matches[:, 1]
        protocols[name] = reference, probes, own, controls
    if not windows_only and not {"usable within", "usable between"}.issubset(protocols):
        raise ValueError("Missing comparison protocol")
    return Study(valid, protocols, matrices, sequential)


def vectors(rows, study, encode):
    embeddings = encode(channels([rows[i][2] for i in study.valid]))
    result = np.full((len(rows), embeddings.shape[1]), np.nan)
    result[study.valid] = embeddings
    return result


def fit(jar, data):
    development = list(keyrecs_rows(data, development=True))
    train, calibration = development_split(owner for owner, _, _ in development)
    training = [r for r in development if r[0] in train]
    valid = read_study(jar, training, 30, windows_only=True).valid
    blocks = [training[i] for i in valid]
    sessions = {}
    for i, (owner, visit, _) in enumerate(blocks):
        sessions.setdefault(owner, ([], []))[visit - 1].append(i)
    pairs = [(a, b) for a, b in sessions.values() if min(len(a), len(b)) >= PROBE]
    encode = train_encoder(channels([block for _, _, block in blocks]), pairs)

    rows = [r for r in development if r[0] in calibration]
    study = read_study(jar, rows, 30)
    z = vectors(rows, study, encode)
    limits = {}
    for count in (PROBE, REFERENCE):
        trials = []
        for name in ("usable within", "usable between"):
            refs, probes, own, _ = study.protocols[name]
            trials.append((cosine_distance(z[refs[:, :count]], z[probes]), own))
        limits[count] = calibrate(trials)
        print("calibration keys", count * KEYS, "genuine", sum(own.sum() for _, own in trials),
              "other", sum((~own).sum() for _, own in trials), "cutoff", limits[count], flush=True)
    return encode, limits


def evaluate(name, rows, jars, encode, limits):
    rows = list(rows)
    for seconds, jar in jars:
        study = read_study(jar, rows, seconds)
        z = vectors(rows, study, encode)
        print(name, seconds, "valid", len(study.valid), "/", len(rows), flush=True)
        # Coverage from the very start of the last visit, stopping on any invalid window.
        last = {}
        for i, (owner, visit, _) in enumerate(rows):
            if visit == 2:
                last.setdefault(owner, []).append(i)
        for count, cutoff in limits.items():
            eligible = matched = 0
            for indices in last.values():
                first = z[indices[:count + PROBE]]
                if len(first) == count + PROBE and np.isfinite(first).all():
                    eligible += 1
                    distance = cosine_distance(first[None, :count], first[None, count:])[0, 0]
                    matched += int(distance < cutoff)
            print("first", count * KEYS, "eligible", eligible, "/", len(last), "consistent", matched)
        for protocol, (refs, probes, own, controls) in study.protocols.items():
            print(protocol, "writers", len(refs), "genuine", own.sum(), "other", (~own).sum(),
                  "original", *controls[:, 0].sum(0), "sequential", *controls[:, 1].sum(0))
            for count, cutoff in limits.items():
                distances = cosine_distance(z[refs[:, :count]], z[probes])
                errors = compare(distances, own, cutoff, controls[:, 0])
                vs_short = compare(distances, own, cutoff, controls[:, 1])
                passed = errors[0] < controls[:, 0, 0].sum() and errors[-1] == 0
                print("keys", count * KEYS, "FR FA", *errors[:2], "FR-down/up FA-up", *errors[2:],
                      "vs-seq", *vs_short[2:], "pass", passed,
                      "separated", separated_genuine(distances, own), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar30", type=Path)
    parser.add_argument("jar60", type=Path)
    parser.add_argument("fixed", type=Path)
    parser.add_argument("free", type=Path)
    parser.add_argument("mit", type=Path)
    parser.add_argument("tappy", type=Path)
    args = parser.parse_args()
    with args.free.open("rb") as stream:
        corpus = read_timings(args.fixed, stream)
    encoder, thresholds = fit(args.jar30, corpus)
    artifacts = [(30, args.jar30), (60, args.jar60)]
    evaluate("KeyRecs", keyrecs_rows(corpus, development=False), artifacts, encoder, thresholds)
    for title, path, parse in (("MIT-CSXPD", args.mit, mit_rows), ("Tappy", args.tappy, tappy_rows)):
        with path.open("rb") as stream:
            evaluate(title, parse(stream), artifacts, encoder, thresholds)
