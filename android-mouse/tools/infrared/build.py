"""Build offline profiles. See README.md for pinned MIT sources and the host decoder."""
import base64
import collections
import ctypes
import hashlib
import io
import itertools
import json
import pathlib
import struct
import sys
import zlib

ROOT = pathlib.Path(sys.argv[1]) / "app/src/main/assets"
LIB = ctypes.CDLL(str(pathlib.Path(sys.argv[2]).resolve()))
DEST = pathlib.Path(sys.argv[3])
DEST.mkdir(parents=True, exist_ok=True)
buf = (ctypes.c_uint16 * 2048)()

# IRext key numbers, using the mappings in SimpleRemote (MIT).
NAV = "up down left right ok"
TV = "power mute " + NAV + " vol_up vol_down back input menu "
STB = TV + "ch_up ch_down 0 1 2 3 4 5 6 7 8 9"
MEDIA = "power " + NAV + " vol_up vol_down "
FAN = "power - - - - - speed_up speed_down swing speed mode"
KEYS = {
    2: TV + "home settings 0 1 2 3 4 5 6 7 8 9",
    3: STB, 4: MEDIA + "back menu home", 5: STB,
    6: MEDIA + "play pause eject rew ff menu", 7: FAN,
    8: MEDIA + "zoom_out menu zoom_in back", 9: MEDIA + "mute menu",
    10: "power color1 color2 color3 color4 white bright_up bright_down on rainbow off",
    11: STB, 12: "power up down left right play stop - auto spot speed timer dock schedule",
    13: "power - - - - ion - - auto speed mode timer light", 14: FAN,
}
MODES = ["cool", "heat", "auto", "fan_only", "dry"]
FANS = ["auto", "low", "mid", "high"]


def read(path):
    return json.loads((ROOT / path).read_text(encoding="utf8"))


def signal(values, repeats=0, hz=38000):
    if not values or any(t < 0 for t in values):
        return None
    frame = [max(1, t) for t in values]
    if len(frame) % 2 == 0:
        frame[-1] = min(frame[-1], 100000)
    seq = frame[:]
    for _ in range(repeats):
        extra = ([40000] if len(seq) % 2 else []) + frame
        if sum(seq) + sum(extra) >= 2000000:
            break
        seq.extend(extra)
    if sum(seq) >= 2000000 or len(seq) > 8192:
        return None
    return struct.pack(">IH%dI" % len(seq), hz, len(seq), *seq)


def decode(data, cat, sub, key, power=0, mode=0, temp=8, fan=0, swing=1):
    n = LIB.decode(data, len(data), cat, sub, key, power, mode, temp, fan, swing, buf)
    return signal(buf[:n]) if n else None


def device(entry):
    data = (ROOT / "ir_irext" / (entry["file"] + ".bin")).read_bytes()
    keys = KEYS[entry["ic"]].split()
    return {keys[k]: decode(data, entry["ic"], entry["sub"], k)
            for k in entry["k"] if k < len(keys) and keys[k] != "-"}


# 0x11D3 系列。旧的 4585 文件把校验固定在 0x22，只有少数状态能被接收。
# 根据完整状态重新编码 56 位帧。时序、功能位和实录参考见 README.md。
SKYWORTH_ID = "irext:创维:new_ac_4585"


def skyworth(standard):
    def encode(mode, temp, fan, swing, on=True):
        # 按字节低位在前，末字节随温度、摆风、电源等一起变化。
        op = {"auto": 0, "cool": 1, "dry": 2, "fan_only": 3, "heat": 4}[mode]
        level = ({"auto": 0, "low": 2, "mid": 3, "high": 4} if standard else
                 {"auto": 0, "low": 1, "mid": 3, "high": 5})[fan]
        flags = 0 if standard else 0x80
        if mode != "auto" or not on:
            flags |= 4
        if mode == "heat" and on:
            flags |= 0x10
        state = [0xD3, 0x11, op | (8 if on else 0) | (level << 4), temp - 16, int(swing == "swing"), flags]
        state.append(((127 - sum(state)) & 255) ^ 0x2C)
        header, space, mark, one, zero = (6630, 3350, 400, 1260, 430) if standard else (6700, 3400, 430, 1250, 410)
        wave = [header, space]
        for value in state:
            for bit in range(8):
                wave.extend([mark, one if value & (1 << bit) else zero])
        return signal(wave + [mark])

    codes = {"off": encode("cool", 16, "auto", "fixed", False)}
    for mode in MODES:
        temperatures = range(16, 32 if standard else 31) if mode in ("cool", "heat") else [0]
        fans = FANS if mode in ("cool", "heat") or (standard and mode == "fan_only") else [""]
        for t, fan, swing in itertools.product(temperatures, fans, ["fixed", "swing"]):
            key = "|".join((mode, str(t), fan, swing))
            temp = t or (31 if standard and mode == "auto" else 25)
            codes[key] = encode(mode, temp, fan or "auto", swing)
            if standard:
                codes[key + ":off"] = encode(mode, temp, fan or "auto", swing, False)
    return codes


