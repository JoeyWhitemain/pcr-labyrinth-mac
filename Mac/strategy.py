"""Local generation using the upstream desktop-v2.1.2 CN pack, NumPy and OpenCV.
Store compact colour descriptors only. Templates cover all available portrait variants.
"""
from pathlib import Path
import base64
import json
import cv2
import numpy as np

import tarfile
from hashlib import sha256

root=Path(__file__).resolve().parents[1]
pack='LimingjieDesktop-desktop-v2.1.2/desktop/core/src/main/resources/assets/resource-packs/cn-bilibili/'
icons={}
with tarfile.open(root/'.build/src.tgz') as upstream:
    for entry in upstream:
        if not entry.isfile():
            continue
        if entry.name == pack+'labyrinth-role-decision.json':
            data=json.load(upstream.extractfile(entry))
        if entry.name.startswith(pack+'icons/characters/icon_unit_') and entry.name.endswith('.png'):
            icons[Path(entry.name).stem]=upstream.extractfile(entry).read()
items=[]
for row in data['characters']:
    cid=row['characterId']
    descriptors=[]
    for asset in sorted(k for k in icons if k[:-2]=='icon_unit_'+cid):
        image=cv2.imdecode(np.frombuffer(icons[asset],dtype=np.uint8),cv2.IMREAD_COLOR)
        pixels=cv2.resize(image,(12,12),interpolation=cv2.INTER_AREA)[2:10,1:11,::-1]
        descriptors.append(base64.b64encode(np.ascontiguousarray(pixels)).decode())
    fun=row.get('functions') or {}
    def stat(k,default=0):
        return row.get(k) if row.get(k)!=None else default
    phys=row['damageType']=='PHYSICAL'
    base=stat('userScore',40)
    single=stat('physicalDamage1Target' if phys else 'magicDamage1Target',base if row['roleClass']=='攻击者' else 10)
    items.append(dict(id=int(cid),name=row['displayName'],element=stat('attribute',''),role=stat('roleClass',''),
        position=stat('position',550),phys=phys,quality=base,single=single,
        multi=stat('physicalDamage3Target' if phys else 'magicDamage3Target',single),
        pBuff=stat('physicalTeamUplift'),mBuff=stat('magicTeamUplift'),
        pBreak=fun.get('physicalDefenseDown') or 0,mBreak=fun.get('magicDefenseDown') or 0,
        tank=fun.get('reliableVanguard') or 0,heal=fun.get('healing') or 0,
        icons=descriptors))
encoded=json.dumps(items,ensure_ascii=False,separators=(',',':')).encode()
if sha256(encoded).hexdigest() != '89293f7e39a9b63b5135f8c5890e32d771fdf355f90240c72cc948e06d7740c2':
    raise SystemExit("角色特征与 1.5.6 不一致，请检查源码包、NumPy 和 OpenCV 版本。")
(root/'.build/Strategy.json').write_bytes(encoded)
print('Strategy OK:',len(items),'characters,',sum(len(i['icons']) for i in items),'portraits')
