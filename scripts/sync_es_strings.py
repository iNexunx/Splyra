#!/usr/bin/env python3
"""Keep neutral Spanish (values-es) and language wiring in sync with base strings.

Idempotent helper used locally and by .github/workflows/sync-upstream.yml after
merging upstream changes:
  1. Preserves existing Spanish translations and auto-translates newly added
     upstream keys to neutral Spanish (fallback: English) in base order.
  2. Guarantees every Spanish string has the exact same placeholders as base so
     Android lint (StringFormatMatches) never fails a release build.
  3. Ensures lang_es exists in values/, values-zh/, values-es/.
  4. Ensures `es` is listed in res/xml/locales_config.xml.
  5. Ensures AppLanguage.ES is present in SplyraSettings.kt.

Auto-translation uses deep-translator when available; if unavailable or any
translation fails placeholder validation, the script falls back to English so
the workflow/build never breaks.
"""

from __future__ import annotations

import argparse
import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RES_DIR = ROOT / "app/src/main/res"
BASE_XML = RES_DIR / "values/strings.xml"
ZH_XML = RES_DIR / "values-zh/strings.xml"
ES_DIR = RES_DIR / "values-es"
ES_XML = ES_DIR / "strings.xml"
LOCALES_XML = RES_DIR / "xml/locales_config.xml"
SETTINGS_KT = (
    ROOT
    / "app/src/main/java/com/kulipai/splyra/settings/SplyraSettings.kt"
)

STRING_LINE_RE = re.compile(r'^(\s*)<string name="([^"]+)">(.*?)</string>(\s*)$')
PLACEHOLDER_RE = re.compile(r"%(?:\d+\$)?[a-zA-Z%]")
ES_ENUM_LINE = '    ES("Español", "es", R.string.lang_es),'
ES_LOCALE_LINE = '    <locale android:name="es" />'
ES_LANG_LINE = '    <string name="lang_es">Español</string>'

# Brand / autonym labels that must not be translated.
FIXED_ES_VALUES = {
    "app_name": "Splyra",
    "lang_zh_cn": "简体中文",
    "lang_en": "English",
    "lang_es": "Español",
    # Command/technical hints: keep literal.
    "about_terminal_hint": "help() / 1 + 1",
}

# Values that are intentionally identical in Spanish (technical names/codes).
KEEP_SAME_VALUES = {
    "Material 3",
    "DexKit",
    "IL2CPP",
    "Sandbox",
    "Local",
    "SAF",
    "Error",
    "OK",
    "ID",
    "URL",
    "API",
    "Auto",
    "lua…",
}


def is_translation_invariant(text: str) -> bool:
    """True when text has no meaningful translatable content (only placeholders/symbols/codes)."""
    # Command/code-like hints should not be machine-translated.
    if re.search(r"\b[A-Za-z_]+\(\)", text):
        return True
    # Remove Android format placeholders and common escapes.
    stripped = PLACEHOLDER_RE.sub("", text)
    stripped = stripped.replace("\\n", " ").replace("\\t", " ").replace("\\'", "'").replace('\"', '"')
    # Keep only letters/spaces for word detection.
    words = re.findall(r"[A-Za-zÀ-ÿ]{2,}", stripped)
    if not words:
        return True
    # Single short/common tokens that are typically identical in ES.
    same_words = {"auto", "local", "error", "ok", "id", "url", "api", "saf", "dexkit", "il2cpp", "sandbox", "lua", "commits", "commit"}
    norm = [w.lower() for w in words]
    return all(w in same_words for w in norm)


def decode_android_text(raw: str) -> str:
    s = raw
    s = s.replace(r"\n", "\n").replace(r"\t", "\t")
    s = s.replace(r"\'", "'").replace(r'\"', '"')
    s = s.replace(r"\\", "\\")
    s = s.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
    return s


def encode_android_text(text: str) -> str:
    s = text
    s = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    s = s.replace("\\", r"\\")
    s = s.replace("\n", r"\n").replace("\t", r"\t")
    s = s.replace("'", r"\'").replace('"', r"\"")
    return s


def placeholders(text: str) -> list[str]:
    return sorted(p for p in PLACEHOLDER_RE.findall(text) if p != "%%")


def parse_string_lines(text: str) -> dict[str, str]:
    result: dict[str, str] = {}
    for line in text.splitlines():
        m = STRING_LINE_RE.match(line)
        if m:
            result[m.group(2)] = decode_android_text(m.group(3))
    return result


def write_if_changed(path: Path, content: str, check: bool, changes: list[str]) -> None:
    old = path.read_text(encoding="utf-8") if path.exists() else None
    if old == content:
        return
    changes.append(str(path.relative_to(ROOT)))
    if not check:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")


def ensure_lang_es_in_xml(path: Path, check: bool, changes: list[str]) -> None:
    text = path.read_text(encoding="utf-8")
    if 'name="lang_es"' in text:
        # Normalize its value to Español on a single line if needed.
        new_text = re.sub(
            r'([ \t]*<string name="lang_es">).*?(</string>)',
            r"\g<1>Español\g<2>",
            text,
            count=1,
        )
        write_if_changed(path, new_text, check, changes)
        return
    new_text, n = re.subn(
        r'(\n[ \t]*<string name="lang_en">.*?</string>)',
        lambda m: m.group(1) + "\n" + ES_LANG_LINE,
        text,
        count=1,
    )
    if n == 0:
        new_text = text.replace("</resources>", ES_LANG_LINE + "\n</resources>")
    write_if_changed(path, new_text, check, changes)


