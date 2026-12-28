import unittest
from contextlib import redirect_stdout
import io
from unittest.mock import patch

import numpy as np

from ouhd_writer import fragments, promotion, register
from siamese_writer import pairs, radius
from writer_study import evaluate, OUTPUT, TEMPORAL


class TemporalWriterTest(unittest.TestCase):
    def test_phase_model_rejects_prior_schema_and_probe_leakage(self):
        sample = np.zeros(152 + TEMPORAL)
        rows = [(i, 'train', sample) for i in (0, 0, 1, 1)]
        self.assertEqual([2, 2], [len(group) for group in pairs(rows)])
        for bad in [(1, 'probe', sample), (1, 'train', np.zeros(248)),
                    (1, 'train', np.full_like(sample, np.nan))]:
            with self.assertRaises(ValueError):
                pairs(rows[:-1] + [bad])
        with self.assertRaises(ValueError):
            pairs(rows[:-1])

    def test_threshold_is_below_closest_other_writer_in_each_corpus(self):
        self.assertAlmostEqual(.45, radius([(0, 0, .9), (0, 1, .5), (1, 0, .8)]))
        for bad in [[], [(0, 0, .6)], [(0, 0, .6), (1, 0, float('nan'))]]:
            with self.assertRaises(ValueError):
                radius(bad)

    def test_whole_strokes_and_air_time_are_preserved_without_air_positions(self):
        data = np.array([(i, 10, 2*i, i%3 != 2, i//3) for i in range(72)])
        cuts = fragments(data)
        self.assertEqual(12, len(cuts))
        self.assertEqual([[0, 10, 0, 0], [1, 10, 2, 0], [3, 10, 6, 1], [4, 10, 8, 1]], cuts[0].tolist())
        self.assertEqual([i for i in range(72) if i%3 != 2], [p[0] for cut in cuts for p in cut])
        self.assertEqual(0, cuts[-1][0][2])
        for bad in (data[:30], data[::-1], data * np.nan):
            with self.assertRaises(ValueError):
                fragments(bad)

    def test_manifest_rejects_mixed_writers_duplicate_lines_or_boards(self):
        records, boards = {}, {}
        row = dict(id='7', writer_id='1', csv='Dataset/Data_1000/csv/csv_0007_0.csv')
        register(row, records, boards)
        next_series = dict(id='77', writer_id='2', csv='Dataset/Data_1500/csv/csv_0007_0.csv')
        register(next_series, records, boards)
        self.assertEqual({1, 2}, set(records))
        for bad in [row, dict(row, writer_id='3', id='8'), dict(row, csv='../other.csv'),
                    dict(next_series, id='7', writer_id='3', csv='Dataset/Data_2000/csv/csv_0001_1.csv'),
                    dict(row, id='8', csv='Dataset/Data_1000/csv/csv_0008_1.csv')]:
            with self.assertRaises(ValueError):
                register(bad, records, boards)

    def test_factor_replay_preserves_line_clock_and_keeps_sensors_out_of_baseline(self):
        data = np.array([(i, i, 200 + i, 1, i//3, 800+i, -100, 200) for i in range(36)])
        replay = fragments(data, sensors=True)
        legacy = fragments(data[:, :5])
        self.assertEqual([3, 3, 203, 1, 803, -100, 200], replay[1][0].tolist())
        for old, new in zip(legacy, replay, strict=True):
            normalized = new[:, :4].copy()
            normalized[:, 2:] -= new[0, 2:4]
            np.testing.assert_array_equal(normalized, old)
        with self.assertRaises(ValueError):
            fragments(data[:, :5], sensors=True)

    def test_substantial_gain_requires_coverage_and_no_per_profile_regression(self):
        good = [(i, 'g', False, i == 0) for i in range(5)]
        other = [(i, 'r', i == 2, i == 2) for i in range(5)]
        self.assertTrue(promotion(good + other))
        self.assertFalse(promotion(good + other[:-1]))
        self.assertFalse(promotion(good + other + [(3, 'g', False, False)]))
        self.assertFalse(promotion(good + other + [(0, 'r', False, True), (2, 'r', True, False)]))
        self.assertFalse(promotion([(1, 'g', True, True), (1, 'r', False, False)]))
        self.assertFalse(promotion([]))

    def test_temporal_replay_fails_closed_on_an_extra_impostor_match(self):
        rows = [(i, role, np.zeros(152 + TEMPORAL)) for i in range(2)
                for role in ['ref'] * 3 + ['probe'] * 2]
        trials = []
        with patch('writer_study.pipe', return_value=[
                '0 0 false true', '0 1 false false', '1 0 false true', '1 1 false true'
        ]) as run, redirect_stdout(io.StringIO()):
            self.assertFalse(evaluate(None, rows, np.zeros((10, OUTPUT)), temporal=True, collect=trials))
        self.assertEqual('score-temporal', run.call_args.args[1])
        self.assertEqual(4, len(trials))
        self.assertFalse(promotion(trials))
