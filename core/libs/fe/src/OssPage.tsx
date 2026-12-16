'use client';
// 오픈소스 고지 — 로그인하지 않아도 본다. 코드를 옮겨 온 오픈소스(licenses.ts 의 COPIED_SOURCES)도 함께 고지한다 (docs/15. 품질 검사.md §4-5, API.md §9). 목록은 `cli oss` 가 만든 /oss.json
import { ChevronDown16Regular, ChevronRight16Regular } from '@fluentui/react-icons';
import { COPIED_SOURCES, licenseInfo, splitLicenses } from './licenses';
import { Fragment, useEffect, useState } from 'react';
import { installClickGuard } from './api';
import { BrandLogo, BrandName } from './branding';
import { Button, cx, Notice, Page, PageTitle, Popover, Spinner, StatusBadge, Table, TableWrap, Td, Th, TextLink } from './ui';

/** 한 줄 — group · texts · side 는 없을 수 있다 */
type Oss = { group?: string | null; name: string; version: string; license: string; texts?: string[]; side?: string; verdict?: string; flagged?: string[] };

/** 라이선스 판정 → 위험 정도. 판정은 cli 가 한 곳에서 하고(docs/15. 품질 검사.md §4-8) oss.json 의 verdict 로 온다 */
export type Risk = 'bad' | 'warn' | 'cond' | null;
export function riskOf(verdict: string | undefined): Risk {
  if (verdict === 'FORBIDDEN') return 'bad';
  if (verdict === 'COPYLEFT_CHOICE' || verdict === 'UNKNOWN') return 'warn';
  if (verdict === 'WEAK_COPYLEFT') return 'cond';
  return null;
}
export function riskLabel(r: Risk): string {
  return r === 'bad' ? '위반' : r === 'warn' ? '주의' : r === 'cond' ? '조건부' : '';
}
/** 더 나쁜 쪽이 큰 수 — 라이선스 종류 버튼은 가장 나쁜 것으로 칠한다 */
function rankOf(r: Risk | undefined): number {
  return r === 'bad' ? 3 : r === 'warn' ? 2 : r === 'cond' ? 1 : 0;
}
/** 위험 정도 → 표 줄 모양 — 옅은 바탕 + 첫 칸 왼쪽 띠. 위반 빨강 · 주의 주황 · 조건부 ink (docs/16. 화면.md §1-9) */
export function riskClass(r: Risk): string | undefined {
  if (r === 'bad') return '[&>td]:bg-negative/10 [&>td:first-child]:shadow-[inset_4px_0_0_var(--color-negative)]';
  if (r === 'warn') return '[&>td]:bg-warning/10 [&>td:first-child]:shadow-[inset_4px_0_0_var(--color-warning)]';
  if (r === 'cond') return '[&>td]:bg-field [&>td:first-child]:shadow-[inset_4px_0_0_var(--color-ink)]';
  return undefined;
}
/** 위험 정도 → 라이선스 종류 버튼 모양 */
function riskChipClass(r: Risk | undefined): string | undefined {
  if (r === 'bad') return 'border-negative bg-negative/10 text-negative hover:bg-negative/15 hover:text-negative';
  if (r === 'warn') return 'border-warning bg-warning/10 text-warning hover:bg-warning/15 hover:text-warning';
  if (r === 'cond') return 'bg-field text-ink';
  return undefined;
}
export function riskTone(r: Risk): 'danger' | 'warning' | 'brand' {
  return r === 'bad' ? 'danger' : r === 'warn' ? 'warning' : 'brand';
}

/** 오픈소스 목록의 판정을 패키지 이름 · 버전으로 찾는다 — SBOM 화면이 같은 판정으로 칠한다 */
export function useOssVerdicts(): Map<string, string> | null {
  const [map, setMap] = useState<Map<string, string> | null>(null);
  useEffect(() => {
    fetch('/oss.json', { cache: 'no-store' })
      .then((r) => (r.ok ? (r.json() as Promise<unknown>) : []))
      .then((j) => setMap(new Map((Array.isArray(j) ? (j as Oss[]) : []).map((o) => [`${o.group ?? ''}|${o.name}|${o.version}`, o.verdict ?? '']))))
      .catch(() => setMap(new Map()));
  }, []);
  return map;
}

