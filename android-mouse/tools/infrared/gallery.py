"""Build the visual appliance index from public handset photos and user-local inputs.

Runs on the development machine, separately from the APK build. See README.md.
"""
import collections
import hashlib
import json
import math
import pathlib
import re
import shutil
import struct
import sys
import xml.etree.ElementTree as ET
import zlib
import numpy as np
from PIL import Image, ImageOps
from ai_edge_litert.interpreter import Interpreter

Path = pathlib.Path
root, out = map(Path, sys.argv[1:3])
private = out / ".remote-photos/infrared/samples"
assets = out / "app/src/main/assets/infrared"
vision = assets / "vision"
private.mkdir(parents=True, exist_ok=True)
(assets / "samples").mkdir(exist_ok=True)
net = Interpreter(model_path=str(vision / "mobilenet_v3_small.tflite"), num_threads=3)
net.allocate_tensors()
input_id = net.get_input_details()[0]["index"]
output_id = net.get_output_details()[0]["index"]

# Reference and query images use the same RGB range, orientation and bilinear resize.
def vector(img):
    rgb = np.asarray(img.resize((224, 224), Image.Resampling.BILINEAR), dtype=np.float32)
    net.set_tensor(input_id, rgb[None] / 255.0)
    net.invoke()
    v = net.get_tensor(output_id)[0]
    return np.clip(np.rint(v / max(1e-8, np.linalg.norm(v)) * 512), -127, 127).astype("int8").tobytes()


def frame(hz, seq, repeat=1):
    if not (20000 <= hz <= 60000 and 5 <= len(seq) < 8192 and all(t > 0 for t in seq)):
        return None
    if len(seq) % 2 == 0:
        seq[-1] = min(seq[-1], 100000)
    if repeat > 1:
        seq = (seq if len(seq) % 2 == 0 else seq+[max(10000, 45000 - sum(seq))]) * repeat
    if sum(seq) >= 2_000_000 or len(seq) > 8192:
        return None
    return struct.pack(">IH%dI" % len(seq), hz, len(seq), *seq)


def pack(commands):
    data = b""
    for key, value in commands.items():
        if value:
            name = key.encode()
            data += struct.pack(">H", len(name)) + name + value
    return zlib.compress(data)


aliases = dict(power="power power2 standby onoff pwr poweronoff offon", on="on poweron", off="off poweroff",
               up="up cursorup arrowup", down="down cursordown arrowdown", left="left cursorleft arrowleft",
               right="right cursorright arrowright", ok="ok enter select center confirm", menu="menu topmenu",
               input="video input source av tvav external switchvideomode", home="home homepage",
               back="back return previousmenu", mute="mute muting", settings="settings config setup options",
               vol_up="volumeup volup vol+ volume+ v+", vol_down="volumedown voldown vol- volume- v-",
               ch_up="channelup channel+ ch+ chup p+ programup", ch_down="channeldown channel- ch- chdown p- programdown",
               play="play", pause="pause", play_pause="playpause", stop="stop", rew="rew rewind fastrewind",
               ff="ff fwd fastforward", prev="prev previous prevsong", next="next nextsong", eject="eject openclose",
               red="red", green="green", yellow="yellow", blue="blue", info="info display", guide="epg guide",
               exit="exit", subtitle="subtitle subtitles", audio="audio language", aspect="aspect aspectratio",
               bright_up="brighter brightnessup", bright_down="dimmer brightnessdown", auto="auto",
               mode="mode", focus_plus="focus+", focus_minus="focus-")
names = {word: key for key, words in aliases.items() for word in words.split()}
for i in range(10):
    names[str(i)] = names["numeric"+str(i)] = str(i)


def button(raw):
    name = re.sub(r"^key_", "", raw.strip().lower())
    return names.get(re.sub(r"[^a-z0-9+-]", "", name))


def ccf(path):
    # Pronto stores durations as integral carrier periods, MSB first.
    signals = {}
    if not path.exists():
        return signals
    try:
        codes = ET.parse(path).findall(".//code")
    except ET.ParseError:
        return signals
    for code in codes:
        k = button(code.get("name", ""))
        if not k or k in signals:
            continue
        data = [int(w, 16) for w in code.findtext("ccf", "").split()]
        if len(data) < 10 or data[0] != 0 or not 65 <= data[1] <= 207:
            continue
        if len(data) != 4 + 2 * (data[2] + data[3]):
            continue
        us = data[1] * 0.241246
        seq = [round(x*us) for x in data[4:4+2*(data[2] or data[3])]]
        sony = any(t.get("protocol", "").startswith("Sony") for t in code.findall("decoding"))
        val = frame(40000 if sony else round(1e6/us/1000)*1000, seq, 3 if sony else 1)
        if val:
            signals[k] = val
    return signals


