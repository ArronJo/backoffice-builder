#!/usr/bin/env python3
"""
gradle/verification-metadata.xml 에 적은 jar 가 Maven Central · Gradle 플러그인 포털이 공개한 해시와 같은지 본다
(docs/15. 품질 검사.md §6-18 — 받은 파일은 저장소가 공개한 해시와 대조한다). 설명: scripts/00. README.md §8
사용법: verify-central-hashes.py <verification-metadata.xml> <Gradle 캐시 modules-2/files-2.1 폴더>
종료코드: 0 모두 같다 · 1 다르거나 확인 못 함 · 2 사용법 틀림
"""
import hashlib, subprocess, sys, xml.etree.ElementTree as ET
from pathlib import Path

if len(sys.argv) != 3:
    print(__doc__, file=sys.stderr); sys.exit(2)
ns = {'v': 'https://schema.gradle.org/dependency-verification'}
root = ET.parse(sys.argv[1]).getroot()
cache = Path(sys.argv[2])
repos = ['https://repo1.maven.org/maven2', 'https://plugins.gradle.org/m2']
bad = checked = 0
for c in root.iterfind('.//v:component', ns):
    g, n, ver = c.get('group'), c.get('name'), c.get('version')
    for a in c.iterfind('v:artifact', ns):
        name = a.get('name')
        if not name.endswith('.jar'):
            continue
        want256 = a.find('v:sha256', ns).get('value')
        # Kotlin 멀티플랫폼 라이브러리는 파일이 다른 모듈 경로에 있다 — 캐시에서 그 파일을 찾아 실제 좌표로 묻는다
        local = next((p for p in (cache / g / n / ver).glob(f'*/{name}')), None) or next((p for p in cache.glob(f'{g}/*/{ver}/*/{name}')), None)
        if local is None:
            print(f'확인 못 함 (캐시에 없음): {g}:{n}:{ver} {name}'); bad += 1; continue
        data = local.read_bytes()
        if hashlib.sha256(data).hexdigest() != want256:
            print(f'다름 (메타데이터 sha256): {g}:{n}:{ver} {name}'); bad += 1; continue
        sha1 = hashlib.sha1(data).hexdigest()
        published = None
        rg, rn, rv = local.parts[-5], local.parts[-4], local.parts[-3]
        # Gradle 모듈 메타데이터가 버전 없는 파일 이름을 쓰기도 한다 — 저장소에는 <모듈>-<버전>.jar 로 있다
        names = [name] if rv in name else [name, f'{rn}-{rv}.jar']
        for r in repos:
            for fn in names:
                # curl 로 받는다 — 운영체제의 인증서 저장소를 쓴다 (python.org 판 Python 은 인증서가 따로 없어 HTTPS 확인에 실패한다)
                res = subprocess.run(['curl', '-fsS', '--max-time', '20', f"{r}/{rg.replace('.', '/')}/{rn}/{rv}/{fn}.sha1"], capture_output=True, text=True)
                if res.returncode == 0 and res.stdout.split():
                    published = res.stdout.split()[0].strip().lower(); break
            if published:
                break
        checked += 1
        if published != sha1:
            print(f'다름 (공개 sha1 {published}): {g}:{n}:{ver} {name}'); bad += 1
print(f'jar {checked}개 대조 — 다르거나 확인 못 한 것 {bad}개')
sys.exit(1 if bad else 0)
