"""BDSHWA paired sentence study on a single tablet. No text or participant IDs in output."""
import argparse
from collections import defaultdict
import csv
import hashlib
import io
from pathlib import Path
from zipfile import ZipFile

from independent_ink import report
from ouhd_writer import fragments, promotion
from writer_factors import assess, likelihood, likelihood_gate, replay, summaries
import numpy as np

NAME = 'handwriting_multimodal_forensic_dataset_v1.zip'
SHA = '465cfbfbd9fa52412309d972713188b62083330302fef1e1a606c4dc9d924ef7'


def archive(path):
    with ZipFile(path) as outer:
        item, = [i for i in outer.infolist() if i.filename.rsplit('/', 1)[-1] == NAME]
        if item.file_size != 761855664:
            raise ValueError('Unexpected release')
        data = outer.read(item)
    if hashlib.sha256(data).hexdigest() != SHA:
        raise ValueError('Unexpected BDSHWA payload')
    return ZipFile(io.BytesIO(data))


def sentence(raw):
    data = np.loadtxt(io.BytesIO(raw), skiprows=1, delimiter=',', usecols=(1, 2, 0, 9, 10, 5, 6, 7))
    data[:, 2] = np.rint((data[:, 2] - data[0, 2]) * 1000)
    data[:, 5:] = np.rint(data[:, 5:])
    if (np.diff(data[:, 2]) < 0).any():
        raise ValueError('Clock regression')
    return fragments(data, count=20, sensors=True)


