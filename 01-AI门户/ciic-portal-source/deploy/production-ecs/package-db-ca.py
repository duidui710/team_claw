#!/usr/bin/env python3
"""Validate user-provided public CA certificates and build a scoped JDBC patch."""
import hashlib
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'deploy/production-ecs/portal-db-ca'
OUT = ROOT / '.deploy/portal-db-ca-fix-20261026'
OUT.mkdir(parents=True, exist_ok=True)
incoming = Path(sys.argv[1])
jks = incoming / 'ApsaraDB-CA-Chain.jks'
assert hashlib.sha256(jks.read_bytes()).hexdigest() == 'd7d9c7d1c93598b6908f4d9aec5e353da496c33d938f5d9da372eb8318f6736d'
assert b'PRIVATE KEY' not in (incoming / 'ApsaraDB-CA-Chain.pem').read_bytes()
jdk = ROOT / '.runtime/jdk21-build/jdk-21.0.8+9/bin'
audit = OUT / 'AuditCa.java'
audit.write_text('''import java.nio.file.*;
import java.security.*;
import java.security.cert.*;
import java.util.*;
public class AuditCa {
  public static void main(String[] args) throws Exception {
    Path dir=Path.of(args[0]);
    KeyStore store=KeyStore.getInstance("JKS");
    try(var in=Files.newInputStream(dir.resolve("ApsaraDB-CA-Chain.jks"))) {store.load(in,"apsaradb".toCharArray());}
    if(store.size()!=2) throw new Exception("Unexpected CA count");
    Set<String> fingerprints=new HashSet<>();
    List<X509Certificate> certs=new ArrayList<>();
    for(var aliases=store.aliases();aliases.hasMoreElements();) {
      String alias=aliases.nextElement();
      if(!store.isCertificateEntry(alias) || store.isKeyEntry(alias)) throw new Exception("Keys prohibited");
      X509Certificate cert=(X509Certificate)store.getCertificate(alias);
      cert.checkValidity();
      if(cert.getBasicConstraints()<0) throw new Exception("Not a CA");
      fingerprints.add(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded())));
      certs.add(cert);
    }
    X509Certificate root=certs.stream().filter(c->c.getSubjectX500Principal().equals(c.getIssuerX500Principal())).findFirst().orElseThrow();
    for(var cert:certs) cert.verify(root.getPublicKey());
    for(String name:List.of("ApsaraDB-CA-Chain.pem","ApsaraDB-CA-Chain.p7b")) {
      Set<String> actual=new HashSet<>();
      try(var in=Files.newInputStream(dir.resolve(name))) {
        for(var cert:CertificateFactory.getInstance("X.509").generateCertificates(in)) actual.add(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded())));
      }
      if(!actual.equals(fingerprints)) throw new Exception("CA formats differ: "+name);
    }
    System.out.println("CA_AUDIT_PASS: 2 valid CA-only entries; signatures and all three formats match");
  }
}
''', encoding='utf-8', newline='\n')
subprocess.run([str(jdk / 'java.exe'), str(audit), str(incoming)], check=True)
audit.unlink()
extension = '&trustCertificateKeyStoreUrl=file:/db-ca/ApsaraDB-CA-Chain.jks&trustCertificateKeyStoreType=JKS&trustCertificateKeyStorePassword=apsaradb&fallbackToSystemTrustStore=false'
java = (ROOT / 'deploy/production-ecs/portal-bootstrap/DbPreflight.java').read_text(encoding='utf-8')
java = java.replace('public final class DbPreflight {', 'public final class DbPreflightCa {').replace('&socketTimeout=15000"', '&socketTimeout=15000' + extension + '"')
(OUT / 'DbPreflightCa.java').write_text(java, encoding='utf-8', newline='\n')
subprocess.run([str(jdk / 'javac.exe'), '--release', '21', '-d', str(OUT), str(OUT / 'DbPreflightCa.java')], check=True)
subprocess.run([str(jdk / 'java.exe'), '-cp', str(OUT), 'DbPreflightCa', '--self-test'], check=True)
yaml = (ROOT / 'deploy/production-ecs/portal-bootstrap/db-login-job.yaml').read_text(encoding='utf-8')
yaml = yaml.replace("'DbPreflight'", "'DbPreflightCa'").replace('name: mateclaw-db-preflight-code', 'name: mateclaw-db-preflight-ca-code')
yaml = yaml.replace('            - name: tmp\n              mountPath:', '            - name: db-ca\n              mountPath: /db-ca\n              readOnly: true\n            - name: tmp\n              mountPath:')
yaml += '        - name: db-ca\n          configMap:\n            name: mateclaw-db-ca\n'
(OUT / 'db-login-ca-job.yaml').write_text(yaml, encoding='utf-8', newline='\n')
for name in ('apply-db-ca.sh', 'README-DB-CA.txt'):
    (OUT / name).write_text((SOURCE / name).read_text(encoding='utf-8'), encoding='utf-8', newline='\n')
shutil.copyfile(jks, OUT / jks.name)
names = ('ApsaraDB-CA-Chain.jks', 'DbPreflightCa.java', 'DbPreflightCa.class', 'db-login-ca-job.yaml', 'apply-db-ca.sh', 'README-DB-CA.txt')
lines = [hashlib.sha256((OUT / name).read_bytes()).hexdigest() + '  ' + name for name in names]
(OUT / 'DB-CA-SHA256SUMS').write_text('\n'.join(lines) + '\n', encoding='ascii', newline='\n')
for name in ('DB-CA-SHA256SUMS', 'DbPreflightCa.java', 'db-login-ca-job.yaml', 'apply-db-ca.sh', 'README-DB-CA.txt'):
    assert b'\r' not in (OUT / name).read_bytes()
archive = OUT.with_suffix('.zip')
with zipfile.ZipFile(archive, 'w', compression=zipfile.ZIP_DEFLATED) as target:
    for name in names + ('DB-CA-SHA256SUMS',):
        target.write(OUT / name, OUT.name + '/' + name)
with zipfile.ZipFile(archive) as target:
    assert target.testzip() is None
print('PACKAGE=' + str(archive))
print('BYTES=' + str(archive.stat().st_size))
print('SHA256=' + hashlib.sha256(archive.read_bytes()).hexdigest())
