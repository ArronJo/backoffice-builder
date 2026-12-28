'use client';
// 결재 — 승인 · 반려 표와 권한 요청 팝업 (docs/07. 개인정보 처리.md §4-11 ~ §4-21 · docs/14. 빌더 구조.md §6-6)
// 모양: UI Pattern Atlas — data-table · status-dot · tag · modal-dialog (ui/*)
import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { messageOf, post, sealFor } from './api';
import { approvalStatusLabel, formatTime, roleLabel, targetLabel } from './labels';
import type { Approval } from './shell';
import { Button, EmptyState, Modal, Notice, PasswordField, Select, StatusBadge, Table, TableWrap, Tag, Td, Th, type NoticeValue } from './ui';

/** 승인 · 반려 — 결재자 비밀번호를 봉투에 넣어 보낸다. 문구는 서버가 준다 (API.md §7, docs/07. 개인정보 처리.md §4-12-1) */
export async function decide(id: string, approve: boolean, password: string): Promise<string> {
  const path = approve ? '/api/pii-access/approve' : '/api/pii-access/reject';
  const r = await post<{ message: string }>(path, { id, sealed: await sealFor(path, { password }) });
  return r.message;
}

type PasswordAction = { title: string; text: string; confirm: string; run: (password: string) => Promise<void> };

/**
 * 비밀번호 확인 팝업 — 승인 · 반려처럼 본인 확인이 필요한 동작 앞에 띄운다.
 * 비밀번호가 틀리면 팝업에 그대로 남아 다시 넣게 한다. 쓰는 화면은 돌려준 요소를 그린다
 */
export function usePasswordAction(): [(a: PasswordAction) => void, ReactNode] {
  const [action, setAction] = useState<PasswordAction | null>(null);
  const [password, setPassword] = useState('');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  const close = () => {
    setAction(null);
    setPassword('');
    setNotice(null);
  };
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!action) return;
    if (!password) {
      setNotice({ intent: 'error', text: '비밀번호를 입력하세요.' });
      return;
    }
    setBusy(true);
    setNotice(null);
    try {
      await action.run(password);
      close();
    } catch (err) {
      setPassword('');
      setNotice({ intent: 'error', text: messageOf(err) });
    } finally {
      setBusy(false);
    }
  };
  const element = (
    <Modal
      open={action !== null}
      title={action?.title ?? ''}
      onClose={close}
      actions={
        <>
          <Button variant="primary" type="submit" form="password-action" loading={busy}>
            {action?.confirm ?? '확인'}
          </Button>
          <Button onClick={close}>취소</Button>
        </>
      }
    >
      <form id="password-action" className="flex flex-col gap-4" onSubmit={(e) => void submit(e)} noValidate>
        <p className="text-body-sm text-ink">{action?.text}</p>
        <Notice value={notice} />
        <PasswordField label="비밀번호" required value={password} onChange={(e) => setPassword(e.currentTarget.value)} autoComplete="current-password" data-autofocus="" />
      </form>
    </Modal>
  );
  return [setAction, element];
}

/**
 * 결재 표 — 요청 번호(확인 팝업의 `N번 요청` 과 맞춰 본다) · 요청자 · 화면 · 요청 시각, 오래 기다린 요청 강조, 클릭하시면 승인 · 반려 (docs/16. 화면.md §2-5).
 * 개인정보가 들어가지 않는다 (docs/07. 개인정보 처리.md §4-17).
 */
export function ApprovalTable({
  label,
  rows,
  menus,
  onDecide,
  showRequester = true,
}: {
  label: string;
  rows: Approval[];
  menus: { id: string; name: string }[];
  onDecide?: (id: string, approve: boolean) => void;
  showRequester?: boolean;
}) {
  if (rows.length === 0) return <EmptyState inline title="없습니다." />;
  return (
    <TableWrap>
      <Table aria-label={label}>
        <thead>
          <tr>
            {onDecide && <Th>결재</Th>}
            <Th numeric>요청 번호</Th>
            {showRequester && <Th>요청자 (사번)</Th>}
            <Th>화면 · 기능</Th>
            <Th>요청 시각</Th>
            <Th>상태</Th>
            {!onDecide && <Th>만료 시각</Th>}
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.id}>
              {onDecide && (
                <Td>
                  {r.status === 'PENDING' && (
                    <span className="inline-flex gap-2">
                      <Button size="sm" variant="primary" onClick={() => onDecide(r.id, true)} aria-label={`${r.id}번 승인`}>
                        승인
                      </Button>
                      <Button size="sm" onClick={() => onDecide(r.id, false)} aria-label={`${r.id}번 반려`}>
                        반려
                      </Button>
                    </span>
                  )}
                </Td>
              )}
              <Td numeric>{r.id}</Td>
              {showRequester && (
                <Td>
                  {r.requester} <span className="text-graphite">({r.requesterEmployeeNo})</span>
                </Td>
              )}
              <Td>{targetLabel(r.kind, r.target, menus)}</Td>
              <Td>
                <span className="inline-flex items-center gap-2 tabular-nums">
                  {formatTime(r.requestedAt)}
                  {r.longWaiting && <Tag tone="negative">오래 기다림</Tag>}
                </span>
              </Td>
              <Td>
                <StatusBadge tone={r.status === 'APPROVED' ? 'success' : r.status === 'REJECTED' ? 'danger' : r.status === 'PENDING' ? 'informative' : 'warning'}>
                  {approvalStatusLabel(r.status)}
                </StatusBadge>
              </Td>
              {!onDecide && <Td className="tabular-nums">{expiryText(r)}</Td>}
            </tr>
          ))}
        </tbody>
      </Table>
    </TableWrap>
  );
}

