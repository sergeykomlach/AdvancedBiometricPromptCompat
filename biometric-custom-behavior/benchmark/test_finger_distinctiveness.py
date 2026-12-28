import unittest

from finger_distinctiveness import DistinctivenessStudy


class DistinctivenessTest(unittest.TestCase):
    def test_held_out_and_all_writers_have_separate_gates(self):
        s = DistinctivenessStudy(fixed=False)
        s.enroll('1', 'OVERLAP')
        s.enroll('2', 'SEPARATED_IN_SAMPLE')
        for owner in ('1', '2'):
            s.add(owner, 'g', False, 'R' if owner == '1' else 'M', 0, 0)
            s.add(owner, 'r', False, 'R', 0, 0)
        self.assertTrue(s.passes({'1', '2'}))
        s.add('2', 'c', False, 'M', 0, 0)
        self.assertEqual((2, 0, 0), s.held['style'].counts('r')[:3])
        self.assertEqual((3, 0, 1), s.all_writers['style'].counts('r')[:3])
        self.assertFalse(s.passes({'1', '2'}))

    def test_shifted_imitation_blocks_even_without_genuine_attempts(self):
        s = DistinctivenessStudy(fixed=True, imitations=True)
        s.enroll('1', 'SEPARATED_IN_SAMPLE/SEPARATED_IN_SAMPLE')
        s.enroll('2', 'SEPARATED_IN_SAMPLE/NONE')
        with self.assertRaises(ValueError):
            s.add('2', 'gsingle', False, 'M', 0, 0)
        for group in ('single', 'pair', 'shift'):
            s.add('1', 'g' + group, False, 'M', 0, 0)
            for owner in ('1', '2'):
                s.add(owner, 'r' + group, False, 'R', 0, 0)
                s.add(owner, 'i' + group, False, 'R', 0, 0)
        self.assertTrue(s.passes({'1', '2'}))
        s.add('1', 'ishift', False, 'M', 0, 0)
        self.assertEqual(1, s.held['shift'].worse('i'))
        self.assertFalse(s.passes({'1', '2'}))

    def test_both_triples_must_be_separated_to_extend_an_existing_mark(self):
        s = DistinctivenessStudy(fixed=True)
        for status in ('NEAR_MATCH', 'OVERLAP', 'INSUFFICIENT_DATA', 'SEPARATED_IN_SAMPLE'):
            s.enroll(status, status + '/SEPARATED_IN_SAMPLE')
            s.add(status, 'gsingle', False, 'M', 0, 0)
            s.add(status, 'rsingle', False, 'M', 0, 0)
            s.add(status, 'csingle', True, 'M', 0, 0)
        self.assertEqual((4, 4, 3), s.held['single'].counts('g')[:3])
        self.assertEqual((4, 0, 1), s.held['single'].counts('r')[:3])
        self.assertEqual((8, 4, 5), s.all_writers['single'].counts('r')[:3])
        self.assertEqual((8, 4, 8), s.candidate_only['single'].counts('r')[:3])

    def test_no_recovery_without_separation_and_no_dropped_success(self):
        s = DistinctivenessStudy(fixed=False)
        s.enroll('1', 'INSUFFICIENT_DATA')
        with self.assertRaises(ValueError):
            s.add('1', 'g', False, 'M', 0, 0)
        with self.assertRaises(ValueError):
            s.add('1', 'r', True, 'R', 0, 0)
        with self.assertRaises(ValueError):
            s.enroll('1', 'OVERLAP')
        with self.assertRaises(ValueError):
            s.enroll('3', 'UNKNOWN')
        s.add('1', 'r', False, 'X', 0, 0)
        s.add('1', 'c', False, 'R', 0, 0)
        self.assertFalse(s.passes({'1'}))
        self.assertEqual(1, s.held['style'].invalid['r'])
