"""Test vectors for the Kotlin port of ICLOUD-SDK's notes_doc: synthetic notes only."""
import base64, gzip, os, importlib.util, json, random, sys, types, zlib
SDK = os.environ["ICLOUD_SDK"]  # a checkout of the private ICLOUD-SDK
pkg = types.ModuleType("icloud"); pkg.__path__ = [SDK + "/src/icloud"]; sys.modules["icloud"] = pkg
exc = types.ModuleType("icloud.exceptions")
class ParseError(Exception): pass
exc.ParseError = ParseError; sys.modules["icloud.exceptions"] = exc
spec = importlib.util.spec_from_file_location("icloud.notes_doc", SDK + "/src/icloud/notes_doc.py")
nd = importlib.util.module_from_spec(spec); sys.modules["icloud.notes_doc"] = nd; spec.loader.exec_module(nd)
NoteDocument, Paragraph, ReadOnlyNote = nd.NoteDocument, nd.Paragraph, nd.ReadOnlyNote
_char, _int, _sub = nd._char, nd._int, nd._sub
src = open(SDK + "/tests/test_notes_doc.py").read()
helpers = src[src.index("DEVICE = "):src.index("# -- reading")]
exec(helpers, globals())

counter = [0]
def fake_urandom(n):
    counter[0] += 1
    return bytes([counter[0] & 0xFF]) * n
nd.os = types.SimpleNamespace(urandom=fake_urandom)

TABLET = bytes.fromhex("a3e1c07b5d2f4e8996b1f0c2d4e6a8b0")
EARLY = bytes.fromhex("0102030405060708090a0b0c0d0e0f10")

def raw(packed):
    d = base64.b64decode(packed)
    return gzip.decompress(d) if d[:2] == b"\x1f\x8b" else zlib.decompress(d)

def para(p): return [p.text, p.kind, p.checked]

parse_cases, edit_cases = [], []

def add_parse(name, packed):
    try:
        d = NoteDocument.parse(packed)
        parse_cases.append({"name": name, "packed": packed, "paragraphs": [para(p) for p in d.paragraphs()],
                            "readOnly": d.read_only is not None})
    except ParseError:
        parse_cases.append({"name": name, "packed": packed, "error": "parse"})

def add_edit(name, packed, target, replica):
    counter[0] = 0
    case = {"name": name, "packed": packed, "target": [para(p) for p in target], "replica": replica.hex()}
    try:
        out = NoteDocument.parse(packed).edit(target, replica)
        case["expected"] = base64.b64encode(raw(out.encode())).decode()
        case["paragraphs"] = [para(p) for p in out.paragraphs()]
    except ReadOnlyNote:
        case["error"] = "readonly"
    except (ValueError, ParseError):
        case["error"] = "invalid"
    edit_cases.append(case)
    return case

# Reading
add_parse("shopping", device_note(SHOPPING))
add_parse("trailing newline", device_note(SHOPPING, trailing_newline=True))
add_parse("emoji", device_note(["Lista 🍞", "", "🥒 gurka", "ägg"]))
add_parse("heading is other", device_note(SHOPPING, style={2: 1}))
add_parse("bulleted is other", device_note(SHOPPING, style={2: 101}))
add_parse("indent field 4", device_note(SHOPPING, style_extra={2: _int(4, 1)}))
add_parse("direction field 3", device_note(SHOPPING, style_extra={3: _int(3, 1)}))
add_parse("a link", device_note(SHOPPING, run_extra=_sub(9, b"https://example.com")))
add_parse("data detector", device_note(SHOPPING, run_extra=_sub(9, b"x-apple-data-detectors://1")))
add_parse("attachment in note", device_note(SHOPPING, note_extra=_sub(6, b"x")))
add_parse("branching history", device_note(SHOPPING, kids={1: [2, 3]}))
add_parse("text count too low", device_note(SHOPPING, clock=3))
add_parse("garbage", "bm90IGEgbm90ZQ==")
for i in range(3):
    add_parse(f"web app checklist {i}", NoteDocument.parse(device_note(SHOPPING)).edit(checklist(SHOPPING, {2} if i else set()), US).encode())

# Editing: the SDK's own random walk, then the same from the tablet's writer id
for replica, seed, label in ((US, 20261123, "sdk"), (TABLET, 7, "tablet"), (EARLY, 99, "early writer")):
    rng = random.Random(seed)
    words = ["mjölk", "gurka", "tomat", "ost", "bröd", "🥒", "kaffe · 59,90 kr", "", "ägg 12", "a b"]
    packed = device_note(SHOPPING, style_extra={3: _int(3, 1)})
    target = checklist(SHOPPING)
    c = add_edit(f"{label} 0", packed, target, replica)
    packed = base64.b64encode(zlib.compress(base64.b64decode(c["expected"]))).decode()
    for step in range(1, 90):
        lines = list(target)
        for _ in range(rng.randint(1, 3)):
            i = rng.randrange(2, len(lines) + 1)
            action = rng.choice(["add", "drop", "type", "tick", "plain", "cut"])
            if action == "add" or len(lines) <= 3:
                lines.insert(i, Paragraph(rng.choice(words), rng.choice(["checklist", "body"])))
            elif action == "drop":
                del lines[min(i, len(lines) - 1)]
            else:
                j = min(i, len(lines) - 1)
                p = lines[j]
                if action == "type":
                    cut = rng.randint(0, len(p.text))
                    lines[j] = Paragraph(p.text[:cut] + rng.choice(words) + p.text[cut:], p.kind, p.checked)
                elif action == "cut" and p.text:
                    a = rng.randint(0, len(p.text) - 1)
                    lines[j] = Paragraph(p.text[:a] + p.text[a + 1:], p.kind, p.checked)
                elif action == "tick":
                    lines[j] = Paragraph(p.text, "checklist", not p.checked)
                else:
                    lines[j] = Paragraph(p.text, "body")
        c = add_edit(f"{label} {step}", packed, lines, replica)
        assert "expected" in c, c
        packed = base64.b64encode(zlib.compress(base64.b64decode(c["expected"]))).decode()
        target = lines

# A long line replaced whole
long_old = "x" * 600
long_new = "y" * 600
p = device_note(["Lång", "", long_old])
add_edit("long line", p, [Paragraph("Lång", "title"), Paragraph("", "body"), Paragraph(long_new, "body")], TABLET)
# Refusals
base = device_note(SHOPPING)
ok = [Paragraph(t, "title" if i == 0 else "body") for i, t in enumerate(SHOPPING)]
add_edit("plain body", base, ok, TABLET)
add_edit("title changed", base, [Paragraph("Lidl", "title")] + ok[1:], TABLET)
add_edit("other kind", base, ok[:2] + [Paragraph("x", "other")], TABLET)
add_edit("ticked body", base, ok[:2] + [Paragraph("x", "body", True)], TABLET)
add_edit("newline in line", base, ok[:2] + [Paragraph("a\nb", "body")], TABLET)
add_edit("read-only note", device_note(SHOPPING, style={2: 101}), ok, TABLET)
add_edit("clear everything", base, ok[:1], TABLET)

json.dump({"parse": parse_cases, "edit": edit_cases}, open(sys.argv[1], "w"), ensure_ascii=False, indent=0)
print(len(parse_cases), len(edit_cases), sum("error" in c for c in edit_cases))
