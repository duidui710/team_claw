"""Package the already built offline archives. Explicit whitelist, never include backups."""
from pathlib import Path
from io import BytesIO
import hashlib, tarfile, gzip, shutil
root=Path('.runtime/ciic-prod-20261215-r8')
here=Path(__file__).resolve().parent
def checksums(folder,names):
    return ''.join(hashlib.sha256((folder/name).read_bytes()).hexdigest()+'  '+name+'\n' for name in names)
archives=[]
for role,files,manifest in [
    ('worker',['images.oci.tar','required-base-content.txt','expected-images.tsv','import-images.sh'],'CONTENT_SHA256SUMS'),
    ('control',['deploy.sh','deploy.py','verify.py','images.json','public-assets.json'],'CONTROL_SHA256SUMS')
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
