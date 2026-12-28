import unittest

from finger_distinctiveness import DistinctivenessStudy
from finger_sequence import evaluate


class PopulationTest(unittest.TestCase):
    def test_export_is_explicit_and_limited_to_the_reference_domains(self):
        with self.assertRaises(ValueError):
            evaluate(None, None, 'digits-fixed', export_reference=True)
        with self.assertRaises(ValueError):
            evaluate(None, None, 'mobisig', population=True, export_reference=True)

    def test_uncommon_only_extends_when_both_triples_are_uncommon(self):
        study = DistinctivenessStudy(fixed=True, population=True)
        for status in ('TYPICAL', 'BORDERLINE', 'UNCOMMON', 'INSUFFICIENT_DATA'):
            study.enroll(status, status + '/UNCOMMON')
            study.add(status, 'gsingle', False, 'M', 0, 0)
            study.add(status, 'rshift', False, 'M', 0, 0)
        self.assertEqual((4, 4, 3), study.held['single'].counts('g')[:3])
        self.assertEqual((4, 0, 1), study.held['shift'].counts('r')[:3])
        self.assertEqual(1, study.held['shift'].worse('r'))

    def test_profile_types_cannot_be_mixed(self):
        study = DistinctivenessStudy(fixed=False, population=True)
        with self.assertRaises(ValueError):
            study.enroll('1', 'SEPARATED_IN_SAMPLE')
        with self.assertRaises(ValueError):
            DistinctivenessStudy(fixed=False).enroll('1', 'UNCOMMON')
        with self.assertRaises(ValueError):
            evaluate(None, None, 'digits', population=True, distinctiveness=True)
        study.enroll('1', 'INSUFFICIENT_DATA')
        with self.assertRaises(ValueError):
            study.add('1', 'g', False, 'M', 0, 0)
