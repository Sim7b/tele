"""Fanart.tv artwork of the plugin."""

import unittest
from unittest import mock

from tele_api import fanart


class FanartTest(unittest.TestCase):
    def test_the_logo_of_the_language_then_english_the_most_liked(self):
        answer = {
            "hdmovielogo": [
                {"url": "https://assets.fanart.tv/fanart/a.png", "lang": "en", "likes": "9"},
                {"url": "https://assets.fanart.tv/fanart/b.png", "lang": "fr", "likes": "1"},
                {"url": "https://assets.fanart.tv/fanart/c.png", "lang": "fr", "likes": "5"},
            ],
            "moviebackground": [{"url": "https://assets.fanart.tv/fanart/bg.jpg", "lang": "", "likes": "2"}],
        }
        self.assertEqual(fanart.pick(answer, "movie", "fr"), {"logo": "https://assets.fanart.tv/fanart/c.png", "backdrop": "https://assets.fanart.tv/fanart/bg.jpg"})
        self.assertEqual(fanart.pick(answer, "movie", "de")["logo"], "https://assets.fanart.tv/fanart/a.png")

    def test_only_https_images_of_fanart(self):
        answer = {"hdtvlogo": [{"url": "http://assets.fanart.tv/x.png", "lang": "en"}, {"url": "https://evil.example/x.png", "lang": "en"}], "showbackground": "nope"}
        self.assertEqual(fanart.pick(answer, "series", "en"), {"logo": None, "backdrop": None})
        self.assertEqual(fanart.pick(None, "movie", "en"), {"logo": None, "backdrop": None})

    def test_nothing_without_a_key(self):
        with mock.patch.object(fanart.vault, "fanart_key", return_value=None), mock.patch.object(fanart, "_get") as get:
            self.assertEqual(fanart.artwork(None, "movie", "603", "en"), {"logo": None, "backdrop": None})
            get.assert_not_called()

    def test_a_series_needs_its_tvdb_id(self):
        with mock.patch.object(fanart.vault, "fanart_key", return_value="k" * 32), mock.patch.object(fanart, "_tvdb_id", return_value=None), \
                mock.patch.object(fanart, "_get") as get:
            self.assertEqual(fanart.artwork(None, "series", "1399", "en"), {"logo": None, "backdrop": None})
            get.assert_not_called()


if __name__ == "__main__":
    unittest.main()
