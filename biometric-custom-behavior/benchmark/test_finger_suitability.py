import json
import unittest

from finger_suitability import SuitabilityStudy, digit_records
from finger_sequence import SequenceStudy, evaluate


class SuitabilityTest(unittest.TestCase):
    def test_reselection_exposes_losses_and_new_attacks_even_when_totals_tie(self):
        study = SequenceStudy(imitations=False, reselect=True)
        study.enroll('a', 'RESELECTED')
        study.enroll('b', 'ORIGINAL')
        for kind in ('g', 'r'):
            study.add('a', kind + 'single', True, 'R', 0, 0)
            study.add('a', kind + 'single', False, 'M', 0, 0)
        single = study.groups['single']
        self.assertEqual((2, 1, 1), single.counts('r')[:3])
        self.assertEqual(1, single.lost)
        self.assertEqual(1, single.new['r'])
        with self.assertRaises(ValueError):
            study.add('b', 'rshift', False, 'M', 0, 0)
        with self.assertRaises(ValueError):
            evaluate(None, None, 'digits', reselect=True)

    def test_digit_protocol_separates_authors_and_never_invents_contact_size(self):
        class Archive:
            def namelist(self):
                for writer in range(1, 21):
                    folder = f'user_{writer}'
                    if writer >= 17:
                        folder += '_device_2' if writer == 20 else '_device_1'
                    for digit in range(10):
                        for n in range(200):
                            yield f'raw/{folder}/{digit}/{n}.json'
                yield 'raw/user_17_device_2/0/0.json'
                yield 'raw/user_20_Thump/0/0.json'

            def read(self, path):
                _, folder, digit, file = path.split('/')
                if folder in ('user_17_device_2', 'user_20_Thump'):
                    raise AssertionError('Unexpected alternate input')
                point = dict(x=int(file[:-5]), y=30, force=0.52, time=420)
                return json.dumps(dict(canvas=dict(width=256, height=256), digit=digit, segments=[[point]]))

        rows = list(digit_records(Archive(), fixed=True))
        self.assertEqual(4200, len(rows))
        self.assertEqual((1, 0, 'ref', [(5, 30, 0, 0, .52)]), rows[5])
        self.assertEqual((1, 0, 'probe', [(185, 30, 0, 0, .52)]), rows[6])
        self.assertEqual((20, 9, 'probe', [(199, 30, 0, 0, .52)]), rows[-1])

    def test_shifted_starts_missing_denominators_and_impostors_are_separate(self):
        study = SuitabilityStudy()
        study.enroll('a', 'REPEATABLE')
        study.add('a', 'gshift', False, 'X', 0, 0)
        study.add('a', 'rshift', True, 'M', 0, 0)
        self.assertEqual(1, study.by_profile['a', 'shift']['g_invalid'])
        self.assertEqual(0, study.by_profile['a', 'shift']['g_trials'])
        self.assertEqual((1, 1, 1), study.groups['shift'].counts('r')[:3])
        self.assertEqual((0, 0, 0), study.groups['pair'].counts('r')[:3])
        with self.assertRaises(ValueError):
            study.report({'a', 'b'})

    def test_excluding_an_unstable_owner_cannot_count_as_recovery(self):
        study = SuitabilityStudy(fixed=False)
        study.enroll('a', 'REPEATABLE')
        study.enroll('b', 'UNSTABLE')
        for owner in ['a', 'b']:
            study.add(owner, 'r', False, 'R', 0, 0)
        study.add('a', 'g', True, 'M', 0, 0)
        study.add('b', 'g', False, 'R', 0, 0)
        study.add('b', 'g', True, 'M', 0, 0)
        self.assertEqual((3, 1, 2), study.groups['style'].counts('g')[:3])
        self.assertEqual((1, 0, 0), study.retained['style'].counts('g')[:3])
        self.assertFalse(study.passes({'a', 'b'}))

    def test_only_fail_closed_routing_is_permitted_and_attacks_remain_visible(self):
        study = SuitabilityStudy()
        study.enroll('a', 'INSUFFICIENT_DATA')
        study.add('a', 'rpair', True, 'M', 0, 0)
        study.add('a', 'ipair', True, 'M', 0, 0)
        self.assertEqual((1, 1, 0), study.groups['pair'].counts('i')[:3])
        self.assertEqual((1, 1, 0), study.groups['pair'].counts('r')[:3])
        with self.assertRaises(ValueError):
            study.add('a', 'rpair', False, 'M', 0, 0)
        with self.assertRaises(ValueError):
            study.enroll('a', 'REPEATABLE')
        with self.assertRaises(ValueError):
            study.enroll('b', 'UNKNOWN')
