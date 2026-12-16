"""Verify the offline parts of the demo launcher. No Docker daemon needed."""
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("flybook", ROOT / "flybook.py")
app = importlib.util.module_from_spec(spec)
spec.loader.exec_module(app)


class LauncherTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.env = Path(tmp.name) / ".env"
        switch = patch.object(app, "ENV_FILE", self.env)
        switch.start()
        self.addCleanup(switch.stop)

    def read_config(self):
        return dict(line.split("=", 1) for line in self.env.read_text(encoding="utf-8").splitlines()
                    if line and not line.startswith("#"))

    def test_independent_values_and_no_provider_credentials(self):
        app.initialize()
        config = self.read_config()
        values = [config[k] for k in app.REQUIRED]
        self.assertEqual(len(set(values)), len(values))
        self.assertTrue(all(len(v) >= 32 for v in values))
        self.assertFalse(config["OPENAI_API_KEY"])

    def test_existing_file_is_not_overwritten(self):
        self.env.write_bytes(b"existing configuration\n")
        app.initialize()
        self.assertEqual(self.env.read_bytes(), b"existing configuration\n")

    def test_project_and_environment_are_isolated(self):
        app.initialize()
        with patch.object(app.subprocess, "run") as invoke:
            with patch.dict(app.os.environ, {"COMPOSE_PROFILES": "uploads", "DB_PASSWORD": "unused",
                                             "MYSQL_ROOT_PASSWORD": "unused"}):
                app.compose("ps")
        args = invoke.call_args.args[0]
        self.assertIn("flybook-showcase", args)
        self.assertIn(str(self.env), args)
        env = invoke.call_args.kwargs["env"]
        self.assertNotIn("MYSQL_ROOT_PASSWORD", env)
        self.assertNotIn("COMPOSE_PROFILES", env)

    def test_probe_retries_while_the_demo_is_generating_flights(self):
        empty = b'{"code":200,"data":{"content":[]}}'
        ready = b'{"code":200,"data":{"content":[{"economySeats":2,"economyPrice":500,"status":"NORMAL"}]}}'
        with patch.object(app, "build_opener") as build, patch.object(app.time, "sleep") as sleep:
            request = build.return_value.open
            request.side_effect = [io.BytesIO(response) for response in (empty, empty, empty, ready)]
            app.probe(wait=60)
        sleep.assert_called_once_with(15)
        self.assertEqual(request.call_count, 4)
        self.assertTrue(all(call.args[0].startswith(app.HOME + "/api/flights/search?")
                            for call in request.call_args_list))

    def test_rejects_non_local_port(self):
        cfg = {"name": app.PROJECT, "services": {k: {} for k in app.CORE}}
        cfg["services"]["frontend"]["ports"] = [
            {"host_ip": "0.0.0.0", "target": 80, "published": "3100"}
        ]
        with patch.object(app, "compose", return_value=app.json.dumps(cfg)):
            with self.assertRaisesRegex(ValueError, "3100"):
                app.check()


if __name__ == "__main__":
    unittest.main()
