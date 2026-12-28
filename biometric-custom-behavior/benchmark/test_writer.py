from contextlib import redirect_stdout
import io
import unittest
from unittest.mock import patch

import numpy as np

from writer_data import split_words, segments, check_split
from writer_study import WIDTH, OUTPUT, calibrate, continuous, distances, evaluate, evaluate_external, fit


class WriterDataTest(unittest.TestCase):
    def test_disjoint_content_keeps_first_occurrence_and_order(self):
        records = [(str(i), i) for i in range(62)]
        refs, tests = split_words(records[:36] + [('0', 100)] + records[36:])
        self.assertEqual(list(range(36)), refs)
        self.assertEqual(list(range(36, 60)), tests)
        self.assertIsNone(split_words(records[:59]))

    def test_training_and_validation_must_not_include_evaluation_writers(self):
        check_split({0, 1}, {2}, {3, 4})
        for groups in [({1}, {1}, {3}), ({1}, {2}, {1}), ({1}, {2}, {2}), (set(), {2}, {3})]:
            with self.assertRaises(ValueError):
                check_split(*groups)

    def test_larger_enrollment_pool_reserves_its_own_disjoint_test_suffix(self):
        records = [(str(i), i) for i in range(108)]
        refs, attempts = split_words(records, 60)
        self.assertEqual(list(range(60)), refs)
        self.assertEqual(list(range(60, 108)), attempts)
        self.assertIsNone(split_words(records[:83], 60))
        with self.assertRaises(ValueError):
            split_words(records, 37)

    def test_plucoll_never_uses_the_same_prompt_for_enrollment_and_probe(self):
        groups = {i: [('ref', (0, i)), ('later', (1, i)), ('later', (2, i)),
                      ('probe', (3, i)), ('probe', (4, i))] for i in range(60)}
        refs, attempts = continuous(groups)
        self.assertEqual([(i // 12, i) for i in range(36)], refs)
        self.assertEqual([(day, i) for day in (3, 4) for i in range(36, 60)], attempts)
        groups[0].pop(0)
        with self.assertRaises(ValueError):
            continuous(groups)

    def test_multiday_split_and_training_never_consume_test_features(self):
        with self.assertRaises(ValueError):
            fit([(0, 'probe', np.zeros(248))])
        labels = [(owner, role, np.zeros(248)) for owner in range(2)
                  for role in ['ref'] * 3 + ['probe'] * 2]
        with self.assertRaises(ValueError):
            calibrate(labels, np.zeros(WIDTH), np.zeros((WIDTH, OUTPUT)))
        with self.assertRaises(ValueError):
            list(distances(labels[:-1], np.zeros((9, OUTPUT))))

    def test_one_new_random_match_fails_even_when_more_genuine_matches_recover(self):
        rows = [(owner, role, np.zeros(248)) for owner in range(2)
                for role in ['ref'] * 3 + ['probe'] * 2]
        vectors = np.zeros((len(rows), OUTPUT))
        decisions = ['0 0 false true', '0 1 false false', '1 0 false false', '1 1 false true']

        def run(expected):
            with patch('writer_study.pipe', return_value=expected), redirect_stdout(io.StringIO()):
                return evaluate(None, rows, vectors)

        self.assertTrue(run(decisions))
        self.assertFalse(run(decisions[:1] + ['0 1 false true'] + decisions[2:]))
        with self.assertRaises(ValueError):
            run(decisions[:-1])
        with self.assertRaises(ValueError):
            run(['0 0 true false'] + decisions[1:])
        with self.assertRaises(ValueError):
            run([decisions[1], decisions[0]] + decisions[2:])

    def test_no_enrollment_is_not_a_zero_error_result(self):
        series = [[(str(i), i) for i in range(108)]]
        with patch('writer_study.external', return_value={1000: series}), \
                patch('writer_study.windows', return_value=[(0, 'probe', np.zeros(248))]), \
                patch('writer_study.infer') as infer, redirect_stdout(io.StringIO()):
            self.assertFalse(evaluate_external(None, None, None))
            infer.assert_not_called()

    def test_unenrolled_actor_still_counts_in_the_false_accept_budget(self):
        rows = [(owner, role, np.zeros(248)) for owner in range(2)
                for role in ['ref'] * (3 if owner == 0 else 0) + ['probe'] * 2]
        vectors = np.zeros((len(rows), OUTPUT))
        with patch('writer_study.pipe', return_value=['0 0 false true', '0 1 false true']), \
                redirect_stdout(io.StringIO()):
            self.assertFalse(evaluate(None, rows, vectors))

    def test_two_rejected_windows_cannot_cancel_each_others_errors(self):
        rows = [(0, role, np.zeros(248)) for role in ['ref'] * 3 + ['probe'] * 2]
        vectors = np.zeros((5, OUTPUT))
        vectors[3:, 0] = [-2., 2.]
        self.assertEqual([(0, 0, 0.)], list(distances(rows, vectors)))
        self.assertEqual([(0, 0, 2.)], list(distances(rows, vectors, independent=True)))

    def test_empty_air_markers_do_not_shift_text_segmentation(self):
        source = b'.PEN_DOWN\n10 12\n.PEN_UP\n.PEN_DOWN\n20 25\n.PEN_UP\n0 0\n'
        index = (b'.SEGMENT WORD 0:1 ? "partial"\n.SEGMENT WORD 0,2 ? "split"\n'
                 b'.SEGMENT WORD 1 ? "Next"\n')
        self.assertEqual([('next', [(20., 25., 0, 0)])], list(segments(index, source, 1., text=True)))

    def test_leading_air_is_not_ink_and_repeated_streams_fail(self):
        source = b'.PEN_UP\n0 0\n.PEN_DOWN\n12 14\n.PEN_UP\n0 0\n'
        index = b'.SEGMENT WORD 0-2 OK "A"\n'
        self.assertEqual([('a', [(12., 14., 0, 0)])], list(segments(index, source, 1.0)))
        with self.assertRaises(ValueError):
            list(segments(index + index, source, 1.0))

    def test_timed_air_and_boundaries(self):
        source = b'.PEN_DOWN\n10 20\n20 40\n.PEN_UP\n70 70\n80 80\n.PEN_DOWN\n30 50\n'
        self.assertEqual([('pen', [(1., 2., 0, 0), (2., 4., 10, 0), (3., 5., 40, 1)])],
                         list(segments(b'.SEGMENT WORD 0-2 ? "Pen"\n', source, 0.1)))
        with self.assertRaises(ValueError):
            list(segments(b'.SEGMENT WORD 0-9 ? "Pen"\n', source, 0.1))


if __name__ == '__main__':
    unittest.main()
