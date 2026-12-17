#!/usr/bin/env python3
"""Stop only a Java service whose recorded PID and artifact still match this local deployment."""
import argparse
import os
import signal
import subprocess
import time
import re
from configure import ROOT, DEST


def main():
    parser=argparse.ArgumentParser();parser.add_argument('service',choices=('center','sample','portal'));args=parser.parse_args()
    pid_file=DEST.parent/(args.service+'.pid')
    if not pid_file.exists():raise SystemExit('No launcher PID recorded; nothing stopped')
    pid=int(pid_file.read_text());command=subprocess.run(['ps','-p',str(pid),'-o','args='],capture_output=True,text=True).stdout.strip()
    permitted={
        'center':[str(ROOT/'user-center-server/target/user-center-server-1.8.0.jar')],
        'sample':[str(ROOT/'identity-sample-app/target/identity-sample-app-1.8.0.jar')],
        'portal':[str(DEST.parent/'portal-build/mateclaw-server-1.8.0.jar'),str(DEST.parent/'compatible-baseline/mateclaw-server.jar')],
    }[args.service]
    if not command:print('Recorded process is already stopped.');return
    module={'center':'user-center-server','sample':'identity-sample-app','portal':'mateclaw-server'}[args.service]
    immutable=re.escape('-jar '+str(DEST.parent/'artifacts'/module)+'-')+r'[a-f0-9]{64}\.jar(?:\s|$)'
    if not any('-jar '+path in command for path in permitted) and not re.search(immutable,command):
        raise SystemExit('Recorded PID belongs to a different process; nothing stopped')
    os.kill(pid,signal.SIGTERM)
    # Spring's graceful shutdown may wait for open streams and schedulers. Give
    # it its normal grace period before reporting that it is still stopping.
    for unused in range(300):
        if subprocess.run(['ps','-p',str(pid)],stdout=subprocess.DEVNULL).returncode:
            print(args.service+' stopped.');return
        time.sleep(.1)
    raise SystemExit('Shutdown is still in progress; no forced kill attempted')


if __name__=='__main__':main()
