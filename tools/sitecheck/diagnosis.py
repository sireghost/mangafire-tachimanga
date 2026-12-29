"""Opt-in repair advice. Only predefined labels and bounded counts go to a model."""

import http.client
import json
import re
import unicodedata

from . import COMIX, DISTRICTS, FIRE, SITES, STAGES


REASONS = {
    "parser", "incomplete", "mode_difference", "series_identity", "credits", "chapter_links",
    "duplicate_chapters", "duplicate_images", "catalog_cover", "image_address", "layout", "count_drop", "release_change",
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
    "A count drop or release change may be deliberate. Verify missing items before recommending changes. "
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
            if row["reason"] in ("count_drop", "release_change"):
                for key in ("count", "previous", "missing"):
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


def validate_advice(values):
    if not isinstance(values, dict) or set(values) != set(FIELDS):
        raise ValueError("Invalid advice fields")
    for value in values.values():
        if (not isinstance(value, str) or not value.strip() or len(value) > 350 or
                any(unicodedata.category(char).startswith("C") for char in value) or
                re.search(r"://|[<>\x60$;{}\\|]|\bsk-|\bBearer\s|(?:^|\s)(?:cmd|powershell|curl|sudo|git|pwsh)\b",
                          value, re.I)):
            raise ValueError("Only plain text suggestions are accepted")
    return values


def advice(response):
    if not response.get("done") or response["message"].get("tool_calls"):
        raise ValueError("Incomplete advice")
    return validate_advice(json.loads(response["message"]["content"]))


def local_suggestions(cases):
    model = local_model()
    for case in cases:
        packet = {
            "model": model, "stream": False, "think": False, "format": FORMAT, "keep_alive": 0,
            "options": {"temperature": 0, "num_ctx": 4096, "num_predict": 500},
            "messages": [{"role": "system", "content": SYSTEM},
                         {"role": "user", "content": json.dumps(case)}],
        }
        yield advice(local_api("chat", packet))


class OpenAIError(Exception):
    """An HTTP failure, with no request or response text."""


def openai_suggestions(cases, key):
    """Make one bounded HTTPS request, without redirects, tools or retries."""
    names = {f"case_{n}": case for n, case in enumerate(cases, 1)}
    schema = {
        "type": "object", "properties": {name: FORMAT for name in names},
        "required": list(names), "additionalProperties": False,
    }
    packet = {
        "model": "gpt-6-luna", "store": False, "reasoning": {"effort": "none"},
        "max_output_tokens": 600 * len(cases),
        "instructions": SYSTEM + " Assess each named case independently using only its own counts.",
        "input": json.dumps(names),
        "text": {"format": {"type": "json_schema", "name": "site_advice", "strict": True, "schema": schema}},
    }
    conn = http.client.HTTPSConnection("api.openai.com", timeout=30)
    try:
        conn.request("POST", "/v1/responses", json.dumps(packet).encode(),
                     {"Authorization": "Bearer " + key, "Content-Type": "application/json"})
        with conn.getresponse() as response:
            if response.status != 200:
                # API error bodies can include sensitive details. Keep only the status.
                raise OpenAIError(response.status)
            raw = response.read(262145)
            if len(raw) > 262144:
                raise ValueError("Unexpected response size")
    finally:
        conn.close()
    data = json.loads(raw)
    if data["status"] != "completed" or data.get("error") or data.get("incomplete_details"):
        raise ValueError("Incomplete response")
    # The Responses API can include reasoning items before an assistant message.
    message, = [item for item in data["output"] if item["type"] != "reasoning"]
    if message["type"] != "message" or message["role"] != "assistant" or message["status"] != "completed":
        raise ValueError("Expected one completed assistant message")
    content, = message["content"]
    if content["type"] != "output_text" or not isinstance(content["text"], str):
        raise ValueError("No advice returned")
    values = json.loads(content["text"])
    if not isinstance(values, dict) or values.keys() != names.keys():
        raise ValueError("Mismatched cases")
    for name in names:
        suggestion = validate_advice(values[name])
        if any(key in value for value in suggestion.values()):
            raise ValueError("Unexpected key in advice")
        yield suggestion


def diagnose(results, *, provider, api_key=None):
    cases = list(cases_for(results))[:3]
    if not cases:
        return {"status": "not_needed"}
    try:
        if provider == "openai":
            if not api_key or not re.fullmatch(r"[!-~]{1,512}", api_key):
                return {"status": "unavailable", "reason": "missing_key"}
            responses = openai_suggestions(cases, api_key)
        elif provider == "gemma":
            responses = local_suggestions(cases)
        else:
            raise ValueError("Unknown provider")
        suggestions = []
        for case, suggestion in zip(cases, responses, strict=True):
            for attribute in re.findall(r"(?<![\w-])(?:data-[\w-]+|src(?:set)?)\b", " ".join(suggestion.values()), re.I):
                if f"img[{attribute}]" not in case["counts"]:
                    raise ValueError("The suggested attribute was not observed")
            suggestions.append({"source": case["source"], "stage": case["stage"], **suggestion})
        return {"status": "advisory", "suggestions": suggestions}
    except OpenAIError as problem:
        return {"status": "unavailable", "http": problem.args[0]}
    except (OSError, ValueError, KeyError, TypeError, AttributeError, RecursionError, http.client.HTTPException):
        # A stopped model or an invalid reply must never mask a failed check.
        return {"status": "unavailable"}
