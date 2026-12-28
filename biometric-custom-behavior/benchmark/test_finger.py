import io
import unittest
from zipfile import ZipFile

from finger import FingerStudy, finger_letters, mobile_visit


class FingerStudyTest(unittest.TestCase):
    def test_an_imitation_blocked_by_motion_is_counted_only_in_the_unguarded_arm(self):
        study = FingerStudy('held')
        study.add(1, 'g', False, 'M', 1.0, 0.19, 'LOW', '1')
        study.add(1, 'g', False, 'R', 1.0, 0.36, 'UNCERTAIN', '0')
        study.add(1, 'r', False, 'R', -1.0, -1.0, 'UNCERTAIN', '0')
        study.add(1, 'i', False, 'R', 0.0, 0.20, 'ELEVATED', '1')
        self.assertTrue(study.passes({1}))
        self.assertFalse(study.unguarded.passes({1}))
        self.assertEqual((2, 2, 0, 0), study.first.counts('g'))
        self.assertEqual((2, 2, 1, 0), study.counts('g'))
        study.add(1, 'i', False, 'M', 1.0, 0.15, 'LOW', '1')
        self.assertFalse(study.passes({1}))

    def test_no_credit_for_missing_sensors_or_an_omitted_control_match(self):
        study = FingerStudy('mmg')
        with self.assertRaises(ValueError):
            study.add(1, 'g', False, 'M', -1.0, -1.0, 'LOW', '0')
        with self.assertRaises(ValueError):
            study.add(1, 'r', True, 'R', 0.0, 0.42, 'UNCERTAIN', '0')

    def test_second_visit_never_supplies_final_probes_or_first_references(self):
        for dev in (False, True):
            split = [mobile_visit(i, False, dev) for i in range(1, 46)]
            self.assertEqual(['ref'] * 6 + [None] * 9 + ['later'] * 3, split[:18])
            self.assertEqual((['probe'] * 12 + [None] * 15 if dev else
                              [None] * 12 + ['probe'] * 15), split[18:])
            self.assertEqual('imitation', mobile_visit(1, True, dev))
        self.assertIsNone(mobile_visit(11, True, True))
        self.assertEqual('imitation', mobile_visit(20, True, False))

    def test_mmg_uses_only_fingers_and_keeps_clock_failures_in_their_original_slots(self):
        data = io.BytesIO()
        with ZipFile(data, 'w') as archive:
            for tool, order in [('finger', 1), ('finger', 7), ('stylus', 8)]:
                name = f'05-{tool}-MEDIUM/05-{tool}-medium-D-{order:02}.xml'
                start = 102 if order == 1 else 100
                archive.writestr(name,
                    f'<Gesture Name="D~{order:02}" Subject="05" InputType="{tool}" Speed="MEDIUM" NumPts="2">'
                    f'<Stroke index="1"><Point X="1" Y="2" T="{start}" Pressure="128"/>'
                    '<Point X="2" Y="3" T="101" Pressure="128"/></Stroke></Gesture>')
        with ZipFile(data) as archive:
            rows = list(finger_letters(archive))
        self.assertEqual(['ref', 'probe'], [r[2] for r in rows])
        self.assertEqual([], rows[0][-1])
        self.assertEqual([(1, 2, 0, 0), (2, 3, 1, 0)], rows[1][-1])


if __name__ == '__main__':
    unittest.main()
