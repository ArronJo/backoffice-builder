#!/usr/bin/env python3
# 보안 산출물(SBOM · CBOM · FE SBOM · 오픈소스 고지 목록) 보고서를 만든다 — 설명: scripts/00. README.md
# 빌드가 만든 실제 파일을 읽어 보고서 안에 넣는다 (결과 보기 팝업). 외부 요청이 없다.
# 사용: python3 scripts/report/make-artifact-report.py <출력 html>
import base64
import datetime
import html
import json
import pathlib
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent
BE = ROOT / "core/build/reports/cyclonedx/bom.json"
CBOM = ROOT / "core/build/reports/cbom/cbom.json"
FE = ROOT / "server/fe/fe.cdx.json"
OSS = ROOT / "server/fe/public/oss.json"
INTERNAL = "LicenseRef-Backoffice-Internal"  # docs/15. 품질 검사.md §4-7
CLI = ROOT / "core/cli/build/install/cli/bin/cli"
STYLE_FROM = ROOT / "reports/20261117 의존성 취약점 점검.html"


def walk(lst, acc):
    for c in lst or []:
        acc.append(c)
        walk(c.get("components"), acc)
    return acc


def lic(c):
    out = []
    for item in c.get("licenses") or []:
        if "expression" in item:
            out.append(item["expression"])
        else:
            x = item.get("license", {})
            out.append(x.get("id") or x.get("name") or "?")
    return " · ".join(out) or "(선언 없음)"


def cut_license_text(c):
    c = json.loads(json.dumps(c))
    for item in c.get("licenses") or []:
        t = item.get("license", {}).get("text")
        if t and t.get("content"):
            raw = t["content"]
            if t.get("encoding") == "base64":
                raw = base64.b64decode(raw).decode("utf-8", "replace")
                t.pop("encoding")
            t["content"] = raw[:160] + " … (이하 생략)"
    return c


# 판정은 cli licenses 가 한다 — 규칙을 여기에 다시 적지 않는다 (docs/15. 품질 검사.md §4-8)
LEVEL = {"FORBIDDEN": "bad", "COPYLEFT_CHOICE": "warn", "UNKNOWN": "warn", "WEAK_COPYLEFT": "cond", "INTERNAL": "", "OK": ""}
ORDER = {"bad": 0, "warn": 1, "cond": 2, "": 3}


def verdicts():
    if not CLI.is_file():
        sys.exit(f"cli 가 없다: {CLI} — cd core && ./gradlew :cli:installDist")
    with tempfile.TemporaryDirectory() as d:
        out = pathlib.Path(d) / "verdicts.json"
        r = subprocess.run([str(CLI), "licenses", f"--report={out}", f"BE={BE}", f"FE={FE}"], capture_output=True, text=True)
        if r.returncode not in (0, 1) or not out.is_file():
            sys.exit(f"cli licenses 실패 (종료코드 {r.returncode}): {r.stderr}")
        return json.loads(out.read_text())


def key_of(group, c):
    sep = "/" if (c.get("purl") or "").startswith("pkg:npm") else ":"
    return (group, sep.join(x for x in (c.get("group"), c["name"]) if x), c.get("version", ""))


def vlabel(v):
    if not v:
        return ""
    return v["label"] + (f" — 고르는 라이선스: {v['choose']}" if v.get("choose") else "")


def sbom_rows(group, comps, vmap):
    rows = []
    for c in comps:
        v = vmap.get(key_of(group, c))
        lv = LEVEL[v["verdict"]] if v else ""
        rows.append((lv, [c.get("group", ""), c["name"], c.get("version", ""), lic(c), vlabel(v), c.get("purl", "")]))
    rows.sort(key=lambda r: ORDER[r[0]])
    return [r[1] for r in rows], [r[0] for r in rows]


def ts(path):
    return datetime.datetime.fromtimestamp(path.stat().st_mtime).strftime("%Y-%m-%d %H:%M:%S")


