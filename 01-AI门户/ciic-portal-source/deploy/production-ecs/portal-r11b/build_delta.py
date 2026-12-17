"""Build offline amd64 overlays against pinned release archives. Run from repository root."""
from pathlib import Path
from io import BytesIO
import gzip, hashlib, json, re, tarfile, zipfile

src = Path(__file__).resolve().parent
root = Path('.runtime/ciic-prod-20261216-r11b')
worker, control = root/'worker', root/'control'
for directory in (worker,control):
    directory.mkdir(parents=True,exist_ok=True)
bases={'mateclaw-server':('20261215-r8','2a63d5b5f30c04a3d20852476a9fac20807dcbf56f5603305fdfd395eca3d55c')}
static=Path('mateclaw-server/src/main/resources/static')
def sha(b):
    return 'sha256:'+hashlib.sha256(b).hexdigest()
def dump(x):
    return json.dumps(x,sort_keys=True,separators=(',',':')).encode()
def key(d):
    return 'blobs/sha256/'+d['digest'][7:]
def put(t,name,data):
    info=tarfile.TarInfo(name)
    info.size=len(data)
    info.mode=0o644
    t.addfile(info,BytesIO(data))
def get(base,desc):
    body=base.extractfile(key(desc)).read()
    assert sha(body)==desc['digest']
    return body
def overlay(name,base,manifest):
    out={}
    with tarfile.open(fileobj=base.extractfile(key(manifest['layers'][-1]))) as layer:
        old={f.name:sha(layer.extractfile(f).read()) for f in layer if f.isfile() and '/classes/static/' in f.name}
    assert len(old)>200
    for f in sorted(static.rglob('*')):
        if f.is_file() and not f.name.startswith('.') and not f.name.endswith('.map'):
            target='app/BOOT-INF/classes/static/'+f.relative_to(static).as_posix()
            data=f.read_bytes()
            if old.get(target)!=sha(data):out[target]=data
    assert 'app/BOOT-INF/classes/static/index.html' in out
    print(len(out),'changed assets')
    from classfiles import overlays
    backend=overlays()
    print(len(backend),'portal class files')
    out.update(backend)
    return out
shared=set()
expected=[]
baseline={}
index={'schemaVersion':2,'mediaType':'application/vnd.oci.image.index.v1+json','manifests':[]}
seen=set()
with tarfile.open(worker/'images.oci.tar','w') as delta,tarfile.open(root/'full.oci.tar','w') as full:
    def write(name,data):
        if name not in seen:
            for target in (delta,full): put(target,name,data)
            seen.add(name)
    def descriptor(data,kind):
        d={'digest':sha(data),'size':len(data),'mediaType':'application/vnd.oci.image.'+kind}
        write(key(d),data)
        return d
    for name,(folder,digest) in bases.items():
        path=Path('.runtime/ciic-prod-'+folder)
        oldtag,oldhash=next(row.split() for row in (path/'worker/expected-images.tsv').read_text().splitlines() if '/mateclaw-server:' in row)
        assert oldhash=='sha256:'+digest
        with tarfile.open(path/'full.oci.tar') as base:
            m=json.loads(get(base,{'digest':oldhash}))
            config=json.loads(get(base,m['config']))
            assert config['architecture']=='amd64' and config['os']=='linux'
            for desc in m['layers']:
                shared.add(desc['digest'])
                if key(desc) not in seen:
                    put(full,key(desc),get(base,desc))
                    seen.add(key(desc))
            buf=BytesIO()
            with tarfile.open(fileobj=buf,mode='w') as layer:
                for f,data in overlay(name,base,m).items(): put(layer,f,data)
            raw=buf.getvalue()
            config['rootfs']['diff_ids'].append(sha(raw))
            config['history'].append({'created_by':'CIIC R11b PDF, Excel, generated file links incl R9-R11'})
            newcfg=descriptor(dump(config),'config.v1+json')
            layers=m['layers']+[descriptor(gzip.compress(raw,compresslevel=6,mtime=0),'layer.v1.tar+gzip')]
            manifest=descriptor(dump(dict(schemaVersion=2,mediaType='application/vnd.oci.image.manifest.v1+json',config=newcfg,layers=layers)),'manifest.v1+json')
            tag='1.8.0-prod-20261216-r11b'
            image='docker.io/mateclaw/'+name+':'+tag
            manifest.update(platform={'os':'linux','architecture':'amd64'},annotations={'io.containerd.image.name':image,'org.opencontainers.image.ref.name':image})
            index['manifests'].append(manifest)
            expected.append(image+'\t'+manifest['digest'])
            baseline[name]=dict(old=oldtag,old_digest=oldhash,new=image,new_digest=manifest['digest'],old_config=m['config']['digest'],new_config=newcfg['digest'])
    write('oci-layout',dump({'imageLayoutVersion':'1.0.0'}))
    write('index.json',dump(index))
(worker/'required-base-content.txt').write_text(''.join(x+'\n' for x in sorted(shared)))
(worker/'expected-images.tsv').write_text('\n'.join(expected)+'\n')
(control/'images.json').write_text(json.dumps(baseline,indent=2))
assets=re.findall('(?:href|src)="(/portal/[^"]+)"',(static/'index.html').read_text())
assert len(assets)>=7
for pattern in ['zh-CN-*.js','ChatConsole-*.js','ModelSelector-*.js','MainLayout-*.js','Dashboard-*.js','MdmManagement-*.js','Management-*.js','Management-*.css']:
    f,=(static/'assets').glob(pattern)
    assets.append('/portal/assets/'+f.name)
assert '/identity/mdm/' in next((static/'assets').glob('Management-*.js')).read_text()
(control/'public-assets.json').write_text(json.dumps(assets,indent=2))
print(*expected,sep='\n')
