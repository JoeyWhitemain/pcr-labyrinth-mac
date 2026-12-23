"""Package existing PNG icon representations without recompressing."""
import struct
from pathlib import Path
import sys
def chunk(code, contents):
    return struct.pack(">4sI",code.encode(),8+len(contents))+contents
parts=[]
for size, small, retina in [(16,"icp4","ic11"),(32,"icp5","ic12"),(128,"ic07","ic13"),(256,"ic08","ic14"),(512,"ic09","ic10")]:
    for code,suffix in [(small,""),(retina,"@2x")]:
        png=Path(f".build/Dawn.iconset/icon_{size}x{size}{suffix}.png").read_bytes()
        parts.append(chunk(code,png))
Path(sys.argv[1]).write_bytes(chunk("icns",b"".join(parts)))
