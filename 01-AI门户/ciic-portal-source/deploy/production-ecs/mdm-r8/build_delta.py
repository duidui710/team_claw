"""Build offline amd64 overlays against pinned release archives. Run from repository root."""
from pathlib import Path
from io import BytesIO
import gzip, hashlib, json, re, tarfile, zipfile

src = Path(__file__).resolve().parent
root = Path('.runtime/ciic-prod-20261215-r8')
worker, control = root/'worker', root/'control'
for directory in (worker,control):
    directory.mkdir(parents=True,exist_ok=True)
bases = {
    'user-center-server':('20261211-r5-uc','5b1bf6169d160788b540003494c940bea51e3eb21aaa4339b113c18354b0dc87'),
    'mateclaw-server':('20261214-r7','e453d1f6dd22b72da3724c8713fd8dc4fc692fa86884aa28477336ac1d51282e')
}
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
def classes(project,patterns):
    directory=Path(project)/'target/classes'
    files={}
    for stem in patterns:
        assert (directory/(stem+'.class')).is_file(),stem
        for f in sorted(directory.glob(stem+'*.class')):
            if f.stem==Path(stem).name or '$' in f.stem:
                files[f.relative_to(directory).as_posix()]=f.read_bytes()
    return files
def jar(raw,files):
    buf=BytesIO()
    with zipfile.ZipFile(BytesIO(raw)) as old,zipfile.ZipFile(buf,'w') as new:
        for item in old.infolist():
            if item.filename not in files: new.writestr(item,old.read(item))
        for name,body in files.items():
            new.writestr(name,body,compress_type=zipfile.ZIP_DEFLATED)
    with zipfile.ZipFile(buf) as check:
        assert check.testzip() is None
        for f in files: assert check.read(f)==files[f]
    return buf.getvalue()
def get(base,desc):
    body=base.extractfile(key(desc)).read()
    assert sha(body)==desc['digest']
    return body
def original(base,manifest,name):
    for desc in reversed(manifest['layers']):
        with tarfile.open(fileobj=base.extractfile(key(desc))) as layer:
            try: return layer.extractfile(name).read()
            except KeyError: pass
    raise ValueError(name)
def overlay(name,base,manifest):
    if name=='user-center-server':
        files=classes(name,['vip/mate/usercenter/'+p for p in ('configuration/AuthorizationConfiguration','configuration/SecurityConfiguration','mdm/MdmAuditController','mdm/MdmAuditReceipts')])
        return {'app/app.jar':jar(original(base,manifest,'app/app.jar'),{'BOOT-INF/classes/'+k:v for k,v in files.items()})}
    files=classes(name,['vip/mate/auth/center/'+p for p in ('PortalMdmController','PortalIdentityConfiguration','PortalCenterController','PortalDirectoryConsumer','PortalDirectoryProjector')])
    out={'app/BOOT-INF/classes/'+k:v for k,v in files.items()}
    lib='app/BOOT-INF/lib/identity-client-1.8.0.jar'
    out[lib]=jar(original(base,manifest,lib),classes('identity-client',['vip/mate/identityclient/IdentityClient']))
    for f in sorted(static.rglob('*')):
        if f.is_file() and not f.name.startswith('.') and not f.name.endswith('.map'):
            out['app/BOOT-INF/classes/static/'+f.relative_to(static).as_posix()]=f.read_bytes()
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
        oldtag,oldhash=(path/'release/expected-images.tsv').read_text().strip().split()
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
            config['history'].append({'created_by':'CIIC R8 MDM administration'})
            newcfg=descriptor(dump(config),'config.v1+json')
            layers=m['layers']+[descriptor(gzip.compress(raw,compresslevel=6,mtime=0),'layer.v1.tar+gzip')]
            manifest=descriptor(dump(dict(schemaVersion=2,mediaType='application/vnd.oci.image.manifest.v1+json',config=newcfg,layers=layers)),'manifest.v1+json')
            tag='1.8.0-prod-20261215-r8'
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
for pattern in ['Dashboard-*.js','MdmManagement-*.js','Management-*.js','Management-*.css']:
    f,=(static/'assets').glob(pattern)
    assets.append('/portal/assets/'+f.name)
assert '/identity/mdm/' in next((static/'assets').glob('Management-*.js')).read_text()
(control/'public-assets.json').write_text(json.dumps(assets,indent=2))
print(*expected,sep='\n')