def protect_placeholders(text: str) -> tuple[str, list[str]]:
    tokens: list[str] = []

    def repl(m: re.Match[str]) -> str:
        token = m.group(0)
        if token == "%%":
            return token
        tokens.append(token)
        return f"[[PH{len(tokens)-1}]]"

    return PLACEHOLDER_RE.sub(repl, text), tokens


def restore_placeholders(text: str, tokens: list[str]) -> str:
    out = text
    for i, tok in enumerate(tokens):
        out = out.replace(f"[[PH{i}]]", tok)
        out = out.replace(f"[[PH {i}]]", tok)
        out = out.replace(f"[[ PH{i} ]]", tok)
        out = out.replace(f"[PH{i}]", tok)
    return out


def _translate_google_gtx(text: str) -> str | None:
    """Best-effort translation via Google's public gtx endpoint (stdlib only)."""
    try:
        import json
        import urllib.parse
        import urllib.request

        url = "https://translate.googleapis.com/translate_a/single?" + urllib.parse.urlencode(
            {"client": "gtx", "sl": "en", "tl": "es", "dt": "t", "q": text}
        )
        req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
        with urllib.request.urlopen(req, timeout=15) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        parts = data[0] if isinstance(data, list) and data else []
        out = "".join(p[0] for p in parts if isinstance(p, list) and p and isinstance(p[0], str))
        return out or None
    except Exception:
        return None


