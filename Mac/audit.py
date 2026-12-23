"""Inspect the exact Git index without printing any suspected private values."""
from pathlib import Path
import json
import os
import re
import subprocess
import sys

os.chdir(Path(__file__).resolve().parents[1])
def git(*args):
    return subprocess.check_output(['git', *args])

top = {'.gitignore','LICENSE','README.md','PRIVACY.md','SOURCES.md','THIRD_PARTY_NOTICES.md',
       'requirements.txt','暂停并释放平板.command','Mac/Info.plist','Mac/SHA256SUMS',
       'Mac/tests/fixtures/cold-start.json'}
code = re.compile(r'Mac/(?:Visual/|engine/|compileOnly/|tests/)?[A-Za-z0-9_]+\.(?:swift|java|kt|py|sh)$')
rules = {
    'local path': r'(?<![a-z])/(?:Users|home|private/var/folders)/[^/\s]+/',
    'email': r'[\w.+-]+@[\w.-]+\.[a-z]{2,}',
    'private key': r'-----BEGIN [A-Z ]*PRIVATE KEY',
    'access token': r'(?:gh[pousr]_|github_pat_|sk-(?:proj-)?)[a-z0-9_-]{18,}',
    'literal credential': r"""(?:token|password|access_key|cookie|secret)\s*[:=]\s*['"][^'"\n]{8,}['"]""",
    'long identifier': r'(?<![\w])\d{12,}(?![\w])',
    'remote IP': r'(?<![\d.])(?!(?:127|0)\.)(?:\d{1,3}\.){3}\d{1,3}(?![\d.])',
    'opaque string': r'(?<![\w+/])[a-z0-9+/=_-]{80,}(?![\w+/])',
}
errors=[]
entries=git('ls-files','--stage','-z').rstrip(b'\0').split(b'\0')
for item in entries:
    meta, raw=item.split(b'\t',1)
    mode, oid, stage=meta.decode().split()
    path=raw.decode()
    if mode not in ('100644','100755') or stage!='0' or not (path in top or code.fullmatch(path)):
        errors.append('unexpected path or file type')
        continue
    data=git('cat-file','blob',oid)
    if b'\x00' in data or len(data)>200000:
        errors.append(path+' size or binary')
        continue
    s=data.decode('utf-8')
    if path.endswith('.json'):
        d=json.loads(s)
        if (d['batchId'],d['accountId'],d['currentEnterId'])!=('offline',1,123):
            errors.append(path+' fixture')
    # Normalize only reviewed constants, never ignore an entire test file.
    if path in ('Mac/tests/InputCheck.swift','Mac/audit.py'):
        s=s.replace('token:"test-local"', 'token:""')
    if path in ('Mac/tests/PerformanceCheck.java','Mac/audit.py'):
        s=s.replace('"124246142734612553781635236712536378"', '"route"')
    if path in ('requirements.txt','Mac/audit.py'):
        s=s.replace('opencv-contrib-python==4.13.0.92','opencv')
    s=re.sub(r'(?m)^ +// -{80,}$','',s)
    for name, pattern in rules.items():
        for match in re.finditer(pattern,s,re.I):
            errors.append('%s line %d (%s)'%(path,s.count('\n',0,match.start())+1,name))
if errors:
    print('\n'.join(errors))
    sys.exit(1)
print('Git index OK:',len(entries),'text files. Review contents and commit identity manually too.')
