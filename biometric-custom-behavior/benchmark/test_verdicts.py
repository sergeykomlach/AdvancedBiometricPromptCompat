import io
import unittest
from zipfile import ZipFile

from evidence import four_visits, keyboard, stylus
from handwriting import mobile
from verdicts import Comparison, RiskStudy, combine, roc, touch_attempt


class VerdictTests(unittest.TestCase):
    def test_fourth_visit_is_reserved_and_later_days_do_not_reuse_enrollment(self):
        days = [[i] for i in range(8)]
        sessions = [days, [[], [], [], [99]], days[:3]]
        self.assertEqual([(0, 1, 0), (0, 2, 1), (0, 3, 2), (0, 4, 3), (1, 4, 99)],
                         list(four_visits(sessions, 0)))
        self.assertEqual([(0, 1, 4), (0, 2, 5), (0, 3, 6), (0, 4, 7)],
                         list(four_visits(sessions, 4)))

    def test_external_writers_cannot_enroll_or_overlap_the_local_cohort(self):
        for row in [(10001, 3, [1]), (9999, 4, [1])]:
            with self.assertRaises(ValueError):
                keyboard(None, 'mixed', [], [row])
        with self.assertRaises(ValueError):
            keyboard(None, 'mixed', [(10000, 1, [1])])

    def test_unknown_stylus_release_cannot_run_as_the_separate_sample(self):
        with self.assertRaises(ValueError):
            stylus(None, io.BytesIO(b'other release'), sample=True)

    def test_early_finger_split_retains_the_same_enrollment_and_imitations(self):
        data = io.BytesIO()
        with ZipFile(data, 'w') as archive:
            for i in (6, 7, 15, 16):
                archive.writestr(f'USER1/SIGN_GEN_USER1_USER1_{i}.csv', f'header\n{i},2,3,4,5')
            archive.writestr('USER1/SIGN_FOR_USER1_USER2_19.csv', 'header\n19,2,3,4,5')
        def split(early):
            return [(role, points[0][0]) for _, _, role, points in mobile(data, early=early)]
        self.assertEqual([('ref', 6), ('probe', 7), ('probe', 15), ('imitation', 19)], split(True))
        self.assertEqual([('ref', 6), ('probe', 16), ('imitation', 19)], split(False))

    def test_ink_requires_a_proposed_match_and_low_risk_but_keeps_old_decisions(self):
        risk = RiskStudy(typing=False, imitation=True)
        for old, decision, level in [(True, 'M', 'ELEVATED'), (False, 'R', 'LOW'),
                                     (False, 'M', 'UNCERTAIN'), (False, 'M', 'LOW')]:
            risk.add(0, 'g', old, decision, 0.4, 0.5, level, '0')
        risk.add(0, 'i', False, 'M', 0.2, 1.3, 'UNCERTAIN', '0')
        risk.add(0, 'r', False, 'R', 0.2, 0.3, 'LOW', '0')
        self.assertEqual((4, 3, 2, 1), risk.guarded.counts('g'))
        self.assertEqual(1, risk.control.new['i'])
        self.assertTrue(risk.passes({0}))
        risk.add(0, 'i', False, 'M', 0.2, 1.3, 'LOW', '0')
        self.assertFalse(risk.passes({0}))

    def test_personal_risk_and_equal_weight_control_use_exactly_the_same_trials(self):
        risk = RiskStudy(typing=True, imitation=False)
        risk.add(0, 'g', False, 'R', 0.2, 0.5, 'LOW', '0')
        risk.add(0, 'r', False, 'M', 0.2, 0.5, 'ELEVATED', '1')
        risk.add(0, 'r', False, 'X', 0.0, 0.0)
        self.assertEqual((1, 1, 0, 0), risk.guarded.counts('g'))
        self.assertEqual((1, 1, 1, 0), risk.control.counts('g'))
        self.assertEqual(1, risk.control.new['r'])
        self.assertTrue(risk.passes({0}))
        self.assertEqual(risk.control.invalid, risk.guarded.invalid)
        with self.assertRaises(ValueError):
            risk.add(0, 'r', False, 'R', 0.2, 0.5, 'UNKNOWN', '0')

    def test_touch_backspace_preserves_replacement_timing_and_prompt(self):
        def key(name, value, time):
            return dict(keyType='KeyTypes.' + name, keyText=value,
                        pressTime=str(time), releaseTime=str(time + 20))
        rows = [key('textKey', 'a', 10), key('textKey', 'c', 45), key('backSpace', '', 75),
                key('spaceKey', '', 100), key('textKey', 'b', 135)]
        self.assertEqual([0, 90, 125, 20, 110, 145], touch_attempt('a b', rows))
        self.assertIsNone(touch_attempt('a c', rows))
        self.assertIsNone(touch_attempt('a b', rows[:-1] + [key('textKey', 'b', 31000)]))

    def test_proxy_keeps_each_hold_paired(self):
        row = [100 * i for i in range(10)]
        times = combine([row + [n + 73 for n in row]] * 3)
        self.assertEqual([73] * 30, [b - a for a, b in zip(times, times[30:])])

    def test_ties_are_one_threshold(self):
        self.assertEqual((0.5, 0.5), roc([1, 1], [1, 1]))
        self.assertEqual((0.0, 1.0), roc([3, 4], [1, 2]))
        self.assertEqual((1.0, 0.0), roc([1], [2]))
        self.assertIsNone(roc([], [1]))
        self.assertIsNone(roc([1], []))

    def test_uncertain_is_a_miss_and_invalid_is_not_a_correct_rejection(self):
        study = Comparison()
        study.add(0, 'g', False, 'U', 0.4, 0.5)
        study.add(0, 'g', False, 'M', 0.4, 0.8)
        study.add(0, 'r', False, 'R', 0.2, 0.3)
        study.add(0, 'r', False, 'X', None, None)
        self.assertEqual((2, 2, 1, 1), study.counts('g'))
        self.assertEqual((1, 0, 0, 0), study.counts('r'))
        self.assertTrue(study.passes())

    def test_no_cross_profile_or_attack_type_compensation_even_without_genuine(self):
        for owner, kind in [(1, 'r'), (0, 'i')]:
            study = Comparison()
            study.add(0, 'g', False, 'M', 0.2, 0.8)
            study.add(0, 'r', True, 'R', 0.8, 0.1)
            study.add(owner, kind, False, 'M', 0.2, 0.8)
            self.assertFalse(study.passes())
            self.assertEqual(1, study.worse(kind))

    def test_missing_attack_evidence_cannot_certify_a_profile(self):
        study = Comparison()
        study.add(0, 'g', False, 'M', 0.1, 1.0)
        study.add(0, 'r', False, 'R', 0.1, 0.2)
        self.assertFalse(study.passes({0, 1}))
        study.add(1, 'r', False, 'R', 0.1, 0.2)
        self.assertTrue(study.passes({0, 1}))
        study.add(0, 'i', False, 'R', 0.1, 0.2)
        study.add(1, 'i', False, 'X', None, None)
        self.assertFalse(study.passes({0, 1}))

    def test_regression_after_veto_or_lost_genuine_is_not_a_pass(self):
        study = Comparison()
        study.add(0, 'g', True, 'U', 1, 0.7)
        for _ in range(4):
            study.add(1, 'g', False, 'M', 0, 1)
        study.add(0, 'r', False, 'R', 0, 0)
        study.add(1, 'r', False, 'R', 0, 0)
        self.assertFalse(study.passes())
        with self.assertRaises(ValueError):
            study.add(0, 'g', True, 'M', 1, float('nan'))

    def test_a_changed_attack_cannot_hide_behind_an_equal_count_for_one_owner(self):
        study = Comparison()
        study.add(0, 'g', False, 'M', 0.2, 1.0)
        study.add(0, 'r', True, 'R', 1.0, 0.0)
        study.add(0, 'r', False, 'M', 0.0, 1.0)
        self.assertEqual(0, study.worse('r'))
        self.assertFalse(study.passes())

    def test_explicit_imitation_protocol_fails_without_usable_attacks(self):
        study = Comparison(require_imitations=True)
        study.add(0, 'g', False, 'M', 0.2, 1.0)
        study.add(0, 'r', False, 'R', 0.1, 0.2)
        self.assertFalse(study.passes())
        study.add(0, 'i', False, 'R', 0.1, 0.1)
        self.assertTrue(study.passes())


if __name__ == '__main__':
    unittest.main()
