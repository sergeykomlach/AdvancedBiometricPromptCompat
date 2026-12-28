import io
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from handwriting import (words, mobile_points, prompt_split, comparison_prompts, fixed_prompts,
                         extra_available, additional_references, plucoll)


class HandwritingTest(unittest.TestCase):
    def test_missing_first_set_preserves_both_days_and_all_probe_positions(self):
        members = [SimpleNamespace(name=f'plucoll/a/set{i}.dat', size=1, isfile=lambda: True)
                   for i in (2, 3, 4, 5, 6)]
        with patch('handwriting.tarfile.open') as source, patch('handwriting.words') as parser:
            source.return_value.__enter__.return_value.__iter__.return_value = members
            parser.side_effect = [(day, {i: [i] for i in range(210)}) for day in (1, 3, 3, 6, 6)]
            rows = list(plucoll('unused', study='additional', sessions=True))
        self.assertEqual(1050, len(rows))
        self.assertEqual(['ref', 'later', 'later', 'probe', 'probe'], [r[2] for r in rows[::210]])
        self.assertEqual([(0, 209, 'probe', [209])] * 2, rows[839::210])

    def test_additional_writers_require_two_earlier_days_and_a_missing_original_reference(self):
        def refs(days):
            return additional_references({index: (day, []) for index, day in days.items()})
        self.assertEqual([1, 3, 4], refs({1: 2, 3: 5, 4: 5, 5: 7, 6: 7}))
        self.assertEqual([1, 2, 4], refs({1: 2, 2: 2, 4: 5, 6: 7}))
        for dates in ({1: 2, 2: 2, 3: 5, 4: 5, 5: 7}, {1: 2, 3: 5, 5: 7, 6: 8},
                      {1: 2, 2: 2, 4: 2, 5: 7}, {1: 2, 3: 5, 4: 5, 5: 5}, {1: 5, 3: 2, 4: 2, 6: 8}):
            self.assertEqual([], refs(dates))

    def test_fixed_study_keeps_previous_words_and_reserves_all_other_prompts(self):
        vocabulary = list(range(210))
        original = list(range(0, 210, 21)) + list(range(190, 210, 2)) + list(range(191, 210, 2))
        self.assertEqual(original, fixed_prompts(vocabulary, 'fixed-development'))
        self.assertEqual(sorted(set(vocabulary) - set(original)), fixed_prompts(vocabulary, 'fixed'))

    def test_an_extra_word_must_precede_every_probe_and_not_predate_the_third_set(self):
        sessions = {4: (5, []), 5: (7, []), 6: (6, [])}
        self.assertTrue(extra_available(sessions, 5, [5, 6]))
        for day in (4, 6, 7, 8):
            self.assertFalse(extra_available({**sessions, 4: (day, [])}, 5, [5, 6]))
        self.assertFalse(extra_available({5: (6, [])}, 5, [5]))

    def test_comparison_keeps_original_order_and_reserves_ten_unseen_fixed_words(self):
        vocabulary = list(range(210))
        for n in (1, 2, 3, 5, 6):
            first = prompt_split(vocabulary, n, False)
            reserved = prompt_split(vocabulary, n, True)
            fixed, continuous = comparison_prompts(vocabulary, n)
            self.assertEqual(first[:10] + reserved[:10] + list(range(191, 210, 2)), fixed)
            self.assertEqual(first[10:] + (reserved[10:] if n > 3 else []), continuous)
            self.assertEqual(len(set(fixed + continuous)), len(fixed + continuous))

    def test_reserved_prompts_never_appear_in_initial_trials_or_continuous_enrollment(self):
        vocabulary = list(range(210))
        original = [prompt_split(vocabulary, n, False) for n in (1, 2, 3, 5, 6)]
        reserved = [prompt_split(vocabulary, n, True) for n in (1, 2, 3, 5, 6)]
        for population, count in ((original, 132), (reserved, 84)):
            self.assertEqual(list(range(0, 210, 21)) if count == 132 else list(range(190, 210, 2)),
                             population[0][:10])
            self.assertTrue(all(row[:10] == population[0][:10] for row in population))
            self.assertEqual(count, len({word for row in population for word in row[10:]}))
        self.assertTrue(set().union(*original).isdisjoint(set().union(*reserved[3:])))

    def test_air_samples_consume_time_without_adding_ink(self):
        rows = io.BytesIO(b""".POINTS_PER_SECOND 100
.DATE 07 14 94
.SEGMENT WORD 0-2 OK "one"
.PEN_DOWN
 100 5
 200 8
.PEN_UP
 300 5
 400 7
.PEN_DOWN
 500 6
.SEGMENT WORD 3-3 BAD "two"
.PEN_DOWN
 200 7
""")
        day, samples = words(rows)
        self.assertEqual(1994, day.year)
        self.assertEqual([(10., .5, 0, 0), (20., .8, 10, 0), (50., .6, 40, 1)], samples[b'one'])
        self.assertEqual([(20., .7, 0, 0)], samples[b'two'])

    def test_mobile_gap_is_strict_and_clock_is_relative(self):
        points = mobile_points([b'1,2,400,1,0.1', b'2,2,500,1,0.1', b'2,3,601,1,0.2'])
        self.assertEqual([0, 100, 201], [p[2] for p in points])
        self.assertEqual([0, 0, 1], [p[3] for p in points])
        with self.assertRaises(ValueError):
            mobile_points([b'1,2,400,1,0.1', b'1,2,399,1,0.1'])


if __name__ == "__main__":
    unittest.main()
