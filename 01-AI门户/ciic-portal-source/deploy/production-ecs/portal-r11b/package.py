"""Package the already built offline archives. Explicit whitelist, never include backups."""
from pathlib import Path
from io import BytesIO
import hashlib, tarfile, gzip, shutil, json
root=Path('.runtime/ciic-prod-20261216-r11b')
here=Path(__file__).resolve().parent
def checksums(folder,names):
    return ''.join(hashlib.sha256((folder/name).read_bytes()).hexdigest()+'  '+name+'\n' for name in names)
archives=[]
for previous in ('r9','r10','r11'):
    folder=root/('control-from-'+previous)
    folder.mkdir(exist_ok=True)
    shutil.copyfile(root/'control/public-assets.json',folder/'public-assets.json')
    manifest=json.loads((root/'control/images.json').read_text())
    prev=json.loads((root.parent/('ciic-prod-20261215-'+previous)/'control/images.json').read_text())['mateclaw-server']
    assert prev['old_digest']==manifest['mateclaw-server']['old_digest']
    for suffix in ('','_config','_digest'):
        manifest['mateclaw-server']['old'+suffix]=prev['new'+suffix]
    (folder/'images.json').write_text(json.dumps(manifest,indent=2))
for role,files,manifest in [
    ('worker',['images.oci.tar','required-base-content.txt','expected-images.tsv','import-images.sh'],'CONTENT_SHA256SUMS'),
    *[(role,['deploy.sh','deploy.py','verify.py','images.json','public-assets.json'],'CONTROL_SHA256SUMS') for role in ('control','control-from-r9','control-from-r10','control-from-r11')]
]:
    folder=root/role
    for name in files:
        if name.endswith(('.py','.sh')): shutil.copyfile(here/name,folder/name)
    (folder/manifest).write_text(checksums(folder,files))
    name=root.name+'-'+role+'.tar.gz'
    archives.append(name)
    with (root/name).open('wb') as output, gzip.GzipFile(fileobj=output,mode='wb',mtime=0,filename='') as gz, tarfile.open(fileobj=gz,mode='w') as tar:
        for member in files+[manifest]:
            info=tarfile.TarInfo(member)
            content=(folder/member).read_bytes()
            info.size=len(content)
            info.mode=0o700 if member.endswith('.sh') else 0o600
            tar.addfile(info,BytesIO(content))
(root/'SHA256SUMS').write_text(checksums(root,archives))
print((root/'SHA256SUMS').read_text())
