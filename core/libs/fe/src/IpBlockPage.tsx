'use client';
// 차단 IP 관리 — owner 이상이 보고, primary-owner 만 차단하고 푼다 (docs/01. 접근 통제.md §2-4)
import { Add20Regular } from '@fluentui/react-icons';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { Code, FilterBar, InlineCode as C, Muted } from './adminParts';
import { messageOf, post } from './api';
import { canSee, formatTime } from './labels';
import { useShell } from './shell';
import { Button, ConfirmDialog, EmptyRow, MyIp, Notice, Page, PageTitle, Section, Table, TableWrap, Tag, Td, TextField, Th, type NoticeValue } from './ui';

type Row = { entry: string; range: string; reason: string; detail: string; createdBy: string; createdAt: string };
type IpBlock = { rows: Row[]; myIp: string; canEdit: boolean };

/** 사유 최대 글자 수 — 안내용. 판정은 서버가 한다 */
const MEMO_MAX = 50;

/** 차단 사유 (docs/01. 접근 통제.md §2-3) */
function reasonLabel(r: string): string {
  switch (r) {
    case 'BURST':
      return '같은 API 연타 (자동)';
    case 'LOGIN_FAILURES':
      return '로그인 대입 (자동)';
    case 'ABNORMAL':
      return '화면이 만들지 않는 요청 (자동)';
    case 'RATE_LIMITED':
      return '요청 횟수 제한 반복 (자동)';
    case 'ADMIN':
      return '관리자 차단';
    case 'USER_REQUEST':
      return '사용자 요청 (디바이스 관리)';
    default:
      return r;
  }
}

export function IpBlockPage() {
  const { dashboard } = useShell();
  const [data, setData] = useState<IpBlock | null>(null);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [removing, setRemoving] = useState<Row | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      setData(await post<IpBlock>('/api/ip-block/list'));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  if (!canSee.ipBlock(dashboard.me.role)) return <Notice value={{ intent: 'error', text: '권한이 없습니다.' }} />;

  const remove = async (row: Row) => {
    setBusy(true);
    try {
      const r = await post<{ message: string }>('/api/ip-block/delete', { entry: row.entry });
      setNotice({ intent: 'success', text: r.message });
      void load();
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setBusy(false);
      setRemoving(null);
    }
  };

  return (
    <Page>
      <PageTitle description="허용된 IP 라도 공격으로 보이는 요청을 보내면 서버가 자동으로 차단합니다. 차단된 IP 에서는 화면과 API 를 쓸 수 없고, 관리자가 풀 때까지 유지됩니다.">
        차단 IP 관리
      </PageTitle>
      <Notice value={notice} />
      {data && (
        <>
          <MyIp ip={data.myIp} note="이 IP 가 포함된 항목은 차단할 수 없습니다." />

          <Section id="ip-block-rule" title="자동 차단 기준">
            <ul className="flex list-disc flex-col gap-1 pl-5 text-caption text-ink marker:text-subtle">
              <li>같은 API 연타 — 같은 API 를 짧은 시간에 여러 번 호출합니다 (기본 1초 안 10회).</li>
              <li>로그인 대입 — 한 IP 에서 로그인이 여러 번 실패합니다. ID 를 바꿔도 합산합니다 (기본 10분 안 10회).</li>
              <li>화면이 만들지 않는 요청 — 없는 API · POST 가 아닌 요청 · 따옴표 없는 숫자 · 위변조된 봉투 · 등급 밖 API 를 보냅니다 (기본 10분 안 5회).</li>
              <li>요청 횟수 제한 반복 — 요청 횟수 제한에 여러 번 걸립니다 (기본 10분 안 3번).</li>
            </ul>
            <Muted>기준 값은 서버 설정 파일(backoffice.access.block)에서 바꿀 수 있습니다. 실제 값은 서버 기동 로그의 &quot;IP 자동 차단&quot; 줄에서 확인하실 수 있습니다.</Muted>
          </Section>

          <Section id="ip-block-list" title="차단 IP">
            {data.canEdit ? (
              <AddForm
                onAdded={(text) => {
                  setNotice({ intent: 'success', text });
                  void load();
                }}
                setNotice={setNotice}
              />
            ) : (
              <Muted>차단 IP 는 primary-owner 만 추가하거나 풀 수 있습니다.</Muted>
            )}
            <TableWrap>
              <Table aria-label="차단 IP">
                <thead>
                  <tr>
                    <Th>IP · 범위</Th>
                    <Th>차단 범위</Th>
                    <Th>사유</Th>
                    <Th>근거 · 설명</Th>
                    <Th>차단한 사람</Th>
                    <Th>차단 시각</Th>
                    {data.canEdit && <Th>풀기</Th>}
                  </tr>
                </thead>
                <tbody>
                  {data.rows.length === 0 && <EmptyRow colSpan={data.canEdit ? 7 : 6}>없습니다.</EmptyRow>}
                  {data.rows.map((r) => (
                    <tr key={r.entry}>
                      <Td>
                        <Code className="text-ink">{r.entry}</Code>
                      </Td>
                      <Td>
                        <Code>{r.range}</Code>
                      </Td>
                      <Td>
                        <Tag tone={r.reason === 'ADMIN' || r.reason === 'USER_REQUEST' ? 'outline' : 'neutral'}>{reasonLabel(r.reason)}</Tag>
                      </Td>
                      <Td wrap className="min-w-48">
                        {r.detail}
                      </Td>
                      <Td>{r.createdBy === 'system:ip-block' ? '서버 (자동)' : r.createdBy}</Td>
                      <Td className="tabular-nums">{formatTime(r.createdAt)}</Td>
                      {data.canEdit && (
                        <Td>
                          <Button size="sm" onClick={() => setRemoving(r)} aria-label={`${r.entry} 차단 풀기`}>
                            풀기
                          </Button>
                        </Td>
                      )}
                    </tr>
                  ))}
                </tbody>
              </Table>
            </TableWrap>
          </Section>
        </>
      )}
      {removing && (
        <ConfirmDialog open title="차단 풀기" confirmText="풀기" busy={busy} onConfirm={() => void remove(removing)} onCancel={() => setRemoving(null)}>
          {removing.entry} ({reasonLabel(removing.reason)}) 의 차단을 푸시겠습니까? 풀면 이 IP 에서 다시 접속할 수 있습니다. 다른 서버에는 10초 안에 반영됩니다.
        </ConfirmDialog>
      )}
    </Page>
  );
}

