import unittest

from evaluate import distance, percentile, recognize, stage_cost, words


class MetricsTest(unittest.TestCase):
    def test_normalization_and_edits(self):
        self.assertEqual(words("It's well-known!"), ["it's", "well", "known"])
        self.assertEqual(distance(["a", "b"], ["a", "b"]), 0)
        self.assertEqual(distance(["a"], ["b"]), 1)
        self.assertEqual(distance([], ["a"]), 1)
        self.assertEqual(distance(["a", "b"], []), 2)
        self.assertEqual(distance(["a", "b", "c"], ["b", "c", "a"]), 2)

    def test_nearest_rank(self):
        self.assertEqual(percentile(list(range(80, 0, -1)), 95), 76)
        self.assertEqual(percentile([3], 50), 3)
        with self.assertRaises(ValueError):
            percentile([], 95)

    def test_pooled_wer_and_warmup(self):
        class Fixture:
            def __init__(self):
                self.calls = 0

            def transcribe(self, audio):
                self.calls += 1
                return "bad warmup" if self.calls == 1 else "one"

        scored = recognize(
            Fixture(), [(b"x", ["one"], 1), (b"y", ["one", "two", "three"], 2)]
        )
        self.assertEqual(scored["attempts"], 2)
        self.assertEqual(scored["word_edits"], 2)
        self.assertEqual(scored["wer"], 0.5)

    def test_cost_scales_with_utilization(self):
        self.assertAlmostEqual(stage_cost(0.89, 0.5, 6, 2), 0.89 / 150)
        with self.assertRaises(ValueError):
            stage_cost(0.89, 0, 6, 2)
