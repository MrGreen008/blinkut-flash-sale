import unittest
from unittest.mock import patch
import telemetry


class TelemetryTest(unittest.TestCase):
    def test_validation(self):
        with self.assertRaises(ValueError):
            telemetry.window("2020-01-01T12:00:00", "2020-01-01T12:01:00")
        with self.assertRaises(ValueError):
            telemetry.window("2020-01-01T12:00:00Z", "2020-01-01T15:01:00Z")
        with self.assertRaises(ValueError):
            telemetry.service_name('checkout"} | json')
        with self.assertRaises(ValueError):
            telemetry.correlation_trace("bad", "2020-01-01T12:00:00Z", "2020-01-01T12:01:00Z")

    def test_insufficient_evidence(self):
        with patch("telemetry.count", return_value=None), patch("telemetry.logs", return_value=[]):
            result = telemetry.checkout_errors("2020-01-01T12:00:00Z", "2020-01-01T12:01:00Z")
            self.assertIsNone(result["current"]["failure_fraction"])
            self.assertIn("Insufficient evidence", result["potential_root_cause"])

    def test_failure_evidence(self):
        with patch("telemetry.count", return_value=1.0), patch("telemetry.logs", return_value=[
                {"operation": "payment_decision", "outcome": "FAILED", "correlation_id": "example"}]):
            result = telemetry.checkout_errors("2020-01-01T12:00:00Z", "2020-01-01T12:01:00Z")
            self.assertEqual(result["current"]["failure_fraction"], 1.0)
            self.assertIn("Payment failures", result["potential_root_cause"])
            self.assertEqual(result["correlation_ids"], ["example"])

    def test_unavailable_telemetry(self):
        from urllib.error import URLError
        with patch("telemetry.urllib.request.urlopen", side_effect=URLError("connection refused")):
            with self.assertRaisesRegex(ValueError, "Telemetry source is unavailable"):
                telemetry.request("http://irrelevant", "/api/v1/query", {"query": "up"})

    def test_sanitized_result(self):
        row = telemetry.clean_log({"service": "checkout"}, ["1000000000",
            '{"operation":"payment_decision","outcome":"FAILED","message":"raw body","authorization":"sensitive"}'])
        self.assertEqual(row["outcome"], "FAILED")
        self.assertNotIn("message", row)
        self.assertNotIn("authorization", row)

    def test_recent_metrics_window(self):
        with patch("telemetry.service_metrics", return_value={"service": "checkout"}) as metrics:
            self.assertEqual(telemetry.recent_service_metrics("checkout"), {"service": "checkout"})
            service, start, end = metrics.call_args.args
            self.assertEqual(service, "checkout")
            start, end = telemetry.window(start, end)
            self.assertEqual((end - start).total_seconds(), 600)


if __name__ == "__main__":
    unittest.main()