/** 수동 차단 — IP · 범위와 사유. 형식 판정은 서버가 한다 */
function AddForm({ onAdded, setNotice }: { onAdded: (text: string) => void; setNotice: (n: NoticeValue) => void }) {
  const [entry, setEntry] = useState('');
  const [memo, setMemo] = useState('');
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!entry.trim() || !memo.trim()) {
      setNotice({ intent: 'error', text: 'IP · 범위와 사유를 입력하세요.' });
      return;
    }
    setBusy(true);
    try {
      const r = await post<{ message: string }>('/api/ip-block/add', { entry: entry.trim(), memo: memo.trim() });
      setEntry('');
      setMemo('');
      onAdded(r.message);
    } catch (err) {
      setNotice({ intent: 'error', text: messageOf(err) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="flex flex-col gap-2">
      <FilterBar bare onSubmit={(e) => void submit(e)} label="차단 IP 추가">
        <TextField
          label="IP · 범위"
          required
          value={entry}
          onChange={(e) => setEntry(e.currentTarget.value)}
          placeholder="10.1.2.3"
          aria-describedby="ip-block-format"
          className="w-56"
          inputClassName="font-mono"
        />
        <TextField label="사유" required value={memo} maxLength={MEMO_MAX} onChange={(e) => setMemo(e.currentTarget.value)} placeholder="반복 공격 시도" className="w-64" />
        <Button type="submit" variant="danger" disabled={busy} leftIcon={<Add20Regular aria-hidden="true" />}>
          차단
        </Button>
      </FilterBar>
      <p id="ip-block-format" className="text-micro text-graphite">
        형식은 접근 IP 관리와 같습니다 (<C>10.1.2.3</C> · <C>10.1.2.0/24</C> · <C>10.1.2.*</C>). 지금 접속하신 IP 가 포함된 항목은 차단하지 않습니다. 사유는 1 ~ {MEMO_MAX}
        자입니다.
      </p>
    </div>
  );
}