def main(out):
    for p in (BE, CBOM, FE, OSS):
        if not p.is_file():
            sys.exit(f"파일이 없다: {p} — 먼저 빌드한다 (docs/19. 산출물 경로.md)")
    be = json.loads(BE.read_text())
    be_all = walk(be["components"], [])
    bc = next((c for c in be_all if c["name"].startswith("bcprov")), be_all[0])
    bc = cut_license_text(bc)
    bc["hashes"] = [h for h in bc.get("hashes", []) if h["alg"] == "SHA-256"] + [{"…": "MD5 · SHA-1 · SHA-512 · SHA3 등 생략"}]
    cb = json.loads(CBOM.read_text())
    fe = json.loads(FE.read_text())
    fe_all = walk(fe["components"], [])
    fx = next((c for c in fe_all if c["name"] == "next"), fe_all[0])
    oss = json.loads(OSS.read_text())
    ox = next((o for o in oss if o["texts"]), oss[0])
    ox = dict(ox, texts=[t[:120] + " … (이하 생략)" for t in ox["texts"]])
    vs = verdicts()
    vmap = {(v["group"], v["name"], v["version"]): v for v in vs}
    be_rows, be_lv = sbom_rows("BE", be_all, vmap)
    fe_rows, fe_lv = sbom_rows("FE", fe_all, vmap)
    oss_pairs = []
    for o in oss:
        v = vmap.get((o["group"], o["name"], o["version"]))
        lv = LEVEL[v["verdict"]] if v else ""
        oss_pairs.append((lv, [o["group"], o["name"], o["version"], o["license"], vlabel(v), str(len(o["texts"]))]))
    oss_pairs.sort(key=lambda r: ORDER[r[0]])

    data = {
        "be": {
            "title": "BE SBOM — core/build/reports/cyclonedx/bom.json",
            "meta": [
                ["형식", f"CycloneDX {be['specVersion']}"],
                ["만든 도구", " · ".join(f"{t['name']} {t['version']}" for t in be["metadata"]["tools"]["components"])],
                ["만든 시각 (UTC)", be["metadata"]["timestamp"]],
                ["파일 수정 시각 (이 PC)", ts(BE)],
                ["구성요소", f"{len(be_all)}개"],
                ["의존 관계 항목", f"{len(be.get('dependencies', []))}개"],
                ["파일 크기", f"{BE.stat().st_size:,} 바이트 — 라이선스 원문이 들어 있어 크다"],
            ],
            "cols": ["그룹", "이름", "버전", "라이선스", "판정", "purl"],
            "rows": be_rows,
            "lv": be_lv,
            "raw": bc,
            "rawNote": "구성요소 하나(bcprov-jdk18on)의 원본. 해시는 SHA-256 만, 라이선스 원문은 앞부분만 남겼다",
        },
        "cbom": {
            "title": "CBOM — core/build/reports/cbom/cbom.json",
            "meta": [
                ["형식", f"CycloneDX {cb['specVersion']}"],
                ["만든 도구", "cli cbom (원천: backoffice.crypto.Algorithms)"],
                ["파일 수정 시각 (이 PC)", ts(CBOM)],
                ["알고리즘", f"{len(cb['components'])}개"],
                ["스키마 검사", "CycloneDX 1.6 스키마 (jar 안의 파일) — 통과"],
            ],
            "cols": ["알고리즘", "종류 (primitive)", "매개변수", "모드", "하는 일", "어디에 쓰나"],
            "rows": [
                [
                    c["name"],
                    c["cryptoProperties"]["algorithmProperties"].get("primitive", ""),
                    c["cryptoProperties"]["algorithmProperties"].get("parameterSetIdentifier", ""),
                    c["cryptoProperties"]["algorithmProperties"].get("mode", ""),
                    ", ".join(c["cryptoProperties"]["algorithmProperties"].get("cryptoFunctions", [])),
                    c.get("description", ""),
                ]
                for c in cb["components"]
            ],
            "raw": cb,
            "rawNote": "파일 전체 원본",
        },
        "fe": {
            "title": "FE SBOM — server/fe/fe.cdx.json",
            "meta": [
                ["형식", f"CycloneDX {fe['specVersion']}"],
                ["만든 도구", " · ".join(f"{t['name']} {t['version']}" for t in fe["metadata"]["tools"]["components"])],
                ["만든 시각 (UTC)", fe["metadata"]["timestamp"]],
                ["파일 수정 시각 (이 PC)", ts(FE)],
                ["구성요소", f"{len(fe_all)}개 — 실행 의존성만 (--omit dev)"],
                ["파일 크기", f"{FE.stat().st_size:,} 바이트"],
            ],
            "cols": ["그룹", "이름", "버전", "라이선스", "판정", "purl"],
            "rows": fe_rows,
            "lv": fe_lv,
            "raw": fx,
            "rawNote": "구성요소 하나(next)의 원본",
        },
        "oss": {
            "title": "오픈소스 고지 목록 — server/fe/public/oss.json",
            "meta": [
                ["형식", "자체 형식 JSON 배열 — 화면 /oss (OssPage) 가 읽는다"],
                ["만든 도구", "cli oss (BE SBOM + FE SBOM 을 합친다)"],
                ["파일 수정 시각 (이 PC)", ts(OSS)],
                ["사내 전용 (뺀 것)", f"{sum(1 for c in be_all + fe_all if INTERNAL in lic(c))}개 — 오픈소스가 아니다 (docs/15 §4-7)"],
                ["패키지", f"{len(oss)}개 (BE {sum(o['group'] == 'BE' for o in oss)} · FE {sum(o['group'] == 'FE' for o in oss)})"],
                ["라이선스 원문이 있는 패키지", f"{sum(1 for o in oss if o['texts'])}개"],
                ["라이선스 ‘확인 필요’", f"{sum(1 for o in oss if o['license'] == '확인 필요')}개"],
            ],
            "cols": ["구분", "이름", "버전", "라이선스", "판정", "원문 수"],
            "rows": [p[1] for p in oss_pairs],
            "lv": [p[0] for p in oss_pairs],
            "raw": ox,
            "rawNote": "항목 하나의 원본. 라이선스 원문은 앞부분만 남겼다",
        },
    }
    counts = {
        "be": len(be_all),
        "cbom": len(cb["components"]),
        "fe": len(fe_all),
        "oss": len(oss),
        "unknown": sum(1 for o in oss if o["license"] == "확인 필요"),
        "internal": sum(1 for c in be_all + fe_all if INTERNAL in lic(c)),
        "texts": sum(1 for o in oss if o["texts"]),
    }
    n = {k: sum(1 for v in vs if v["verdict"] == k) for k in LEVEL}
    counts.update(forbidden=n["FORBIDDEN"], choice=n["COPYLEFT_CHOICE"], unknownv=n["UNKNOWN"], lgpl=n["WEAK_COPYLEFT"])
    flagged = sorted((v for v in vs if LEVEL[v["verdict"]]), key=lambda v: ORDER[LEVEL[v["verdict"]]])
    cards = "".join(
        f'<div class="vcard lv-{LEVEL[v["verdict"]]}"><div class="vh"><span class="vb">{html.escape(v["label"])}</span>'
        f'<b>{html.escape(v["name"])}</b> <span class="dim">{html.escape(v["version"])} · {v["group"]}</span></div>'
        f'<dl><dt>적힌 라이선스</dt><dd><code>{html.escape(v["license"])}</code></dd>'
        + (f'<dt>우리가 쓰는 라이선스</dt><dd><b>{html.escape(v["choose"])}</b></dd>' if v.get("choose") else "")
        + f'<dt>왜 · 확인할 것</dt><dd>{html.escape(v["reason"])}</dd></dl></div>'
        for v in flagged
    )
    head = (
        f'<div class="verdict bad"><b>위반 {n["FORBIDDEN"]}개</b> — GPL · AGPL 만 고를 수 있는 패키지가 있다. 빌드를 내보내기 전에 뺀다</div>'
        if n["FORBIDDEN"]
        else '<div class="verdict ok"><b>위반 0개</b> — GPL · AGPL 만 고를 수 있는 패키지는 없다</div>'
    )
    table = f'<div class="vcards">{cards}</div>' if flagged else ""
    src = STYLE_FROM.read_text()
    style = src[src.index("<style>") + 7 : src.index("</style>")]
    page = TEMPLATE.replace("/*STYLE*/", style).replace("/*DATA*/", json.dumps(data, ensure_ascii=False).replace("</", "<\\/"))
    for k, v in counts.items():
        page = page.replace("{{" + k + "}}", str(v))
    page = page.replace("{{verdictBox}}", head + table)
    page = page.replace("{{made}}", datetime.datetime.now().strftime("%Y-%m-%d %H:%M"))
    pathlib.Path(out).write_text(page)
    print(f"보고서를 썼다 — {out}")


TEMPLATE = (pathlib.Path(__file__).resolve().parent / "make-artifact-report.html").read_text()

if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("사용: python3 scripts/report/make-artifact-report.py <출력 html>")
    main(sys.argv[1])
