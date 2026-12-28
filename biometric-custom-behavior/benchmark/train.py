"""Research only. Train on groups 0+1, calibrate on 2, evaluate once on 3."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess

os.environ.setdefault("TF_ENABLE_ONEDNN_OPTS", "0")
os.environ.setdefault("TF_CPP_MIN_LOG_LEVEL", "2")
import numpy as np
import tensorflow as tf

from evaluate import corpus, write_samples

GENUINE, RANDOM, IMITATION = range(3)


def pairs(jar, dataset, path):
    source, read = corpus(dataset)
    with subprocess.Popen(["java", "-Xmx1g", "-jar", str(jar), source, "--training-pipe"],
                          text=True, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as process:
        # Kotlin emits nothing until all raw input has been read and counted.
        write_samples(process.stdin, read, path)
        rows = np.loadtxt(process.stdout, delimiter=",", dtype=np.float32)
    size = 8 if dataset == "signeeg" else 40
    if process.returncode or rows.ndim != 2 or rows.shape[1] != 3 + size or not np.isfinite(rows).all():
        raise ValueError("Invalid matcher output")
    return rows


def partition(rows, signature):
    group, kind, accepted = rows[:, :3].T
    if not (np.isin(group, range(4)).all() and np.isin(kind, range(3 if signature else 2)).all()
            and np.isin(accepted, [0, 1]).all()):
        raise ValueError("Unexpected labels")
    train, validation, test = group < 2, group == 2, group == 3
    for mask in (train, validation, test):
        if set(kind[mask]) != set(range(3 if signature else 2)):
            raise ValueError("Missing trial class")
    return train, validation, test


def threshold(scores, labels):
    # Separate constraints avoid hiding imitations inside a larger random population.
    if (scores.ndim != 1 or labels.shape != scores.shape or not np.isfinite(scores).all()
            or not ((0 <= scores) & (scores <= 1)).all()
            or set(labels) not in ({GENUINE, RANDOM}, {GENUINE, RANDOM, IMITATION})):
        raise ValueError("Invalid calibration set")
    limits = []
    for label in set(labels) - {GENUINE}:
        negative = np.sort(scores[labels == label])[::-1]
        limits.append(negative[len(negative) // 100])
    limit = np.nextafter(np.float32(max(limits)), np.float32(1.0))
    if not np.isfinite(limit) or max(limits) >= 1 or limit <= 0:
        raise ValueError("No usable veto threshold")
    return float(limit)


def classifier(size):
    """Small fixed-shape networks using only built-in LiteRT operators."""
    inputs = tf.keras.Input(shape=(size,))
    layers = tf.keras.layers
    if size == 40:
        # TypeFormer adaptation for ten fixed positions. Gaussian range encoding
        # replaces absolute key identities. No recurrence between different attempts.
        steps = layers.Reshape((10, 4, 1))(inputs)
        centers = tf.constant([-1., 0., 1.])
        encoded = layers.Lambda(lambda x: tf.exp(-2.0 * tf.square(x - centers)),
                                output_shape=(10, 4, 3))(steps)
        temporal = layers.Reshape((10, 12))(encoded)
        channels = layers.Reshape((4, 30))(layers.Permute((2, 1, 3))(encoded))

        def branch(sequence):
            hidden = layers.LSTM(8, return_sequences=True, unroll=True)(sequence)
            context = layers.MultiHeadAttention(num_heads=2, key_dim=4)(hidden, hidden)
            return layers.GlobalAveragePooling1D()(layers.Add()([hidden, context]))

        x = layers.Concatenate()([branch(temporal), branch(channels), inputs])
    else:
        x = inputs
    x = layers.Dense(12, activation="relu")(x)
    return tf.keras.Model(inputs, layers.Dense(1, activation="sigmoid")(x))


def convert(model, x, destination):
    @tf.function(input_signature=[tf.TensorSpec([1, x.shape[1]], tf.float32)])
    def infer(vector):
        return model(vector, training=False)

    converter = tf.lite.TFLiteConverter.from_concrete_functions([infer.get_concrete_function()])
    converter.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS]
    blob = converter.convert()
    runtime = tf.lite.Interpreter(model_content=blob, num_threads=1)
    runtime.allocate_tensors()
    source, = runtime.get_input_details()
    target, = runtime.get_output_details()

    def run(row):
        runtime.set_tensor(source["index"], row[None, :])
        runtime.invoke()
        return runtime.get_tensor(target["index"])[0, 0]

    scores = np.array([run(row) for row in x])
    reference = np.concatenate([model(batch, training=False).numpy()[:, 0]
                                for batch in np.array_split(x, 1 + len(x) // 256)])
    np.testing.assert_allclose(scores, reference, atol=1e-4, rtol=1e-4, verbose=False)
    if not np.isfinite(scores).all() or not ((0 <= scores) & (scores <= 1)).all():
        raise ValueError("Invalid output")
    golden = float(run(np.zeros(x.shape[1], np.float32)))
    destination.write_bytes(blob)
    return scores, {"sha256": hashlib.sha256(blob).hexdigest(), "zeros": golden,
                    "max_error": float(np.max(np.abs(reference - scores))), "bytes": len(blob)}


def train(jar, dataset, path, output):
    tf.keras.utils.set_random_seed(57)
    rows = pairs(jar, dataset, path)
    fit, validation, test = partition(rows, dataset == "signeeg")
    kind, baseline, x = rows[:, 1], rows[:, 2].astype(bool), rows[:, 3:].copy()
    model = classifier(x.shape[1])
    model.compile(optimizer=tf.keras.optimizers.Adam(0.003), loss="binary_crossentropy")
    # Draw an equal number of genuine and negative pairs. Half the stylus
    # negatives imitate the target. No validation/test row enters the optimizer.
    rng = np.random.default_rng(57)
    indices = [np.flatnonzero(fit & (kind == label)) for label in sorted(set(kind))]
    counts = [32, 16, 16] if len(indices) == 3 else [32, 32]
    for _ in range(240):
        batch = np.concatenate([rng.choice(pool, n) for pool, n in zip(indices, counts)])
        model.train_on_batch(x[batch], (kind[batch] == GENUINE).astype(np.float32)[:, None])
    scores, report = convert(model, x, output / (dataset + ".tflite"))
    cutoff = threshold(scores[validation], kind[validation])
    learned = scores >= cutoff
    report.update(threshold=cutoff, schema=1, dataset=dataset, training_counts=list(map(len, indices)))
    for label, name in enumerate(("genuine", "random", "imitation")):
        mask = test & (kind == label)
        if mask.any():
            report[name] = dict(n=int(mask.sum()), accepted=[
                int(decision[mask].sum()) for decision in (baseline, learned, baseline & learned)])
    print(json.dumps(report))
    (output / (dataset + ".json")).write_text(json.dumps(report, indent=2), encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("dataset", choices=("meu", "cmu", "signeeg"))
    parser.add_argument("corpus", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    tf.config.threading.set_intra_op_parallelism_threads(2)
    tf.config.threading.set_inter_op_parallelism_threads(1)
    train(args.jar, args.dataset, args.corpus, args.output)
