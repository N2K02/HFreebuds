import unittest
from ui_tour import explicit_github_outage


class ExternalGateTest(unittest.TestCase):
    def test_only_observed_runner_outages(self):
        for label in [
            "Failed to connect to api.github.com/127.0.0.2:443",
            "GitHub is limiting update checks from this network (HTTP 403). Try again in about an hour.",
            "GitHub is limiting update checks from this network (HTTP 429). Try again in about an hour.",
        ]:
            self.assertEqual(explicit_github_outage([label]),label)

    def test_generic_network_and_parser_errors_never_accepted(self):
        for label in ["Could not check for updates", "Metadata parser error", "HTTP 403",
                      "Failed to connect to api.github.com/192.0.2.1:443",
                      "Failed to connect to api.github.com/127.0.0.2:443 extra"]:
            self.assertIsNone(explicit_github_outage([label]))


if __name__=="__main__":
    unittest.main()
