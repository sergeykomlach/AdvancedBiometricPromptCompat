"""Train on public Latin handwriting. Freeze a builtins-only model before external evaluation."""
import argparse
from collections import defaultdict
import hashlib
from pathlib import Path

from writer_study import (CHANNELS, OUTPUT, PHASES, TEMPORAL, continuous, distances,
                          evaluate, infer, windows)
from writer_data import UNIPEN, check_split, external, plucoll_groups, split_words, verify
from handwriting import PLUCOLL
import numpy as np


def corpora(jar, plucoll, unipen):
    verify(plucoll, PLUCOLL)
    verify(unipen, UNIPEN)
    original = plucoll_groups(plucoll, 'fixed')
    if len(original) != 24:
        raise ValueError('Incomplete PluColl cohort')
    # Within each set keep prompt order, not five adjacent copies of the same prompt.
    groups = []
    for prompts in original.values():
        sets = zip(*prompts.values(), strict=True)
        groups.append(([points for group in sets for _, points in group], continuous(prompts)))
    yield 'PluColl', *partition(jar, groups, 16)
    del original, groups, prompts, sets
    series = external(unipen)
    for dpi in (500, 1000):
        groups = [([points for _, points in records], split_words(records, 60))
                  for records in series[dpi]]
        yield f'UNIPEN-{dpi}', *partition(jar, groups, len(groups) - 6)


def partition(jar, groups, count):
    train = {i: (records, []) for i, (records, _) in enumerate(groups) if i < count}
    held = {i: trials for i, (_, trials) in enumerate(groups) if i >= count}
    check_split(set(train), set(held))
    return (windows(jar, train, training=True, temporal=True),
            windows(jar, held, temporal=True))


def pairs(rows):
    by_owner = defaultdict(list)
    for owner, kind, values in rows:
        if kind != 'train' or values.shape != (152 + TEMPORAL,) or not np.isfinite(values).all():
            raise ValueError('Invalid training window')
        by_owner[owner].append(values[152:])
    if len(by_owner) < 2 or min(map(len, by_owner.values())) < 2:
        raise ValueError('Each corpus needs at least two pairs')
    return [np.asarray(v, dtype=np.float32) for v in by_owner.values()]


def encode(tf, inputs, params):
    mean, scale, kernel, bias, second, offset, projection = params
    x = (tf.reshape(inputs, [-1, PHASES, CHANNELS]) - mean) * scale
    x = tf.nn.relu(tf.nn.conv1d(x, kernel, stride=1, padding='SAME') + bias)
    x = tf.nn.relu(tf.nn.conv1d(x, second, stride=1, padding='SAME') + offset)
    pooled = tf.concat([tf.reduce_mean(x, 1), tf.reduce_max(x, 1)], axis=1)
    return tf.math.l2_normalize(tf.matmul(pooled, projection), axis=1)


def train(batches):
    import tensorflow as tf
    rng = np.random.default_rng(20261228)
    groups = [pairs(rows) for rows in batches]
    data = np.concatenate([owner for group in groups for owner in group]).reshape(-1, CHANNELS)
    mean = tf.constant(data.mean(0))
    scale = tf.constant(1 / np.maximum(data.std(0), .05))
    print('Training writers by corpus', list(map(len, groups)), flush=True)
    # Each writer supplies a pair of distinct windows. Only same-corpus negatives
    # compete, so learning to recognize the tablet alone cannot solve the task.
    domain = np.repeat(np.arange(len(groups)), list(map(len, groups)))
    mask = tf.constant(np.where(domain[:, None] == domain, 0., -1e4), tf.float32)

    def weights(*shape):
        return tf.Variable(rng.normal(0., np.sqrt(2 / np.prod(shape[:-1])), shape).astype('float32'))

    variables = [weights(3, CHANNELS, 32), tf.Variable(tf.zeros(32)),
                 weights(3, 32, 32), tf.Variable(tf.zeros(32)), weights(64, OUTPUT)]
    optimizer = tf.keras.optimizers.Adam(.002)

    @tf.function
    def step(batch):
        with tf.GradientTape() as tape:
            left, right = tf.split(encode(tf, batch, [mean, scale, *variables]), 2)
            logits = tf.matmul(left, right, transpose_b=True) / .08 + mask
            labels = tf.range(len(domain))
            loss = tf.reduce_mean([tf.nn.sparse_softmax_cross_entropy_with_logits(labels, scores)
                                   for scores in (logits, tf.transpose(logits))])
        optimizer.apply_gradients(zip(tape.gradient(loss, variables), variables))
        return loss

    for iteration in range(240):
        batch = [owner[rng.choice(len(owner), 2, replace=False)] for group in groups for owner in group]
        loss = step(np.concatenate(list(zip(*batch, strict=True))))
        if iteration in (0, 239):
            print('Step', iteration + 1, 'contrastive loss', float(loss), flush=True)
    return [mean, scale, *(tf.constant(v.numpy()) for v in variables)]


def radius(estimates):
    genuine = [d for a, b, d in estimates if a == b]
    others = [d for a, b, d in estimates if a != b]
    if not genuine or not others or not np.isfinite(genuine + others).all() or min(others) <= 0:
        raise ValueError('Missing or invalid calibration pairs')
    return min(float(np.quantile(genuine, .90)), .9 * min(others))


def freeze(jar, datasets):
    import tensorflow as tf
    params = train([training for _, training, _ in datasets])
    checks, limits = [], []
    for name, _, rows in datasets:
        x = np.stack([r[2][152:] for r in rows]).astype(np.float32)
        vectors = encode(tf, x, params).numpy()
        estimates = list(distances(rows, vectors, independent=True))
        limit = radius(estimates)
        print(name, 'calibration pairs', len(estimates), 'radius', limit, flush=True)
        checks.append((rows, vectors))
        limits.append(limit)
    limit = float(min(limits))
    if limit <= 0:
        raise ValueError('Collapsed calibration')

    @tf.function(input_signature=[tf.TensorSpec([1, TEMPORAL], tf.float32)])
    def project(x):
        return encode(tf, x, params) / limit

    converter = tf.lite.TFLiteConverter.from_concrete_functions([project.get_concrete_function()])
    converter.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS]
    blob = converter.convert()
    for rows, vectors in checks:
        actual = infer(blob, rows, temporal=True)
        error = np.abs(vectors / limit - actual).max()
        print('Max LiteRT error', error, flush=True)
        if error > 1e-4 or not evaluate(jar, rows, actual, temporal=True):
            raise ValueError('Calibration regression or inference mismatch')
    return blob


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('jar', 'plucoll', 'unipen', 'model'):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    if args.model.exists():
        parser.error('Choose a new output path')
    blob = freeze(args.jar, list(corpora(args.jar, args.plucoll, args.unipen)))
    with args.model.open('xb') as out:
        out.write(blob)
    print('Frozen SHA256', hashlib.sha256(blob).hexdigest(), len(blob), flush=True)


if __name__ == '__main__':
    main()
