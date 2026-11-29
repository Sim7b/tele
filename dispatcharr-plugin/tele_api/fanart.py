"""Logos and HD backdrops of the movies and series from Fanart.tv, with the key of the plugin (vault): the TVs ask
the plugin, the key never leaves the server. Series are found by their TVDB id, given by TMDB (the TMDB key of the
plugin). Answers are kept a week (a day when nothing was found), only https images of fanart.tv are given back."""

from __future__ import annotations

import json
import logging
import urllib.parse
import urllib.request
from typing import Any, Dict, List, Optional

from . import core, vault

logger = logging.getLogger("plugins.tele_api")

API = "https://webservice.fanart.tv/v3"
MAX_ANSWER = 2_000_000
KEEP = 7 * 24 * 3600
KEEP_MISSING = 24 * 3600
CACHE_KEY = "tele_api:fanart:{}:{}:{}"
IMAGE_HOSTS = ("assets.fanart.tv", "images.fanart.tv")


def _get(url: str) -> Optional[Any]:
    request = urllib.request.Request(url, headers={"Accept": "application/json", "User-Agent": f"Tele API v{core.PLUGIN_VERSION}"})
    try:
        with urllib.request.urlopen(request, timeout=10) as response:  # noqa: S310 (fixed https host)
            return json.loads(response.read(MAX_ANSWER))
    except Exception as error:
        # The address holds the key: only the kind of error is logged
        logger.info("Télé API: Fanart.tv not read (%s)", type(error).__name__)
        return None


def _image(value: Any) -> Optional[str]:
    url = core.to_text(value) if isinstance(value, str) else None
    if not url or len(url) > 400 or not url.startswith("https://"):
        return None
    host = urllib.parse.urlsplit(url).hostname or ""
    return url if host in IMAGE_HOSTS else None


def best(images: Any, language: str) -> Optional[str]:
    """The image of [images] (a Fanart.tv list) in [language], else English, else without text, the most liked."""
    if not isinstance(images, list):
        return None
    rank = {language: 0, "en": 1, "00": 2, "": 2}
    found = []
    for image in images[:200]:
        if not isinstance(image, dict):
            continue
        url = _image(image.get("url"))
        if not url:
            continue
        lang = (core.to_text(image.get("lang")) or "").lower()[:5]
        likes = core.to_int(image.get("likes")) or 0
        found.append((rank.get(lang, 3), -likes, url))
    return min(found)[2] if found else None


def pick(answer: Any, kind: str, language: str) -> Dict[str, Optional[str]]:
    """The logo and the backdrop of a Fanart.tv answer for a movie or a series."""
    if not isinstance(answer, dict):
        return {"logo": None, "backdrop": None}
    if kind == "movie":
        logo = best(answer.get("hdmovielogo"), language) or best(answer.get("movielogo"), language)
        backdrop = best(answer.get("moviebackground"), "00")
    else:
        logo = best(answer.get("hdtvlogo"), language) or best(answer.get("clearlogo"), language)
        backdrop = best(answer.get("showbackground"), "00")
    return {"logo": logo, "backdrop": backdrop}


def _tvdb_id(tmdb_id: str) -> Optional[str]:
    """The TVDB id of the TMDB series [tmdb_id], from TMDB (the key of the plugin)."""
    key = vault.tmdb_key()
    if not key:
        return None
    from . import tmdb

    try:
        answer = tmdb._get(f"/tv/{tmdb_id}/external_ids", {}, key)
    except PermissionError:
        return None
    value = core.to_int((answer or {}).get("tvdb_id"))
    return str(value) if value and value > 0 else None


def artwork(redis_client, kind: str, tmdb_id: str, language: str) -> Dict[str, Optional[str]]:
    """The logo and the backdrop of the movie or series [tmdb_id], kept in redis."""
    empty: Dict[str, Optional[str]] = {"logo": None, "backdrop": None}
    key = vault.fanart_key()
    if not key:
        return empty
    cache_key = CACHE_KEY.format(kind, tmdb_id, language)
    if redis_client is not None:
        try:
            kept = redis_client.get(cache_key)
            if kept:
                value = json.loads(kept)
                if isinstance(value, dict):
                    return {"logo": _image(value.get("logo")), "backdrop": _image(value.get("backdrop"))}
        except Exception:
            pass
    if kind == "movie":
        target = f"movies/{tmdb_id}"
    else:
        tvdb = _tvdb_id(tmdb_id)
        if not tvdb:
            return empty
        target = f"tv/{tvdb}"
    answer = _get(f"{API}/{target}?api_key={urllib.parse.quote(key, safe='')}")
    found = pick(answer, kind, language)
    if redis_client is not None and answer is not None:
        try:
            redis_client.set(cache_key, json.dumps(found), ex=KEEP if (found["logo"] or found["backdrop"]) else KEEP_MISSING)
        except Exception:
            pass
    return found


def test_key(key: str) -> bool:
    """Whether Fanart.tv accepts [key] (a well known movie looked up with it)."""
    answer = _get(f"{API}/movies/603?api_key={urllib.parse.quote(key.strip(), safe='')}")
    return isinstance(answer, dict) and ("hdmovielogo" in answer or "moviebackground" in answer or "name" in answer)