def lirc_direct(text):
    """Only parse unambiguous pulse-distance/pulse-width and raw definitions."""
    signals = {}
    for block in re.findall(r"begin remote\b(.*?)end remote", text, re.S | re.I):
        spec = {m[0].lower(): m[1].split("#")[0].strip() for m in re.findall(
            r"(?m)^[ \t]*([A-Za-z0-9_]+)[ \t]+([^\n]+)", block.split("begin codes")[0])}
        hz = int(spec.get("frequency", "38000").split()[0]) or 38000
        flags = spec.get("flags", "")
        if "RAW_CODES" in flags:
            for name, pulses in re.findall(r"(?im)^\s*name\s+(\S+)\s*\n([\s\d]+)", block):
                k = button(name)
                seq = [int(x) for x in pulses.split()]
                if k and len(seq)>=10 and (v := frame(hz,seq)):
                    signals.setdefault(k,v)
            continue
        if "SPACE_ENC" not in flags or re.search(r"REVERSE|SHIFT_ENC|RC6|RC5|SPACE_FIRST",flags):
            continue
        if not all(x in spec for x in ("one","zero","bits")):
            continue
        pairs = [[int(j) for j in spec[x].split()] for x in ("zero","one")]
        if any(len(pair)!=2 or min(pair)<=0 for pair in pairs):
            continue
        sony = pairs[1][0] > pairs[0][0]*1.5 and abs(pairs[1][1]-pairs[0][1])<180
        def field(k):
            return [int(i) for i in spec[k].split()] if k in spec else []
        def encode(n,bits):
            return [duration for j in reversed(range(bits)) for duration in pairs[(n>>j)&1]]
        for code in re.findall(r"(?is)begin codes(.*?)end codes",block):
            for raw,bits in re.findall(r"(?im)^\s*(\S+)\s+(0x[0-9a-f]+)[ \t]*(?:#.*)?$",code):
                k = button(raw)
                if not k or k in signals:
                    continue
                seq = field("header")
                seq += encode(int(spec.get("pre_data","0"),0),int(spec.get("pre_data_bits","0")))
                seq += field("pre") + encode(int(bits,16),int(spec["bits"])) + field("post")
                seq += encode(int(spec.get("post_data","0"),0),int(spec.get("post_data_bits","0")))
                seq += field("ptrail")
                if sony:
                    seq[-1] += max(0, 45000 - sum(seq))
                if len(seq)>=10 and (v:=frame(40000 if sony else hz,seq,3 if sony else 1)):
                    signals[k]=v
    return signals


def family(p, txt, keys):
    desc=" ".join(re.findall(r"(?im)^#.*?(?:devices being controlled|used with|device:)(.*)$",txt))[:185].lower()
    name=p.parent.name.lower()
    if "projector" in desc: return "projector"
    if "fan " in desc or "cooler" in desc: return "fan"
    if re.search(r"apple tv|android|chromecast|roku|media player|google tv|tv box|fire tv|kodi",desc): return "streaming"
    if re.search(r"satellite|set.top|sat.receiver|dvb|cable (box|receiver)|decoder|satbox|tuner box",desc): return "stb"
    if re.search(r"(?:blu.?ray|dvd|vcr|cd player|videorecorder)",desc):return "disc"
    if re.search(r"hifi|stereo|amplifier|audio|sound|hi.fi|av receiver|a/v|av.r|radio",desc) or name in ("denon","harman_kardon","yamaha","onkyo","marantz"): return "audio"
    if re.search(r"tv|television|lcd|plasma|televisor|fernseh|bravia|led display",desc):return "tv"
    if re.search(r"webcam|computer|pc\b|usb|xbox|media center",desc): return "other"
    if name in ("lg","sony","philips","panasonic","samsung","grundig","toshiba","sharp","hitachi","jvc","thomson","hisense","sanyo","telefunken","tcl") and any(k in keys for k in ("ch_up","ch_down","input","guide")):
        return "tv"
    if name in ("hauppauge","pinnacle_systems","avermedia","mceusb","x10","microsoft","terratec"):return "other"
    return "other"


