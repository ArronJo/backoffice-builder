'use client';
// SBOM · CBOM 보기 — 도움말 화면에 넣는다. owner 이상만 (서버가 판정한다, docs/16. 화면.md §1-8 · §1-24)
import { useEffect, useState } from 'react';
import { messageOf, post } from './api';
import { formatTime } from './labels';
import { riskClass, riskLabel, riskOf, riskTone, useOssVerdicts } from './OssPage';
import { Notice, SearchField, Spinner, StatusBadge, Table, TableWrap, Tabs, Td, Th } from './ui';

type Component = { group: string; name: string; version: string; license: string; purl: string };
type Sbom = { available: boolean; spec: string | null; generatedAt: string | null; tool: string | null; components: Component[] };
type Algorithm = { name: string; primitive: string; parameterSet: string; mode: string; functions: string[]; purpose: string; quantumLevel: number | null };
type Cbom = { available: boolean; spec: string | null; algorithms: Algorithm[] };

/** CycloneDX 의 암호 종류 이름 — 화면에 보일 우리말 */
const PRIMITIVE = new Map([
  ['ae', '인증 암호화'],
  ['mac', '위변조 확인값(MAC)'],
  ['kdf', '키 · 비밀번호 유도'],
  ['kem', '키 교환(KEM)'],
  ['hash', '해시'],
  ['signature', '전자서명'],
]);

/** SBOM — 서버 · 화면 탭과 찾기 */
export function SbomView() {
  const [data, setData] = useState<{ be: Sbom; fe: Sbom } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = useState<'be' | 'fe'>('be');
  const [q, setQ] = useState('');
  const verdicts = useOssVerdicts();
  useEffect(() => {
    post<{ be: Sbom; fe: Sbom }>('/api/boms/sbom')
      .then(setData)
      .catch((e) => setError(messageOf(e)));
  }, []);
  if (error) return <Notice value={{ intent: 'error', text: error }} />;
  if (!data) return <Spinner>불러오는 중입니다</Spinner>;
  const cur = tab === 'be' ? data.be : data.fe;
  const t = q.trim().toLowerCase();
  const rows = cur.components.filter((x) => !t || `${x.group} ${x.name} ${x.version} ${x.license}`.toLowerCase().includes(t));
  return (
    <div className="flex flex-col gap-3">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <Tabs
          label="SBOM 구분"
          value={tab}
          onChange={setTab}
          items={[
            { value: 'be', label: `서버 (BE) ${data.be.available ? `${data.be.components.length}개` : ''}` },
            { value: 'fe', label: `화면 (FE) ${data.fe.available ? `${data.fe.components.length}개` : ''}` },
          ]}
        />
        <SearchField
          className="w-full sm:w-72"
          size="sm"
          value={q}
          onChange={(e) => setQ(e.currentTarget.value)}
          onClear={() => setQ('')}
          placeholder="이름 · 버전 · 라이선스로 찾기"
          aria-label="SBOM 찾기"
        />
      </div>
      {!cur.available ? (
        <Notice value={{ intent: 'warning', text: 'SBOM 파일이 없습니다. 빌드한 뒤 서버 설정(backoffice.boms)의 경로에 파일을 두세요.' }} />
      ) : (
        <>
          <p className="text-micro text-graphite">
            형식 CycloneDX {cur.spec ?? '-'} · 만든 시각 {formatTime(cur.generatedAt)} · 만든 도구 {cur.tool ?? '-'} · 보이는 것 {rows.length} / {cur.components.length}개
          </p>
          <TableWrap>
            <Table aria-label={`${tab === 'be' ? '서버' : '화면'} SBOM`}>
              <thead>
                <tr>
                  <Th>그룹</Th>
                  <Th>이름</Th>
                  <Th>버전</Th>
                  <Th>라이선스</Th>
                  <Th>purl</Th>
                </tr>
              </thead>
              <tbody>
                {rows.map((x) => {
                  // 판정은 오픈소스 목록(cli 가 판정)에서 이름 · 버전으로 찾는다 — 사내 전용 모듈은 목록에 없어 칠하지 않는다
                  const name = x.group ? `${x.group}${x.purl.startsWith('pkg:npm') ? '/' : ':'}${x.name}` : x.name;
                  const risk = riskOf(verdicts?.get(`${tab === 'be' ? 'BE' : 'FE'}|${name}|${x.version}`));
                  return (
                    <tr key={x.purl || `${x.group}:${x.name}@${x.version}`} className={riskClass(risk)}>
                      <Td>{x.group || '-'}</Td>
                      <Td>{x.name}</Td>
                      <Td className="tabular-nums">{x.version}</Td>
                      <Td>
                        <span className="inline-flex items-center gap-2">
                          {x.license || '-'}
                          {risk && <StatusBadge tone={riskTone(risk)}>{riskLabel(risk)}</StatusBadge>}
                        </span>
                      </Td>
                      <Td className="font-mono text-micro text-graphite">{x.purl}</Td>
                    </tr>
                  );
                })}
              </tbody>
            </Table>
          </TableWrap>
        </>
      )}
    </div>
  );
}

