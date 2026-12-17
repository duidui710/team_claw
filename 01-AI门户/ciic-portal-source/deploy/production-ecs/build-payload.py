#!/usr/bin/env python3
"""Download locked release inputs and verified RPMs; run under WSL, not on ECS."""
import gzip
import hashlib
import json
import re
import subprocess
import sys
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent
OUT = ROOT.parent.parent / '.deploy/production-k8s-20261023/payload'
OUT.mkdir(parents=True, exist_ok=True)
K8S = '1.36.5'
CALICO = 'v3.33.0'
BASE = 'https://mirrors.aliyun.com/kubernetes-new/core/stable/v1.36/rpm/'
evidence = {}

def read(url):
    with urllib.request.urlopen(url, timeout=45) as response:
        return response.read()

def fetch(url, relative, checksum=None):
    target = OUT / relative
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.exists() and checksum and hashlib.sha256(target.read_bytes()).hexdigest() == checksum:
        evidence[relative] = {'url': url, 'sha256': checksum, 'official_expected_sha256': checksum}
        print('cached', relative, flush=True)
        return target
    partial = target.with_name(target.name + '.part')
    urls = [url]
    if url.startswith('https://github.com/') or url.startswith('https://raw.githubusercontent.com/'):
        urls.insert(0, 'https://gh-proxy.com/' + url)
    for candidate in urls:
        github = 'github.com/' in candidate or 'raw.githubusercontent.com/' in candidate
        curl = '/mnt/c/Windows/System32/curl.exe' if github and Path('/mnt/c/Windows/System32/curl.exe').exists() else 'curl'
        output = subprocess.check_output(['wslpath', '-w', str(partial)], text=True).strip() if curl.endswith('.exe') else str(partial)
        result = subprocess.run([curl, '-fsSL', '--retry', '1', '--connect-timeout', '5', '--max-time', '180', '-o', output, candidate])
        if result.returncode == 0:
            break
    else:
        raise RuntimeError('Download failed: ' + url)
    digest = hashlib.sha256(partial.read_bytes()).hexdigest()
    if checksum and digest != checksum:
        raise RuntimeError('SHA256 mismatch: ' + relative)
    partial.replace(target)
    evidence[relative] = {'url': url, 'sha256': digest, 'official_expected_sha256': checksum}
    print('downloaded', relative, flush=True)
    return target

def github_asset(repo, tag, name):
    endpoint = f'https://api.github.com/repos/{repo}/releases/{"latest" if tag is None else "tags/" + tag}'
    release = json.loads(read(endpoint))
    actual_tag = release['tag_name']
    asset_name = name(actual_tag) if callable(name) else name
    asset = next(a for a in release['assets'] if a['name'] == asset_name)
    digest = asset.get('digest', '')
    if not digest.startswith('sha256:'):
        raise RuntimeError('Official GitHub asset lacks SHA256 digest: ' + asset_name)
    evidence[repo] = {'tag': actual_tag, 'api': endpoint, 'asset_digest': digest}
    return fetch(asset['browser_download_url'], 'downloads/' + asset_name, digest[7:])

def rpms():
    repomd = ET.fromstring(read(BASE + 'repodata/repomd.xml'))
    ns = {'r': 'http://linux.duke.edu/metadata/repo', 'p': 'http://linux.duke.edu/metadata/common'}
    primary = repomd.find("r:data[@type='primary']", ns)
    body = read(BASE + primary.find('r:location', ns).attrib['href'])
    if hashlib.sha256(body).hexdigest() != primary.find('r:checksum', ns).text:
        raise RuntimeError('RPM index checksum mismatch')
    packages = ET.fromstring(gzip.decompress(body))
    for name in ['kubeadm', 'kubelet', 'kubectl', 'cri-tools', 'kubernetes-cni']:
        candidates = [p for p in packages if p.find('p:name', ns).text == name and p.find('p:arch', ns).text == 'x86_64']
        if name in ('kubeadm', 'kubelet', 'kubectl'):
            candidates = [p for p in candidates if p.find('p:version', ns).attrib['ver'] == K8S]
        candidates.sort(key=lambda p: tuple(int(x) for x in p.find('p:version', ns).attrib['ver'].split('.')))
        package = candidates[-1]
        location = package.find('p:location', ns).attrib['href']
        fetch(BASE + location, 'rpms/' + Path(location).name, package.find('p:checksum', ns).text)
    fetch(BASE + 'repodata/repomd.xml.key', 'rpms/kubernetes-repo.key')

def calico():
    source = fetch(f'https://raw.githubusercontent.com/projectcalico/calico/{CALICO}/manifests/calico.yaml', 'manifests/calico-source.yaml')
    text = source.read_text()
    # Explicit VXLAN avoids depending on BGP or IP-in-IP routing in the cloud VPC.
    for key, value in [('CALICO_IPV4POOL_IPIP', 'Never'), ('CALICO_IPV4POOL_VXLAN', 'Always')]:
        text, count = re.subn(r'(- name: ' + key + r'\s+value: )"[^"]*"', lambda m: m[1] + json.dumps(value), text)
        if count != 1:
            raise RuntimeError('Unrecognized Calico pool setting: ' + key)
    if text.count('calico_backend: "bird"') != 1:
        raise RuntimeError('Unrecognized Calico backend')
    text = text.replace('calico_backend: "bird"', 'calico_backend: "vxlan"')
    text = re.sub(r'^\s+- --bird-(?:live|ready)\s*$', '', text, flags=re.M)
    # Keep the source manifest unchanged and retain the exact generated input for audit.
    (OUT / 'manifests/calico.yaml').write_text(text)
    images = sorted(set(re.findall(r'^\s+image:\s*["\x27]?([^\s"\x27]+)', text, re.M)))
    if not images:
        raise RuntimeError('No Calico images found')
    (OUT / 'calico-images.txt').write_text('\n'.join(images) + '\n')

def kubeadm_images():
    url = f'https://dl.k8s.io/release/v{K8S}/bin/linux/amd64/kubeadm'
    checksum = read(url + '.sha256').decode().strip()
    if not re.fullmatch('[0-9a-f]{64}', checksum):
        raise RuntimeError('Invalid official kubeadm checksum')
    binary = fetch(url, 'tools/kubeadm', checksum)
    binary.chmod(0o755)
    result = subprocess.check_output([str(binary), 'config', 'images', 'list', '--kubernetes-version', 'v' + K8S], text=True)
    (OUT / 'k8s-images.txt').write_text(result)

if __name__ == '__main__':
    rpms()
    github_asset('containerd/containerd', 'v2.2.8', 'containerd-static-2.2.8-linux-amd64.tar.gz')
    github_asset('opencontainers/runc', 'v1.5.2', 'runc.amd64')
    github_asset('containernetworking/plugins', 'v1.9.1', lambda tag: f'cni-plugins-linux-amd64-{tag}.tgz')
    calico()
    kubeadm_images()
    (OUT / 'release-inputs.json').write_text(json.dumps(evidence, indent=2) + '\n')
    print('PAYLOAD_INPUTS_DOWNLOADED', OUT, flush=True)
