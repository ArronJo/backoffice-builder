"""SBOM(CycloneDX JSON) 두 개의 패키지를 OSV API 로 조회한다 — 이름 · 버전(purl)만 보낸다.
사용법: python3 -I scripts/check/osv-online-scan.py <BE bom.json> <FE fe.cdx.json> <결과 json>
인터넷이 필요하다. 망분리 운영의 정식 검사는 check-vulns.sh (OSV-Scanner --offline) 다."""
import json, subprocess, sys
BE, FE, OUT = sys.argv[1:4]
def comps(path, side):
    d = json.load(open(path)); out = []
    def walk(l):
        for c in l or []:
            if c.get('purl'): out.append((side, c.get('group',''), c['name'], c.get('version',''), c['purl'].split('?')[0]))
            walk(c.get('components'))
    walk(d.get('components')); return out
pk = sorted(set(comps(BE,'BE') + comps(FE,'FE')))
def post(url, body):
    r = subprocess.run(['curl','-s','-X','POST',url,'-H','Content-Type: application/json','--data-binary','@-'], input=json.dumps(body), capture_output=True, text=True)
    return json.loads(r.stdout)
def get(url): return json.loads(subprocess.run(['curl','-s',url],capture_output=True,text=True).stdout)
res = []
for i in range(0, len(pk), 500):
    # 결과가 많으면 나눠서 온다 — next_page_token 이 있는 것은 이어서 묻는다. 안 그러면 뒤쪽 취약점이 조용히 빠진다
    ask = [(p, None) for p in pk[i:i+500]]
    while ask:
        r = post('https://api.osv.dev/v1/querybatch', {'queries':[{'package':{'purl':p[4]}, **({'page_token':t} if t else {})} for p, t in ask]})
        more = []
        for (p, _), q in zip(ask, r['results'], strict=True):
            for v in q.get('vulns', []): res.append((p, v['id']))
            if q.get('next_page_token'): more.append((p, q['next_page_token']))
        ask = more
details = {}
for _, vid in res:
    if vid not in details: details[vid] = get(f'https://api.osv.dev/v1/vulns/{vid}')
json.dump({'packages':[list(p) for p in pk], 'hits':[[list(p), v] for p, v in res], 'details':details}, open(OUT,'w'), ensure_ascii=False, indent=1)
print('packages', len(pk), 'BE', sum(p[0]=='BE' for p in pk), 'FE', sum(p[0]=='FE' for p in pk), 'hits', len(res))
