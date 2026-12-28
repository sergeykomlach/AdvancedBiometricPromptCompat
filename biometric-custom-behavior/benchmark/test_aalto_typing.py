import io
import os
from pathlib import Path
import unittest

import numpy as np

from aalto_typing import (HEADER, _scores, active_window, candidates, decisions, fragments,
                          segmented_vectors, sentence_windows, training_pairs)
from siamese_typing import channels, pair_channels, read_study, train_encoder


def pairs(n, delay=0):
    down = np.arange(n) * 130 + np.arange(n) % 5
    return np.column_stack((down, down + 70 + np.arange(n) % 11)) + delay


def recording(text=b"ignored"):
    return io.BytesIO(HEADER + b"\n" + b"".join(
        b"7\t%d\t%s\t%s\t0\t%d\t%d\tX\t88\n" % (s, text, text, d, u)
        for s in range(12) for d, u in pairs(30, s * 5000)))


class PauseTest(unittest.TestCase):
    def test_active_time_budget_is_bounded_even_across_short_runs(self):
        p = pairs(50)
        p[25:] += p[24, 1] + 29999 - p[25, 0]
        self.assertGreater(p[-1, 1], 30000)
        self.assertTrue(active_window(p))
        p[25:] += 1
        self.assertFalse(active_window(p))
        # Two short pauses must not enable an indefinitely long window.
        p = pairs(50)
        p[10:] += 27000
        p[30:] += 27000
        self.assertFalse(active_window(p))
        p = pairs(50)
        p[-1, 1] = 30000
        self.assertFalse(active_window(p))

    def test_boundary_uses_last_release_including_overlaps(self):
        p = pairs(50)
        p[23, 1] = p[24, 1] + 80
        p[25:] += p[23, 1] + 1499 - p[25, 0]
        self.assertEqual([(0, 50)], fragments(p))
        p[25:] += 1
        self.assertEqual([(0, 25), (25, 50)], fragments(p))

    def test_no_cross_pause_transition_or_padding(self):
        p = pairs(50)
        p[20:] += 5000
        # An encoder returning its input mean makes the expected weights explicit.
        actual = segmented_vectors(p[None], lambda x: x.mean(1))
        raw = channels(p.T.reshape(1, -1))
        expected = np.delete(raw, 19, axis=1).mean(1)
        np.testing.assert_allclose(actual, expected, atol=1e-6)

    def test_reject_malformed_input_and_never_rescue_a_silent_probe(self):
        p = pairs(50)
        p[5, 1] = p[5, 0]
        self.assertRaises(ValueError, fragments, p)
        p = pairs(50) + np.arange(50)[:, None] * 3000
        self.assertFalse(np.isfinite(segmented_vectors(p[None], lambda x: x.mean(1))).any())