def flipper(file, is_ac):
    values={}
    for s in re.split(r"(?m)^name: ", file.read_text())[1:]:
        fields = dict(re.findall(r"(?m)^(\w+): (.*)$",s))
        name = s.splitlines()[0].strip()
        if is_ac and name!="Off":
            if name.startswith("Off_"):continue
            parts=name.split("_")
            m={"Cool":"cool","Dry":"dry","Fan":"fan_only","Furn":"heat"}[parts[0]]
            k="|".join([m,parts[1] if len(parts)==3 else "0",parts[-1].lower(),""])
        else:
            k=button(name)
        if not k:continue
        if fields["type"]=="raw":
            seq=[int(n) for n in fields["data"].split()]
            if len(seq)<10:continue  # NEC repeat bursts have no command.
            signal=frame(int(fields["frequency"]),seq)
        else:
            a,c=[int.from_bytes(bytes.fromhex(fields[x]),'little') for x in ("address","command")]
            if fields["protocol"] in ("NEC","NECext"):
                if fields["protocol"]=="NEC":
                    a|=(255-a)<<8
                    c|=(255-c)<<8
                seq=[9000,4500]
                for j in range(32):
                    seq.extend([560,1690 if (a|(c<<16)) & (1<<j) else 560])
                signal=frame(38000,seq+[560])
            elif fields["protocol"]=="SIRC20":
                seq=[2400,600]
                for j in range(20):
                    seq.extend([1200 if (c|(a<<7)) & (1<<j) else 600,600])
                seq[-1]+=max(0,45000-sum(seq))
                signal=frame(40000,seq,3)
            else:continue
        if signal: values[k]=signal
    return values

# Build index
def safe(s):
    return " ".join(str(s).replace('\t',' ').split())


def photo_id(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()[:18]


def build():
    rows, extra, vectors = [], [], []
    seen=set()
    blob=bytearray()
    def register(path, brand, model, kind, origin, cmds, existing=""):
        tag=photo_id(path)
        if tag in seen: return
        seen.add(tag)
        try:
            with Image.open(path) as f:
                img=ImageOps.exif_transpose(f).convert('RGB')
        except OSError:
            print("Skipped unreadable photo:", path)
            return
        if min(img.size)<32:return
        sample=tag+path.suffix.lower()
        # Only explicitly redistributable originals go in the source tree.
        dest=(private if origin=="lirc" else assets/"samples") / sample
        shutil.copyfile(path, dest)
        profile=existing
        if len(cmds)>=3:
            profile="photo:"+tag
            packed=pack(cmds)
            extra.append([profile,kind,brand,model,"F" if kind=="ac" and origin=="cc0" else "C",len(blob),len(packed)])
            blob.extend(packed)
        rows.append([sample,kind,brand,model,origin,profile])
        vectors.append(vector(img))
    for x in json.loads(Path(__file__).with_name("usable_all.json").read_text()):
        image=root / x["image"]
        assert hashlib.sha256(image.read_bytes()).hexdigest()==x["image_sha256"]
        assert hashlib.sha256((root/x["ir"]).read_bytes()).hexdigest()==x["ir_sha256"]
        values=flipper(root/x["ir"],x["device"]=="ac") if not x.get("verified_profile") else {}
        register(image,x["brand"],x["model"],x["device"],"cc0",values,x.get("verified_profile",""))
    for path in sorted((root/"code/remotes").glob("*/*")):
        if path.suffix.lower() not in (".jpg",".jpeg",".gif",".png",".webp") or path.parent.name=="images":
            continue
        conf=path.with_suffix(".lircd.conf")
        if not conf.exists():continue
        text=conf.read_text(errors="ignore")
        cmd=ccf(root/"github-lirc"/path.parent.name/(path.stem+".xml"))
        if not cmd:
            cmd=lirc_direct(text)
        brand=path.parent.name.replace("_"," ")
        brand=brand.upper() if len(brand)<5 else brand.title()
        register(path,brand,path.stem,family(path,text,cmd),"lirc",cmd)
    def write(name,fields):
        (vision/name).write_text("".join("\t".join(map(safe,row))+"\n" for row in fields))
    write("remotes.tsv",extra)
    write("references.tsv",rows)
    (vision/"remotes.irpack").write_bytes(blob)
    (vision/"embeddings.bin").write_bytes(b"".join(vectors))
    print("pictures",len(rows),"brands",len(set(x[2].lower() for x in rows)),"linked",sum(bool(x[-1]) for x in rows),
          "extra profiles",len(extra),"packed bytes",len(blob),"categories",collections.Counter(x[1] for x in rows))


if __name__=="__main__":
    build()
