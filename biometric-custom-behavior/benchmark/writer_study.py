"""Supervised writer metric. All traces and features stay in the local subprocess pipes."""
import argparse
from collections import Counter, defaultdict
import hashlib
import os
from pathlib import Path
import subprocess

os.environ.setdefault('TF_ENABLE_ONEDNN_OPTS', '0')
os.environ.setdefault('TF_CPP_MIN_LOG_LEVEL', '2')
os.environ.setdefault('OPENBLAS_NUM_THREADS', '1')
import numpy as np

from handwriting import write_capture, PLUCOLL
from independent_ink import compare, report
from writer_data import check_split, external, plucoll_groups, split_words, UNIPEN, verify

WIDTH, OUTPUT = 240, 64
PHASES, CHANNELS = 12, 24
TEMPORAL = PHASES * CHANNELS
ENTRY = 'dev.skomlach.biometric.compat.engine.internal.behavior.WriterStudyKt'


def pipe(jar, mode, write):
    with subprocess.Popen(['java', '-Xmx1500m', '-cp', str(jar), ENTRY, mode], text=True,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as p:
        with p.stdin as stream:
            write(stream)
            print('end', file=stream)
        lines = p.stdout.read().splitlines()
    if p.returncode or not lines or lines.pop() != 'end':
        raise ValueError('Incomplete Kotlin study')
    return lines


def windows(jar, writers, training=False, *, temporal=False):
    def write(stream):
        for owner, (refs, attempts) in writers.items():
            for role, words in [('ref', refs), ('probe', attempts)]:
                for word in words:
                    write_capture(stream, owner, 0, role, word)

    rows, excluded = [], {}
    action = 'train' if training else 'test'
    width = 144 + TEMPORAL if temporal else WIDTH
    for line in pipe(jar, action + ('-temporal' if temporal else ''), write):
        writer, kind, *rest = line.split()
        owner = int(writer)
        if kind == 'excluded':
            excluded[owner] = int(rest[0])
            continue
        values = np.asarray(rest, dtype=np.float64)
        if (values.shape != (8 + width,) or not np.isfinite(values).all() or
                kind not in (('train',) if training else ('ref', 'probe'))):
            raise ValueError('Invalid features')
        rows.append((owner, kind, values))
    if set(excluded) != set(writers) or not rows:
        raise ValueError('Missing writer')
    print('Writers', len(writers), 'excluded captures', sum(excluded.values()),
          'windows', Counter(row[1] for row in rows), flush=True)
    return rows


def continuous(prompts):
    # Different prompts for all three enrollment windows and for every test window.
    # No enrollment record can move to a different slot or into a later-day trial.
    groups = list(prompts.values())
    roles = [kind for kind, _ in groups[0]]
    if any([kind for kind, _ in group] != roles for group in groups):
        raise ValueError('Inconsistent session order')
    refs = [groups[i][i // 12][1] for i in range(36)]
    if 'probe' in roles[:3] or 'probe' not in roles[3:]:
        raise ValueError('Incomplete enrollment')
    size = (len(groups) - 36) // 24 * 24
    attempts = [group[j][1] for j, role in enumerate(roles) if role == 'probe'
                for group in groups[36:36 + size]]
    return refs, attempts


def fit(rows):
    # Supervised within-writer whitening in the leading 64 principal directions.
    # Ridge shrinkage keeps low-variance directions from dominating the distance.
    samples = defaultdict(list)
    for owner, role, vector in rows:
        if role != 'train':
            raise ValueError('Evaluation data entered training')
        samples[owner].append(vector[8:])
    x = np.concatenate(list(samples.values()))
    mean = x.mean(axis=0)
    within = np.concatenate([v - np.mean(v, axis=0) for v in samples.values()])
    _, _, axes = np.linalg.svd(x - mean, full_matrices=False)
    basis = axes[:OUTPUT].T
    covariance = np.cov((within @ basis).T)
    values, directions = np.linalg.eigh(covariance)
    weights = basis @ directions / np.sqrt(values + values.mean())
    if weights.shape != (WIDTH, OUTPUT) or not np.isfinite(weights).all():
        raise ValueError('Invalid projection')
    return mean, weights


def distances(rows, vectors, *, independent=False):
    refs, pairs = defaultdict(list), defaultdict(list)
    for (owner, role, _), vector in zip(rows, vectors, strict=True):
        (refs if role == 'ref' else pairs)[owner].append(vector)
    for owner, enrolled in refs.items():
        if len(enrolled) != 3:
            raise ValueError('Incomplete enrollment')
        center = np.mean(enrolled, axis=0)
        for actor, attempts in pairs.items():
            for batch in np.asarray(attempts).reshape(-1, 2, OUTPUT):
                distance = (np.linalg.norm(batch - center, axis=1).max() if independent else
                            np.linalg.norm(center - batch.mean(axis=0)))
                yield owner, actor, distance


def calibrate(rows, mean, weights):
    estimates = list(distances(rows, (np.stack([r[2][8:] for r in rows]) - mean) @ weights))
    genuine = [d for a, b, d in estimates if a == b]
    random = [d for a, b, d in estimates if a != b]
    if not genuine or not random:
        raise ValueError('No calibration trials')
    limit = min(np.quantile(genuine, .90), .80 * min(random))
    if not np.isfinite(limit) or limit <= 0:
        raise ValueError('No threshold')
    print('Calibration', len(genuine), len(random), 'limit', round(limit, 5), flush=True)
    return (weights / limit).astype(np.float32)


def convert(mean, weights):
    import tensorflow as tf
    bias = tf.constant((-mean @ weights).astype(np.float32))
    matrix = tf.constant(weights)

    @tf.function(input_signature=[tf.TensorSpec([1, WIDTH], tf.float32)])
    def project(x):
        return tf.matmul(x, matrix) + bias

    converter = tf.lite.TFLiteConverter.from_concrete_functions([project.get_concrete_function()])
    converter.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS]
    return converter.convert()


def infer(blob, rows, mean=None, weights=None, *, temporal=False):
    import tensorflow as tf
    runtime = tf.lite.Interpreter(model_content=blob, num_threads=1)
    runtime.allocate_tensors()
    source, = runtime.get_input_details()
    target, = runtime.get_output_details()
    width = TEMPORAL if temporal else WIDTH
    if list(source['shape']) != [1, width] or list(target['shape']) != [1, OUTPUT]:
        raise ValueError('Model shape mismatch')
    inputs = np.stack([row[2][152 if temporal else 8:] for row in rows]).astype(np.float32)
    vectors = []
    for data in inputs:
        runtime.set_tensor(source['index'], data[None])
        runtime.invoke()
        vectors.append(runtime.get_tensor(target['index'])[0])
    actual = np.stack(vectors)
    if not np.isfinite(actual).all():
        raise ValueError('Nonfinite projection')
    if weights is not None:
        expected = (inputs - mean) @ weights
        if np.max(np.abs(actual - expected)) > 1e-4:
            raise ValueError('LiteRT does not reproduce learned projection')
        print('Max projection error', float(np.max(np.abs(actual - expected))), flush=True)
    return actual


def evaluate(jar, rows, vectors, *, temporal=False, collect=None):
    def write(stream):
        for (owner, kind, features), vector in zip(rows, vectors, strict=True):
            print(owner, kind, *features, *vector, file=stream)

    expected = list(distances(rows, vectors.astype(np.float64), independent=True))
    trials, ml, baseline = [], [], []
    action = 'score-temporal' if temporal else 'score'
    for line, (owner, actor, dist) in zip(pipe(jar, action, write), expected, strict=True):
        a, b, before, after = line.split()
        if (int(a), int(b)) != (owner, actor) or not {before, after} <= {'true', 'false'}:
            raise ValueError('Mismatched probes')
        kind = 'g' if owner == actor else 'r'
        old, new = before == 'true', after == 'true'
        if old and not new or new and not old and dist > 1.0:
            raise ValueError('Unexpected hybrid outcome')
        baseline.append((owner, kind, old, old))
        ml.append((owner, kind, old, dist <= 1.0))
        trials.append((owner, kind, old, new))
    profiles = {owner for owner, kind, _ in rows if kind == 'ref'}
    print('Enrolled', len(profiles))
    report('PenTurns', baseline)
    report('Embedding alone', ml)
    report('Hybrid proposal', trials)
    if not profiles or any({r[0] for r in trials if r[1] == k} != profiles for k in 'gr'):
        raise ValueError('Missing genuine or random coverage')
    if collect is not None:
        collect.extend(trials)
    return not any(compare(trials)[1:])


def evaluate_external(jar, path, blob, mean=None, weights=None):
    passed = True
    for dpi, series in sorted(external(path).items(), reverse=True):
        if dpi == 1270:
            # Prespecified for the text transfer check. Reserve enough distinct
            # complete words for both enrollment budgets and two 24-word probes.
            series = [words for words in series if len({label for label, _ in words}) >= 108]
            print('Text series with at least 108 distinct complete words', len(series), flush=True)
        for reserve in (36, 60):
            print('UNIPEN', dpi, 'reserve', reserve, flush=True)
            data = {i: split_words(words, reserve) for i, words in enumerate(series)}
            if None in data.values():
                raise ValueError('Insufficient unique words')
            rows = windows(jar, data)
            if not any(role == 'ref' for _, role, _ in rows):
                print('No enrollment. No FRR or FAR estimate for this protocol.', flush=True)
                # A larger independent enrollment pool must produce actual paired evidence.
                if reserve == 60:
                    passed = False
                continue
            passed &= evaluate(jar, rows, infer(blob, rows, mean, weights))
    return passed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('plucoll', type=Path)
    parser.add_argument('unipen', type=Path)
    parser.add_argument('model', type=Path)
    parser.add_argument('--external-only', action='store_true',
                        help='Replay UNIPEN using only the pinned study artifact')
    args = parser.parse_args()
    verify(args.plucoll, PLUCOLL)
    verify(args.unipen, UNIPEN)
    if args.external_only:
        blob = args.model.read_bytes()
        if hashlib.sha256(blob).hexdigest() != 'ef84ea8faf33f3cd79cbd8ad311bd627a78d69a58e5cd9e866e49aa86db32df2':
            raise ValueError('Expected the frozen pilot model')
        if not evaluate_external(args.jar, args.unipen, blob):
            raise SystemExit('Hybrid proposal failed per-profile or coverage gate. Keep shadow only.')
        return
    original = plucoll_groups(args.plucoll, 'fixed')
    if len(original) != 24:
        raise ValueError('Expected 24 original writers')
    train, calibration = list(original)[:12], list(original)[12:]
    check_split(set(train), set(calibration))
    training = {owner: ([points for samples in original[owner].values() for _, points in samples], [])
                for owner in train}
    mean, weights = fit(windows(args.jar, training, training=True))
    validation = windows(args.jar, {owner: continuous(original[owner]) for owner in calibration})
    del training, original
    weights = calibrate(validation, mean, weights)
    blob = convert(mean, weights)
    if not evaluate(args.jar, validation, infer(blob, validation, mean, weights)):
        raise ValueError('Calibration regression')
    with args.model.open('xb') as stream:
        stream.write(blob)
    print('Frozen SHA256', hashlib.sha256(blob).hexdigest(), len(blob), flush=True)
    held = plucoll_groups(args.plucoll, 'additional')
    check_split(set(train), set(calibration), set(held))
    if len(held) != 17:
        raise ValueError('Expected 17 additional writers')
    print('PluColl additional', flush=True)
    rows = windows(args.jar, {owner: continuous(prompts) for owner, prompts in held.items()})
    passed = evaluate(args.jar, rows, infer(blob, rows, mean, weights))
    del held
    passed &= evaluate_external(args.jar, args.unipen, blob, mean, weights)
    if not passed:
        raise SystemExit('Hybrid proposal failed per-profile or coverage gate. Keep shadow only.')


if __name__ == '__main__':
    main()