def auto_translate_map(texts: dict[str, str]) -> dict[str, str]:
    """Translate missing English strings to neutral Spanish.

    Returns only entries that translated successfully and preserve placeholders.
    On any failure (missing dependency/network), returns an empty/partial map so
    callers can safely fall back to English.
    """
    if not texts:
        return {}
    if os.environ.get("SPLYRA_NO_AUTO_TRANSLATE") == "1":
        return {}

    out: dict[str, str] = {}
    keys = list(texts.keys())

    # Preferred backend: deep-translator (if installed).
    translator = None
    try:
        from deep_translator import GoogleTranslator  # type: ignore

        translator = GoogleTranslator(source="en", target="es")
    except Exception:
        translator = None

    batch_size = 25
    for start in range(0, len(keys), batch_size):
        batch_keys = keys[start : start + batch_size]
        protected: list[str] = []
        token_lists: list[list[str]] = []
        for k in batch_keys:
            ptxt, toks = protect_placeholders(texts[k])
            protected.append(ptxt)
            token_lists.append(toks)

        translated_batch: list[str] | None = None
        if translator is not None:
            try:
                translated_batch = translator.translate_batch(protected)
            except Exception:
                translated_batch = None
            if translated_batch is None or len(translated_batch) != len(protected):
                translated_batch = []
                ok = True
                for item in protected:
                    try:
                        translated_batch.append(translator.translate(item))
                    except Exception:
                        ok = False
                        break
                if not ok or len(translated_batch) != len(protected):
                    translated_batch = None

        # Fallback backend: stdlib gtx endpoint (no dependency).
        if translated_batch is None:
            translated_batch = []
            for item in protected:
                tr = _translate_google_gtx(item)
                if tr is None:
                    translated_batch = None
                    break
                translated_batch.append(tr)

        if translated_batch is None:
            continue

        for k, src, tr_text, toks in zip(
            batch_keys, [texts[k] for k in batch_keys], translated_batch, token_lists
        ):
            if not isinstance(tr_text, str) or not tr_text.strip():
                continue
            restored = restore_placeholders(tr_text, toks)
            # Never accept a translation that breaks placeholders.
            if placeholders(restored) != placeholders(src):
                continue
            out[k] = restored
    return out


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--check",
        action="store_true",
        help="Do not modify files; exit 1 if any file is out of sync.",
    )
    parser.add_argument(
        "--no-translate",
        action="store_true",
        help="Do not auto-translate missing strings; use English fallback.",
    )
    args = parser.parse_args()
    changes: list[str] = []

    # 1. Base + zh lang_es
    ensure_lang_es_in_xml(BASE_XML, args.check, changes)
    ensure_lang_es_in_xml(ZH_XML, args.check, changes)

    # 2. values-es/strings.xml aligned with base keys/order
    base_text = BASE_XML.read_text(encoding="utf-8")
    base_strings = parse_string_lines(base_text)
    existing_es = (
        parse_string_lines(ES_XML.read_text(encoding="utf-8"))
        if ES_XML.exists()
        else {}
    )

    out_lines: list[str] = []
    used: set[str] = set()
    fallback_keys: list[str] = []
    needs_translation: dict[str, str] = {}

    for line in base_text.splitlines(keepends=True):
        raw_line = line.rstrip("\r\n")
        m = STRING_LINE_RE.match(raw_line)
        if not m:
            continue
        key = m.group(2)
        base_val = base_strings[key]
        if key in FIXED_ES_VALUES:
            continue
        if key in existing_es:
            cand = existing_es[key]
            if placeholders(cand) != placeholders(base_val):
                fallback_keys.append(key)
                if not is_translation_invariant(base_val):
                    needs_translation[key] = base_val
                continue
            # Keep existing Spanish translation, but if it is still identical to
            # English (likely an old fallback), try auto-translation.
            if (
                cand == base_val
                and base_val not in KEEP_SAME_VALUES
                and not is_translation_invariant(base_val)
                and re.search(r"[A-Za-z]", base_val)
            ):
                fallback_keys.append(key)
                needs_translation[key] = base_val
            continue
        fallback_keys.append(key)
        if not is_translation_invariant(base_val):
            needs_translation[key] = base_val

    translated: dict[str, str] = {}
    # --check reports drift without mutating files; avoid network/translation side effects.
    if needs_translation and not args.no_translate and not args.check:
        translated = auto_translate_map(needs_translation)
    elif needs_translation and not args.no_translate and args.check:
        # Report as out of sync: these keys can be auto-translated by a real run.
        changes.append(f"{ES_XML.relative_to(ROOT)} (pending auto-translation for {len(needs_translation)} key(s))")

    for line in base_text.splitlines(keepends=True):
        raw_line = line.rstrip("\r\n")
        newline = "\n" if line.endswith("\n") else ""
        m = STRING_LINE_RE.match(raw_line)
        if m:
            indent, key = m.group(1), m.group(2)
            base_val = base_strings[key]
            if key in FIXED_ES_VALUES:
                es_val = FIXED_ES_VALUES[key]
            elif key in translated and placeholders(translated[key]) == placeholders(base_val):
                es_val = translated[key]
            elif key in existing_es and placeholders(existing_es[key]) == placeholders(base_val):
                es_val = existing_es[key]
            else:
                es_val = base_val
            out_lines.append(f'{indent}<string name="{key}">{encode_android_text(es_val)}</string>\n')
            used.add(key)
        else:
            out_lines.append(line if newline else raw_line)

    missing_in_out = set(base_strings) - used
    if missing_in_out:
        raise RuntimeError(f"Keys lost while rendering values-es: {sorted(missing_in_out)}")

    write_if_changed(ES_XML, "".join(out_lines), args.check, changes)

    # Validate resulting XML files parse and keys match exactly.
    keys_en = [
        el.attrib["name"]
        for el in ET.parse(BASE_XML).getroot()
        if el.tag == "string"
    ]
    keys_es = [
        el.attrib["name"]
        for el in ET.parse(ES_XML).getroot()
        if el.tag == "string"
    ]
    keys_zh = [
        el.attrib["name"]
        for el in ET.parse(ZH_XML).getroot()
        if el.tag == "string"
    ]
    if keys_en != keys_es or keys_en != keys_zh:
        raise RuntimeError(
            f"Locale key mismatch: base={len(keys_en)} es={len(keys_es)} zh={len(keys_zh)}"
        )

    # 3. locales_config.xml
    loc_text = LOCALES_XML.read_text(encoding="utf-8")
    if 'android:name="es"' not in loc_text:
        if '    <locale android:name="en" />\n' in loc_text:
            loc_new = loc_text.replace(
                '    <locale android:name="en" />\n',
                '    <locale android:name="en" />\n' + ES_LOCALE_LINE + "\n",
                1,
            )
        else:
            loc_new = loc_text.replace("</locale-config>", ES_LOCALE_LINE + "\n</locale-config>")
        write_if_changed(LOCALES_XML, loc_new, args.check, changes)
    ET.parse(LOCALES_XML)

    # 4. AppLanguage enum in SplyraSettings.kt
    kt_text = SETTINGS_KT.read_text(encoding="utf-8")
    if not re.search(r'^\s*ES\("Español",\s*"es",\s*R\.string\.lang_es\),', kt_text, re.M):
        kt_new, n = re.subn(
            r'^([ \t]*)EN\("English",\s*"en",\s*R\.string\.lang_en\),[ \t]*$',
            lambda m: m.group(0) + "\n" + ES_ENUM_LINE,
            kt_text,
            count=1,
            flags=re.M,
        )
        if n == 0:
            raise RuntimeError("Could not find AppLanguage.EN entry in SplyraSettings.kt")
        write_if_changed(SETTINGS_KT, kt_new, args.check, changes)

    if changes:
        mode = "Out of sync" if args.check else "Updated"
        print(f"{mode} files ({len(changes)}): {', '.join(changes)}")
        if fallback_keys:
            auto = [k for k in fallback_keys if k in translated]
            still = [k for k in fallback_keys if k not in translated]
            if auto:
                print(f"Auto-translated to Spanish: {len(auto)} key(s)")
            if still:
                print(
                    f"Spanish strings filled from English for {len(still)} new/unmatched keys: "
                    + ", ".join(still[:20])
                    + (" ..." if len(still) > 20 else "")
                )
        return 1 if args.check else 0

    print("Spanish strings and language wiring are fully in sync.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
