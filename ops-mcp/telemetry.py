"""Bounded, read-only telemetry queries. No user-supplied PromQL or LogQL."""
import json
import math
import os
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timedelta, timezone

SERVICES = ("catalog", "inventory", "checkout", "payment", "notification")
SERVICE_PATTERN = "|".join(SERVICES)
PROMETHEUS = os.environ.get("PROMETHEUS_URL", "http://prometheus:9090")
LOKI = os.environ.get("LOKI_URL", "http://loki:3100")
MAX_WINDOW = timedelta(hours=2)
MAX_BYTES = 2_000_000


def window(start_time: str, end_time: str) -> tuple[datetime, datetime]:
    try:
        start, end = (datetime.fromisoformat(value.replace("Z", "+00:00"))
                      for value in (start_time, end_time))
    except (ValueError, AttributeError):
        raise ValueError("Use ISO 8601 timestamps with an explicit timezone, e.g. 2026-01-01T20:03:00+05:30")
    if start.tzinfo is None or end.tzinfo is None:
        raise ValueError("Both timestamps must include a timezone")
    if end <= start or end - start > MAX_WINDOW:
        raise ValueError("Choose a positive time range of at most two hours")
    if end > datetime.now(timezone.utc) + timedelta(minutes=1):
        raise ValueError("The end time must be in the past")
    return start.astimezone(timezone.utc), end.astimezone(timezone.utc)


def describe(start: datetime, end: datetime) -> dict:
    return {"start_utc": start.isoformat(), "end_utc": end.isoformat(), "timezone": "UTC"}


def service_name(service: str) -> str:
    if service not in SERVICES:
        raise ValueError("Unknown service; select catalog, inventory, checkout, payment or notification")
    return service


def request(base: str, path: str, parameters: dict) -> dict:
    url = base + path + "?" + urllib.parse.urlencode(parameters)
    try:
        with urllib.request.urlopen(url, timeout=4) as response:
            raw = response.read(MAX_BYTES + 1)
        if len(raw) > MAX_BYTES:
            raise ValueError("Telemetry response exceeded the result limit")
        result = json.loads(raw)
        if result["status"] != "success":
            raise ValueError("Telemetry query did not succeed")
        return result["data"]
    except (urllib.error.URLError, TimeoutError, OSError, KeyError, json.JSONDecodeError):
        raise ValueError("Telemetry source is unavailable or returned an invalid response")


def prom(query: str, end: datetime) -> list:
    data = request(PROMETHEUS, "/api/v1/query", {"query": query, "time": end.timestamp()})
    return data["result"][:50]


def number(result: list) -> float | None:
    if not result:
        return None
    value = float(result[0]["value"][1])
    return round(value, 4) if math.isfinite(value) else None


def count(metric: str, selector: str, start: datetime, end: datetime) -> float | None:
    seconds = max(1, int((end - start).total_seconds()))
    return number(prom(f"sum(increase({metric}{{{selector}}}[{seconds}s]))", end))


def fraction(failed: float | None, total: float | None) -> float | None:
    return round(failed / total, 4) if failed is not None and total is not None and total > 0 else None


def service_metrics(service: str, start_time: str, end_time: str) -> dict:
    service = service_name(service)
    start, end = window(start_time, end_time)
    seconds = max(1, int((end - start).total_seconds()))
    selector = f'job="{service}",uri!~"/actuator.*"'
    total = count("http_server_requests_seconds_count", selector, start, end)
    failures = count("http_server_requests_seconds_count", selector + ',status=~"5.."', start, end)
    if failures is None and total is not None:
        failures = 0.0
    p95 = number(prom(f'histogram_quantile(0.95,sum by (le)(rate(http_server_requests_seconds_bucket{{{selector}}}[{seconds}s])))', end))
    statuses = prom(f'sum by (status)(increase(http_server_requests_seconds_count{{{selector}}}[{seconds}s]))', end)
    return {**describe(start, end), "service": service, "requests_estimate": total,
            "requests_per_second": round(total / seconds, 4) if total is not None else None,
            "http_5xx_estimate": failures, "http_5xx_fraction": fraction(failures, total),
            "p95_seconds": p95, "statuses": [{"status": row["metric"].get("status"), "estimate": number([row])} for row in statuses],
            "note": "Prometheus increases are scrape-based estimates. Null means no matching data."}


def recent_service_metrics(service: str) -> dict:
    end = datetime.now(timezone.utc)
    return service_metrics(service, (end - timedelta(minutes=10)).isoformat(), end.isoformat())


def clean_log(labels: dict, value: list) -> dict | None:
    try:
        entry = json.loads(value[1])
    except (ValueError, TypeError):
        return None
    if not isinstance(entry, dict):
        return None
    # Only application-generated structured fields are returned. Raw log lines and request bodies stay in Loki.
    allowed = ("operation", "outcome", "order_id", "correlation_id", "exception", "level", "logger_name")
    sanitized = {}
    for key in allowed:
        current = entry.get(key)
        if isinstance(current, (int, float, str)):
            sanitized[key] = str(current)[:180]
    return {"timestamp_utc": datetime.fromtimestamp(int(value[0])/1e9, timezone.utc).isoformat(),
            "service": labels.get("service"), **sanitized}