export function OssPage() {
  useEffect(installClickGuard, []);
  const [count, setCount] = useState<number | null>(null);

  return (
    <div className="flex min-h-dvh flex-col bg-paper text-ink">
      {/* 로그인하지 않고 보는 화면 — 로그인한 뒤와 같은 머리글(paper 바탕 · 아래 rule 선) */}
      <header className="border-b border-rule bg-paper">
        <div className="mx-auto flex h-14 max-w-page items-center gap-2 px-4 sm:px-6">
          <span className="inline-flex min-w-0 items-center gap-2 text-lead font-semibold">
            <BrandLogo markClass="block size-6 shrink-0" logoClass="block h-6 w-auto max-w-30 shrink-0 object-contain" />
            <BrandName />
          </span>
          <TextLink href="/login" nav className="ml-auto shrink-0 text-caption">
            로그인 화면으로 →
          </TextLink>
        </div>
      </header>
      <main id="main" className="mx-auto w-full max-w-page flex-1 px-4 py-8 sm:px-6">
        <Page>
          <PageTitle
            description={
              count !== null
                ? `이 서비스가 쓰는 오픈소스 ${count}개 — 이름 · 버전 · 라이선스와 라이선스 원문`
                : '이 서비스가 쓰는 오픈소스 — 이름 · 버전 · 라이선스와 라이선스 원문'
            }
          >
            오픈소스 고지
          </PageTitle>
          <OssList onLoad={setCount} />
        </Page>
      </main>
    </div>
  );
}

/** BE · FE 묶음의 화면 이름 — 도움말 화면의 접는 목록 (docs/16. 화면.md §1-24) */
const GROUPS: [string, string][] = [
  ['BE', '서버 (BE)'],
  ['FE', '화면 (FE)'],
];

/**
 * 오픈소스 목록 — 로그인 화면의 오픈소스 고지와 도움말 화면이 함께 쓴다. 목록은 /oss.json, 끝에 코드를 옮겨 온 오픈소스(COPIED_SOURCES).
 * grouped 이면 요약 · 라이선스 종류를 먼저 보이고 서버 · 화면으로 나눈 접는 목록을 그린다 (도움말 화면)
 */
