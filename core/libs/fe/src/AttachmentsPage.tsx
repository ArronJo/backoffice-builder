'use client';

/**
 * 설정 > 업로드 파일 관리 — 모든 메뉴의 첨부 파일. owner 이상 (docs/21. 파일 저장.md §11).
 * 파일 이름은 가린 값으로 보이고, "개인정보 보기" 로 비밀번호를 다시 확인해야 원문이 한 번 보인다 (docs/07. 개인정보 처리.md §4-2 ~ §4-8).
 * 내려받기는 사유, 삭제는 사유 · 비밀번호를 받는다. 모두 감사 로그에 남는다.
 */
import { ArrowDownload16Regular, Delete16Regular, Eye20Regular } from '@fluentui/react-icons';
import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { Code, Sub } from './adminParts';
import { isRedirected, messageOf, post, postFile, saveFile, sealFor, toJson, type PageSize } from './api';
import { DownloadDialog, RevealDialog, type RevealRequest } from './CrudScreen';
import { canSee, formatTime } from './labels';
import { useShell } from './shell';
import { Button, EmptyRow, Notice, Page, PageTitle, Pager, PasswordInput, Popup, Select, StatusDot, Table, TableWrap, Tag, Td, Textarea, Th, type NoticeValue } from './ui';

type Row = { id: string; menu: string; number: string; name: string; mime: string; size: string; scan: string; createdAt: string; createdBy: string };
type MenuName = { id: string; name: string };
type Result = { items: Row[]; page: number; size: number; total: number; menus: MenuName[] };
type Search = { menu: string; page: number; size: PageSize };

