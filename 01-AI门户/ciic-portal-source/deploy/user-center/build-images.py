#!/usr/bin/env python3
"""Build independent executables with a context containing no source or credentials."""
import datetime
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from configure import ROOT, DEST
from local_control import LocalFailure


def main():
    namespace={'m':'http://maven.apache.org/POM/4.0.0'}
    version=ET.parse(ROOT/'pom.xml').findtext('m:properties/m:revision',namespaces=namespace)
    report={'builtAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'images':{},
            'contextFiles':['Dockerfile','service.jar'],'secretsIncluded':False}
    for module in ('user-center-server','identity-sample-app'):
        artifact=ROOT/module/'target'/f'{module}-{version}.jar'
        if not artifact.exists():raise LocalFailure(f'Build {module} before building its image')
        with tempfile.TemporaryDirectory(prefix='image-context-',dir=DEST.parent) as folder:
            context=Path(folder);shutil.copyfile(ROOT/'deploy/user-center/Dockerfile',context/'Dockerfile')
            shutil.copyfile(artifact,context/'service.jar')
            with (context/'service.jar').open('rb') as stream:digest=hashlib.file_digest(stream,'sha256').hexdigest()
            tag=f'ciic-{module}:{version}-local'
            subprocess.run(['docker','build','--network=none','--pull=false','--label',f'ciic.artifact.sha256={digest}',
                            '--label',f'org.opencontainers.image.title={module}','--tag',tag,str(context)],check=True)
        image=json.loads(subprocess.check_output(['docker','image','inspect',tag],text=True))[0]
        if image['Config']['User']!='10001:10001':raise LocalFailure('Application image must run without root')
        report['images'][module]={'tag':tag,'id':image['Id'],'artifactSha256':digest,'user':image['Config']['User']}
    output=DEST.parent/'image-build.json';output.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    print('Independent center and sample images built; evidence: '+str(output.relative_to(ROOT)))


if __name__=='__main__':
    try:main()
    except (LocalFailure,subprocess.CalledProcessError) as error:raise SystemExit(str(error)) from None
