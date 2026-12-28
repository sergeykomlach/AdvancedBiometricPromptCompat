import unittest
from unittest.mock import patch

import numpy as np

import keyboard_alternatives as alt


def synthetic():
    rng = np.random.default_rng(57)
    templates = rng.normal(size=(12, 1, 19))
    refs = templates + rng.normal(scale=0.1, size=(12, 3, 19))
    probes = np.repeat(templates[:, 0], 4, axis=0)
    return alt.Panel(np.arange(12), refs, np.repeat(np.arange(12), 4), probes,
                     np.zeros((12, 48), dtype=bool))


class KeyboardAlternativesTest(unittest.TestCase):
    def test_transfer_uses_retained_indices_and_screened_probes(self):
        first = list(range(0, 1000, 100))
        def row(i, session, duration):
            return " ".join(map(str, [i, session, *first, *(t + duration for t in first)]))

        encoded = "\n".join([row(0, 1, x) for x in range(70, 76)] +
                            [row(0, 2, 77), row(0, 2, 78), row(1, 2, 79)])
        trials = {"0": (1, 1, 0)}
        panel = alt.panel(encoded, "101", trials, ["paired 0 0,1,5 10"])
        np.testing.assert_allclose(panel.refs[0, :, 0], np.log1p([70, 71, 75]))
        np.testing.assert_allclose(panel.probes[:, 0], np.log1p([77, 79]))
        np.testing.assert_array_equal(panel.baseline, [[True, False]])
        for wrong in ["paired 0 0,0,1 10", "paired 0 0,1,6 10", "paired 0 0,1,2 01",
                      "paired 0 0,1,2 1", "paired 0 0,1,2 1x"]:
            with self.assertRaises(ValueError):
                alt.panel(encoded, "101", trials, [wrong])

    def test_calibration_owners_never_contribute_training_probes(self):
        fit, calibration = alt.split(synthetic())
        self.assertFalse(set(fit.owners) & set(calibration.writers))
        self.assertFalse(set(fit.writers) & set(calibration.owners))
        self.assertEqual(set(fit.owners) | set(calibration.owners), set(range(12)))
        for sample in (fit, calibration):
            self.assertEqual(set(sample.owners), set(sample.writers))
            self.assertEqual(sample.baseline.shape, (len(sample.refs), len(sample.probes)))

    def test_same_corpus_control_excludes_test_writers_from_fit_and_calibration(self):
        dev, test = alt.split(synthetic())
        fit, calibration = alt.split(dev)
        self.assertFalse(set(test.writers) & (set(fit.writers) | set(calibration.writers)))
        self.assertEqual(len(test.owners) + len(fit.owners) + len(calibration.owners), 12)
        self.assertEqual(test.genuine.sum(), 4 * len(test.owners))

    def test_equal_scores_do_not_overrun_any_owner_budget(self):
        scores = np.array([[2., 2., 1.], [1., 8., 9.]])
        impostors = np.array([[True, True, False], [False, True, True]])
        limits = alt.cutoffs(scores, impostors, np.array([1, 0]))
        np.testing.assert_array_equal(limits, [2., 9.])
        self.assertFalse(((scores > limits[:, None]) & impostors).any())
        with self.assertRaises(ValueError):
            alt.cutoffs(scores * np.nan, impostors, np.array([1, 0]))

    def test_strict_operating_point_protects_each_calibration_owner_even_with_ties(self):
        data = synthetic()
        data.baseline[0, 4] = True
        scores = np.zeros(data.baseline.shape)
        scores[0, 4:6] = [9., 8.]
        scores[1, :2] = [8., 8.]
        limits = alt.operating_points(scores, data)
        self.assertEqual(8., limits["per-owner"])
        accepted = scores > limits["per-owner"]
        np.testing.assert_array_equal(accepted, data.baseline)
        pooled = (scores > limits["pooled-1%"]) & ~data.genuine
        self.assertLessEqual(pooled.sum() * 100, (~data.genuine).sum())

    def test_report_rejects_pooled_gains_with_one_owner_regression(self):
        data = synthetic()
        data.baseline[0, 4:6] = True
        data.baseline[1, 4] = True
        better = data.genuine
        with patch("builtins.print"):
            self.assertTrue(alt.report("gain", data, better))
            self.assertFalse(alt.report("unchanged", data, data.baseline))
            better[2, 0] = True
            self.assertFalse(alt.report("higher FAR", data, better))
            better[2, 0] = False
            better[1, 4:8] = False
            self.assertFalse(alt.report("higher FRR", data, better))

    def test_ordinal_comparison_ignores_separate_uniform_channel_shifts(self):
        ref = np.arange(19, dtype=float)
        same = ref + np.repeat([1., -2.], [10, 9])
        score = alt.ordinal(np.tile(ref, (1, 3, 1)), np.stack([same, -ref]))
        np.testing.assert_allclose(score, [[1., -1.]])

    def test_every_model_scores_unseen_owners_and_handles_constant_dimensions(self):
        fit, test = alt.split(synthetic())
        fit.refs[:, :, 0] = 1.
        fit.probes[:, 0] = 1.
        models = alt.models(fit)
        self.assertEqual(len(models), 3)
        for name, model in models.items():
            with self.subTest(name=name):
                scores = model(test.refs, test.probes)
                self.assertEqual(scores.shape, test.baseline.shape)
                self.assertTrue(np.isfinite(scores).all())
                own = test.owners[:, None] == test.writers
                self.assertGreater(scores[own].mean(), scores[~own].mean())
                np.testing.assert_allclose(scores, model(test.refs[:, ::-1], test.probes), atol=1e-8)


if __name__ == "__main__":
    unittest.main()
