"""Reproduce V74 on an isolated disposable MySQL 8 container, never a company DB."""
import subprocess
import time
import uuid
from pathlib import Path

root = Path(__file__).resolve().parents[3]
# V74 is immutable again. This is only the approved bootstrap DDL fixture;
# the versioned default correction now lives in V190.
original = (root / 'mateclaw-server/src/main/resources/db/migration/mysql/V74__shedlock_table.sql').read_text()
fixed = original.replace('TIMESTAMP(3) NOT NULL', 'TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)')
name = 'mateclaw-v74-local-' + uuid.uuid4().hex[:10]

def docker(*args, **kwargs):
    return subprocess.run(['docker', *args], text=True, capture_output=True, **kwargs)

def sql(statement):
    return docker('exec', '-i', name, 'mysql', '-uroot', '--batch', '--skip-column-names', input=statement)

created = False
try:
    run = docker('run', '-d', '--name', name, '--network', 'none', '--tmpfs',
                 '/var/lib/mysql:rw,size=768m', '-e', 'MYSQL_ALLOW_EMPTY_PASSWORD=yes',
                 'mysql:8', '--explicit-defaults-for-timestamp=OFF',
                 '--sql-mode=STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION')
    if run.returncode: raise RuntimeError(run.stderr)
    created = True
    for attempt in range(60):
        logs = docker('logs', name)
        result = sql('SELECT 1;')
        if 'MySQL init process done' in logs.stdout + logs.stderr and result.returncode == 0: break
        time.sleep(1)
    else: raise RuntimeError('Local test MySQL not ready')
    result = sql('CREATE DATABASE v74_disposable;')
    assert result.returncode == 0, result.stderr
    result = sql('USE v74_disposable; SET SESSION explicit_defaults_for_timestamp=OFF; ' + original)
    assert result.returncode != 0 and '1067' in result.stderr and 'locked_at' in result.stderr, result.stderr
    print("REPRODUCED_ORIGINAL: 1067 Invalid default value for locked_at", flush=True)
    for mode in ('OFF', 'ON'):
        result = sql('USE v74_disposable; DROP TABLE IF EXISTS shedlock; '
                     'SET SESSION explicit_defaults_for_timestamp=' + mode + '; ' + fixed + '\n' + fixed)
        assert result.returncode == 0, result.stderr
        result = sql("USE v74_disposable; INSERT INTO shedlock(name,lock_until,locked_at,locked_by) "
                     "VALUES('check','2026-01-02 03:04:05.123','2026-01-02 03:04:06.456','before'); "
                     "UPDATE shedlock SET locked_by='after' WHERE name='check'; "
                     "SELECT DATE_FORMAT(lock_until,'%Y-%m-%d %H:%i:%s.%f'), "
                     "DATE_FORMAT(locked_at,'%Y-%m-%d %H:%i:%s.%f') FROM shedlock WHERE name='check';")
        assert result.returncode == 0, result.stderr
        assert result.stdout.strip() == '2026-01-02 03:04:05.123000\t2026-01-02 03:04:06.456000', result.stdout
        print('FIX_PASS: strict SQL mode, timestamp defaults=' + mode + ', repeat execution, millisecond precision, no implicit ON UPDATE', flush=True)
finally:
    if created:
        result = docker('rm', '-f', name)
        if result.returncode: raise RuntimeError('Could not clean up owned local test container: ' + name)
