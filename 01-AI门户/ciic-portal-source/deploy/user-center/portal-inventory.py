#!/usr/bin/env python3
"""Inventory the original running H2 portal via AUTO_SERVER; never copy a live database file."""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import subprocess

from configure import ROOT, DEST, read_env


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--env-file',type=Path,default=ROOT/'.env')
    args=parser.parse_args()
    config=read_env(args.env_file)
    url=config.get('SPRING_DATASOURCE_URL','')
    if not url.startswith('jdbc:h2:file:') or 'AUTO_SERVER=TRUE' not in url.upper():
        raise SystemExit('Live H2 inventory requires the existing AUTO_SERVER connection; use an offline consistent backup otherwise')
    if 'IFEXISTS=' not in url.upper():url+=';IFEXISTS=TRUE'
    jars=sorted((Path.home()/'.m2/repository/com/h2database/h2').glob('*/h2-*.jar'))
    if not jars:raise SystemExit('Build the portal first to resolve its H2 JDBC driver')
    java_home=os.environ.get('JAVA_HOME','/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home')
    env=os.environ.copy();env.update(INVENTORY_DB_URL=url,INVENTORY_DB_USERNAME=config.get('SPRING_DATASOURCE_USERNAME','sa'),INVENTORY_DB_PASSWORD=config.get('SPRING_DATASOURCE_PASSWORD',''))
    output=DEST.parent/('portal-inventory-'+datetime.datetime.now().strftime('%Y%m%d-%H%M%S')+'.json')
    result=subprocess.run([str(Path(java_home)/'bin/java'),'--class-path',str(jars[-1]),str(ROOT/'deploy/user-center/tools/PortalInventory.java'),str(output)],cwd=ROOT,env=env,text=True,capture_output=True)
    if result.returncode:
        # JDBC errors can include the connection URL. Keep diagnostics private.
        log=output.with_suffix('.error.log');fd=os.open(log,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
        with os.fdopen(fd,'w') as stream:stream.write(result.stderr)
        raise SystemExit('Read-only inventory failed; diagnostic retained in the private runtime directory')
    data=json.loads(output.read_text());summary={
        'source':'original-running-portal','consistentTransaction':True,
        'counts':{key:len(rows) for key,rows in data.items()},
        'activeBindingsByProvider':{},
        'sha256':hashlib.sha256(output.read_bytes()).hexdigest(),
        'privateInventory':str(output.relative_to(ROOT)),
    }
    for row in data['externalBindings']:
        if row['deleted']=='0':summary['activeBindingsByProvider'][row['provider']]=summary['activeBindingsByProvider'].get(row['provider'],0)+1
    report=DEST.parent/'portal-inventory-summary.json';report.write_text(json.dumps(summary,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps(summary,ensure_ascii=False))


if __name__=='__main__':main()
