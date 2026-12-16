'use client';
// 접근 IP 관리 — owner 이상이 보고, primary-owner 만 더하고 지운다 (docs/01. 접근 통제.md §1-5, API.md §10)
import { Add20Regular } from '@fluentui/react-icons';
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { Code, FilterBar, InlineCode as C, Muted } from './adminParts';
import { messageOf, post } from './api';
import { canSee, formatTime } from './labels';
import { useShell } from './shell';
import { Button, ConfirmDialog, EmptyRow, MyIp, Notice, Page, PageTitle, Section, Table, TableWrap, Td, TextField, Th, type NoticeValue } from './ui';

type Added = { entry: string; range: string; memo: string; createdBy: string; createdAt: string };
type IpAllow = { base: { entry: string; range: string }[]; added: Added[]; myIp: string; myIpAllowedBy: string | null; canEdit: boolean };

/** 설명 최대 글자 수 — 안내용. 판정은 서버가 한다 */
const MEMO_MAX = 50;

export function IpAllowPage() {
  const { dashboard } = useShell();
  const [data, setData] = useState<IpAllow | null>(null);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [removing, setRemoving] = useState<Added | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      setData(await post<IpAllow>('/api/ip-allow/list'));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  if (!canSee.ipAllow(dashboard.me.role)) return <Notice value={{ intent: 'error', text: '권한이 없습니다.' }} />;

  const remove = async (row: Added) => {
    setBusy(true);
    try {
      const r = await post<{ message: string }>('/api/ip-allow/delete', { entry: row.entry });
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
      <PageTitle description="백오피스에 접속할 수 있는 IP 를 관리합니다. 목록에 없는 IP 에서 온 요청은 모두 거절합니다.">접근 IP 관리</PageTitle>
      <Notice value={notice} />
      {data && (
        <>
          <MyIp ip={data.myIp} note={data.myIpAllowedBy ? `${data.myIpAllowedBy} 항목으로 허용되어 있습니다.` : '허용 항목을 찾지 못했습니다.'} />

          <Section
            id="ip-base"
            title="기본 허용 IP (서버 설정 파일)"
            description="서버 설정 파일(backoffice.access.allow)에 적힌 목록입니다. 화면에서는 바꿀 수 없고, 서버 설정 파일에서만 바꿀 수 있습니다."
          >
            <TableWrap>
              <Table aria-label="기본 허용 IP">
                <thead>
                  <tr>
                    <Th>IP · 범위</Th>
                    <Th>허용 범위</Th>
                  </tr>
                </thead>
                <tbody>
                  {data.base.length === 0 && <EmptyRow colSpan={2}>없습니다.</EmptyRow>}
                  {data.base.map((b) => (
                    <tr key={b.entry}>
                      <Td>
                        <Code className="text-ink">{b.entry}</Code>
                      </Td>
                      <Td>
                        <Code>{b.range}</Code>
                      </Td>
                    </tr>
                  ))}
                </tbody>
              </Table>
            </TableWrap>
          </Section>

          <Section id="ip-added" title="추가 허용 IP">
            {data.canEdit ? (
              <AddForm
                onAdded={(text) => {
                  setNotice({ intent: 'success', text });
                  void load();
                }}
                setNotice={setNotice}
              />
            ) : (
              <Muted>추가 허용 IP 는 primary-owner 만 추가하거나 삭제할 수 있습니다.</Muted>
            )}
            <TableWrap>
              <Table aria-label="추가 허용 IP">
                <thead>
                  <tr>
                    <Th>IP · 범위</Th>
                    <Th>허용 범위</Th>
                    <Th>설명</Th>
                    <Th>등록한 사람</Th>
                    <Th>등록 시각</Th>
                    {data.canEdit && <Th>삭제</Th>}
                  </tr>
                </thead>
                <tbody>
                  {data.added.length === 0 && <EmptyRow colSpan={data.canEdit ? 6 : 5}>없습니다.</EmptyRow>}
                  {data.added.map((a) => (
                    <tr key={a.entry}>
                      <Td>
                        <Code className="text-ink">{a.entry}</Code>
                      </Td>
                      <Td>
                        <Code>{a.range}</Code>
                      </Td>
                      <Td>{a.memo}</Td>
                      <Td>{a.createdBy}</Td>
                      <Td className="tabular-nums">{formatTime(a.createdAt)}</Td>
                      {data.canEdit && (
                        <Td>
                          <Button size="sm" variant="dangerOutline" onClick={() => setRemoving(a)} aria-label={`${a.entry} 삭제`}>
                            삭제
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
        <ConfirmDialog open title="추가 허용 IP 삭제" confirmText="삭제" danger busy={busy} onConfirm={() => void remove(removing)} onCancel={() => setRemoving(null)}>
          {removing.entry} ({removing.memo}) 을(를) 삭제하시겠습니까? 삭제하시면 이 IP · 범위에서는 더 이상 접속할 수 없습니다. 다른 서버에는 10초 안에 반영됩니다.
        </ConfirmDialog>
      )}
    </Page>
  );
}

/** 추가 — IP · 범위와 설명. 형식 판정은 서버가 한다 */
function AddForm({ onAdded, setNotice }: { onAdded: (text: string) => void; setNotice: (n: NoticeValue) => void }) {
  const [entry, setEntry] = useState('');
  const [memo, setMemo] = useState('');
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!entry.trim() || !memo.trim()) {
      setNotice({ intent: 'error', text: 'IP · 범위와 설명을 입력하세요.' });
      return;
    }
    setBusy(true);
    try {
      const r = await post<{ message: string }>('/api/ip-allow/add', { entry: entry.trim(), memo: memo.trim() });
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
      <FilterBar bare onSubmit={(e) => void submit(e)} label="추가 허용 IP 추가">
        <TextField
          label="IP · 범위"
          required
          value={entry}
          onChange={(e) => setEntry(e.currentTarget.value)}
          placeholder="10.1.2.*"
          aria-describedby="ip-format"
          className="w-56"
          inputClassName="font-mono"
        />
        <TextField label="설명" required value={memo} maxLength={MEMO_MAX} onChange={(e) => setMemo(e.currentTarget.value)} placeholder="본사 3층" className="w-64" />
        <Button type="submit" variant="primary" disabled={busy} leftIcon={<Add20Regular aria-hidden="true" />}>
          추가
        </Button>
      </FilterBar>
      <div id="ip-format" className="flex flex-col gap-1 text-micro text-graphite">
        <p>
          쓸 수 있는 형식: <C>10.1.2.3</C> (IP 하나) · <C>10.1.2.0/24</C> (범위) · <C>10.1.2.*</C> (10.1.2.0 ~ 10.1.2.255) · <C>10.1.*.*</C> (10.1.0.0 ~ 10.1.255.255). IPv6 는 IP
          하나와 범위(/48 이상)만 받습니다.
        </p>
        <p>
          받지 않는 형식: 앞쪽 칸의 <C>*</C> (<C>10.*.*.*</C> · <C>10.*.2.3</C> · <C>10.1.*.3</C>), /16 보다 넓은 범위, 호스트 이름. 설명은 1 ~ {MEMO_MAX}자입니다.
        </p>
      </div>
    </div>
  );
}