def writers(path):
    assignments = defaultdict(lambda: defaultdict(list))
    with archive(path) as source:
        for item in source.infolist():
            parts = item.filename.split('/')
            if (len(parts) != 7 or parts[0] != 'Raw_Data' or parts[3].lower() != 'sentence'
                    or not parts[-1].endswith('.csv')):
                continue
            if item.file_size > 8_000_000:
                raise ValueError('Oversized recording')
            with source.open(item) as data:
                reader = csv.DictReader(io.TextIOWrapper(data, encoding='utf-8-sig'))
                row = next(reader)
                if [reader.fieldnames[i] for i in (1, 2, 0, 9, 10, 5, 6, 7)] != [
                    'raw_x', 'raw_y', 'timestamp', 'pen_down', 'stroke', 'pressure', 'tilt_x', 'tilt_y'
                ] or row['category'] != 'sentence':
                    raise ValueError('Invalid sentence schema')
                assignments[parts[1]][row['script'], int(row['task_index'])].append(item)
        if len(assignments) != 29 or sum(len(v) for a in assignments.values() for v in a.values()) != 292:
            raise ValueError('Incomplete release')
        expected = [(language, j + offset) for language, offset in [('EN', 0), ('BN', 5)] for j in range(5)]
        result = {}
        ambiguous = invalid = 0
        for owner, index in enumerate(assignments.values()):
            if set(index) != set(expected) or any(len(items) != 1 for items in index.values()):
                ambiguous += 1
                continue
            try:
                lines = [sentence(source.read(index[k][0])) for k in expected]
            except ValueError as error:
                if str(error) not in ('Time or stroke regression', 'Incomplete line'):
                    raise
                invalid += 1
                continue
            for lang in (0, 1):
                words = sum(lines[5*lang:5*lang+5], [])
                result[2*owner + lang] = (words[:60], words[60:])
    print('Sentence writers', len(result)//2, 'ambiguous', ambiguous, 'invalid', invalid, flush=True)
    return result


def language_pairs(decisions):
    # The two language entries for each writer always represent the same person.
    owners = {i for i, _, _ in decisions}
    paired = {i//2 for i in owners if i ^ 1 in owners}
    actors = {(j, n) for _, j, n in decisions}
    both = sorted({(j//2, n) for j, n in actors if (j ^ 1, n) in actors})
    subjects = paired.intersection(w for w, _ in both)
    if not subjects or len({w for w, _ in both}) < 2:
        raise ValueError('Insufficient paired trials')
    groups = {}
    for enrolled in (0, 1):
        for probe in (0, 1):
            groups[enrolled, probe] = {
                (i, j, n): decisions[2*i + enrolled, 2*j + probe, n] == '1'
                for i in sorted(subjects) for j, n in both
            }
    return groups


def dual_trial(baselines, votes):
    """Use both scripts from the same actor at the same attempt index."""
    first, second = baselines
    english, bengali = votes
    if not first or first.keys() != second.keys() or first.keys() != english.keys() or first.keys() != bengali.keys():
        raise ValueError('Incomplete dual attempt')
    old = {key: first[key] or second[key] for key in first}
    return old, [english[key] and bengali[key] for key in first]


def fit_language(samples, keys, development, enrolled):
    combined = {(i//2, k): v for (i, k), v in samples.items() if i % 2 == enrolled}
    scores = likelihood(combined, keys, development)
    return combined, scores, likelihood_gate(keys, scores, development)


def consensus(samples, keys, development, votes):
    # A single influential calibration writer must not authorize a recovery.
    # Require the full fit and every delete-one fit for both scripts.
    agreed = [dict(v) for v in votes]
    for excluded in sorted(development):
        for enrolled in (0, 1):
            _, scores, limit = fit_language(samples, keys, development - {excluded}, enrolled)
            for key, accepted in zip(keys, scores >= limit, strict=True):
                agreed[enrolled][key] &= bool(accepted)
    return agreed


def rotations(samples, matched, participants, *, robust=False):
    # Sensitivity analysis. Each person is held out equally often, with both
    # scripts on the same side of the split. Repeated trials are dependent.
    if len(participants) != 23 or len(set(participants)) != 23:
        raise ValueError('Unexpected paired population')
    baselines = matched[0, 0], matched[1, 1]
    keys = list(baselines[0])
    regressions = set()
    passes = unsafe = 0
    gains, trials = [], []
    for start in range(len(participants)):
        development = set((participants + participants)[start:start+10])
        votes = []
        for enrolled in (0, 1):
            _, scores, limit = fit_language(samples, keys, development, enrolled)
            votes.append(dict(zip(keys, scores >= limit, strict=True)))
        if robust:
            votes = consensus(samples, keys, development, votes)
        baseline, joint = dual_trial(baselines, votes)
        held = [(i, 'g' if i == j else 'r', baseline[i, j, n], baseline[i, j, n] or bool(yes))
                for (i, j, n), yes in zip(keys, joint, strict=True)
                if i not in development and j not in development]
        if len(held) != 13*13 or sum(k == 'g' for _, k, _, _ in held) != 13:
            raise ValueError('Incomplete sensitivity matrix')
        increased = {i for i, kind, before, after in held if kind == 'r' and after and not before}
        regressions.update(increased)
        unsafe += bool(increased)
        passes += promotion(held)
        gains.append(sum(k == 'g' and b and not a for _, k, a, b in held))
        trials.extend(held)
    report('Repeated baseline', [(i, k, a, a) for i, k, a, _ in trials])
    report('Repeated dual', trials)
    print('Passing splits', passes, 'unsafe splits', unsafe, 'affected profiles', len(regressions),
          'recovered range', min(gains), max(gains), flush=True)
    return passes == len(participants)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('dataset', type=Path)
    args = parser.parse_args()
    records = writers(args.dataset)
    selected, decisions = replay(args.jar, records, controls=False)
    matched = language_pairs(decisions)
    participants = sorted({i for i, _, _ in matched[0, 0]})
    print('Paired profiles', len(participants))
    languages = ['EN', 'BN']
    for (enrolled, probe), values in matched.items():
        trials = [(i, 'g' if i == j else 'r', matched[enrolled, enrolled][i, j, n], accepted)
                  for (i, j, n), accepted in values.items()]
        report(languages[enrolled] + ' to ' + languages[probe], trials)
    samples = summaries(records, selected, (2, 4))
    # Use a single reference language for fitting, including the correlation
    # estimate. Always hold out both languages of the same person together.
    development = set(participants[:10])
    passed = True
    votes = []
    for enrolled, lang in enumerate(languages):
        keys = list(matched[enrolled, enrolled])
        combined, scores, limit = fit_language(samples, keys, development, enrolled)
        votes.append(dict(zip(keys, scores >= limit, strict=True)))
        print('Calibration language', lang, 'limit', float(limit))
        for probe, target in enumerate(languages):
            if enrolled != probe:
                # Use the same frozen fit. Only the test probe comes from the other script.
                other = {(i//2, k): v for (i, k), v in samples.items() if i % 2 == probe and k == 'P'}
                cross = likelihood(combined, keys, development, other_script=other)
            else:
                cross = scores
            passed &= assess(lang + ' to ' + target, matched[enrolled, probe], keys,
                             cross >= limit, development)
    # Separate workload. Baseline has two opportunities on exactly the same
    # 72 reference fragments and 48 probe fragments as the candidate.
    baseline, joint = dual_trial((matched[0, 0], matched[1, 1]), votes)
    combined_pass = assess('Both scripts', baseline, list(baseline), joint, development)
    print('Dual gate', combined_pass, flush=True)
    stable = rotations(samples, matched, participants)
    agreed = consensus(samples, keys, development, votes)
    baseline, joint = dual_trial((matched[0, 0], matched[1, 1]), agreed)
    primary = assess('Delete-one', baseline, list(baseline), joint, development)
    print('Delete-one primary gate', primary, flush=True)
    repeatable = rotations(samples, matched, participants, robust=True)
    print('Delete-one repeatability gate', repeatable, flush=True)
    if not passed:
        raise SystemExit('Single-script transfer gate failed')
    if not combined_pass or not stable:
        raise SystemExit('Dual-script gate failed')
    if not primary or not repeatable:
        raise SystemExit('Delete-one gate failed')


if __name__ == '__main__':
    main()