class AaltoTest(unittest.TestCase):
    def test_only_timings_leave_the_reader(self):
        a = sentence_windows(recording(), b"7")
        b = sentence_windows(recording(b"different"), b"7")
        self.assertEqual((12, 25, 2), a.shape)
        np.testing.assert_array_equal(a, b)
        np.testing.assert_array_equal(a[:, 0, 0], 0)
        np.testing.assert_array_equal(a[0], pairs(25))

    def test_bad_writer_and_short_sections_cannot_form_a_positive(self):
        self.assertRaises(ValueError, sentence_windows, recording(), b"8")
        self.assertRaises(ValueError, sentence_windows, io.BytesIO(b"wrong\n"), b"7")
        self.assertIsNone(sentence_windows(io.BytesIO(HEADER + b"\n"), b"7"))

    def test_reader_never_joins_short_runs_or_skips_damage_in_a_section(self):
        rows = recording().getvalue().splitlines(keepends=True)
        # In the first sentence both sides of the gap have fewer than 25 keys.
        for i in range(16, 31):
            fields = rows[i].split(b"\t")
            for column in (5, 6):
                fields[column] = str(int(fields[column]) + 5000).encode()
            rows[i] = b"\t".join(fields)
        self.assertIsNone(sentence_windows(io.BytesIO(b"".join(rows)), b"7"))
        # A malformed row after the first 25 presses invalidates the whole section.
        rows = recording().getvalue().splitlines(keepends=True)
        rows[30] = b"7\t0\tbroken\n"
        self.assertIsNone(sentence_windows(io.BytesIO(b"".join(rows)), b"7"))

    def test_no_shared_sentence_between_views(self):
        visits = training_pairs(3)
        self.assertEqual(3, len(visits))
        indices = [i for a, b in visits for group in (a, b) for i in group]
        self.assertEqual(list(range(36)), sorted(indices))
        for writer, (left, right) in enumerate(visits):
            self.assertEqual({writer}, {i // 12 for i in [*left, *right]})

    def test_subsampled_training_accepts_variable_length_evaluation(self):
        x = np.stack([pairs(25) for _ in range(36)])
        x[:, :, 1] += np.arange(36)[:, None]
        encode = train_encoder(pair_channels(x), training_pairs(3), steps=2, batch_writers=2)
        for length in (5, 25, 50):
            result = encode(pair_channels(pairs(length)[None]))
            self.assertEqual((1, 32), result.shape)
            self.assertTrue(np.isfinite(result).all())

    def test_combined_cannot_recover_a_distant_or_unscorable_probe(self):
        refs = np.arange(12)[None]
        probes = np.arange(12, 36).reshape(4, 6)
        z = np.ones((36, 2))
        z[30:] = np.nan
        original = np.array([[3.9, 4., 8., 5.]])
        distances = _scores(original, z, z, refs, probes)["combined"]
        np.testing.assert_array_equal(decisions("combined", distances, .01, original),
                                      [[True, True, False, False]])
        z[6:12, 0] = -1.
        distances = _scores(original, z, z, refs, probes)["combined"]
        np.testing.assert_array_equal(decisions("combined", distances, .01, original),
                                      [[True, False, False, False]])

    def test_split_veto_preserves_existing_matches_and_rejects_inconsistent_halves(self):
        refs = np.arange(12)[None]
        probes = np.arange(12, 36).reshape(4, 6)
        z = np.ones((36, 2))
        z[12:15] = z[18:21] = [2., 0.]
        z[15:18] = z[21:24] = [0., 2.]
        z[-1] = np.nan
        original = np.array([[3., 5., 5., 5.]])
        scores = _scores(original, z, z, refs, probes)
        self.assertTrue((scores["split"] >= scores["combined"]).all())
        np.testing.assert_array_equal(decisions("combined", scores["combined"], .01, original),
                                      [[True, True, True, False]])
        np.testing.assert_array_equal(decisions("split", scores["split"], .01, original),
                                      [[True, False, True, False]])

    def test_neural_match_alone_cannot_override_both_monitors(self):
        original = np.array([[3., 5., 5., 5.]])
        sequential = np.array([[False, False, True, True]])
        scores = {"combined": np.array([[2., 0., 0., 0.5]])}
        result = candidates(original, sequential, scores, {"combined": .5})
        np.testing.assert_array_equal(result["union"], [[True, False, True, True]])
        np.testing.assert_array_equal(result["confirmed"], [[True, False, True, False]])

    def test_kotlin_scores_reproduce_both_genuine_and_other_counts(self):
        paths = os.environ.get("SIAMESE_STUDY_JARS")
        if not paths:
            self.skipTest("Set SIAMESE_STUDY_JARS to the study jars")
        rows = []
        for writer in range(2):
            for visit in (1, 2):
                for i in range(18):
                    block = pairs(50)
                    block[:, 1] += writer * 160 + (np.arange(50) * 3 + i + 19 * visit) % 47
                    rows.append((writer, visit, block.T.flatten()))
        result = read_study(Path(paths.split(os.pathsep)[0]), rows, 30, scores=True)
        self.assertEqual(4, len(result.scores))
        for name, matrix in result.scores.items():
            own = result.protocols[name][2]
            self.assertEqual(own.shape, result.sequential[name].shape)
            self.assertFalse(result.sequential[name][~own].any())
            self.assertTrue((matrix[~own] >= 4.).all())
            self.assertTrue((matrix[own] < 4.).any())


if __name__ == "__main__":
    unittest.main()