/** CBOM — 암호 알고리즘 표. 양자내성 등급 0 은 빨갛게 (docs/16. 화면.md §1-9) */
export function CbomView() {
  const [data, setData] = useState<Cbom | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    post<Cbom>('/api/boms/cbom')
      .then(setData)
      .catch((e) => setError(messageOf(e)));
  }, []);
  if (error) return <Notice value={{ intent: 'error', text: error }} />;
  if (!data) return <Spinner>불러오는 중입니다</Spinner>;
  if (!data.available) return <Notice value={{ intent: 'warning', text: 'CBOM 파일이 없습니다. 빌드한 뒤 서버 설정(backoffice.boms)의 경로에 파일을 두세요.' }} />;
  return (
    <div className="flex flex-col gap-3">
      <p className="text-micro text-graphite">
        형식 CycloneDX {data.spec ?? '-'} · 이 서비스가 쓰는 암호 알고리즘 {data.algorithms.length}개 · 양자내성 등급은 NIST 기준 1 ~ 5 (클수록 강함), 0 은 양자 컴퓨터에 깨지는
        알고리즘이라 빨갛게 표시합니다. - 는 등급을 매길 근거가 없는 것입니다. 판정 근거: CBOM 파일의 nistQuantumSecurityLevel
      </p>
      <TableWrap>
        <Table aria-label="CBOM">
          <thead>
            <tr>
              <Th>알고리즘</Th>
              <Th>종류</Th>
              <Th>매개변수</Th>
              <Th>모드</Th>
              <Th>하는 일</Th>
              <Th>어디에 쓰나</Th>
              <Th>양자내성 (NIST 등급)</Th>
            </tr>
          </thead>
          <tbody>
            {data.algorithms.map((a) => (
              // 등급 0 = 어느 NIST 등급도 못 미침 — 양자 컴퓨터에 깨지는 알고리즘이라 빨갛게 (docs/16. 화면.md §1-9)
              <tr key={a.name} className={a.quantumLevel === 0 ? riskClass('bad') : undefined}>
                <Td className="font-medium">{a.name}</Td>
                <Td>{PRIMITIVE.get(a.primitive) ?? a.primitive}</Td>
                <Td>{a.parameterSet || '-'}</Td>
                <Td>{a.mode || '-'}</Td>
                <Td>{a.functions.join(', ')}</Td>
                <Td wrap className="min-w-60">
                  {a.purpose}
                </Td>
                <Td>{a.quantumLevel === null ? '-' : a.quantumLevel === 0 ? <StatusBadge tone="danger">0 · 양자에 취약</StatusBadge> : `${a.quantumLevel}등급`}</Td>
              </tr>
            ))}
          </tbody>
        </Table>
      </TableWrap>
    </div>
  );
}
