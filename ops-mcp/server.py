"""Authenticated stateless MCP over Streamable HTTP."""
import os
import secrets
from typing import Any

import uvicorn
from mcp.server.fastmcp import FastMCP
from starlette.concurrency import run_in_threadpool
from starlette.responses import JSONResponse
import telemetry

mcp = FastMCP("Blinkut AI Ops", instructions="Read-only investigation of Blinkut metrics and logs.",
              host="0.0.0.0", port=8000, stateless_http=True, json_response=True)


@mcp.tool()
def get_service_metrics(service: str, start_time: str, end_time: str) -> dict[str, Any]:
    """RED metrics and status counts for one Blinkut service. Timestamps are ISO 8601 with timezone."""
    return telemetry.service_metrics(service, start_time, end_time)


@mcp.tool()
def search_service_logs(service: str, start_time: str, end_time: str, severity: str | None = None) -> dict[str, Any]:
    """Return up to 50 sanitized structured logs from one service; optional severity."""
    return telemetry.service_logs(service, start_time, end_time, severity)


@mcp.tool()
def trace_correlation_id(correlation_id: str, start_time: str, end_time: str) -> dict[str, Any]:
    """Find up to 100 correlated records across Blinkut services in the requested time range."""
    return telemetry.correlation_trace(correlation_id, start_time, end_time)


@mcp.tool()
def get_consumer_lag(time_window_minutes: int = 10) -> dict[str, Any]:
    """Return the maximum client consumer lag time series over 1–120 minutes."""
    return telemetry.consumer_lag(time_window_minutes)


@mcp.tool()
def analyze_checkout_errors(start_time: str, end_time: str) -> dict[str, Any]:
    """Compare checkout failure rates with the preceding equal duration and investigate actual payment/inventory evidence."""
    return telemetry.checkout_errors(start_time, end_time)


@mcp.custom_route("/health", methods=["GET"])
async def health(request):
    return JSONResponse({"status": "UP"})


@mcp.custom_route("/ops/summary", methods=["GET"])
async def summary(request):
    service = request.query_params.get("service", "checkout")
    try:
        telemetry.service_name(service)
    except ValueError as error:
        return JSONResponse({"error": str(error)}, status_code=400)
    try:
        result = await run_in_threadpool(telemetry.recent_service_metrics, service)
    except ValueError:
        return JSONResponse({"error": "Telemetry is currently unavailable"}, status_code=503)
    return JSONResponse(result, headers={"Cache-Control": "no-store"})


def authenticated_app(token: str):
    if len(token) < 32:
        raise ValueError("MCP_TOKEN must contain at least 32 characters")
    inner = mcp.streamable_http_app()
    expected = ("Bearer " + token).encode()

    async def app(scope, receive, send):
        if scope["type"] == "http" and scope["path"] != "/health":
            headers = dict(scope["headers"])
            if not secrets.compare_digest(headers.get(b"authorization", b""), expected):
                await JSONResponse({"error": "Unauthorized"}, status_code=401,
                                   headers={"WWW-Authenticate": "Bearer"})(scope, receive, send)
                return
        await inner(scope, receive, send)

    return app


if __name__ == "__main__":
    uvicorn.run(authenticated_app(os.environ["MCP_TOKEN"]), host="0.0.0.0", port=8000, access_log=False)
