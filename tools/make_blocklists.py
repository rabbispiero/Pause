"""Makes the adult and gambling site lists that Pause It ships with.

Source: The Block List Project (https://github.com/blocklistproject/Lists),
released into the public domain (Unlicense). Files used: alt-version/porn-nl.txt
and alt-version/gambling-nl.txt.

Each site name is stored only as a 40-bit hash (FNV-1a 64, top 40 bits), sorted,
as gaps written in 7-bit varints. So the app holds no readable list of sites.
Keep the hash in step with Block.java.

Use: python3 tools/make_blocklists.py porn-nl.txt gambling-nl.txt app/src/main/assets/blk
"""
import os, re, struct, sys

def load(p):
    s = set()
    for l in open(p, encoding="utf-8", errors="ignore"):
        l = l.strip().lower()
        if not l or l.startswith("#"):
            continue
        l = l.split()[-1]
        if l.startswith("www."):
            l = l[4:]
        if not re.fullmatch(r"[a-z0-9.-]+\.[a-z0-9-]+", l):
            continue
        # schools and governments are never blocked (the list has a few by mistake)
        if re.search(r"\.(gov|edu|mil)(\.[a-z]{2})?$", l):
            continue
        s.add(l)
    # a site whose parent is already listed adds nothing
    return {d for d in s if not any(".".join(d.split(".")[i:]) in s for i in range(1, d.count(".")))}

def h40(d):
    x = 0xcbf29ce484222325
    for b in d.encode():
        x ^= b
        x = (x * 0x100000001b3) & 0xFFFFFFFFFFFFFFFF
    return x >> 24

def write(domains, out):
    hs = sorted({h40(d) for d in domains})
    buf = bytearray(b"PB1") + struct.pack(">I", len(hs))
    prev = 0
    for v in hs:
        g = v - prev
        prev = v
        while True:
            b = g & 0x7F
            g >>= 7
            if g:
                buf.append(b | 0x80)
            else:
                buf.append(b)
                break
    open(out, "wb").write(buf)
    print(out, len(hs), "sites", len(buf), "bytes")

if __name__ == "__main__":
    porn, gamb, outdir = sys.argv[1:4]
    os.makedirs(outdir, exist_ok=True)
    write(load(porn), os.path.join(outdir, "adult.bin"))
    write(load(gamb), os.path.join(outdir, "gamble.bin"))
    print("check", hex(h40("example.com")))
