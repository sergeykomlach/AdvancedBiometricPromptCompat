from io import BytesIO
import json
import os
from pathlib import Path
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import numpy as np

import fusion_typing as fusion
import kvc_desktop as desktop
import kvc_typing as kvc
from kvc_aalto import _groups
from aalto_typing import HEADER, InvalidRecording, sentence_sections
from test_rhythm_typing import block


class KvcTest(unittest.TestCase):
    def test_balanced_trials_have_disjoint_roles_and_exact_group_counts(self):
        cells = np.repeat(np.arange(12), 11)
        pairs = kvc.trials(cells)
        self.assertEqual((132, 30, 5, 2), pairs.shape)
        for i, row in enumerate(pairs):
            np.testing.assert_array_equal(row[:, :, 0], np.tile(i * 15 + np.arange(5), (30, 1)))
            self.assertTrue((row[:, :, 1] == row[:, :1, 1]).all())
            probes = row[:, 0, 1]
            self.assertTrue((probes % 15 >= 5).all())
            np.testing.assert_array_equal(probes[:10], i * 15 + np.arange(5, 15))
            peers = probes[10:] // 15
            self.assertEqual(20, len(set(peers)))
            self.assertNotIn(i, peers)
            self.assertTrue((cells[peers[:10]] == cells[i]).all())
            self.assertTrue((cells[peers[10:]] % 2 != cells[i] % 2).all())
            self.assertTrue((cells[peers[10:]] // 2 != cells[i] // 2).all())
        with self.assertRaises(ValueError):
            kvc.trials(cells[1:])

    def test_roc_ties_and_perfect_separation(self):
        positive = np.repeat([True, False], [10, 20])
        auc, eer, errors = kvc.metrics(positive, positive.astype(float))
        self.assertEqual((1., 0.), (auc, eer))
        # KVC uses the first closest ROC point even for ties at very low FMR.
        self.assertEqual([(0., 1.)] * 3, errors)
        expected = kvc.metrics(np.array([True, False, True, False]), np.array([.8, .8, .4, .1]))
        self.assertEqual((.625, .5), expected[:2])
        self.assertEqual(.5, kvc.metrics(positive, np.ones(30))[0])
        self.assertEqual(0., kvc.metrics(positive, ~positive)[0])
        for invalid in (np.ones(29), np.full(30, np.nan)):
            with self.assertRaises(ValueError):
                kvc.metrics(positive, invalid)

    def test_only_relative_press_and_release_times_affect_a_sentence(self):
        times = np.array([[0, 180], [30, 90], [50, 75], [130, 165], [170, 200]])
        np.testing.assert_array_equal(kvc.sentence(times[[2, 0, 1, 4, 3]] + 500), times)
        self.assertEqual(0, len(kvc.sentence(times[:4])))
        self.assertEqual(0, len(kvc.sentence(times * 150)))
        with self.assertRaises(ValueError):
            kvc.sentence(times.astype(float) + np.nan)
        with self.assertRaises(ValueError):
            kvc.sentence(np.zeros((10, 3)))
        np.testing.assert_array_equal(kvc.sentence(block(65)), block())

    def test_foreign_author_disqualifies_the_whole_recording(self):
        rows = HEADER + b"\n1\t5\ta\tb\t1\t10\t20\ta\t1\n2\t6\ta\tb\t2\t40\t50\ta\t1\n"
        with self.assertRaises(InvalidRecording):
            sentence_sections(BytesIO(rows), b"1")

    def test_age_boundaries_and_missing_demographics(self):
        rows = b"PARTICIPANT_ID\tAGE\tGENDER\tOTHER\n"
        for i, age in enumerate([9, 10, 13, 14, 17, 18, 26, 27, 35, 36, 44, 45, 79, 80]):
            rows += f"{i}\t{age}\tmale\t0\n".encode()
        self.assertEqual(np.repeat([0, 2, 4, 6, 8, 10], 2).tolist(), list(_groups(BytesIO(rows)).values()))
        self.assertEqual(15000, kvc.OWNERS)
        self.assertEqual(2250000, kvc.N_PAIRS)

    def test_paired_cross_matches_worst_fold_from_original_fusion(self):
        x = block()
        refs = kvc._families([x, x[:28], x * 2])
        probes = kvc._families([x[:31], x, x + [0, 70]])
        banks = kvc.backgrounds([x + [0, 3 * i] for i in range(48)])
        drift = tuple(np.zeros(r.shape[:2]) for r in refs)
        original = [np.diag(fusion.scores(refs, probes, b, drift)["cross"]) for b in banks]
        np.testing.assert_allclose(fusion.paired_cross(refs, probes, banks),
                                   np.maximum.reduce(original), atol=1e-12)
        self.assertTrue(np.isinf(fusion.paired_cross(refs, probes,
                        kvc.backgrounds([x] * 48))[1]))

    @unittest.skipUnless(os.getenv("KVC_JAR"), "Compile the KVC JVM driver first")
    def test_live_kotlin_and_fusion_score_only_the_requested_pairs(self):
        x = block()
        y = x + [0, 90]
        sessions = [x, y, x.copy(), x[:27], np.empty((0, 2), dtype=int)]
        pairs = np.array([[0, 1], [0, 2], [0, 3], [4, 0], [2, 1]])
        banks = kvc.backgrounds([x * 2] * 48)
        result = kvc.compare(Path(os.environ["KVC_JAR"]), sessions, pairs, banks)
        for values in result.values():
            self.assertEqual(5, len(values))
            self.assertEqual(0., values[3])
            self.assertEqual(1., values[1])
            self.assertEqual(values[0], values[4])
            self.assertGreater(values[2], 0.)
            self.assertLess(values[0], values[1])
        with self.assertRaises(ValueError):
            kvc.compare(Path(os.environ["KVC_JAR"]), sessions, np.array([[-1, 0]]), banks)

    def test_official_order_keycode_independence_and_missing_id(self):
        x = block()
        recorded = np.column_stack((x, np.arange(50)))
        np.testing.assert_array_equal(desktop._timing(recorded), x)
        recorded[:, 2] = 65535
        np.testing.assert_array_equal(desktop._timing(recorded), x)
        ids = ["third", "first", "second"]
        pairs = [("first", "third"), ("second", "third"), ("first", "second")]
        np.testing.assert_array_equal(desktop._indices(ids, pairs), [[1, 0], [2, 0], [1, 2]])
        for pair in [("first", "absent"), ("first", "first")]:
            with self.assertRaises(ValueError):
                desktop._indices(ids, [pair])
        for incomplete in (pairs[:-2], pairs + [pairs[0]]):
            with self.assertRaises(ValueError):
                desktop._indices(ids, incomplete)
        with self.assertRaises(ValueError):
            desktop.submissions("unused", {}, {}, pairs, ".")

    @unittest.skipUnless(os.getenv("KVC_JAR"), "Compile the KVC JVM driver first")
    def test_full_adapter_writes_separate_archives_in_pair_order(self):
        x = block()
        dev = {i: {0: x * 2} for i in range(96)}
        evaluation = {i: x + [0, i * 3] for i in range(15)}
        evaluation[14] = x.copy()
        pairs = [(i, i + 1) for i in range(14)] + [(0, 14)]
        files = {}
        write = desktop._archive

        def capture(path, scores):
            files[path.name] = stream = BytesIO()
            write(stream, scores)

        with patch.multiple(desktop, OWNERS=1, N_PAIRS=15, _archive=capture):
            desktop.submissions(os.environ["KVC_JAR"], dev, evaluation, pairs, Path(__file__).parent)
        self.assertEqual({"Kotlin.zip", "Cross.zip"}, set(files))
        for stream in files.values():
            with ZipFile(stream) as zipped:
                scores = json.loads(zipped.read("desktop_unconstrained_predictions.txt"))
                self.assertEqual(15, len(scores))
                self.assertEqual(1., scores[-1])
                self.assertLess(scores[-2], scores[-1])

    def test_archive_preserves_every_pair_across_chunks_and_rejects_bad_values(self):
        stream = BytesIO()
        scores = np.linspace(0., 1., 8201)
        with patch.object(desktop, "N_PAIRS", len(scores)):
            desktop._archive(stream, scores)
            with ZipFile(stream) as archive:
                self.assertEqual(["desktop_unconstrained_predictions.txt"], archive.namelist())
                np.testing.assert_array_equal(json.loads(archive.read(archive.namelist()[0])), scores)
            for value in (np.inf, np.nan, -.01, 1.001):
                scores[0] = value
                with self.assertRaises(ValueError):
                    desktop._archive(BytesIO(), scores)


if __name__ == "__main__":
    unittest.main()
