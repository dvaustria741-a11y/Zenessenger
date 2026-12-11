#!/usr/bin/env python3
"""
Repeats the music_note_length resolvers of MusicNoteLength.kt on a real Messenger APK with androguard, so a shape that
does not match shows up before a patch is pushed.

    py -3.13 -m pip install androguard
    py -3.13 scripts/androguard_mirror_music_note_length.py <base.apk or folder of classes*.dex>

Exit code 0 only when the hooks are found exactly as the Kotlin finder wants them: one poster, one player, one or more
viewers, one ring button and that screen's one stop timer. Names are for the build it runs on.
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
    calls = [(off, o) for off, n, o in code if n == "invoke-interface/range"
             and "Lcom/facebook/presence/note/repository/NotesRepository;->" in o
             and split_params(o[o.rindex("->"):].split("->")[1][o[o.rindex("->"):].split("->")[1].index("("):])[1:2] == [model]]
    if len(calls) != 1:
        return None
    off, out = calls[0]
    start = int(re.search(r"v(\d+) \.\.\. v(\d+)", out).group(1))
    return {"at": f"0x{off:04x}", "model_register": f"v{start + 2}"}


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


def writes(entry, register):
    """Whether the instruction writes the register (either half of a wide result)."""
    _, name, out = entry
    if not name.startswith(("const", "move", "iget", "sget", "aget", "new-", "add", "sub", "mul", "div", "long-", "int-")):
        return False
    first = out.split(",")[0].strip()
    if not re.fullmatch(r"v\d+", first):
        return False
    low = int(first[1:])
    wide = "wide" in name or name.startswith(("long-", "int-to-long")) or "-long" in name
    return register == low or (wide and register == low + 1)


def stop_sites(cls, method):
    code = instructions(method)
    sites = []
    for at in range(1, len(code)):
        off, name, out = code[at]
        if name != "invoke-virtual" or "Ljava/util/Timer;->schedule(Ljava/util/TimerTask; J)V" not in out:
            continue
        timer, task, low, _ = re.findall(r"v\d+", out.split(", L")[0])
        _, load_name, load_out = code[at - 1]
        if load_name != "const-wide/16" or load_out != f"{low}, 30000":
            continue
        for i in range(at - 2, max(-1, at - 9), -1):
            _, made_name, made = code[i]
            if made_name == "invoke-direct" and "-><init>(" in made and made.startswith(f"{task}, "):
                params = split_params(made[made.index("-><init>") + 8:])
                if len(params) == 1:
                    sites.append({"at": f"0x{off:04x}", "screen_register": made.split(",")[1].strip(),
                                  "length_register": low, "screen_type": params[0]})
                    break
    return sites


def ring_sites(cls, method):
    code = instructions(method)
    own = cls.get_name()
    if method.get_name() != "render" or not any(f"{own}->" in o and o.endswith(" " + NOTE) for _, _, o in code):
        return []
    sites = []
    for at, (off, name, out) in enumerate(code):
        if name != "const/16" or not out.endswith(", 30000"):
            continue
        value = out.split(",")[0].strip()
        built = next((i for i in range(at + 1, min(at + 11, len(code))) if code[i][1] == "new-instance"), None)
        if built is None:
            continue
        kind = code[built][2].split(",")[-1].strip()
        puts = [i for i in range(built + 1, min(built + 13, len(code))) if f"{kind}->" in code[i][2]]
        put = next((i for i in puts if code[i][1] == "iput" and code[i][2].startswith(value + ", ")
                    and code[i][2].endswith(" I")), None)
        if put is None or not any(code[i][1] == "iput-boolean" for i in puts):
            continue
        if not any(code[i][2].endswith("Lkotlin/jvm/functions/Function0;") and f"{kind}->" in code[i][2]
                   for i in range(put + 1, min(put + 9, len(code)))):
            continue
        if any(writes(code[i], int(value[1:])) for i in range(at + 1, put)):
            continue
        read = next((i for i in range(at - 1, max(-1, at - 21), -1) if f"{own}->" in code[i][2]), None)
        if read is None:
            continue
        screen = code[read][2].split(",")[1].strip()
        if any(writes(code[i], int(screen[1:])) for i in range(read + 1, put)):
            continue
        sites.append({"at": f"0x{code[put][0]:04x}", "screen_register": screen, "length_register": value})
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
    posts, players, viewers, rings, stops = [], [], [], [], []
    for path in dex_files(sys.argv[1]):
        dex = DEX(open(path, "rb").read())
        for cls in dex.get_classes():
            for method in cls.get_methods():
                if (site := post_site(cls, method)):
                    posts.append((os.path.basename(path), cls.get_name(), method.get_name(), site))
                if (site := player_site(cls, method)):
                    players.append((os.path.basename(path), cls.get_name(), method.get_name(), site))
                if method.get_code() is not None:
                    for site in ring_sites(cls, method):
                        rings.append((os.path.basename(path), cls.get_name(), method.get_name(), site))
                    for site in stop_sites(cls, method):
                        stops.append((os.path.basename(path), cls.get_name(), method.get_name(), site))
                if method.get_code() is not None and cls.get_name() != PLAYER:
                    for site in viewer_sites(cls, method):
                        viewers.append((os.path.basename(path), cls.get_name(), method.get_name(), site))
    screen = rings[0][1] if len(rings) == 1 else None
    stops = [item for item in stops if item[3]["screen_type"] == screen]
    for label, found in (("poster", posts), ("player", players), ("viewer", viewers), ("ring", rings), ("stop", stops)):
        print(f"{label}: {len(found)}")
        for item in found:
            print("   ", *item)
    ok = (len(posts) == 1 and len(players) == 1 and len(viewers) >= 1 and players[0][3]["fits_four_bits"]
          and len(rings) == 1 and len(stops) == 1)
    print("RESULT:", "match" if ok else "NO MATCH, the Kotlin finder would hook nothing")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
