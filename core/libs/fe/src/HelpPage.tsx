'use client';
// 도움말 — 설정의 "도움말" 로 온다. 기본 정보 · 오픈소스 라이선스는 로그인한 누구나, 구성 버전 · 등급 안내 · SBOM · CBOM 은 owner 이상 (docs/16. 화면.md §1-24, API.md §8-2)
import { useEffect, useState } from 'react';
import { messageOf, post } from './api';
import { CbomView, SbomView } from './boms';
import { formatTime, isOwner } from './labels';
import { DESIGN_SOURCES } from './licenses';
import { OssList } from './OssPage';
import { useShell } from './shell';
import { Notice, Page, PageTitle, Section, Spinner, Table, TableWrap, Td, TextLink, Th } from './ui';

type RoleEntry = { role: string; code: string; name: string; summary: string; can: string[]; cannot: string[]; grantedBy: string };
/** `/api/help/info` 응답 — 읽지 못한 값은 null, components · roles 는 owner 이상에게만 온다 */
type HelpInfo = {
  product: string | null;
  version: string | null;
  builtAt: string | null;
  components: { label: string; value: string }[] | null;
  roles: { entries: RoleEntry[]; note: string } | null;
};

const UNKNOWN = '확인 불가';

/** 등급 설명 안의 한글 등급 이름(처음 한 번)에 형광펜(marker)을 칠한다 — 이름이 설명에 들어 있는 것은 서버 `RoleGuide.Entry` 가 보장한다 */
function RoleSummary({ summary, name }: { summary: string; name: string }) {
  const at = summary.indexOf(name);
  if (at < 0) return <>{summary}</>;
  return (
    <>
      {summary.slice(0, at)}
      {/* "최고 관리자" 가 두 줄로 갈라지지 않게 */}
      <mark className="px-1 font-semibold whitespace-nowrap">{name}</mark>
      {summary.slice(at + name.length)}
    </>
  );
}

