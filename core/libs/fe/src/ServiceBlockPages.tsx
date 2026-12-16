'use client';
// 서비스 차단 목록 · 보기 · 등록 (docs/22. 공지사항.md §5-13). 진행 중인 차단은 종료한 뒤에 삭제할 수 있다
// Atlas 모양: 찾기 줄(Toolbar) · rule 선 표 · 상태 점 · 보기는 상세 페이지처럼 제목 · graphite 메타 · rule 선 · 팝업은 Modal
import type { Editor } from '@tiptap/react';
import NextLink from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { Suspense, useCallback, useEffect, useRef, useState } from 'react';
import { isRedirected, messageOf, post, type PageOf, type PageSize } from './api';
import { formatTime } from './labels';
import { NoticeEditor, type EditorImageContext } from './NoticeEditor';
import { Actions, EditorField, PeriodInput } from './NoticePages';
import { DocHead, FormSection, quietClass, rowLinkClass, sheetClass, StateMark } from './NoticeParts';
import { RichDocView } from './RichDocView';
import { Button, ConfirmDialog, EmptyState, Modal, Notice, Page, PageTitle, Pager, Select, Table, TableWrap, Td, TextField, Th, Toolbar, type NoticeValue } from './ui';

type Phase = 'WAITING' | 'ACTIVE' | 'ENDED' | 'STOPPED';
type Row = {
  number: string;
  title: string;
  message: string;
  content: string;
  phase: Phase;
  startAt: string | null;
  endAt: string | null;
  stoppedAt: string | null;
  stoppedBy: string | null;
  createdAt: string;
  createdBy: string;
  updatedAt: string;
  updatedBy: string;
};

const API = '/api/service-block';
const HREF = '/service-block';
const EMPTY_DOC = '{"type":"doc","content":[{"type":"paragraph"}]}';
const isOpen = (p: Phase) => p === 'WAITING' || p === 'ACTIVE';
const minute = (v: string | null) => v?.replace('T', ' ') ?? '';
const periodText = (r: Row) => `${minute(r.startAt) || '제한 없음'} ~ ${minute(r.endAt) || '직접 종료할 때까지'}`;

function PhaseMark({ phase }: { phase: Phase }) {
  if (phase === 'ACTIVE') return <StateMark tone="danger">차단 중</StateMark>;
  if (phase === 'WAITING') return <StateMark tone="wait">차단 예정</StateMark>;
  if (phase === 'ENDED') return <StateMark tone="off">기간 종료</StateMark>;
  return <StateMark tone="off">직접 종료</StateMark>;
}

