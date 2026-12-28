import io
import unittest
from zipfile import ZipFile

from handwriting import mobile_records
from finger_sequence import SequenceStudy


class FingerSeriesTest(unittest.TestCase):
    def test_forgery_pair_requires_one_target_actor_and_visit(self):
        data = io.BytesIO()
        with ZipFile(data, 'w') as archive:
            for actor, n in [(4, 9), (4, 10), (4, 11), (5, 12)]:
                archive.writestr(f'USER2/SIGN_FOR_USER2_USER{actor}_{n}.csv', b'header\n1,2,3,4,5')
        rows = list(mobile_records(data, lambda *_: 'imitation', group_imitations=True))
        self.assertEqual([9, 9, 10, 12], [row[1] for row in rows])
        self.assertEqual([0] * 4, [r[1] for r in mobile_records(data, lambda *_: 'imitation')])

    def test_disjoint_success_does_not_hide_shifted_attack_or_missing_coverage(self):
        study = SequenceStudy()
        for group in ('single', 'pair', 'shift'):
            study.add('a', 'g' + group, False, 'M', 0, 0)
            study.add('a', 'r' + group, False, 'R', 0, 0)
            study.add('a', 'i' + group, False, 'R', 0, 0)
        self.assertTrue(study.passes({'a'}))
        self.assertFalse(study.passes({'a', 'b'}))
        study.add('a', 'ishift', False, 'M', 0, 0)
        self.assertFalse(study.passes({'a'}))

    def test_one_false_acceptance_in_a_single_reading_blocks_the_whole_study(self):
        study = SequenceStudy(imitations=False)
        for group in ('single', 'pair', 'shift'):
            study.add('a', 'g' + group, False, 'M', 0, 0)
            study.add('a', 'r' + group, False, 'R', 0, 0)
        self.assertTrue(study.passes({'a'}))
        study.add('a', 'rsingle', False, 'M', 0, 0)
        self.assertFalse(study.passes({'a'}))

    def test_baseline_cannot_lose_an_early_success(self):
        with self.assertRaises(ValueError):
            SequenceStudy().add('a', 'gpair', True, 'R', 0, 0)


if __name__ == '__main__':
    unittest.main()