def climate(entry):
    if entry["id"] == SKYWORTH_ID:
        return skyworth(False)
    data = (ROOT / "ac_irext" / (entry["file"] + ".bin")).read_bytes()
    codes = {"off": decode(data, 1, 1, 0, 1)}
    for mode, caps in entry["caps"].items():
        for t, f, s in itertools.product(caps["temps"] or [0], caps["fans"] or [""],
                                          ["fixed", "swing"] if caps["swing"] else [""]):
            state = "|".join([mode, str(t), f, s])
            args = (MODES.index(mode), (t or 24) - 16, FANS.index(f or "auto"), int(s != "swing"))
            base = decode(data, 1, 1, 0, 0, *args)
            if not base:
                continue
            codes[state] = base
            # 有些遥控器在完整状态之外还编码具体按下的键。只保存有差异的帧。
            for key, action in [(0, "off"), (1, "mode"), (2, "plus"), (3, "minus"),
                                (9, "fan"), (10 if s == "swing" else 11, "swing")]:
                if (key in (2, 3) and not t) or (key == 9 and not f) or (key >= 10 and not s):
                    continue
                value = decode(data, 1, 1, key, int(key == 0), *args)
                if value and value != (codes["off"] if key == 0 else base):
                    codes[state + ":" + action] = value
    return codes


def smart_signal(value):
    if not value:
        return None
    if isinstance(value, list):
        pulses, last = [], -1
        for v in value:
            if not v or (not pulses and v < 0):
                continue
            if (v > 0) == last:
                pulses[-1] += abs(v)
            else:
                pulses.append(abs(v))
            last = v > 0
        return signal(pulses)
    if not isinstance(value, str):
        return None
    try:
        raw = base64.b64decode(value + "===")
    except ValueError:
        return None
    if len(raw) < 5 or raw[0] != 0x26:
        return None
    end = min(len(raw), 4 + int.from_bytes(raw[2:4], "little"))
    pulses, i = [], 4
    while i < end:
        n = raw[i]
        i += 1
        if n == 0:
            if i + 2 > len(raw):
                break
            n = int.from_bytes(raw[i:i+2], "big")
            i += 2
        pulses.append(round(n * 8192 / 269))
    return signal(pulses, raw[1])


def smart_ac(entry):
    ac = read("ac/" + entry["file"] + ".json")
    codes = {k: smart_signal(ac.get(k)) for k in ("off", "on")}
    def walk(node, mode, temp="0", fan="", swing=""):
        if not isinstance(node, dict):
            if all("|" not in k and ":" not in k for k in (mode, fan, swing)):
                codes["|".join([mode, temp, fan, swing])] = smart_signal(node)
            return
        node = {k: v for k, v in node.items() if not k.startswith("_")}
        # 少数码表的叶子键带有父级前缀，例如 fan_quiet、heat_auto_16。
        # 仅在同一分支所有键均可还原成声明的档位或温度时归一化。
        if mode in ("fan", "fan_only") and not fan and all(
                k.startswith("fan_") and k[4:] in ac["fanModes"] for k in node):
            node = {k[4:]: v for k, v in node.items()}
        prefix = mode + "_" + fan + "_"
        if fan and all(k.startswith(prefix) and k[len(prefix):].isdigit() for k in node):
            node = {k[len(prefix):]: v for k, v in node.items()}
        temperatures = all(k.replace(".", "", 1).isdigit() for k in node)
        is_fan = not fan and (any(k in ac["fanModes"] for k in node) or swing)
        for k, v in node.items():
            if temperatures:
                walk(v, mode, "%g" % float(k), fan, swing)
            elif is_fan:
                walk(v, mode, temp, k, swing)
            else:
                walk(v, mode, temp, fan, k)
    for m, tree in ac["commands"].items():
        walk(tree, m)
    return codes


def pack(codes):
    records = io.BytesIO()
    for key, data in codes.items():
        if not data:
            continue
        text = key.encode()
        records.write(struct.pack(">H", len(text)) + text + data)
    raw = records.getvalue()
    return zlib.compress(raw, 6) if raw else None


def field(s):
    return " ".join(str(s).split())


def main():
    rows, cached, offsets = [], {}, {}
    with (DEST / "commands.irpack").open("wb") as output:
        for index, factory in [("ir/irext_index.json", device), ("ac_irext/index.json", climate),
                               ("ac/index.json", smart_ac)]:
            for e in read(index):
                name = field(e.get("brand") or e.get("manufacturer") or "")
                if not name:
                    continue
                tag = (index, e["file"], e.get("ic"), e.get("sub"), tuple(e.get("k", [])))
                if tag not in cached:
                    codes = factory(e)
                    if factory != device and (not codes.get("off") or not any("|" in k and v for k, v in codes.items())):
                        continue
                    data = pack(codes)
                    if not data:
                        continue
                    digest = hashlib.sha256(data).hexdigest()
                    if digest not in offsets:
                        offsets[digest] = (output.tell(), len(data))
                        output.write(data)
                    cached[tag] = offsets[digest]
                offset, length = cached[tag]
                models = " / ".join(field(i) for i in e.get("models", []) if i.lower() not in ("unknown", "n/a"))
                if e["id"] == SKYWORTH_ID:
                    name, models = "Skyworth", "创维 · 标准方案"
                rows.append([e["id"], e.get("cat", "ac"), name, models, "F" if e.get("fahrenheit") else "C", str(offset), str(length)])
            print(index, len(rows), output.tell(), flush=True)
        # 不将同协议的其他品牌说成原厂型号。兼容项注明来源，复用录制帧的偏移。
        rd = pack(skyworth(True))
        rows.append(["ac56:rd1a1", "ac", "Skyworth", "RD1A1 · 协议兼容", "C", str(output.tell()), str(len(rd))])
        output.write(rd)
        source = next(r for r in rows if r[0] == "smartir:3160")
        rows.append(["ac56:3160", "ac", "Skyworth", "AquaThermal LM AURI-12 · 同协议实录", *source[4:]])
    assert len({r[0] for r in rows}) == len(rows)
    (DEST / "profiles.tsv").write_text("".join("\t".join(r) + "\n" for r in rows), encoding="utf8")
    print(collections.Counter(r[1] for r in rows), len({r[5] for r in rows}), "unique profiles")


if __name__ == "__main__":
    main()