def logs(selector: str, start: datetime, end: datetime, limit: int = 50) -> list:
    data = request(LOKI, "/loki/api/v1/query_range", {
        "query": selector, "start": str(int(start.timestamp()*1e9)),
        "end": str(int(end.timestamp()*1e9)), "limit": min(limit, 100), "direction": "backward"})
    results = []
    for stream in data["result"]:
        for value in stream["values"]:
            entry = clean_log(stream["stream"], value)
            if entry:
                results.append(entry)
    return sorted(results, key=lambda row: row["timestamp_utc"], reverse=True)[:limit]


def service_logs(service: str, start_time: str, end_time: str, severity: str | None = None) -> dict:
    service = service_name(service)
    start, end = window(start_time, end_time)
    query = f'{{service="{service}"}} | json'
    if severity is not None:
        severity = severity.upper()
        if severity not in ("TRACE", "DEBUG", "INFO", "WARN", "ERROR"):
            raise ValueError("Severity must be TRACE, DEBUG, INFO, WARN or ERROR")
        query += f' | level="{severity}"'
    return {**describe(start, end), "service": service, "logs": logs(query, start, end), "limit": 50}


def correlation_trace(correlation_id: str, start_time: str, end_time: str) -> dict:
    try:
        correlation_id = str(uuid.UUID(correlation_id))
    except (ValueError, AttributeError):
        raise ValueError("Correlation ID must be a UUID")
    start, end = window(start_time, end_time)
    query = f'{{service=~"{SERVICE_PATTERN}"}} | json | correlation_id="{correlation_id}"'
    return {**describe(start, end), "correlation_id": correlation_id, "logs": logs(query, start, end, 100), "limit": 100}


def consumer_lag(time_window_minutes: int) -> dict:
    if not 1 <= time_window_minutes <= 120:
        raise ValueError("time_window_minutes must be between 1 and 120")
    end = datetime.now(timezone.utc)
    start = end - timedelta(minutes=time_window_minutes)
    data = request(PROMETHEUS, "/api/v1/query_range", {
        "query": "max by (job)(blinkut_consumer_lag_max)", "start": start.timestamp(),
        "end": end.timestamp(), "step": max(5, time_window_minutes * 60 // 120)})
    return {**describe(start, end), "series": data["result"][:10], "note": "Maximum client fetch lag, not committed offset lag."}


def checkout_errors(start_time: str, end_time: str) -> dict:
    start, end = window(start_time, end_time)
    previous = start - (end - start)

    def outcomes(first: datetime, last: datetime) -> dict:
        total = count("blinkut_checkout_outcomes_total", 'job="checkout"', first, last)
        failed = count("blinkut_checkout_outcomes_total", 'job="checkout",outcome="FAILED"', first, last)
        http_total = count("http_server_requests_seconds_count", 'job="checkout",uri!~"/actuator.*"', first, last)
        http_failed = count("http_server_requests_seconds_count", 'job="checkout",status=~"5.."', first, last)
        if http_failed is None and http_total is not None:
            http_failed = 0.0
        return {"terminal_orders_estimate": total, "failed_orders_estimate": failed, "failure_fraction": fraction(failed, total),
                "http_requests_estimate": http_total, "http_5xx_estimate": http_failed,
                "http_5xx_fraction": fraction(http_failed, http_total)}

    current = outcomes(start, end)
    baseline = outcomes(previous, start)
    payment_failed = count("blinkut_payment_outcomes_total", 'job="checkout",outcome="FAILED"', start, end)
    payment_timeout = count("blinkut_payment_outcomes_total", 'job="checkout",outcome="TIMEOUT"', start, end)
    compensations = count("blinkut_saga_compensations_total", 'job="checkout"', start, end)
    inventory_rejected = count("blinkut_reservation_requests_total", 'job="inventory",outcome="rejected"', start, end)
    evidence = logs('{service=~"checkout|payment|inventory"} | json | operation=~"payment_decision|mock_charge|order_transition|saga_retry"',
                    start, end, 100)
    relevant = [row for row in evidence if row.get("outcome") in ("FAILED", "TIMEOUT", "CANCELLING")
                or row.get("operation") == "saga_retry"][:20]
    if (payment_failed or 0) > 0 and any(row.get("outcome") == "FAILED" for row in relevant):
        cause = "Payment failures coincide with failed checkout decisions. Inspect correlated payment and compensation records."
    elif (payment_timeout or 0) > 0:
        cause = "Checkout recorded payment timeouts in this window; inspect callback and partner availability."
    elif (inventory_rejected or 0) > 0:
        cause = "Inventory rejected requests in this window. The data does not establish a causal link to failed orders."
    else:
        cause = "Insufficient evidence to identify a root cause."
    return {**describe(start, end), "baseline": {**describe(previous, start), **baseline},
            "current": current, "payment_failures_estimate": payment_failed,
            "payment_timeouts_estimate": payment_timeout, "compensations_estimate": compensations,
            "inventory_rejections_estimate": inventory_rejected, "error_categories": ["payment failure", "payment timeout", "inventory rejection"],
            "correlation_ids": sorted({row["correlation_id"] for row in relevant if "correlation_id" in row}),
            "representative_logs": relevant, "potential_root_cause": cause,
            "uncertainty": "Counts are scrape estimates. Temporal correlation alone cannot prove causality; null or empty results indicate missing evidence."}
