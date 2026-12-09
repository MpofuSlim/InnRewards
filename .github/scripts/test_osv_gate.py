"""Tests for osv_gate.py: what fails the build and what does not."""

import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import osv_gate  # noqa: E402


def report(groups, packages=60):
    """A report shaped like OSV-Scanner's --format=json --all-packages output."""
    pkgs = [{"package": {"name": f"g:a{i}", "version": "1.0"}} for i in range(packages)]
    for i, (score, label) in enumerate(groups):
        vid = f"GHSA-test-{i}"
        pkgs[i]["vulnerabilities"] = [{
            "id": vid,
            "database_specific": {"severity": label} if label else {},
            "affected": [{"ranges": [{"events": [{"introduced": "0"}, {"fixed": "2.0"}]}]}],
        }]
        pkgs[i]["groups"] = [{"ids": [vid], "aliases": [], "max_severity": score}]
    return {"results": [{"source": {"path": "target/bom.json"}, "packages": pkgs}]}


class GateTest(unittest.TestCase):

    def run_gate(self, data, toml=""):
        with tempfile.TemporaryDirectory() as d:
            rp, cp = os.path.join(d, "r.json"), os.path.join(d, "osv-scanner.toml")
            with open(rp, "w") as f:
                json.dump(data, f)
            with open(cp, "w") as f:
                f.write(toml)
            os.environ.pop("GITHUB_STEP_SUMMARY", None)
            return osv_gate.main(["osv_gate.py", rp, cp])

    def test_noFindings_passes(self):
        self.assertEqual(0, self.run_gate(report([])))

    def test_mediumAndLow_listedButPass(self):
        self.assertEqual(0, self.run_gate(report([("5.3", "MODERATE"), ("2.0", "LOW")])))

    def test_highOrCriticalByScore_fails(self):
        self.assertEqual(1, self.run_gate(report([("7.0", None)])))
        self.assertEqual(1, self.run_gate(report([("9.8", "CRITICAL")])))

    def test_noScore_fallsBackToTheAdvisoryLabel(self):
        self.assertEqual(1, self.run_gate(report([("", "HIGH")])))
        self.assertEqual(0, self.run_gate(report([("", "MODERATE")])))

    def test_unreadableSeverity_failsClosed(self):
        self.assertEqual(1, self.run_gate(report([("", None)])))

    def test_tooFewPackages_fails_soABrokenSbomNeverPasses(self):
        self.assertEqual(1, self.run_gate(report([], packages=3)))
        self.assertEqual(1, self.run_gate({"results": []}))

    def test_missingReport_fails(self):
        with tempfile.TemporaryDirectory() as d:
            cp = os.path.join(d, "c.toml")
            open(cp, "w").close()
            self.assertEqual(1, osv_gate.main(["osv_gate.py", os.path.join(d, "none.json"), cp]))

    def test_aGovernedWaiver_isAccepted(self):
        toml = ('[[IgnoredVulns]]\nid = "GHSA-aaaa-bbbb-cccc"\nignoreUntil = 2027-03-01\n'
                'reason = "@mpofuslim: test scope only, never in an image; no fix released yet"\n')
        self.assertEqual(0, self.run_gate(report([]), toml))

    def test_aWaiverWithoutOwnerReasonOrDate_fails(self):
        for toml in ['[[IgnoredVulns]]\nid = "GHSA-x"\nreason = "@mpofuslim: a long enough reason here"\n',
                     '[[IgnoredVulns]]\nid = "GHSA-x"\nignoreUntil = 2027-03-01\nreason = "fine"\n',
                     '[[IgnoredVulns]]\nid = "GHSA-x"\nignoreUntil = 2027-03-01\n'
                     'reason = "no owner named but a long enough reason"\n']:
            self.assertEqual(1, self.run_gate(report([]), toml), toml)

    def test_severityBands(self):
        self.assertEqual("CRITICAL", osv_gate.severity({"max_severity": "9.0"}, {}))
        self.assertEqual("HIGH", osv_gate.severity({"max_severity": "8.2"}, {}))
        self.assertEqual("MODERATE", osv_gate.severity({"max_severity": "6.9"}, {}))
        self.assertEqual("LOW", osv_gate.severity({"max_severity": "3.1"}, {}))
        self.assertIsNone(osv_gate.severity({"ids": ["X"], "max_severity": ""}, {}))


if __name__ == "__main__":
    unittest.main()
