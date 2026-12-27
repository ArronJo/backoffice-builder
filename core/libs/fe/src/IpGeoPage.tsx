'use client';
// 설정 > IP 위치 DB — 넣은 기록 · IP 찾기 · 구간 목록. owner 이상, 읽기만 (docs/06. 사용자 관리.md §4-7 · docs/16. 화면.md §1-30)
import { ArrowUpload20Regular, ChevronLeft16Regular, ChevronRight16Regular, Search20Regular } from '@fluentui/react-icons';
import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { AlignedAction, Code, Combobox, DbIpSource, FileField, FilterBar, Muted } from './adminParts';
import { messageOf, PAGE_SIZES, post, postForm, type PageSize } from './api';
import { countryName } from './DevicesPage';
import { canSee, formatTime } from './labels';
import { useShell } from './shell';
import {
  Button,
  DescriptionList,
  EmptyRow,
  Notice,
  Page,
  PageTitle,
  Popup,
  ProgressBar,
  RadioGroup,
  Section,
  Select,
  StatusDot,
  Table,
  TableWrap,
  Tag,
  Td,
  TextField,
  Th,
  type NoticeValue,
} from './ui';

type Info = {
  path: string;
  exists: boolean;
  bytes: number | string | null;
  meta: Record<string, string> | null;
  canLoad: boolean;
  chunkBytes: number | string;
  maxBytes: number | string;
};
type LoadStatus = {
  state: 'IDLE' | 'UPLOADING' | 'LOADING' | 'DONE' | 'FAILED';
  source: string | null;
  mode: string | null;
  by: string | null;
  received: number | string;
  total: number | string;
  rows: number | string;
  message: string | null;
  startedAt: string | null;
  finishedAt: string | null;
};
type Mode = 'new' | 'update';
type Filter = { country: string; region: string; city: string };
type Range = { start: string; end: string; country: string | null; region: string | null; city: string | null };
type Ranges = { rows: Range[]; next: string | null; hit: string | null };

const MODE_LABEL = new Map([
  ['new', '초기화 후 새로 넣기'],
  ['update', 'UPDATE'],
]);
const FILE_NAME = /^dbip-(city|country)-lite-\d{4}-\d{2}\.csv(\.gz)?$/;
const englishNames = new Intl.DisplayNames(['en'], { type: 'region' });
/** 영문 나라 이름 — 나라 고르기에서 한글 · 영문 · 코드 어느 것으로도 찾게 (docs/16. 화면.md §1-30) */
function englishName(code: string): string {
  try {
    return englishNames.of(code) ?? code;
  } catch {
    return code;
  }
}
const n = (v: number | string) => Number(v).toLocaleString('ko-KR');

/** 넣기 진행 상태 — 업로드 · 넣기 · 끝 · 실패 */
function LoadState({ s }: { s: LoadStatus }) {
  if (s.state === 'IDLE') return null;
  const tone = s.state === 'DONE' ? 'positive' : s.state === 'FAILED' ? 'negative' : 'warning';
  const label = { UPLOADING: '올리는 중', LOADING: '넣는 중', DONE: '끝', FAILED: '실패' }[s.state];
  return (
    <div role="status" className="flex flex-col gap-2 rounded-control border border-rule bg-field px-4 py-3">
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
        <StatusDot tone={tone}>{label}</StatusDot>
        <span className="text-caption text-graphite">
          {s.source} · {s.mode ? (MODE_LABEL.get(s.mode) ?? s.mode) : '-'} · {s.by ?? '-'}
        </span>
      </div>
      {s.state === 'UPLOADING' && <ProgressBar value={(Number(s.received) / Math.max(1, Number(s.total))) * 100} label="올린 양" />}
      <p className="text-caption text-graphite tabular-nums">
        {s.state === 'LOADING' && `${n(s.rows)}줄 넣는 중입니다.`}
        {s.state === 'UPLOADING' && `${mb(s.received)} / ${mb(s.total)} 올렸습니다.`}
        {(s.state === 'DONE' || s.state === 'FAILED') && `${s.message ?? ''} (${formatTime(s.finishedAt)})`}
      </p>
    </div>
  );
}

function mb(bytes: number | string | null): string {
  return bytes === null ? '-' : `${(Number(bytes) / 1024 / 1024).toLocaleString('ko-KR', { maximumFractionDigits: 1 })}MB`;
}

