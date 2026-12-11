#!/usr/bin/env python3
"""
Repeats the music_note_length resolvers of MusicNoteLength.kt on a real Messenger APK with androguard, so a shape that
does not match shows up before a patch is pushed.

    py -3.13 -m pip install androguard
    py -3.13 scripts/androguard_mirror_music_note_length.py <base.apk or folder of classes*.dex>

Exit code 0 only when the poster hook, the player hook and at least one viewer hook are each found exactly as the
Kotlin finder wants them (one poster, one player, one or more viewers). Names are for the build it runs on.
"""
from __future__ import annotations

import glob
import os
import re
import sys
import tempfile
import zipfile

from loguru import logger

logger.remove()
from androguard.core.dex import DEX  # noqa: E402

TASK = "Lcom/facebook/presence/note/ui/creation/NotesCreationFragment$createNote$2;"
PLAYER = "Lcom/facebook/presence/note/music/player/NotesMusicGrootComponent$Companion;"
NOTE = "Lcom/facebook/presence/api/model/Note;"
NOTE_TYPE = "Lcom/facebook/presence/api/model/NoteTypeEnum;"
STRING = "Ljava/lang/String;"


def instructions(method):
    code = method.get_code()
    if code is None:
        return []
    out, offset = [], 0
    for ins in code.get_bc().get_instructions():
        out.append((offset, ins.get_name(), ins.get_output()))
        offset += ins.get_length() // 2
    return out


def split_params(descriptor: str) -> list[str]:
    inside = descriptor[1:descriptor.index(")")]
    return re.findall(r"\[*(?:[BCDFIJSZ]|L[^;]+;)", inside)


def post_site(cls, method):
    if cls.get_name() != TASK or method.get_name() != "invokeSuspend":
        return None
    code = instructions(method)
    model = next((m.group(1) for _, _, o in code if (m := re.search(r"->\$noteMutatorModel (L[^;]+;)", o))), None)
    if model is None:
        return None
    calls = [(off, o) for off, n, o in code if n.startswith("invoke-direct/range") and f"{model}-><init>(" in o]
    if len(calls) != 1:
        return None
    off, out = calls[0]
    params = split_params(out[out.index("<init>") + 6:out.index(")V") + 2])
    regs = re.search(r"v(\d+) \.\.\. v(\d+)", out)
    words = 1 + sum(2 if p in ("J", "D") else 1 for p in params)
    if int(regs.group(2)) - int(regs.group(1)) + 1 != words or len(params) < 11:
        return None
    if params[1] != NOTE_TYPE or params[10] != STRING:
        return None
    if any(not params[i].startswith("L") or params[i] == STRING for i in range(10)):
        return None
    start = int(regs.group(1))
    return {"at": f"0x{off:04x}", "range": f"v{start + 2}..v{start + 11}"}


def viewer_sites(cls, method):
    code = instructions(method)
    sites = []
    for i, (off, name, out) in enumerate(code):
        if name != "const-wide/16" or not out.rstrip().endswith(", 30000"):
            continue
        low = out.split(",")[0].strip()
        window = code[i + 1:i + 15]
        built = next((o for _, n, o in window if n == "new-instance"), None)
        if built is None:
            continue
        built_type = built.split(",")[-1].strip()
        put = next(((k, code[k]) for k in range(i + 1, min(i + 15, len(code))) if code[k][1] == "iput-wide"
                    and low in code[k][2].split(",")[0] and f"{built_type}->" in code[k][2]), None)
        if put is None:
            continue
        k, (poff, _, pout) = put
        low_n = int(low[1:])
        if low_n > 255 or any(re.match(rf"v({low_n}|{low_n + 1}),", code[m][2]) and code[m][1].startswith(("const", "move", "iget", "new-", "add", "sub", "mul", "div", "long-", "int-", "float-", "double-", "sget"))
                              for m in range(i + 1, k)):
            continue
        card = pout.split(",")[1].strip()
        read = next(((j, code[j]) for j in range(i - 1, max(-1, i - 61), -1) if f"{NOTE}->" in code[j][2]), None)
        if read is None:
            continue
        j, (roff, _, rout) = read
        sites.append({"literal": f"0x{off:04x}", "hook_before": f"0x{roff:04x}", "note_register": rout.split(",")[1].strip(),
                      "length_hook_before": f"0x{poff:04x}", "length_register": low, "card_register": card})
    return sites


def player_site(cls, method):
    if cls.get_name() != PLAYER:
        return None
    desc = method.get_descriptor()
    params = split_params(desc)
    static = "static" in method.get_access_flags_string()
    if not static or len(params) != 7:
        return None
    if params[2] != "Ljava/lang/Integer;" or params[3:6] != [STRING] * 3 or params[6] != "I":
        return None
    regs = method.get_code().get_registers_size()
    return {"registers": regs, "p6_register": f"v{regs - 1}", "fits_four_bits": regs - 1 <= 15}


def dex_files(path):
    if os.path.isdir(path):
        return sorted(glob.glob(os.path.join(path, "classes*.dex")))
    folder = tempfile.mkdtemp()
    with zipfile.ZipFile(path) as apk:
        names = [n for n in apk.namelist() if re.fullmatch(r"classes\d*\.dex", n)]
        apk.extractall(folder, names)
    return sorted(glob.glob(os.path.join(folder, "classes*.dex")))


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__)
        return 2
    posts, players, viewers = [], [], []
    for path in dex_files(sys.argv[1]):
        dex = DEX(open(path, "rb").read())
        for cls in dex.get_classes():
            for method in cls.get_methods():
                if (site := post_site(cls, method)):
                    posts.append((os.path.basename(path), cls.get_name(), method.get_name(), site))
                if (site := player_site(cls, method)):
                    players.append((os.path.basename(path), cls.get_name(), method.get_name(), site))
                if method.get_code() is not None and cls.get_name() != PLAYER:
                    for site in viewer_sites(cls, method):
                        viewers.append((os.path.basename(path), cls.get_name(), method.get_name(), site))
    for label, found in (("poster", posts), ("player", players), ("viewer", viewers)):
        print(f"{label}: {len(found)}")
        for item in found:
            print("   ", *item)
    ok = len(posts) == 1 and len(players) == 1 and len(viewers) >= 1 and players[0][3]["fits_four_bits"]
    print("RESULT:", "match" if ok else "NO MATCH, the Kotlin finder would hook nothing")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
