"""Paired fixed-word experiments. No writer-level output or learned parameters."""
import argparse
import subprocess
from pathlib import Path

from handwriting import write_capture
from independent_ink import load_captures, report, compare


def sequence_results(raw, forward, reverse):
    # Signs encode match / recheck. Magnitudes count the actual submitted prompts.
    counts = tuple(map(int, raw.split(',')))
    if len(counts) != 6:
        raise ValueError("Incomplete sequence")
    for order, legacy in enumerate((forward, reverse)):
        accepted = None
        for budget, count in enumerate(counts[3 * order:3 * order + 3], 3):
            if not 1 <= abs(count) <= budget or legacy != (0 < count <= 2):
                raise ValueError("Changed early decision or invalid length")
            if accepted is not None and count != accepted:
                raise ValueError("Cannot extend an accepted sequence")
            if count > 0:
                accepted = count
    return counts


def summarize(lines, words, expected=None, paired=None):
    header, *records, end = lines
    if end != 'end' or not header.startswith('enrolled '):
        raise ValueError('Incomplete study')
    print(header)
    trials = []
    sequences = []
    for line in records:
        prompt, owner, kind, bits, raw = line.split()
        if kind not in ('g', 'r', 'f') or len(bits) != 9 or set(bits) - set('01'):
            raise ValueError("Unknown decision")
        base, stable, later, near, available, pair, shifted, final, alternate = (bit == '1' for bit in bits)
        if (pair and not (near and available)) or (shifted and not near):
            raise ValueError("Missing confirmation")
        if final != (base or stable or later or pair) or alternate != (base or stable or later or shifted):
            raise ValueError('Unexpected combined result')
        sequences.append(sequence_results(raw, final, alternate))
        trials.append(((int(prompt), int(owner)), kind, base,
                       (base, base or stable, base or later, base or pair, base or shifted,
                        final, alternate),
                       near and available and not (stable or later)))
    if not trials or len({t[0] for t in trials}) != int(header.split()[1]):
        raise ValueError("Unreported profile")
    kinds = 'grf' if any(t[1] == 'f' for t in trials) else 'gr'
    profiles = {t[0] for t in trials}
    if any({t[0] for t in trials if t[1] == k} != profiles for k in kinds if k != 'g'):
        raise ValueError('Incomplete FAR coverage')
    counts = tuple((sum(t[2] for t in trials if t[1] == k), sum(t[1] == k for t in trials)) for k in kinds)
    if expected is not None and counts != expected:
        raise ValueError(f'Baseline mismatch {counts}')
    if paired is not None and tuple(sum(t[3][i] for t in trials if t[1] == 'g') for i in (5, 6)) != paired:
        raise ValueError("Two-word result differs from the prior study")
    for kind in ('g', 'r'):
        print('Second word requests', kind, sum(t[1] == kind and t[4] for t in trials))
    names = ['Adaptive', 'Stability', 'Sessions', 'Two words', 'Shifted', 'Combined', 'Combined shifted']
    passed = True
    for i, name in enumerate(names):
        rows = [(profile, kind, old, flags[i]) for profile, kind, old, flags, _ in trials]
        report(name, rows)
        if not words and any(before != after for _, _, before, after in rows) and i in (2, 3, 4):
            raise ValueError('Unexpected cross-session or second prompt decision')
        if any(compare(rows)[1:]):
            passed = False
    for index, outcomes in enumerate(zip(*sequences, strict=True)):
        order, offset = divmod(index, 3)
        budget = 3 + offset
        rows = [(t[0], t[1], t[3][5 + order], n > 0) for t, n in zip(trials, outcomes, strict=True)]
        if not words and any(abs(n) != 1 for n in outcomes):
            raise ValueError("Unexpected multi-prompt trial")
        report(f"Limit {budget} {'reverse' if order else 'forward'}", rows)
        if any(compare(rows)[1:]):
            passed = False
        if words:
            for kind in ('g', 'r'):
                lengths = [abs(n) for t, n in zip(trials, outcomes, strict=True) if t[1] == kind]
                print(kind, "words used", [lengths.count(n) for n in range(1, budget + 1)])
    return passed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('archive', type=Path)
    parser.add_argument('--study', choices=['fixed-development', 'fixed', 'additional'])
    parser.add_argument('--gzip', default='gzip')
    args = parser.parse_args()
    words = args.archive.name == 'plucoll-2001.tgz'
    if words != bool(args.study):
        parser.error("Specify a study only for PluColl")
    samples = load_captures(args.archive, 'tes', args.gzip, args.study, sessions=words)
    command = ['java', '-Xmx1500m', '-cp', str(args.jar),
               'dev.skomlach.biometric.compat.engine.internal.behavior.WordChallengeStudyKt',
               'words' if words else 'single']
    with subprocess.Popen(command, text=True, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as proc:
        with proc.stdin as stream:
            for capture in samples:
                write_capture(stream, *capture)
            print('end', file=stream)
        lines = proc.stdout.read().splitlines()
    if proc.returncode:
        raise SystemExit(proc.returncode)
    expected = {
        'fixed-development': ((314, 746), (56, 16800)),
        'fixed': ((1862, 4658), (230, 105640)),
        'additional': ((2342, 5884), (378, 94144)),
        'Task1.zip': ((41, 223), (0, 8586), (11, 439)),
        'Task2.zip': ((62, 256), (0, 10040), (12, 517)),
        'pendigits.zip': ((594, 2235), (140, 26747)),
    }
    paired = {'fixed-development': (342, 343), 'fixed': (2016, 2012), 'additional': (2428, 2434)}
    if not summarize(lines, words, expected[args.study or args.archive.name], paired.get(args.study)):
        raise SystemExit("Per-profile regression")


if __name__ == '__main__':
    main()