export function OssList({ onLoad, grouped }: { onLoad?: (count: number) => void; grouped?: boolean }) {
  const [items, setItems] = useState<Oss[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [opened, setOpened] = useState<Set<string>>(new Set());

  useEffect(() => {
    fetch('/oss.json', { cache: 'no-store' })
      .then((r) => {
        if (!r.ok) throw new Error(String(r.status));
        return r.json() as Promise<unknown>;
      })
      .then((j) => {
        const list = Array.isArray(j) ? (j as Oss[]) : [];
        setItems(list);
        onLoad?.(list.length);
      })
      .catch(() => setError('오픈소스 고지 목록을 읽지 못했습니다.'));
  }, [onLoad]);

  if (error)
    return (
      <div className="flex flex-col gap-6">
        <Notice value={{ intent: 'error', text: error }} />
        <CopiedSources />
      </div>
    );
  if (!items) return <Spinner>불러오는 중입니다</Spinner>;
  if (!grouped)
    return (
      <div className="flex flex-col gap-6">
        <OssTable items={items} showGroup />
        <LicenseKinds items={items} />
        <CopiedSources />
      </div>
    );
  // BE · FE 가 아닌 묶음이 생기면 그 이름 그대로 뒤에 붙인다 — 빠뜨리지 않게
  const groups = [...GROUPS, ...[...new Set(items.map((o) => o.group ?? '-'))].filter((g) => !GROUPS.some(([k]) => k === g)).map((g): [string, string] => [g, g])];
  const toggle = (g: string) =>
    setOpened((prev) => {
      const next = new Set(prev);
      if (next.has(g)) next.delete(g);
      else next.add(g);
      return next;
    });
  return (
    <div className="flex flex-col gap-4">
      <p className="text-caption text-graphite">
        {items.length}개 패키지 · {licenseStats(items).counts.size}종 라이선스 — 이 서비스에 들어 있는 오픈소스와 그 라이선스입니다. 이름 · 버전 · 라이선스 원문을 볼 수 있습니다.
      </p>
      <LicenseKinds items={items} />
      <div className="flex flex-col gap-2">
        {groups.map(([g, label]) => {
          const list = items.filter((o) => (o.group ?? '-') === g);
          if (list.length === 0) return null;
          const shown = opened.has(g);
          return (
            <div key={g} className="flex flex-col gap-2">
              <Button
                variant="quiet"
                size="sm"
                className="self-start font-semibold text-ink"
                aria-expanded={shown}
                aria-controls={`oss-group-${g}`}
                leftIcon={shown ? <ChevronDown16Regular aria-hidden="true" /> : <ChevronRight16Regular aria-hidden="true" />}
                onClick={() => toggle(g)}
              >
                {label} <span className="font-normal text-graphite tabular-nums">{list.length}개</span>
              </Button>
              {shown && (
                <div id={`oss-group-${g}`}>
                  <OssTable items={list} />
                </div>
              )}
            </div>
          );
        })}
      </div>
      <CopiedSources />
    </div>
  );
}

/** 오픈소스 표 — 줄의 "원문 보기" 를 클릭하시면 그 아래 줄에 라이선스 원문이 펼쳐진다 */
function OssTable({ items, showGroup }: { items: Oss[]; showGroup?: boolean }) {
  const [open, setOpen] = useState<string | null>(null);
  const cols = showGroup ? 5 : 4;
  return (
    <TableWrap>
      <Table aria-label="오픈소스 목록">
        <thead>
          <tr>
            {showGroup && <Th>구분</Th>}
            <Th>이름</Th>
            <Th>버전</Th>
            <Th>라이선스</Th>
            <Th>라이선스 원문</Th>
          </tr>
        </thead>
        <tbody>
          {items.map((o) => {
            // group 은 BE · FE 구분이다 (cli oss) — 이름에 붙이지 않고 따로 보여 준다
            const key = `${o.group ?? ''}:${o.name}@${o.version}`;
            const shown = open === key;
            const risk = riskOf(o.verdict);
            return (
              <Fragment key={key}>
                <tr className={riskClass(risk)}>
                  {showGroup && <Td>{o.group ?? '-'}</Td>}
                  <Td>
                    {o.name}
                    {o.side ? ` (${o.side})` : ''}
                  </Td>
                  <Td className="tabular-nums">{o.version}</Td>
                  <Td>
                    <span className="inline-flex items-center gap-2">
                      {o.license}
                      {risk && <StatusBadge tone={riskTone(risk)}>{riskLabel(risk)}</StatusBadge>}
                    </span>
                  </Td>
                  <Td>
                    {o.texts && o.texts.length > 0 ? (
                      <Button size="sm" variant="quiet" className="-ml-2" aria-expanded={shown} onClick={() => setOpen(shown ? null : key)}>
                        {shown ? '원문 닫기' : '원문 보기'}
                      </Button>
                    ) : (
                      '-'
                    )}
                  </Td>
                </tr>
                {shown && (
                  // 원문은 표 너비 전체를 쓰는 줄에 — 좁은 칸에 넣으면 한두 낱말씩 끊겨 읽을 수 없다
                  <tr>
                    <Td colSpan={cols} wrap className="bg-field">
                      {o.texts?.map((t, i) => (
                        <LicenseText key={i} text={t} />
                      ))}
                    </Td>
                  </tr>
                )}
              </Fragment>
            );
          })}
        </tbody>
      </Table>
    </TableWrap>
  );
}

/** 라이선스 원문 — 고정폭 글자, 길면 안에서 스크롤 */
function LicenseText({ text, className }: { text: string; className?: string }) {
  return <pre className={cx('max-h-80 overflow-y-auto overscroll-contain rounded-control bg-paper p-3 font-mono text-micro whitespace-pre-wrap text-ink', className)}>{text}</pre>;
}

/** 코드를 옮겨 온 오픈소스 — 패키지로 받지 않고 소스를 옮겨 와 고쳐 쓴 것. 패키지 목록(oss.json)에 나오지 않으므로 따로 고지한다 */
function CopiedSources() {
  if (COPIED_SOURCES.length === 0) return null;
  return (
    <section aria-labelledby="copied-sources" className="flex flex-col gap-3">
      <p id="copied-sources" className="text-caption font-medium text-ink">
        코드를 옮겨 온 오픈소스
      </p>
      <ul className="flex flex-col gap-3">
        {COPIED_SOURCES.map((c) => (
          <li key={c.name} className="rounded-surface border border-rule bg-paper p-5">
            <p className="flex flex-wrap items-baseline gap-x-2 gap-y-1">
              <span className="text-body font-semibold text-ink">{c.name}</span>
              <span className="text-caption text-graphite tabular-nums">{c.version}</span>
              <span className="rounded-tag bg-field px-1.5 text-micro font-medium text-ink">{c.license}</span>
            </p>
            <dl className="mt-3 grid grid-cols-[max-content_1fr] gap-x-4 gap-y-1.5 text-caption [&_dd]:min-w-0 [&_dt]:text-graphite">
              <dt>저작권</dt>
              <dd>Copyright (c) {c.holder}</dd>
              <dt>쓴 곳</dt>
              <dd>{c.files}</dd>
              <dt>가져온 것</dt>
              <dd>{c.taken.join(' / ')}</dd>
              <dt>바꾼 점</dt>
              <dd>{c.changes.join(' / ')}</dd>
              {c.site && (
                <>
                  <dt>사이트</dt>
                  <dd>
                    <TextLink href={c.site} external>
                      {c.site}
                    </TextLink>
                  </dd>
                </>
              )}
              <dt>원본</dt>
              <dd>
                <TextLink href={c.url} external>
                  {c.url}
                </TextLink>
              </dd>
            </dl>
            <details className="group mt-3">
              <summary className="inline-flex cursor-pointer list-none items-center gap-1 rounded-control text-caption font-medium text-graphite hover:text-ink [&::-webkit-details-marker]:hidden">
                <ChevronRight16Regular aria-hidden="true" className="group-open:rotate-90 motion-safe:transition-transform" />
                라이선스 원문
              </summary>
              <LicenseText text={c.text} className="mt-2 bg-field" />
            </details>
          </li>
        ))}
      </ul>
    </section>
  );
}

/** 라이선스 종류마다 쓰는 패키지 수와 가장 나쁜 판정 — 그 라이선스를 쓰는 패키지 중 하나라도 위반이면 빨강 */
function licenseStats(items: Oss[]): { counts: Map<string, number>; risk: Map<string, Risk> } {
  const counts = new Map<string, number>();
  const risk = new Map<string, Risk>();
  for (const o of items)
    for (const id of new Set(splitLicenses(o.license))) {
      counts.set(id, (counts.get(id) ?? 0) + 1);
      // 칠하는 것은 문제가 되는 라이선스 자신뿐이다 — 이중 라이선스의 다른 쪽(EPL 등)은 칠하지 않는다
      const r = o.flagged?.includes(id) ? riskOf(o.verdict) : null;
      if (rankOf(r) > rankOf(risk.get(id))) risk.set(id, r);
    }
  return { counts, risk };
}

/** 라이선스 하나의 설명 */
function LicenseDetail({ id, count }: { id: string; count: number }) {
  const info = licenseInfo(id);
  if (!info) return <p className="text-caption">이 라이선스의 설명은 아직 없습니다. 목록의 &quot;원문 보기&quot; 로 라이선스 원문을 확인하세요.</p>;
  return (
    <div className="flex flex-col gap-2 text-caption">
      <div>
        <p className="text-body font-semibold text-ink">{info.name}</p>
        <p className="text-micro font-medium text-graphite">{info.kind}</p>
      </div>
      <ul className="flex list-disc flex-col gap-1 pl-5">
        {info.points.map((p) => (
          <li key={p}>{p}</li>
        ))}
      </ul>
      <dl className="grid grid-cols-[max-content_1fr] gap-x-3 gap-y-1 [&_dd]:min-w-0 [&_dt]:text-graphite">
        <dt>이 서비스에서</dt>
        <dd>{info.policy}</dd>
        <dt>쓰는 패키지</dt>
        <dd className="tabular-nums">{count}개</dd>
        <dt>원문</dt>
        <dd>
          <TextLink href={info.url} external>
            {info.url}
          </TextLink>
        </dd>
      </dl>
      <p className="text-micro text-graphite">요약입니다. 법률 검토가 아니며, 원문이 우선합니다.</p>
    </div>
  );
}

/**
 * 목록에 나오는 라이선스 종류 — 클릭하시면 그 라이선스 설명이 버튼 아래 작은 창(Popover)으로 뜬다 (docs/16. 화면.md §1-7).
 * 모달 대화상자를 쓰지 않는다. Esc · 바깥 클릭으로 닫힌다.
 */
function LicenseKinds({ items }: { items: Oss[] }) {
  const [open, setOpen] = useState<string | null>(null);
  const { counts, risk } = licenseStats(items);
  const kinds = [...counts.entries()].sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]));
  return (
    <section aria-labelledby="license-kinds" className="flex flex-col gap-2">
      <p className="text-caption font-medium text-ink" id="license-kinds">
        라이선스 종류 — 클릭하시면 설명이 나옵니다.
      </p>
      <div className="flex flex-wrap gap-2">
        {kinds.map(([id, n]) => (
          <Popover
            key={id}
            label={`${id} 설명`}
            width="w-[26rem]"
            open={open === id}
            onOpenChange={(o) => setOpen(o ? id : null)}
            trigger={(p) => (
              <Button {...p} size="sm" className={riskChipClass(risk.get(id))}>
                {id} <span className="tabular-nums">({n})</span>
                {risk.get(id) ? ` · ${riskLabel(risk.get(id) ?? 'warn')}` : ''}
              </Button>
            )}
          >
            <LicenseDetail id={id} count={n} />
          </Popover>
        ))}
      </div>
    </section>
  );
}
