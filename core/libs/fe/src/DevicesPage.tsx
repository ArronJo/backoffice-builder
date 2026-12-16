'use client';
// 디바이스 관리 — 내가 로그인한 기기 · 브라우저 · OS · IP · 위치, IP 차단 요청 (docs/01. 접근 통제.md §2-9 · docs/16. 화면.md §1-29)
import { ShieldProhibited20Regular } from '@fluentui/react-icons';
import { useCallback, useEffect, useState } from 'react';
import { Code, DbIpSource, Muted } from './adminParts';
import { messageOf, post } from './api';
import { formatTime } from './labels';
import { Button, EmptyRow, Notice, Page, PageTitle, Popup, StatusDot, Table, TableWrap, Td, TextField, Th, type NoticeValue } from './ui';

type Device = {
  ip: string;
  device: string | null;
  browser: string | null;
  os: string | null;
  country: string | null;
  region: string | null;
  city: string | null;
  lastAt: string;
  logins: number | string;
  current: boolean;
  block: 'BLOCKED' | 'PENDING' | 'APPROVED' | null;
};
type DeviceList = { days: number | string; myIp: string; devices: Device[] };

const REASON_MAX = 50;
const regionNames = new Intl.DisplayNames(['ko'], { type: 'region' });

/** 나라 코드 → 한글 이름 (코드) */
export function countryName(code: string | null): string {
  if (!code) return '-';
  try {
    return `${regionNames.of(code) ?? code} (${code})`;
  } catch {
    return code;
  }
}

function BlockState({ d }: { d: Device }) {
  if (d.current) return <StatusDot tone="positive">지금 이 기기</StatusDot>;
  switch (d.block) {
    case 'PENDING':
      return <StatusDot tone="warning">차단됨 · 확인 대기</StatusDot>;
    case 'APPROVED':
      return <StatusDot tone="negative">차단됨 · 확인됨</StatusDot>;
    case 'BLOCKED':
      return <StatusDot tone="negative">차단됨</StatusDot>;
    default:
      return <>-</>;
  }
}

export function DevicesPage() {
  const [data, setData] = useState<DeviceList | null>(null);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [target, setTarget] = useState<Device | null>(null);
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      setData(await post<DeviceList>('/api/me/devices'));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);
  useEffect(() => {
    void load();
  }, [load]);

  const close = () => {
    setTarget(null);
    setReason('');
  };
  const request = async () => {
    if (!target) return;
    setBusy(true);
    try {
      const r = await post<{ message: string }>('/api/me/devices/block', { ip: target.ip, reason });
      setNotice({ intent: 'success', text: r.message });
      close();
      await load();
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <Page>
      <PageTitle>디바이스 관리</PageTitle>
      <Notice value={notice} />
      <Muted>
        최근 {String(data?.days ?? 90)}일 동안 이 계정으로 로그인한 기기입니다. 모르는 기기가 있으면 IP 차단을 요청하세요 — 요청하시면 바로 차단되고, owner 이상이 확인합니다.
        반려되면 다시 열립니다. 같은 IP 를 쓰는 다른 사람도 함께 막히니 주의하세요.
      </Muted>
      {data && (
        <TableWrap>
          <Table aria-label="로그인한 기기">
            <thead>
              <tr>
                <Th>기기</Th>
                <Th>브라우저</Th>
                <Th>OS</Th>
                <Th>IP</Th>
                <Th>나라</Th>
                <Th>지역</Th>
                <Th>도시</Th>
                <Th>마지막 로그인</Th>
                <Th numeric>로그인 수</Th>
                <Th>상태</Th>
                <Th>관리</Th>
              </tr>
            </thead>
            <tbody>
              {data.devices.length === 0 && <EmptyRow colSpan={11}>로그인 기록이 없습니다.</EmptyRow>}
              {data.devices.map((d) => (
                <tr key={`${d.ip}|${d.browser ?? ''}|${d.os ?? ''}`}>
                  <Td className="font-medium">{d.device ?? '-'}</Td>
                  <Td>{d.browser ?? '-'}</Td>
                  <Td>{d.os ?? '-'}</Td>
                  <Td>
                    <Code>{d.ip}</Code>
                  </Td>
                  <Td>{countryName(d.country)}</Td>
                  <Td>{d.region ?? '-'}</Td>
                  <Td>{d.city ?? '-'}</Td>
                  <Td className="tabular-nums">{formatTime(d.lastAt)}</Td>
                  <Td numeric>{Number(d.logins).toLocaleString('ko-KR')}회</Td>
                  <Td>
                    <BlockState d={d} />
                  </Td>
                  <Td>
                    {!d.current && d.ip !== data.myIp && d.block === null && (
                      <Button size="sm" variant="dangerOutline" leftIcon={<ShieldProhibited20Regular aria-hidden="true" />} onClick={() => setTarget(d)}>
                        IP 차단 요청
                      </Button>
                    )}
                  </Td>
                </tr>
              ))}
            </tbody>
          </Table>
        </TableWrap>
      )}
      <DbIpSource title="IP별 위치 정보" />
      <Popup
        opened={target !== null}
        title="IP 차단 요청"
        onClose={close}
        actions={
          <>
            <Button onClick={close}>취소</Button>
            <Button variant="danger" loading={busy} disabled={reason.trim() === ''} onClick={() => void request()}>
              차단 요청
            </Button>
          </>
        }
      >
        <div className="flex flex-col gap-4">
          <p>
            <strong className="font-mono font-semibold">{target?.ip}</strong> 의 접속을 바로 차단합니다. 이 IP 를 쓰는 다른 사람도 함께 막힙니다. owner 이상이 확인해 반려하면 다시
            열립니다.
          </p>
          <TextField
            label="사유"
            required
            value={reason}
            maxLength={REASON_MAX}
            onChange={(e) => setReason(e.currentTarget.value)}
            placeholder="제가 로그인한 기기가 아닙니다"
            data-autofocus=""
          />
        </div>
      </Popup>
    </Page>
  );
}
