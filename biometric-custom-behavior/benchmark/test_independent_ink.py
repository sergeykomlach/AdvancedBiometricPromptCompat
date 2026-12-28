import unittest
import io
from contextlib import redirect_stdout

from independent_ink import (agreement, digit, signature, audit, compare, check_reference,
                             genuine_ceiling, paired_subset, svc)
from word_challenge import summarize, sequence_results


class IndependentInkTest(unittest.TestCase):
    def test_longer_challenges_preserve_success_and_count_every_word(self):
        self.assertEqual((-3, -4, 5, -2, -2, -2),
                         sequence_results('-3,-4,5,-2,-2,-2', False, False))
        for malformed in ('3,-4,5', '4,4,5,-2,-2,-2', '0,2,3,-1,-1,-1',
                          '1,2,2,-2,-2,-2', '-3,3,3,-2,-2,-2'):
            with self.assertRaises(ValueError):
                sequence_results(malformed, True, False)

    def test_word_study_keeps_missing_confirmations_and_checks_both_orders(self):
        def evaluate(*rows):
            with redirect_stdout(io.StringIO()):
                return summarize(['enrolled 1 skipped 0 fourth 0', *rows, 'end'], True)

        genuine = '0 1 g 000111010 2,2,2,-2,-2,-2'
        self.assertTrue(evaluate(genuine, '0 1 r 000100000 -1,-1,-1,-1,-1,-1'))
        self.assertFalse(evaluate(genuine, '0 1 r 000100101 -1,-1,-1,2,2,2'))
        self.assertFalse(evaluate(genuine, '0 1 r 000111010 2,2,2,-1,-1,-1'))
        self.assertFalse(evaluate(genuine, '0 1 r 000110000 -3,-4,5,-1,-1,-1'))
        self.assertFalse(evaluate(genuine, '0 1 r 000100000 -1,-1,-1,3,3,3'))
        with self.assertRaises(ValueError):
            evaluate(genuine)
        with self.assertRaises(ValueError):
            evaluate('0 1 r 000101010 2,2,2,-2,-2,-2')
        with self.assertRaises(ValueError):
            evaluate('0 1 r 100000000 -1,-1,-1,-1,-1,-1')

    def test_lifts_keep_elapsed_time_and_button_bit(self):
        rows = b"5\n10 9 50 1\n11 8 60 3\n12 6 70 0\n15 5 80 4\n18 4 95 5\n"
        self.assertEqual([(10, 9, 0, 0), (11, 8, 10, 0), (18, 4, 45, 1)], signature(rows, 1))
        self.assertIsNone(signature(rows.replace(b"70 0", b"58 0"), 1))
        with self.assertRaises(ValueError):
            signature(rows.replace(b"5\n", b"9\n", 1), 1)

    def test_force_is_explicit_and_keeps_the_original_contact_and_clock(self):
        rows = b'3\n1 2 5 1 0 0 1023\n3 5 6 0 0 0 0\n4 7 10 1 0 0 341\n'
        self.assertEqual([(1, 2, 0, 0), (4, 7, 5, 1)], signature(rows, 2))
        self.assertEqual([(1, 2, 0, 0, 1.0), (4, 7, 5, 1, 1 / 3)], signature(rows, 2, pressure=True))
        with self.assertRaises(ValueError):
            signature(rows.replace(b'341', b'1024'), 2, pressure=True)
        with self.assertRaises(ValueError):
            signature(b'1\n3 4 5 1\n', 1, pressure=True)

    def test_tilt_is_from_normal_azimuth_wraps_and_old_format_stays_unchanged(self):
        import math
        raw = b'2\n1 2 0 1 2700 450 1023\n5 8 10 1 1800 900 341\n'
        self.assertEqual(4, len(signature(raw, 2)[0]))
        trace = signature(raw, 2, axes=True)
        self.assertEqual((1, 2, 0, 0, 1.0), trace[0][:5])
        self.assertAlmostEqual(math.pi / 4, trace[0][5])
        self.assertAlmostEqual(-math.pi / 2, trace[0][6])
        self.assertEqual(0, trace[1][5])
        for value in (raw.replace(b'450', b'901'), raw.replace(b'2700', b'3601')):
            with self.assertRaises(ValueError):
                signature(value, 2, axes=True)

    def test_no_invented_air_time_or_pressure(self):
        raw = b' 12  ? "4"\n.COMMENT 4 6 70\n.PEN_DOWN\n1 3\n2 4\n.PEN_UP\n.DT 100\n'
        self.assertEqual((6, 4, 70, [(1, 3, 0, 0), (2, 4, 100, 0)]), digit(raw))
        self.assertIsNone(digit(raw + b'.PEN_DOWN\n5 7\n.PEN_UP\n.DT 100\n'))
        with self.assertRaises(ValueError):
            digit(raw.replace(b'COMMENT 4', b'COMMENT 8'))

    def test_pooled_gain_cannot_mask_a_profile_or_imitation_regression(self):
        # One row per (profile, genuine/random/imitation, baseline, candidate).
        rows = [(0, 'g', False, True), (0, 'r', True, False), (1, 'r', False, True),
                (1, 'f', False, True), (0, 'f', True, False)]
        self.assertEqual((1, 0, 1, 1), compare(rows))
        self.assertFalse(audit(rows))
        self.assertFalse(audit([(0, 'g', True, False)]))
        self.assertFalse(audit([(0, 'g', True, True)]))
        self.assertTrue(audit([(1, 'g', False, True), (1, 'r', False, False)]))
        self.assertFalse(audit([(1, 'g', False, True), (2, 'r', False, False)]))

    def test_one_cutoff_must_respect_each_false_budget_including_ties(self):
        rows = [(0, 'g', 0, 0)] * 3 + [(0, 'r', 1, 0), (0, 'r', 0, 0),
                                        (1, 'r', 0, 0), (1, 'f', 0, 0)]
        self.assertEqual(1, genuine_ceiling(rows, [0.9, 0.8, 0.7, 0.95, 0.75, 0.6, 0.8]))
        self.assertEqual(0, genuine_ceiling(rows, [0.9, 0.8, 0.7, 0.95, 0.9, 0.6, 0.8]))
        self.assertEqual(3, genuine_ceiling(rows[:4], [0.9, 0.8, 0.7, 1.0]))

    def test_bad_reference_slot_cannot_be_replaced_with_a_future_probe(self):
        class Archive:
            def read(self, path):
                time = 4 if path.endswith('S2.TXT') else 6
                return f'2\n0 0 5 1 1 1 1\n1 1 {time} 1 1 1 1\n'.encode()

        first = list(svc(Archive(), 2))[:34]
        self.assertEqual(['ref'] * 4 + ['probe'] * 10 + ['imitation'] * 20, [row[2] for row in first])
        self.assertEqual([True, False, True, True], [bool(row[3]) for row in first[:4]])

    def test_wrong_or_partial_reference_output_cannot_pass(self):
        self.assertEqual([(0.6, 0.0)], check_reference('1 4 0.6 0\n', [(1, 4)]))
        for response in ('', '1 4 nan 0', '1 5 0.7 0', '1 4 0.3 1\n1 4 0.3 1', '1 4 1.1 0'):
            with self.assertRaises(ValueError):
                check_reference(response, [(1, 4)])

    def test_agreement_keeps_previous_matches_and_needs_two_votes_on_the_same_attempt(self):
        rows = [(4, 'g', False, v) for v in (True, False, False, False)]
        scores = [(0.0, 0.0), (0.85, 0.0), (0.74, 1.0), (0.75, 1.0)]
        self.assertEqual([True, False, False, True], [r[3] for r in agreement(rows, scores)])

    def test_fourth_sample_is_excluded_and_random_writer_wraps(self):
        captures = [(i,) for i in (1, 3, 5, 5)]
        statuses = {(0, 5): ('profile', False), (0, 1): ('profile', True)}
        attempts = [(1, 'r', 1, 1), (0, 'r', 0, 0), (2, 'g', 1, 1), (3, 'f', 0, 0)]
        trials = {key: attempts for key in statuses}
        self.assertEqual({(0, 5): attempts[1:]}, paired_subset(captures, statuses, trials))


if __name__ == '__main__':
    unittest.main()
