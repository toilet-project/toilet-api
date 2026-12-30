"""Protect legacy runs that have no access to the API's shared free allowance."""
import contextlib
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

from scripts import translate_region_names as regions
from scripts import translation_korean_traditional as traditional
from scripts import translation_pilot as pilot


ROOT = Path(__file__).resolve().parents[1]
WORKFLOWS = ROOT / ".github/workflows"


class OfflineTranslationTest(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch.dict(os.environ, {"GOOGLE_TRANSLATION_API_KEY": "fake-key",
                                                 "JUSO_ENGLISH_API_KEY": "fake-key"}))
        self.enterContext(patch("urllib.request.urlopen", side_effect=AssertionError("provider request")))
        self.work = Path(self.enterContext(tempfile.TemporaryDirectory()))

    def test_pilot_and_full_only_resume_completed_results(self):
        source, output = self.work / "source.jsonl", self.work / "results.jsonl"
        pilot.write_jsonl(source, [{"toiletId": 1, "name": "공원", "sourceHash": "a" * 64,
                                     "selectedAddressKind": "NONE"}])
        args = pilot.parser().parse_args(["translate", str(source), str(output), "--expected-count", "1"])
        for provider in ("PILOT_GOOGLE_NMT_JUSO", "FULL_GOOGLE_NMT_JUSO"):
            with self.subTest(provider=provider), patch.dict(os.environ, TRANSLATION_PROVIDER_SOURCE=provider):
                with self.assertRaisesRegex(RuntimeError, "Google translation blocked"):
                    pilot.translate(args)
                self.assertFalse(output.exists())
        pilot.write_jsonl(output, [{"toiletId": 1, "name": "Park"}])
        before = output.read_bytes()
        pilot.translate(args)
        self.assertEqual(output.read_bytes(), before)

    def test_district_snapshot_is_offline_and_old_flag_cannot_overwrite_it(self):
        source = ROOT / "src/main/resources/db/migration/V17__create_sigungu_reference.sql"
        output = self.work / "districts.json"
        args = ["translate_region_names.py", str(source), str(output)]
        with patch.object(sys, "argv", args), contextlib.redirect_stdout(io.StringIO()):
            regions.main()
        before = output.read_bytes()
        self.assertGreaterEqual(len(json.loads(before)["districts"]), 250)
        with patch.object(sys, "argv", args + ["--translate"]), contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as error:
                regions.main()
            self.assertNotEqual(error.exception.code, 0)
        self.assertEqual(output.read_bytes(), before)

    def test_nmt_llm_and_packed_misses_do_not_debit_the_legacy_ledger(self):
        ledger = traditional.Ledger(self.work / "ledger.sqlite")
        self.addCleanup(ledger.db.close)
        ledger.save_texts("zh-hk", ["0|공원"], ["0|公園"])
        traditional.translate_packed_hk(ledger, "fake", "project", ["공원"], 100_000_000, sleeper=lambda _: None)
        self.assertEqual(ledger.get("zh-hk", "공원"), "公園")
        for locale, llm in (("zh-tw", False), ("zh-tw", True), ("zh-hk", False)):
            with self.subTest(locale=locale, llm=llm), self.assertRaisesRegex(RuntimeError, "Google translation blocked"):
                traditional.translate(ledger, "fake", "project", locale, ["역"], 100_000_000, use_llm=llm)
        with self.assertRaisesRegex(RuntimeError, "Google translation blocked"):
            traditional.translate_packed_hk(ledger, "fake", "project", ["역"], 100_000_000)
        self.assertEqual(ledger.usage(), {})
        self.assertEqual(ledger.get("zh-hk", "공원"), "公園")

    def test_workflows_leave_provider_jobs_disabled_and_only_run_offline_tools(self):
        for kind in ("pilot", "full"):
            contents = (WORKFLOWS / f"translation-{kind}-run.yml").read_text(encoding="utf-8")
            validation, provider = contents.split("\n  translate:\n")
            self.assertNotIn("secrets.", validation)
            self.assertRegex(provider, r"^(?:    #.*\n)*    if: \$\{\{ false \}\}\n")
            remote = (ROOT / f"scripts/run-translation-{kind}-remote.sh").read_text(encoding="utf-8")
            self.assertLess(remote.index("\nexit 1\n"), remote.index("remote_dir="))
        districts = (WORKFLOWS / "region-name-translation.yml").read_text(encoding="utf-8")
        self.assertNotIn("--translate", districts)
        self.assertNotIn("secrets.", districts)
        rollout = (WORKFLOWS / "traditional-chinese-translation-rollout.yml").read_text(encoding="utf-8")
        self.assertIn('test "$STAGE" = \'audit\'', rollout)
        self.assertIn("python3 - audit --project", rollout)
        self.assertNotIn("python3 - '$STAGE'", rollout)

    def test_no_direct_google_translation_client_in_operations(self):
        for path in [*(ROOT / "scripts").rglob("*"), *WORKFLOWS.glob("*.y*ml")]:
            if path.suffix not in {".py", ".sh", ".mjs", ".cjs", ".yml", ".yaml"} or path.name.startswith("test_"):
                continue
            self.assertNotRegex(path.read_text(encoding="utf-8"),
                                r"(?i)(translation|translate)\.googleapis\.com|google\.cloud\.translate", str(path))


if __name__ == "__main__":
    unittest.main()