export function HelpPage() {
  const { dashboard } = useShell();
  const [info, setInfo] = useState<HelpInfo | null>(null);
  const [error, setError] = useState<string | null>(null);
  // SBOM · CBOM 은 숨기기만 한다 — 판정은 서버가 한다 (docs/16. 화면.md §1-8)
  const owner = isOwner(dashboard.me.role);

  useEffect(() => {
    post<HelpInfo>('/api/help/info')
      .then(setInfo)
      .catch((e) => setError(messageOf(e)));
  }, []);

  // 주소의 #절(예: 사용자관리에서 온 #help-roles)로 간다 — 그 절은 응답을 받은 뒤에 그려지므로 브라우저가 처음 열 때는 찾지 못한다
  useEffect(() => {
    if (!info) return;
    const id = decodeURIComponent(window.location.hash.slice(1));
    if (id) document.getElementById(id)?.scrollIntoView();
  }, [info]);

  const rows: { label: string; value: string }[] = info
    ? [
        { label: '제품', value: info.product ? `${info.product} ${info.version ?? `(버전 ${UNKNOWN})`}` : UNKNOWN },
        { label: '빌드 시각', value: info.builtAt ? formatTime(info.builtAt) : UNKNOWN },
        ...(info.components ?? []),
      ]
    : [];

  const cell = 'align-top';
  return (
    <Page>
      <PageTitle description="이 서비스의 버전, 화면 디자인 출처, 쓰고 있는 오픈소스를 안내합니다.">도움말</PageTitle>

      <Section id="help-basic" title="기본 정보">
        {error && <Notice value={{ intent: 'error', text: error }} />}
        {!info && !error && <Spinner>불러오는 중입니다</Spinner>}
        {info && (
          <TableWrap>
            <Table aria-label="기본 정보">
              <tbody>
                {rows.map((r) => (
                  <tr key={r.label}>
                    {/* 값이 길어도 이름이 줄바꿈되지 않게 */}
                    <Th scope="row" className="w-36">
                      {r.label}
                    </Th>
                    <Td wrap>{r.value}</Td>
                  </tr>
                ))}
              </tbody>
            </Table>
          </TableWrap>
        )}
      </Section>

      {/* 등급 안내 — 서버가 owner 아래 등급의 응답에서 뺀다 (docs/16. 화면.md §1-24-1). 사용자관리의 등급 칸에서 이 절로 온다 */}
      {info?.roles && (
        <Section id="help-roles" className="scroll-mt-20" title="등급 안내" description={info.roles.note}>
          <TableWrap>
            <Table aria-label="등급 안내" className="min-w-[48rem] table-fixed">
              <thead>
                <tr>
                  <Th className="w-52">등급</Th>
                  <Th>할 수 있는 일</Th>
                  <Th>할 수 없는 일</Th>
                  <Th className="w-52">누가 주나</Th>
                </tr>
              </thead>
              <tbody>
                {info.roles.entries.map((r) => (
                  <tr key={r.role}>
                    <Td wrap className={cell}>
                      <p className="font-mono font-semibold text-ink">{r.code}</p>
                      <p className="mt-1 text-graphite">
                        <RoleSummary summary={r.summary} name={r.name} />
                      </p>
                    </Td>
                    <Td wrap className={cell}>
                      <ul className="flex list-disc flex-col gap-1 pl-4">
                        {r.can.map((t) => (
                          <li key={t}>{t}</li>
                        ))}
                      </ul>
                    </Td>
                    <Td wrap className={cell}>
                      <ul className="flex list-disc flex-col gap-1 pl-4">
                        {r.cannot.map((t) => (
                          <li key={t}>{t}</li>
                        ))}
                      </ul>
                    </Td>
                    <Td wrap className={cell}>
                      {r.grantedBy}
                    </Td>
                  </tr>
                ))}
              </tbody>
            </Table>
          </TableWrap>
        </Section>
      )}

      {/* 화면 디자인 출처 — 디자인 · 글꼴을 어디서 가져왔는지 한눈에. 라이선스 원문은 아래 오픈소스 라이선스 절에 있다 */}
      <Section
        id="help-design"
        className="scroll-mt-20"
        title="화면 디자인 출처"
        description="이 서비스의 화면 디자인과 글꼴은 아래 오픈소스에서 가져왔습니다. 라이선스 원문은 아래 오픈소스 라이선스에서 볼 수 있습니다."
      >
        <TableWrap>
          <Table aria-label="화면 디자인 출처" className="min-w-[48rem]">
            <thead>
              <tr>
                <Th className="w-28">구분</Th>
                <Th className="w-56">이름 · 버전</Th>
                <Th className="w-56">저작권 · 라이선스</Th>
                <Th>어디에 쓰나</Th>
              </tr>
            </thead>
            <tbody>
              {DESIGN_SOURCES.map((d) => (
                <tr key={d.name}>
                  <Th scope="row" className={cell}>
                    {d.part}
                  </Th>
                  <Td wrap className={cell}>
                    <TextLink href={d.url} external>
                      {d.name}
                    </TextLink>
                    <p className="mt-1 text-graphite tabular-nums">{d.version}</p>
                  </Td>
                  <Td wrap className={cell}>
                    <p>Copyright (c) {d.holder}</p>
                    <p className="mt-1 text-graphite">{d.license}</p>
                  </Td>
                  <Td wrap className={cell}>
                    {d.use}
                  </Td>
                </tr>
              ))}
            </tbody>
          </Table>
        </TableWrap>
      </Section>

      <Section id="help-oss" title="오픈소스 라이선스">
        <OssList grouped />
      </Section>

      {owner && (
        <Section
          id="help-sbom"
          title="SBOM — 소프트웨어 구성 목록"
          description="SBOM(Software Bill of Materials)은 이 서비스에 들어간 패키지의 이름 · 버전 · 라이선스를 국제 표준 형식(CycloneDX)으로 적은 목록입니다. 빌드할 때 만들어집니다."
        >
          <SbomView />
        </Section>
      )}

      {owner && (
        <Section
          id="help-cbom"
          title="CBOM — 암호 구성 목록"
          description="CBOM(Cryptography Bill of Materials)은 이 서비스가 쓰는 암호 알고리즘과 그 용도를 CycloneDX 형식으로 적은 목록입니다."
        >
          <CbomView />
        </Section>
      )}
    </Page>
  );
}
