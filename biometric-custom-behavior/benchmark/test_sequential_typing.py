import io
import unittest

from sequential_typing import keyboard_blocks, mit_rows, tappy_pair, tappy_rows


class SequentialStudyTest(unittest.TestCase):
    def test_filters_controls_and_preserves_overlapping_releases(self):
        source = ['Shift_L,0.10,9.90,9.80', 'space,0.05,10.15,10.10', 'x,0.22,10.22,10.00']
        source += [f'x,0.06,{i + .06},{i}' for i in range(11, 59)]
        source += ['BackSpace,0.04,59.04,59', 'x,0.05,60.05,60']
        [block] = list(keyboard_blocks(source))
        self.assertEqual(100, len(block))
        self.assertEqual([0, 100, 1000], block[:3])
        self.assertEqual([220, 150, 1060], block[50:53])
        self.assertEqual(48060, block[-1])

    def test_zero_duration_after_rounding_is_not_silently_dropped(self):
        rows = ['x,0.0001,0.0001,0'] + [f'x,0.1,{i + .1},{i}' for i in range(1, 100)]
        first, second = keyboard_blocks(rows)
        self.assertEqual(first[0], first[50])
        self.assertEqual(100, second[50])

    def test_tappy_keeps_each_duration_with_its_own_release(self):
        down, up = tappy_pair([b"", b"", b"00:01:01.125", b"", b"250.0"])
        self.assertEqual((60.875, 61.125), (down, up))
        with self.assertRaises(ValueError):
            tappy_pair([b"", b"", b"10:61:11.000", b"", b"80.0"])
        with self.assertRaises(ValueError):
            list(tappy_rows(io.BytesIO(b"untrusted")))

    def test_rejects_unexpected_archives_and_invalid_timing_columns(self):
        with self.assertRaises(ValueError):
            list(mit_rows(io.BytesIO(b"untrusted")))
        for row in ('x,0.1,1,2', 'x,nan,1,0', 'x,0.1,inf,0'):
            with self.assertRaises(ValueError):
                list(keyboard_blocks([row]))


if __name__ == "__main__":
    unittest.main()
