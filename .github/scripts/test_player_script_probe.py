#!/usr/bin/env python3
"""Offline regression tests for the player diagnostic parser."""
import base64
import importlib.util
import pathlib
import unittest

SCRIPT = pathlib.Path(__file__).with_name("player_script_probe.py")
SPEC = importlib.util.spec_from_file_location("player_script_probe", SCRIPT)
PROBE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PROBE)


class PlayerScriptProbeTests(unittest.TestCase):
    def test_all_eleven_provider_routes_are_monitored(self):
        self.assertEqual(len(PROBE.SOURCES), 11)
        self.assertEqual(len({name for name, _ in PROBE.SOURCES}), 11)

    def test_host_matching_rejects_suffix_spoofing(self):
        self.assertTrue(PROBE.is_player("https://geo.dailymotion.com/player/x.html"))
        self.assertTrue(PROBE.is_player("https://bysejikuar.com/d/abc"))
        self.assertTrue(PROBE.is_player("https://odysee.com/@channel/video"))
        self.assertFalse(PROBE.is_player("https://dailymotion.com.attacker.invalid/video"))
        self.assertFalse(PROBE.is_player("https://notrumble.com/embed/abc"))

    def test_discovers_iframe_dropdown_and_side_by_side_controls(self):
        html = """
        <div id="player">
          <iframe src="https://geo.dailymotion.com/player/x123"></iframe>
          <select><option value="https://ok.ru/videoembed/123">OK.ru</option></select>
          <button role="tab" data-embed="https://rumble.com/embed/vabc/">Rumble</button>
        </div>
        """
        page = PROBE.PageProbe()
        page.feed(html)
        self.assertTrue(any("dailymotion.com" in item for item in page.payloads))
        self.assertTrue(any("ok.ru" in item for item in page.payloads))
        self.assertTrue(any("rumble.com" in item for item in page.payloads))
        self.assertTrue(any(item["label"] == "Rumble" for item in page.controls))

    def test_decodes_base64_player_payload(self):
        embedded = '<iframe src="https://bysejikuar.com/d/abc123"></iframe>'
        token = base64.b64encode(embedded.encode()).decode()
        found = PROBE.extract_urls(token, "https://example.invalid/watch")
        self.assertIn("https://bysejikuar.com/d/abc123", found)

    def test_ignores_unrecognized_and_ad_hosts(self):
        html = '<iframe src="https://ads.example.invalid/track"></iframe>'
        page = PROBE.PageProbe()
        page.feed(html)
        found = set()
        for payload in page.payloads:
            found.update(PROBE.extract_urls(payload, "https://example.invalid/watch"))
        self.assertEqual(found, set())


if __name__ == "__main__":
    unittest.main()
