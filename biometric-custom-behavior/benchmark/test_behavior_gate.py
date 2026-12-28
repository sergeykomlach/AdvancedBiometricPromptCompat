import unittest
from pathlib import Path
import numpy as np
from behavior_gate import compare, digest
from motion_study import features, calibrate, supports, MotionStudy


class GuardTests(unittest.TestCase):
    def test_digest_compares_bytes_across_reads(self):
        source = Path(__file__)
        self.assertEqual(digest(source), digest(source))
        self.assertRegex(digest(source), r'^[a-f0-9]{64}$')

    def test_swapped_attacks_and_lost_matches_fail_even_with_same_totals(self):
        base = {('a', 'g'): 'MR', ('a', 'r'): 'MR', ('a', 'i'): 'RR'}
        self.assertTrue(compare(base, base))
        for key, row in [(('a', 'g'), 'RM'), (('a', 'r'), 'RM'), (('a', 'i'), 'MR'),
                         (('a', 'i'), 'RX'), (('a', 'g'), 'M')]:
            self.assertFalse(compare(base, {**base, key: row}))
        self.assertFalse(compare(base, {('a', 'g'): 'MR'}))
        self.assertFalse(compare({}, {}))

    def test_no_motion_agreement_from_missing_or_stationary_data(self):
        self.assertIsNone(features(np.zeros((20, 6))))
        self.assertIsNone(features(np.full((20, 6), np.nan)))
        motion = features(np.arange(120).reshape(20, 6))
        self.assertIsNotNone(motion)
        self.assertFalse(supports(calibrate([motion] * 8), motion))
        model = calibrate([motion] * 9)
        self.assertFalse(supports(model, None))
        self.assertTrue(supports(model, motion))
        self.assertFalse(supports(model, motion + [0, 1]))

    def test_motion_trials_cannot_be_truncated_or_relabelled(self):
        actor = dict(ref=[None]*6, later=[None]*3, probe=[None]*15, imitation=[None]*20)
        study = MotionStudy([actor])
        with self.assertRaises(ValueError):
            study.add('1', 'r', False, 'R', 1, 0)
        with self.assertRaises(ValueError):
            study.report({'1'})
