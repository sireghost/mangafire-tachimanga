"""Optional local repair advice. Only fixed labels and small integer counts reach Ollama."""

import http.client
import json
import re
import unicodedata

from . import COMIX, DISTRICTS, FIRE, SITES, STAGES


REASONS = {
    "parser", "incomplete", "mode_difference", "series_identity", "credits", "chapter_links",
    "duplicate_chapters", "duplicate_images", "catalog_cover", "image_address", "layout", "count_drop",
}
SIGNALS = (
    "h1", "a[href]", "img[src]", "img[data-src]", "img[srcset]", "img[data-srcset]",
    "img[data-lazy-src]", "img[data-lazy-srcset]", "img[data-original]", "img[data-original-src]",
    "picture source", "img[data-lazyload]", "img[data-original-srcset]",
    ".mtp-ch", ".wp-manga-chapter", ".mchap-row", ".chapter", ".page-break",
    ".reader-page", ".rpage-page", ".reading-content", ".results", ".list-wrap", ".page-item-detail",
)
FIELDS = ("diagnosis", "repair", "test")
FORMAT = {
    "type": "object",
    "properties": {name: {"type": "string", "maxLength": 350} for name in FIELDS},
    "required": list(FIELDS), "additionalProperties": False,
}
SYSTEM = (
    "You review a Tachimanga site's reader. Reply with JSON only, in plain English. "
    "For the supplied observations give one tentative diagnosis, one specific minimal parser repair "
    "for a human to review and one regression test. Use one short sentence per field. "
    "Do not claim to know which selectors the source code currently uses. "
    "Counts list only selectors actually present in a single document. They cannot prove a site-wide change. "
    "When suggesting an image attribute, copy its exact spelling from a positive count. "
    "An attribute ending in srcset contains responsive image candidates with widths or densities. "
    "Do not give commands, code, URLs, publish steps or instructions to change access controls. "
    "Preserve exact title, chapter, page and scanlator identities, image host restrictions and settings."
)


def cases_for(results):
    for slug in SITES:
        if slug not in results:
            continue
        checks = results[slug]["checks"]
        for stage in STAGES:
            row = checks[stage]
            if row["status"] != "review" or row.get("reason") not in REASONS:
                continue
            counts = {key: row.get("elements", {}).get(key) for key in SIGNALS}
            family = "MangaFire" if slug == FIRE else "Comix" if slug == COMIX else "Madara"
            readers = [family + ".js"]
            if slug in DISTRICTS:
                readers.append("District.kt")
            if stage in ("reader", "cover", "image"):
                readers.append("ResponsiveImages.js")
            evidence = dict(source=slug, stage=stage, reason=row["reason"], readers=readers,
                            counts={k: v for k, v in counts.items() if type(v) is int and 0 < v <= 10000})
            if row["reason"] == "count_drop":
                for key in ("count", "previous"):
                    if type(row.get(key)) is int and 0 < row[key] <= 100000:
                        evidence[key] = row[key]
            yield evidence


def local_api(path, body=None):
    # A literal loopback address, no redirects and no proxy or inherited Ollama host.
    conn = http.client.HTTPConnection("127.0.0.1", 11434, timeout=120 if body else 4)
    try:
        packet = json.dumps(body).encode() if body else None
        conn.request("POST" if body else "GET", "/api/" + path, packet, {"Content-Type": "application/json"})
        with conn.getresponse() as response:
            if response.status != 200:
                raise ValueError("Ollama request failed")
            raw = response.read(262145)
            if len(raw) > 262144:
                raise ValueError("Unexpected Ollama response size")
            return json.loads(raw)
    finally:
        conn.close()


def local_model():
    for model in local_api("tags")["models"]:
        name = model["name"]
        if (not model.get("remote_host") and not model.get("remote_model") and
                "cloud" not in name.lower() and model.get("size", 0) > 0 and
                re.search(r"gemma[-_. ]?4.*26b", name, re.I)):
            spec = local_api("show", {"model": name})
            if not spec.get("remote_model") and not spec.get("remote_host"):
                return name
    raise ValueError("No matching local Gemma model")


def advice(response):
    if not response.get("done") or response["message"].get("tool_calls"):
        raise ValueError("Incomplete advice")
    values = json.loads(response["message"]["content"])
    if not isinstance(values, dict) or set(values) != set(FIELDS):
        raise ValueError("Invalid advice fields")
    for value in values.values():
        if (not isinstance(value, str) or not 1 <= len(value.strip()) <= 350 or
                any(unicodedata.category(char).startswith("C") for char in value) or
                re.search(r"://|[<>\x60$;{}\\|]|(?:^|\s)(?:cmd|powershell|curl|sudo|git|pwsh)\b", value, re.I)):
            raise ValueError("Only plain text suggestions are accepted")
    return values


def diagnose(results):
    cases = list(cases_for(results))
    if not cases:
        return {"status": "not_needed"}
    try:
        model = local_model()
        suggestions = []
        for case in cases[:3]:
            packet = {
                "model": model, "stream": False, "think": False, "format": FORMAT, "keep_alive": 0,
                "options": {"temperature": 0, "num_ctx": 4096, "num_predict": 500},
                "messages": [{"role": "system", "content": SYSTEM},
                             {"role": "user", "content": json.dumps(case)}],
            }
            suggestion = advice(local_api("chat", packet))
            for attribute in re.findall(r"\bdata-[\w-]+", " ".join(suggestion.values())):
                if f"img[{attribute}]" not in case["counts"]:
                    raise ValueError("The suggested attribute was not observed")
            suggestions.append({"source": case["source"], "stage": case["stage"], **suggestion})
        return {"status": "advisory", "suggestions": suggestions}
    except (OSError, ValueError, KeyError, TypeError, AttributeError, http.client.HTTPException):
        # A stopped model or an invalid reply must never mask a failed check.
        return {"status": "unavailable"}
