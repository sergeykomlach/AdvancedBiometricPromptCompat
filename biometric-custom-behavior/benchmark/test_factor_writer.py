import os
from contextlib import redirect_stdout
import io
from pathlib import Path
import unittest
from unittest.mock import patch

import numpy as np

from bilingual_writer import consensus, dual_trial, language_pairs, rotations
from writer_factors import (assess, cutoff, distances, features, likelihood, likelihood_gate,
                            packet, projection, replay)


def trace(seed):
    x = np.arange(121)
    return np.column_stack([x * 2.5, np.sin(x * np.pi/20) * (40 + seed % 4)
                            + np.sin(x * np.pi/30) * seed/40, x * 10, x//60,
                            50 + x % 100, x % 20, x % 10])


class FactorWriterTest(unittest.TestCase):
    def test_motion_summary_is_independent_of_position_and_air_time(self):
        words = [trace(i) for i in range(12)]
        inputs = features(words)
        self.assertEqual((151,), inputs.shape)
        for word in words:
            word[:, 0] += 1000
            word[:, 2] += 1000 + word[:, 3] * 200
        np.testing.assert_allclose(features(words), inputs, atol=1e-10)

    def test_pressure_and_tilt_do_not_leak_into_weaker_branches(self):
        words = [trace(i) for i in range(12)]
        old = features(words)
        data = packet({0: (words, [])})
        for word in words:
            word[:, 5:] *= 2
        tilted = features(words)
        np.testing.assert_array_equal(tilted[:85], old[:85])
        self.assertFalse(np.array_equal(tilted, old))
        for word in words:
            word[:, 4] += 250
        pressured = features(words)
        np.testing.assert_array_equal(pressured[:68], old[:68])
        self.assertFalse(np.array_equal(pressured[:85], old[:85]))
        self.assertEqual(data, packet({0: (words, [])}))

    def test_both_roles_must_be_development_for_calibration(self):
        keys = [(0, 1, 0), (1, 1, 0), (2, 1, 0), (0, 2, 0), (2, 3, 0)]
        self.assertEqual(7., cutoff(keys, [10., .01, .1, .2, .3], {0, 1}))
        self.assertEqual(12., likelihood_gate(keys, [10., 30., 50., 70., 100.], {0, 1}))
        for scores in ([1.], [0.] * 5, [float('nan')] * 5):
            with self.assertRaises(ValueError):
                cutoff(keys, scores, {0, 1})
        with self.assertRaises(ValueError):
            cutoff(keys, [1.] * 5, {0})

    def test_cross_partition_impostor_breaks_full_gate(self):
        keys = [(i, j, 0) for i in range(4) for j in range(4)]
        old = dict.fromkeys(keys, False)
        matches = [i == j for i, j, _ in keys]
        with redirect_stdout(io.StringIO()):
            self.assertTrue(assess('test', old, keys, matches, {0, 1}))
            matches[keys.index((0, 2, 0))] = True
            self.assertFalse(assess('test', old, keys, matches, {0, 1}))
            with self.assertRaises(ValueError):
                assess('test', old, keys[:-1], matches[:-1], {0, 1})

    def test_both_scripts_of_one_person_are_genuine_and_unenrolled_actors_stay(self):
        trials = {(i, j, 0): str(int(i//2 == j//2)) for i in range(3) for j in range(5)}
        for rows in language_pairs(trials).values():
            self.assertEqual({(0, 0, 0): True, (0, 1, 0): False}, rows)
        with self.assertRaises(ValueError):
            language_pairs({(0, 0, 0): '1'})

    def test_dual_attempt_never_combines_different_writers_or_different_attempts(self):
        a, b, c = (0, 1, 0), (0, 2, 0), (0, 1, 1)
        first = {a: False, b: True, c: False}
        second = {a: True, b: False, c: False}
        baseline, votes = dual_trial((first, second), (first, {c: True, b: False, a: True}))
        self.assertEqual({a: True, b: True, c: False}, baseline)
        self.assertEqual([False] * 3, votes)
        self.assertEqual([False, True, False], dual_trial((first, second), (first, first))[1])
        with self.assertRaises(ValueError):
            dual_trial((first, second), (first, {a: True}))

    def test_single_influential_reference_cannot_produce_consensus(self):
        a, b, c = keys = [(1, 1, 0), (1, 2, 0), (2, 2, 0)]
        votes = [{a: True, b: True, c: False}, dict.fromkeys(keys, True)]
        def fit(_, trials, dev, language):
            self.assertEqual(9, len(dev))
            return None, np.array([True, language == 0 or 9 in dev, True]), 1
        with patch('bilingual_writer.fit_language', side_effect=fit) as trained:
            joint = consensus(None, keys, set(range(10)), votes)
        self.assertEqual(20, trained.call_count)
        self.assertTrue(votes[1][b])
        self.assertFalse(joint[1][b])
        self.assertTrue(joint[0][b])
        self.assertFalse(joint[0][c])
        self.assertTrue(joint[0][a] and joint[1][a])

    def test_one_false_recovery_in_one_rotation_blocks_promotion(self):
        people = list(range(23))
        baseline = {(i, j, 0): False for i in people for j in people}
        matched = {(0, 0): baseline, (1, 1): baseline}
        splits = []
        fail = False

        def simulate(_, keys, development, language):
            splits.append((language, development))
            extra = fail and development == set(range(10))
            return None, np.array([i == j or extra and (i, j) == (10, 11) for i, j, _ in keys]), 1

        with patch('bilingual_writer.fit_language', side_effect=simulate), redirect_stdout(io.StringIO()):
            self.assertTrue(rotations(None, matched, people))
            self.assertEqual(46, len(splits))
            for first, second in zip(splits[::2], splits[1::2], strict=True):
                self.assertEqual((0, 1), (first[0], second[0]))
                self.assertEqual(first[1], second[1])
            for i in people:
                self.assertEqual(10, sum(i in group for _, group in splits[::2]))
            fail = True
            self.assertFalse(rotations(None, matched, people))

    def test_frozen_projection_uses_neither_held_people_nor_the_other_script_to_fit(self):
        samples = {}
        for i in range(6):
            center = np.array([i, i*i])
            samples[i, 'E'] = center + np.array([[-.01, 0], [0, 0], [.01, 0]])
            samples[i, 'P'] = np.stack([center, center])
        keys = [(4, 4, 0), (4, 5, 0)]
        dev = set(range(4))
        old = likelihood(samples, keys, dev)
        self.assertGreater(old[0], old[1])
        samples[5, 'E'] *= 1000
        alternate = {k: v.copy() for k, v in samples.items() if k[1] == 'P'}
        alternate[0, 'P'] += 900
        np.testing.assert_allclose(old, likelihood(samples, keys, dev, other_script=alternate))
        alternate[4, 'P'][1] = alternate[5, 'P'][1]
        mixed = likelihood(samples, keys, dev, other_script=alternate)
        self.assertAlmostEqual(old[1], mixed[0])

    def test_missing_or_constant_development_profiles_do_not_fit(self):
        for data in [np.ones((3, 3, 5)), np.ones((4, 2, 5)), np.full((4, 3, 5), np.nan)]:
            with self.assertRaises(ValueError):
                projection(data)

    def test_no_averaging_opposite_probes_or_training_on_held_enrollment(self):
        samples = {(i, 'E'): np.full((3, 2), i) for i in range(4)}
        samples[3, 'P'] = np.array([[-2, 0], [2, 0]])
        with patch('writer_factors.projection', return_value=(np.eye(2), np.full(2, np.inf))) as fit:
            value, = distances(samples, [(0, 3, 0)], {0, 1, 2}, 2)
        self.assertEqual(4., value)
        self.assertEqual(3, len(fit.call_args.args[0]))

    @unittest.skipUnless(os.environ.get('WRITER_FACTORS_JAR'), 'compile the Kotlin study to exercise the pipe')
    def test_real_kotlin_replay_keeps_partial_actor_and_skips_invalid_slot(self):
        writers = {0: ([trace(i) for i in range(36)], [trace(i) for i in range(50, 74)]),
                   1: ([], [trace(1)[:3]] + [trace(i) for i in range(90, 114)])}
        selected, rows = replay(Path(os.environ['WRITER_FACTORS_JAR']), writers)
        self.assertEqual({(0, 0, 0), (0, 1, 0)}, set(rows))
        self.assertEqual(list(range(1, 25)), sum(selected[1, 'P'], []))
        self.assertEqual('1', rows[0, 0, 0][0])
        self.assertEqual(rows[0, 0, 0][0], rows[0, 0, 0][3])
        self.assertEqual(rows[0, 0, 0][0], rows[0, 0, 0][4])
        self.assertEqual('0', rows[0, 0, 0][2])