export function ServiceBlockListPage() {
  const [data, setData] = useState<PageOf<Row> | null>(null);
  const [activeCount, setActiveCount] = useState<number | null>(null);
  const [q, setQ] = useState('');
  const [phase, setPhase] = useState('');
  const [size, setSize] = useState<PageSize>('10');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [preview, setPreview] = useState<Row | null>(null);
  const [opening, setOpening] = useState<string | null>(null);

  /** 목록에는 안내문구가 없어 클릭하실 때 읽는다 */
  const openPreview = async (number: string) => {
    setOpening(number);
    setNotice(null);
    try {
      setPreview(await post<Row>(`${API}/detail`, { number }));
    } catch (e) {
      if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setOpening(null);
    }
  };

  const load = useCallback(async (page: number, sz: PageSize, text: string, p: string) => {
    try {
      setData(await post<PageOf<Row>>(`${API}/list`, { page, size: sz, q: text || undefined, phase: p || undefined }));
      const active = await post<PageOf<Row>>(`${API}/list`, { page: 1, size: '10', phase: 'ACTIVE' });
      setActiveCount(Number(active.total));
    } catch (e) {
      if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);

  useEffect(() => {
    void load(1, '10', '', '');
  }, [load]);

  return (
    <Page>
      <PageTitle description="진행 중인 차단이 하나라도 있으면 서비스 API 가 안내문구와 함께 막힙니다. BO 는 계속 쓸 수 있습니다.">서비스 차단공지</PageTitle>
      <Notice value={notice} />
      {activeCount !== null && (
        <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
          <span className="text-caption font-medium text-ink">지금 서비스</span>
          {activeCount > 0 ? <StateMark tone="danger">{`차단 중 ${activeCount}건`}</StateMark> : <StateMark tone="live">열림</StateMark>}
        </div>
      )}
      <form
        role="search"
        aria-label="서비스 차단 찾기"
        onSubmit={(e) => {
          e.preventDefault();
          void load(1, size, q, phase);
        }}
      >
        <Toolbar>
          <Select
            label="상태"
            className="w-36"
            value={phase}
            onChange={(e) => setPhase(e.currentTarget.value)}
            data={[
              { value: '', label: '전체' },
              { value: 'ACTIVE', label: '차단 중' },
              { value: 'WAITING', label: '차단 예정' },
              { value: 'ENDED', label: '기간 종료' },
              { value: 'STOPPED', label: '직접 종료' },
            ]}
          />
          <TextField label="제목" className="w-64" value={q} maxLength={100} onChange={(e) => setQ(e.currentTarget.value)} />
          <Button type="submit">찾기</Button>
          <Button variant="primary" className="ml-auto" href={`${HREF}/write`}>
            차단 등록
          </Button>
        </Toolbar>
      </form>
      {data && (
        <>
          <TableWrap>
            <Table>
              <thead>
                <tr>
                  <Th>상태</Th>
                  <Th>제목</Th>
                  <Th>차단 기간</Th>
                  <Th>등록자</Th>
                  <Th>수정 시각</Th>
                  <Th>
                    <span className="sr-only">미리보기</span>
                  </Th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((r) => (
                  <tr key={r.number}>
                    <Td>
                      <PhaseMark phase={r.phase} />
                    </Td>
                    <Td wrap className="min-w-48 [overflow-wrap:anywhere]">
                      <NextLink className={rowLinkClass} href={`${HREF}/view?number=${encodeURIComponent(r.number)}`}>
                        {r.title}
                      </NextLink>
                    </Td>
                    <Td className={quietClass}>{periodText(r)}</Td>
                    <Td className={quietClass}>{r.createdBy}</Td>
                    <Td className={quietClass}>{formatTime(r.updatedAt)}</Td>
                    <Td className="text-right">
                      <Button size="sm" variant="quiet" aria-label={`${r.title} 미리보기`} disabled={opening !== null} onClick={() => void openPreview(r.number)}>
                        미리보기
                      </Button>
                    </Td>
                  </tr>
                ))}
              </tbody>
            </Table>
            {data.items.length === 0 && <EmptyState inline title="등록된 차단이 없습니다" description="점검 · 장애로 서비스를 막아야 할 때 차단을 등록하세요." />}
          </TableWrap>
          <Pager
            label="서비스 차단 목록"
            page={Number(data.page)}
            size={size}
            total={Number(data.total)}
            onChange={(p, sz) => {
              setSize(sz);
              void load(p, sz, q, phase);
            }}
          />
        </>
      )}
      {preview && <BlockPreview title={preview.title} content={preview.content} onClose={() => setPreview(null)} />}
    </Page>
  );
}

const PREVIEW_NOTICE: NoticeValue = { intent: 'info', text: '미리보기입니다. 저장되지 않습니다.' };

/** 미리보기 — 서비스 이용자에게 보일 안내. 저장 · 기록하지 않아 X · Esc · 닫기로 언제든 닫는다 */
function BlockPreview({ title, content, onClose }: { title: string; content: string; onClose: () => void }) {
  return (
    <Modal
      open
      size="lg"
      title={title || '(제목 없음)'}
      onClose={onClose}
      actions={
        <Button variant="primary" onClick={onClose}>
          닫기
        </Button>
      }
    >
      <div className="flex flex-col gap-3">
        <Notice value={PREVIEW_NOTICE} />
        <RichDocView json={content} imagePath="" number="" />
      </div>
    </Modal>
  );
}

function ViewInner() {
  const router = useRouter();
  const number = useSearchParams().get('number') ?? '';
  const [row, setRow] = useState<Row | null>(null);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [previewing, setPreviewing] = useState(false);
  const [stopping, setStopping] = useState(false);
  const [removing, setRemoving] = useState(false);
  const [busy, setBusy] = useState(false);
  const fail = useCallback((e: unknown) => {
    if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
  }, []);

  useEffect(() => {
    void post<Row>(`${API}/detail`, { number }).then(setRow, fail);
  }, [number, fail]);

  const stop = async () => {
    setBusy(true);
    try {
      setRow(await post<Row>(`${API}/stop`, { number }));
      setNotice({ intent: 'success', text: '차단을 종료했습니다. 다른 서버에는 10초 안에 반영됩니다.' });
    } catch (e) {
      fail(e);
    } finally {
      setBusy(false);
      setStopping(false);
    }
  };

  const remove = async () => {
    setBusy(true);
    try {
      await post(`${API}/delete`, { number });
      router.push(HREF);
    } catch (e) {
      fail(e);
      setBusy(false);
      setRemoving(false);
    }
  };

  return (
    <Page>
      <PageTitle>서비스 차단공지</PageTitle>
      <Notice value={notice} />
      {row && (
        <article aria-label={row.title} className={sheetClass}>
          <DocHead
            mark={<PhaseMark phase={row.phase} />}
            number={row.number}
            title={row.title}
            facts={[
              { label: '차단 기간', value: periodText(row) },
              { label: '등록', value: `${row.createdBy} · ${formatTime(row.createdAt)}` },
              ...(row.stoppedAt ? [{ label: '직접 종료', value: `${row.stoppedBy ?? ''} · ${formatTime(row.stoppedAt)}` }] : []),
            ]}
          />
          <RichDocView json={row.content} imagePath="" number="" />
        </article>
      )}
      <Actions>
        <Button href={HREF}>목록</Button>
        {row && <Button onClick={() => setPreviewing(true)}>미리보기</Button>}
        {row && isOpen(row.phase) && (
          <>
            <Button href={`${HREF}/write?number=${encodeURIComponent(row.number)}`}>수정</Button>
            <Button variant="dangerOutline" onClick={() => setStopping(true)}>
              {row.phase === 'ACTIVE' ? '차단 종료' : '예약 취소'}
            </Button>
          </>
        )}
        {row && row.phase !== 'ACTIVE' && (
          <Button variant="dangerOutline" onClick={() => setRemoving(true)}>
            삭제
          </Button>
        )}
      </Actions>
      {previewing && row && <BlockPreview title={row.title} content={row.content} onClose={() => setPreviewing(false)} />}
      {removing && (
        <ConfirmDialog open danger title="차단 삭제" confirmText="삭제" busy={busy} onConfirm={() => void remove()} onCancel={() => setRemoving(false)}>
          이 차단을 목록에서 삭제합니까? 되돌릴 수 없습니다. 삭제한 사실은 감사 로그에 남습니다.
        </ConfirmDialog>
      )}
      {stopping && (
        <ConfirmDialog open danger title="차단 종료" confirmText="종료" busy={busy} onConfirm={() => void stop()} onCancel={() => setStopping(false)}>
          이 차단을 종료합니까? 기록은 목록에 남습니다. 진행 중인 다른 차단이 있으면 서비스는 계속 막힙니다.
        </ConfirmDialog>
      )}
    </Page>
  );
}

export function ServiceBlockViewPage() {
  return (
    <Suspense>
      <ViewInner />
    </Suspense>
  );
}

function WriteInner() {
  const router = useRouter();
  const number = useSearchParams().get('number') ?? '';
  const [title, setTitle] = useState('');
  const [startAt, setStartAt] = useState('');
  const [endAt, setEndAt] = useState('');
  const [initial, setInitial] = useState<string | null>(number ? null : EMPTY_DOC);
  const [preview, setPreview] = useState<string | null>(null);
  const [confirm, setConfirm] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const editor = useRef<Editor | null>(null);
  const noImage = useRef<EditorImageContext>({ path: '', number: '' });
  const onReady = useCallback((e: Editor) => {
    editor.current = e;
  }, []);
  const fail = useCallback((e: unknown) => {
    if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
  }, []);
  const doc = () => JSON.stringify(editor.current?.getJSON() ?? JSON.parse(EMPTY_DOC));

  useEffect(() => {
    if (!number) return;
    void post<Row>(`${API}/detail`, { number }).then((r) => {
      setTitle(r.title);
      setStartAt(r.startAt ?? '');
      setEndAt(r.endAt ?? '');
      setInitial(r.content);
    }, fail);
  }, [number, fail]);

  const save = async () => {
    setBusy(true);
    setConfirm(false);
    setNotice(null);
    try {
      const saved = await post<Row>(`${API}/save`, { number: number || undefined, title, content: doc(), startAt: startAt || undefined, endAt: endAt || undefined });
      router.push(`${HREF}/view?number=${encodeURIComponent(saved.number)}`);
    } catch (e) {
      fail(e);
      setBusy(false);
    }
  };

  return (
    <Page>
      <PageTitle>{`서비스 차단공지 ${number ? '수정' : '등록'}`}</PageTitle>
      <Notice value={notice} />
      <FormSection title="차단 기간">
        <div className="grid items-start gap-4 sm:grid-cols-2">
          <PeriodInput label="차단 시작 일시" hint="비우면 저장 즉시 차단합니다. 한국 시간입니다." value={startAt} onChange={setStartAt} />
          <PeriodInput label="차단 종료 일시" hint="비우면 직접 종료할 때까지 차단합니다. 한국 시간입니다." value={endAt} onChange={setEndAt} />
        </div>
      </FormSection>
      <FormSection title="내용">
        <TextField label="제목" required maxLength={100} value={title} onChange={(e) => setTitle(e.currentTarget.value)} />
        <EditorField label="안내문구" required>
          {initial && <NoticeEditor initial={initial} context={noImage} onReady={onReady} />}
        </EditorField>
      </FormSection>
      <Actions>
        <Button href={HREF}>취소</Button>
        <Button onClick={() => setPreview(doc())}>미리보기</Button>
        <Button variant="danger" disabled={busy} onClick={() => setConfirm(true)}>
          저장
        </Button>
      </Actions>
      {preview && <BlockPreview title={title} content={preview} onClose={() => setPreview(null)} />}
      {confirm && (
        <ConfirmDialog open danger title="서비스 차단 저장" confirmText="저장" busy={busy} onConfirm={() => void save()} onCancel={() => setConfirm(false)}>
          저장하면 정한 기간 동안 서비스 접속이 막힙니다. 시작 일시가 비어 있으면 바로 막힙니다. BO 는 계속 쓸 수 있습니다.
        </ConfirmDialog>
      )}
    </Page>
  );
}

export function ServiceBlockWritePage() {
  return (
    <Suspense>
      <WriteInner />
    </Suspense>
  );
}