export function IpGeoPage() {
  const { dashboard } = useShell();
  const [info, setInfo] = useState<Info | null>(null);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [from, setFrom] = useState('');
  const [filter, setFilter] = useState<Filter>({ country: '', region: '', city: '' });
  // 찾기를 클릭하신 때의 조건 — 이전 · 다음 쪽은 이 조건으로 넘긴다
  const [applied, setApplied] = useState<Filter>({ country: '', region: '', city: '' });
  const [countries, setCountries] = useState<string[]>([]);
  const [regions, setRegions] = useState<string[]>([]);
  const [size, setSize] = useState<PageSize>('10');
  const [page, setPage] = useState<Ranges | null>(null);
  // 지나온 쪽의 시작 IP — 이전 쪽으로 돌아갈 때 쓴다 (수백만 줄이라 번호가 아니라 시작 IP 로 넘긴다)
  const [trail, setTrail] = useState<string[]>([]);
  const [status, setStatus] = useState<LoadStatus | null>(null);
  const [uploadOpen, setUploadOpen] = useState(false);
  const [file, setFile] = useState<File | null>(null);
  const [mode, setMode] = useState<Mode>('new');
  const [sending, setSending] = useState<number | null>(null);
  const polling = useRef<ReturnType<typeof setInterval> | null>(null);

  const loadInfo = useCallback(async () => {
    try {
      setInfo(await post<Info>('/api/ip-geo/info'));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);

  /** 넣는 동안 1초마다 상태를 읽고, 끝나면 기록 · 목록을 다시 읽는다 */
  const watch = useCallback(() => {
    if (polling.current) return;
    polling.current = setInterval(() => {
      void (async () => {
        try {
          const s = await post<LoadStatus>('/api/ip-geo/load/status');
          setStatus(s);
          if (s.state !== 'UPLOADING' && s.state !== 'LOADING') {
            if (polling.current) clearInterval(polling.current);
            polling.current = null;
            await loadInfo();
          }
        } catch {
          // 다음 번에 다시 읽는다
        }
      })();
    }, 1000);
  }, [loadInfo]);

  /** find 는 찾기를 클릭하신 때만 — 그때만 찾은 줄을 강조하고, 쪽을 넘길 때는 하지 않는다 */
  const loadRanges = useCallback(async (start: string, sz: PageSize, f: Filter, find: boolean) => {
    try {
      const r = await post<Ranges>('/api/ip-geo/ranges', { from: start, size: sz, ...f });
      setPage(find ? r : { ...r, hit: null });
      if (find && start !== '' && r.hit === null) setNotice({ intent: 'info', text: `${start} 가 든 구간이 조건에 없어 그 다음 구간부터 보여 줍니다.` });
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);

  // 나라를 고르면 그 나라의 지역 목록을 읽는다
  useEffect(() => {
    if (filter.country === '') {
      setRegions([]);
      return;
    }
    void post<string[]>('/api/ip-geo/options', { country: filter.country })
      .then(setRegions)
      .catch(() => setRegions([]));
  }, [filter.country]);

  useEffect(() => {
    void loadInfo();
    void loadRanges('', '10', { country: '', region: '', city: '' }, false);
    void post<string[]>('/api/ip-geo/options', { country: '' })
      .then(setCountries)
      .catch(() => setCountries([]));
    void (async () => {
      try {
        const s = await post<LoadStatus>('/api/ip-geo/load/status');
        setStatus(s);
        // 올리는 중(UPLOADING)은 따라보지 않는다 — 올리다 만 것이면 끝나지 않아, 1초마다 부르는 요청이 세션을 계속 늘린다
        if (s.state === 'LOADING') watch();
      } catch {
        // 상태를 못 읽어도 화면은 그대로 쓴다
      }
    })();
    return () => {
      if (polling.current) clearInterval(polling.current);
      polling.current = null;
    };
  }, [loadInfo, loadRanges, watch]);

  if (!canSee.ipGeo(dashboard.me.role)) return <Notice value={{ intent: 'error', text: '권한이 없습니다.' }} />;

  const closeUpload = () => {
    setUploadOpen(false);
    setFile(null);
    setMode('new');
  };
  /** 25MB 조각으로 나눠 순서대로 올리고, 다 올리면 넣기를 시작한다 (docs/06. 사용자 관리.md §4-7-1) */
  const upload = async () => {
    if (!file || !info) return;
    if (!FILE_NAME.test(file.name)) {
      setNotice({ intent: 'error', text: 'DB-IP Lite CSV 이름(dbip-city-lite-연-월.csv.gz 등) 그대로 올리세요.' });
      return;
    }
    if (file.size > Number(info.maxBytes)) {
      setNotice({ intent: 'error', text: `파일 크기는 ${mb(info.maxBytes)} 까지입니다.` });
      return;
    }
    setNotice(null);
    setSending(0);
    try {
      const { id } = await post<{ id: string }>('/api/ip-geo/load/begin', { name: file.name, size: String(file.size) });
      const step = Number(info.chunkBytes);
      for (let i = 0, off = 0; off < file.size; i++, off += step) {
        const form = new FormData();
        form.append('id', id);
        form.append('index', String(i));
        form.append('file', file.slice(off, Math.min(file.size, off + step)), 'part');
        await postForm<{ message: string }>('/api/ip-geo/load/chunk', form);
        setSending(Math.min(file.size, off + step) / file.size);
      }
      const r = await post<{ message: string }>('/api/ip-geo/load/finish', { id, mode });
      setNotice({ intent: 'success', text: r.message });
      closeUpload();
      watch();
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setSending(null);
    }
  };

  const browse = (e: FormEvent) => {
    e.preventDefault();
    setNotice(null);
    setTrail([]);
    setApplied(filter);
    // 앞뒤 공백 · 끝의 점은 서버도 떼지만 화면에서도 정리해 보여 준다
    const ip = from.trim().replace(/\.+$/, '');
    setFrom(ip);
    void loadRanges(ip, size, filter, true);
  };
  const current = page?.rows.at(0)?.start ?? '';
  const meta = info?.meta;

  return (
    <Page>
      <PageTitle>IP 위치 DB</PageTitle>
      <Notice value={notice} />
      {info && !info.exists && (
        <Notice value={{ intent: 'warning', text: 'IP 위치 DB 가 없습니다. 나라 · 지역 · 도시가 비어 보입니다. scripts/data/fetch-db-ip.sh --import 로 받아 넣으세요.' }} />
      )}

      <Section
        id="geo-info"
        title="넣은 기록"
        actions={
          info?.canLoad && (
            <Button
              variant="primary"
              leftIcon={<ArrowUpload20Regular aria-hidden="true" />}
              onClick={() => setUploadOpen(true)}
              // 올리다 만 것은 새로 올리면 버려진다 — 서버가 올리는 중이라고 해도 막지 않는다
              disabled={status?.state === 'LOADING'}
            >
              업로드
            </Button>
          )
        }
      >
        {status && <LoadState s={status} />}
        <div role="group" aria-label="IP 위치 DB 넣은 기록">
          <DescriptionList
            items={[
              { term: '파일', value: <Code className="text-ink">{info?.path ?? '-'}</Code> },
              { term: '크기', value: <span className="tabular-nums">{mb(info?.bytes ?? null)}</span> },
              { term: '원본', value: meta?.source ?? '-' },
              // 2026-12-17 전에 넣은 기록에는 sha256 만 있다
              { term: meta?.sha384 || !meta?.sha256 ? '원본 SHA-384' : '원본 SHA-256', value: <Code className="break-all">{meta?.sha384 ?? meta?.sha256 ?? '-'}</Code> },
              { term: '넣은 방식', value: meta?.mode ? (MODE_LABEL.get(meta.mode) ?? meta.mode) : '-' },
              { term: '넣은 줄 수', value: <span className="tabular-nums">{meta?.rows_in_file ? `${Number(meta.rows_in_file).toLocaleString('ko-KR')}줄` : '-'}</span> },
              { term: '넣은 시각', value: <span className="tabular-nums">{meta?.imported_at ? formatTime(meta.imported_at) : '-'}</span> },
            ]}
          />
        </div>
        <Muted>새 판은 scripts/data/fetch-db-ip.sh 로 받아 이 화면의 업로드(primary-owner) 또는 scripts/data/import-ip-geo.py 로 넣습니다.</Muted>
      </Section>

      <Section id="geo-ranges" title="IP 찾기 · 구간 목록">
        <FilterBar bare top onSubmit={browse} label="IP 찾기">
          <TextField
            label="IP"
            description="그 IP 가 든 구간부터 보여 줍니다. 끝의 점 · 공백은 뗍니다"
            value={from}
            maxLength={45}
            onChange={(e) => setFrom(e.currentTarget.value)}
            placeholder="211.234.10.10"
            className="w-56"
            inputClassName="font-mono"
          />
          <Combobox
            label="나라"
            description="한글 · 영문 이름이나 코드(KR)로 찾습니다"
            clearable
            placeholder="전체"
            value={filter.country}
            onChange={(v) => setFilter({ country: v, region: '', city: '' })}
            options={countries.map((code) => ({ value: code, label: `${countryName(code)} · ${englishName(code)}` }))}
            className="w-72"
          />
          <Combobox
            label="지역"
            clearable
            placeholder={filter.country ? '전체' : '나라를 먼저 고르세요'}
            disabled={filter.country === ''}
            value={filter.region}
            onChange={(v) => setFilter((f) => ({ ...f, region: v }))}
            options={regions}
            className="w-56"
          />
          <TextField
            label="도시"
            placeholder={filter.country ? '이름 일부' : '나라를 먼저 고르세요'}
            disabled={filter.country === ''}
            maxLength={100}
            value={filter.city}
            onChange={(e) => {
              const v = e.currentTarget.value;
              setFilter((f) => ({ ...f, city: v }));
            }}
            className="w-48"
          />
          <Select label="한 쪽 건수" value={size} onChange={(e) => setSize(PAGE_SIZES.find((s) => s === e.currentTarget.value) ?? '10')} data={[...PAGE_SIZES]} className="w-28" />
          <AlignedAction>
            <Button type="submit" variant="primary" leftIcon={<Search20Regular aria-hidden="true" />}>
              찾기
            </Button>
          </AlignedAction>
        </FilterBar>
        {page && (
          <>
            <TableWrap>
              <Table aria-label="IP 위치 구간">
                <thead>
                  <tr>
                    <Th>시작 IP</Th>
                    <Th>끝 IP</Th>
                    <Th>나라</Th>
                    <Th>지역</Th>
                    <Th>도시</Th>
                  </tr>
                </thead>
                <tbody>
                  {page.rows.length === 0 && <EmptyRow colSpan={5}>구간이 없습니다.</EmptyRow>}
                  {page.rows.map((r) => {
                    const hit = r.start === page.hit;
                    return (
                      <tr key={r.start} className={hit ? 'bg-marker/30' : undefined} aria-current={hit ? 'true' : undefined}>
                        <Td>
                          <span className="inline-flex items-center gap-2">
                            <Code className="text-ink">{r.start}</Code>
                            {hit && <Tag tone="marker">찾은 IP</Tag>}
                          </span>
                        </Td>
                        <Td>
                          <Code className="text-ink">{r.end}</Code>
                        </Td>
                        <Td>{r.country === 'ZZ' ? '알 수 없음' : countryName(r.country)}</Td>
                        <Td>{r.region ?? '-'}</Td>
                        <Td>{r.city ?? '-'}</Td>
                      </tr>
                    );
                  })}
                </tbody>
              </Table>
            </TableWrap>
            <nav aria-label="IP 위치 구간 쪽" className="flex flex-wrap items-center gap-2">
              <Button
                size="sm"
                variant="quiet"
                leftIcon={<ChevronLeft16Regular aria-hidden="true" />}
                disabled={trail.length === 0}
                onClick={() => {
                  const prev = trail.at(-1) ?? '';
                  setTrail((t) => t.slice(0, -1));
                  void loadRanges(prev, size, applied, false);
                }}
              >
                이전 쪽
              </Button>
              <Button
                size="sm"
                variant="quiet"
                rightIcon={<ChevronRight16Regular aria-hidden="true" />}
                disabled={page.next === null}
                onClick={() => {
                  setTrail((t) => [...t, current]);
                  void loadRanges(page.next ?? '', size, applied, false);
                }}
              >
                다음 쪽
              </Button>
            </nav>
          </>
        )}
      </Section>

      {/* 업로드 — 올리는 동안은 닫지 못한다 (진행 팝업, docs/16. 화면.md §1-23) */}
      <Popup
        opened={uploadOpen}
        title="IP 위치 DB 업로드"
        onClose={sending === null ? closeUpload : undefined}
        progress={sending !== null}
        actions={
          <>
            <Button onClick={closeUpload} disabled={sending !== null}>
              취소
            </Button>
            <Button variant="primary" onClick={() => void upload()} loading={sending !== null} disabled={!file}>
              올리고 넣기
            </Button>
          </>
        }
      >
        <div className="flex flex-col gap-4">
          <FileField
            label="DB-IP Lite CSV"
            description="scripts/data/fetch-db-ip.sh 로 받은 파일 그대로 — dbip-city-lite-연-월.csv.gz 등"
            accept=".csv,.gz"
            onFile={setFile}
            disabled={sending !== null}
            initialFocus
          />
          <RadioGroup<Mode>
            label="넣는 방식"
            value={mode}
            onChange={(v) => setMode(v === 'update' ? 'update' : 'new')}
            disabled={sending !== null}
            options={[
              { value: 'new', label: '초기화 후 새로 넣기 — 표를 이 파일 내용으로 통째로 바꿉니다' },
              { value: 'update', label: 'UPDATE — 파일에 있는 구간만 바꾸고 나머지는 둡니다' },
            ]}
          />
          {sending !== null && <ProgressBar value={sending * 100} label="올린 양" />}
          <Muted>넣는 동안에도 위치 조회는 계속됩니다. 새로 넣기는 다 넣은 뒤 한 번에 바꿉니다.</Muted>
        </div>
      </Popup>

      <DbIpSource title="IP별 위치 정보" />
    </Page>
  );
}
