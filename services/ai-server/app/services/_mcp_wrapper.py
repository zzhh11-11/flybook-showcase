"""MCP tool wrapper — invoked as subprocess with JSON payload arg.
Suppresses noisy stdout from tool imports, only prints final result JSON."""
import contextlib
import importlib
import io
import json
import sys
import traceback

TOOL_MODULES = {
    "searchFlightRoutes": "flight_ticket_mcp_server.tools.flight_search_tools",
    "getFlightInfo": "flight_ticket_mcp_server.tools.flight_info_tools",
    "getFlightStatus": "flight_ticket_mcp_server.tools.simple_opensky_tools",
    "getWeatherByCity": "flight_ticket_mcp_server.tools.weather_tools",
    "getWeatherByLocation": "flight_ticket_mcp_server.tools.weather_tools",
    "getTransferFlightsByThreePlace": "flight_ticket_mcp_server.tools.flight_transfer_tools",
}


def main():
    try:
        payload = json.loads(sys.argv[1])
        tool = payload["tool"]
        args = payload.get("args", {})

        module_path = TOOL_MODULES.get(tool)
        if not module_path:
            print(json.dumps({"error": f"Unknown tool: {tool}"}))
            sys.exit(1)

        module = importlib.import_module(module_path)
        func = getattr(module, tool)

        # Suppress stdout from the tool function itself
        with contextlib.redirect_stdout(io.StringIO()):
            result = func(**args)

        print(json.dumps(result, ensure_ascii=False, default=str))
    except Exception as e:
        result = {"error": str(e), "traceback": traceback.format_exc()}
        print(json.dumps(result, ensure_ascii=False, default=str))
        sys.exit(1)


if __name__ == "__main__":
    main()
