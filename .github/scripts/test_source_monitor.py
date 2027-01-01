import unittest
from unittest.mock import patch

from source_monitor import classify_source_state, request


class SourceMonitorClassificationTests(unittest.TestCase):
    def test_reachable_homepage_with_rate_limited_sample_is_healthy_but_inconclusive(self):
        self.assertEqual(classify_source_state(200, 12000, 429), ("HEALTHY", "INCONCLUSIVE"))

    def test_reachable_homepage_with_runner_network_failure_is_not_degraded(self):
        self.assertEqual(classify_source_state(200, 12000, 0), ("HEALTHY", "INCONCLUSIVE"))

    def test_unreachable_homepage_due_to_runner_network_failure_is_inconclusive(self):
        self.assertEqual(classify_source_state(0, 0, 0), ("INCONCLUSIVE", "INCONCLUSIVE"))

    def test_http_403_or_503_homepage_is_not_misreported_as_confirmed_offline(self):
        self.assertEqual(classify_source_state(403, 0, 200), ("INCONCLUSIVE", "RESPONDING"))
        self.assertEqual(classify_source_state(503, 0, 503), ("INCONCLUSIVE", "INCONCLUSIVE"))

    def test_real_missing_sample_route_is_broken(self):
        self.assertEqual(classify_source_state(200, 12000, 404), ("BROKEN", "ROUTE_CHANGED"))

    def test_successful_homepage_and_sample_are_healthy(self):
        self.assertEqual(classify_source_state(200, 12000, 200), ("HEALTHY", "RESPONDING"))

    def test_request_records_elapsed_network_time(self):
        class Response:
            status = 200
            def __enter__(self):
                return self
            def __exit__(self, *_):
                return False
            def read(self, _limit):
                return b"ok"
            def geturl(self):
                return "https://example.test/"

        with patch("source_monitor.urlopen", return_value=Response()):
            result = request("https://example.test/")
        self.assertEqual(result["status"], 200)
        self.assertEqual(result["body"], "ok")
        self.assertGreaterEqual(result["elapsed_ms"], 0)


if __name__ == "__main__":
    unittest.main()