/** 만료 시각과 남은 기간 — 승인된 권한은 90일 (docs/07. 개인정보 처리.md §4-14) */
function expiryText(r: Approval): string {
  if (!r.expiresAt) return '-';
  const left = Math.ceil((new Date(r.expiresAt).getTime() - Date.now()) / 86_400_000);
  return r.status === 'APPROVED' && left > 0 ? `${formatTime(r.expiresAt)} (${left}일 남음)` : formatTime(r.expiresAt);
}

type Approver = { loginId: string; name: string; role: string; deptCode: string };

/** 결재자 고르기 목록 — 결재자 · owner · primary-owner (docs/05. 계정 그룹.md §3-14) */
export function useApprovers(enabled: boolean): { approvers: Approver[]; error: string | null } {
  const [approvers, setApprovers] = useState<Approver[]>([]);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    if (!enabled) return;
    post<Approver[]>('/api/pii-access/approvers')
      .then(setApprovers)
      .catch((e: unknown) => setError(messageOf(e)));
  }, [enabled]);
  return { approvers, error };
}

/**
 * 권한 요청 팝업 — 원문 보기(PII_VIEW) · 결재 기능(FEATURE) (docs/07. 개인정보 처리.md §4-12 · §6).
 * 결재자를 지정해 보낸다. 결과 문구(요청함 · 이미 있음 · 결재 중)는 서버가 준다.
 */
export function RequestAccessDialog({
  open,
  kind,
  target,
  title,
  reason,
  onClose,
}: {
  open: boolean;
  kind: 'PII_VIEW' | 'FEATURE';
  target: string;
  title: string;
  reason: string;
  onClose: () => void;
}) {
  const { approvers, error } = useApprovers(open);
  const [approver, setApprover] = useState('');
  const [password, setPassword] = useState('');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState(false);

  useEffect(() => {
    // 닫을 때도 지운다 — 보내지 않고 닫은 비밀번호를 메모리에 두지 않는다
    setPassword('');
    if (open) {
      setNotice(null);
      setDone(false);
      setApprover('');
    }
  }, [open]);

  const submit = async () => {
    if (!approver || !password) {
      setNotice({ intent: 'error', text: !approver ? '결재자를 고르세요.' : '비밀번호를 입력하세요.' });
      return;
    }
    setBusy(true);
    try {
      // 요청할 때도 본인 비밀번호를 다시 확인한다 (docs/07. 개인정보 처리.md §4-12-1)
      const sealed = await sealFor('/api/pii-access/request', { password });
      setPassword('');
      const r = await post<{ message: string }>('/api/pii-access/request', { kind, target, approver, sealed });
      setNotice({ intent: 'success', text: r.message });
      setDone(true);
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal
      open={open}
      title={title}
      onClose={onClose}
      actions={
        <>
          {!done && (
            <Button variant="primary" onClick={() => void submit()} disabled={busy} loading={busy}>
              권한 요청
            </Button>
          )}
          <Button onClick={onClose}>닫기</Button>
        </>
      }
    >
      <div className="flex flex-col gap-4">
        <Notice value={{ intent: 'warning', text: reason }} />
        <Notice value={error ? { intent: 'error', text: error } : notice} />
        {!done && (
          <Select
            label="결재자"
            required
            value={approver}
            onChange={(e) => setApprover(e.currentTarget.value)}
            data={[{ value: '', label: '고르세요' }, ...approvers.map((a) => ({ value: a.loginId, label: `${a.loginId} · ${a.name} · ${roleLabel(a.role)} · ${a.deptCode}` }))]}
          />
        )}
        {!done && (
          <PasswordField
            label="비밀번호"
            description="본인 확인을 위해 비밀번호를 다시 입력하세요"
            required
            value={password}
            onChange={(e) => setPassword(e.currentTarget.value)}
            autoComplete="current-password"
          />
        )}
      </div>
    </Modal>
  );
}