/** 바이트 → 읽기 쉬운 크기 */
function sizeText(raw: string): string {
  const n = Number(raw);
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / 1024 / 1024).toFixed(1)} MB`;
}

/** 형식 — 사람이 아는 이름으로 */
const KINDS = new Map([
  ['image/jpeg', 'JPEG'],
  ['image/png', 'PNG'],
  ['application/pdf', 'PDF'],
  ['application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', 'Excel'],
  ['application/vnd.openxmlformats-officedocument.wordprocessingml.document', 'Word'],
  ['application/vnd.openxmlformats-officedocument.presentationml.presentation', 'PowerPoint'],
  // 2026-12-17 더한 형식 — 서버 UploadType 의 저장 형식 값 (docs/21. 파일 저장.md §4-8)
  ['image/gif', 'GIF'],
  ['image/bmp', 'BMP'],
  ['application/x-hwp', '한글'],
  ['application/hwp+zip', '한글 (HWPX)'],
  ['text/plain', '텍스트'],
  ['text/csv', 'CSV'],
  ['application/postscript', '일러스트레이터'],
  ['message/rfc822', '메일'], // 직접 올리는 형식에서 뺐다(2026-12-22) — 이미 올린 파일을 보일 때만 쓴다
  ['application/zip', 'ZIP'],
  ['application/x-tar', 'TAR'],
  ['application/x-7z-compressed', '7z'],
  ['application/vnd.rar', 'RAR'], // 받는 형식에서 뺐다(2026-12-21) — 이미 올린 파일을 보일 때만 쓴다
  ['audio/ogg', 'OGG'],
]);

export function AttachmentsPage() {
  const { dashboard: d } = useShell();
  const [search, setSearch] = useState<Search>({ menu: '', page: 1, size: '25' });
  const [data, setData] = useState<Result | null>(null);
  const [revealed, setRevealed] = useState(false);
  // 원문을 보여 주는 중인가 — 다시 받지 못해도 원문은 화면에서 지운다
  const raw = useRef(false);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [reveal, setReveal] = useState<RevealRequest | null>(null);
  const [fetching, setFetching] = useState<Row | null>(null);
  const [removing, setRemoving] = useState<Row | null>(null);

  const body = (s: Search) => toJson({ menu: s.menu, page: String(s.page), size: s.size });
  const load = useCallback(async (s: Search) => {
    if (raw.current) setData(null);
    raw.current = false;
    setRevealed(false);
    try {
      setData(await post<Result>('/api/attachments/list', undefined, { raw: body(s) }));
    } catch (e) {
      if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);
  useEffect(() => {
    void load(search);
  }, [load, search]);

  if (!canSee.attachments(d.me.role)) return <Notice value={{ intent: 'error', text: '권한이 없습니다.' }} />;

  const menuName = (id: string) => data?.menus.find((m) => m.id === id)?.name ?? id;

  return (
    <Page>
      <PageTitle description="모든 메뉴에 올라온 첨부 파일입니다. 파일 이름은 개인정보가 들어갈 수 있어 가려서 보이고, 원문 보기 · 내려받기 · 삭제는 모두 감사 로그에 남습니다.">
        업로드 파일 관리
      </PageTitle>
      <Notice value={notice} />
      {revealed && <Notice value={{ intent: 'warning', text: '파일 이름 원문을 보여 주는 중입니다. 다시 찾거나 화면을 벗어나면 가려집니다.' }} />}
      <div className="flex flex-wrap items-end justify-between gap-4 rounded-surface border border-rule bg-paper px-6 py-4">
        <Select
          label="메뉴"
          value={search.menu}
          onChange={(e) => setSearch({ ...search, menu: e.currentTarget.value, page: 1 })}
          data={[{ value: '', label: '전체' }, ...(data?.menus ?? []).map((m) => ({ value: m.id, label: m.name }))]}
          className="w-60"
        />
        <Button
          leftIcon={<Eye20Regular aria-hidden="true" />}
          disabled={!data || data.items.length === 0 || revealed}
          onClick={() =>
            setReveal({
              api: '/api/attachments/list',
              query: body(search),
              apply: (json) => {
                setData(json as Result);
                raw.current = true;
                setRevealed(true);
              },
            })
          }
        >
          개인정보 보기
        </Button>
      </div>
      <div className="flex flex-col gap-4">
        <TableWrap>
          <Table aria-label="업로드 파일 목록">
            <thead>
              <tr>
                <Th>관리</Th>
                <Th>메뉴 · 글 번호</Th>
                <Th>파일 이름</Th>
                <Th>형식 · 크기</Th>
                <Th>악성코드 검사</Th>
                <Th>올린 사람 · 시각</Th>
              </tr>
            </thead>
            <tbody>
              {data?.items.length === 0 && <EmptyRow colSpan={6}>올라온 파일이 없습니다.</EmptyRow>}
              {data?.items.map((r) => (
                <tr key={r.id}>
                  <Td>
                    <div className="flex flex-nowrap items-center gap-1.5">
                      <Button size="sm" leftIcon={<ArrowDownload16Regular aria-hidden="true" />} onClick={() => setFetching(r)}>
                        내려받기
                      </Button>
                      <Button size="sm" variant="dangerOutline" leftIcon={<Delete16Regular aria-hidden="true" />} onClick={() => setRemoving(r)}>
                        삭제
                      </Button>
                    </div>
                  </Td>
                  <Td>
                    <div>{menuName(r.menu)}</div>
                    <Sub>
                      <Code>{r.number}</Code>
                    </Sub>
                  </Td>
                  <Td className="font-medium">{r.name}</Td>
                  <Td>
                    <Tag tone="outline">{KINDS.get(r.mime) ?? r.mime}</Tag>
                    <Sub>
                      <span className="tabular-nums">{sizeText(r.size)}</span>
                    </Sub>
                  </Td>
                  <Td>{r.scan === 'CLEAN' ? <StatusDot tone="positive">검사 통과</StatusDot> : <StatusDot tone="warning">검사 안 함</StatusDot>}</Td>
                  <Td>
                    <div>{r.createdBy}</div>
                    <Sub>
                      <span className="tabular-nums">{formatTime(r.createdAt)}</span>
                    </Sub>
                  </Td>
                </tr>
              ))}
            </tbody>
          </Table>
        </TableWrap>
        {data && (
          <Pager page={Number(data.page)} size={search.size} total={Number(data.total)} label="업로드 파일" onChange={(page, size) => setSearch({ ...search, page, size })} />
        )}
      </div>

      {reveal && (
        <RevealDialog
          request={reveal}
          onClose={() => setReveal(null)}
          onNeedAccess={(_, reason) => {
            setReveal(null);
            setNotice({ intent: 'error', text: reason });
          }}
        />
      )}
      {fetching && (
        <DownloadDialog
          text="이 파일을 내려받습니다. 사유가 감사 로그에 남습니다."
          onClose={() => setFetching(null)}
          onDownload={async (reason, onProgress) => {
            const { blob, filename } = await postFile('/api/attachments/download', { id: fetching.id, reason }, onProgress);
            saveFile(blob, filename);
          }}
          onError={(e) => {
            setFetching(null);
            if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
          }}
        />
      )}
      {removing && (
        <DeleteDialog
          row={removing}
          menu={menuName(removing.menu)}
          onClose={() => setRemoving(null)}
          onDone={(text) => {
            setRemoving(null);
            setNotice({ intent: 'success', text });
            void load(search);
          }}
        />
      )}
    </Page>
  );
}

/** 삭제 — 사유와 본인 비밀번호를 받는다. 글 화면의 첨부 목록에서도 사라진다 */
function DeleteDialog({ row, menu, onClose, onDone }: { row: Row; menu: string; onClose: () => void; onDone: (text: string) => void }) {
  const [reason, setReason] = useState('');
  const [password, setPassword] = useState('');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!reason.trim()) return setNotice({ intent: 'error', text: '삭제 사유를 입력하세요.' });
    if (!password) return setNotice({ intent: 'error', text: '비밀번호를 입력하세요.' });
    setBusy(true);
    setNotice(null);
    try {
      const sealed = await sealFor('/api/attachments/delete', { password });
      setPassword('');
      const res = await post<{ message: string }>('/api/attachments/delete', { id: row.id, reason: reason.trim(), sealed });
      onDone(res.message);
    } catch (err) {
      setPassword('');
      if (!isRedirected(err)) setNotice({ intent: 'error', text: messageOf(err) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <Popup opened title="파일 삭제" onClose={onClose}>
      <form className="flex flex-col gap-4" onSubmit={(e) => void submit(e)} noValidate>
        <p>
          {menu} · {row.number} 글의 파일 <strong className="font-semibold">{row.name}</strong> 을(를) 삭제합니다. 글 화면의 첨부 목록에서도 사라지고 되돌릴 수 없습니다. 사유가
          감사 로그에 남습니다.
        </p>
        <Notice value={notice} />
        <Textarea label="삭제 사유" required value={reason} onChange={(e) => setReason(e.currentTarget.value)} data-autofocus="" />
        <PasswordInput label="비밀번호" required value={password} onChange={(e) => setPassword(e.currentTarget.value)} autoComplete="current-password" />
        <div className="mt-2 flex flex-wrap justify-end gap-2">
          <Button type="submit" variant="danger" loading={busy}>
            삭제
          </Button>
          <Button onClick={onClose}>취소</Button>
        </div>
      </form>
    </Popup>
  );
}
