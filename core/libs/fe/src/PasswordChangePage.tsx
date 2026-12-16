'use client';
// 비밀번호 변경 — 임시 비밀번호 · 90일 만료 · 본인 변경이 모두 이 화면 (docs/16. 화면.md §4)
import { useRouter } from 'next/navigation';
import { useState, type FormEvent } from 'react';
import { messageOf, post, sealFor } from './api';
import { useShell } from './shell';
import { Button, Card, Notice, Page, PageTitle, PasswordInput, PasswordRuleGuide, sameInput, type NoticeValue } from './ui';

export function PasswordChangePage() {
  const router = useRouter();
  const { dashboard, reload } = useShell();
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [confirm, setConfirm] = useState('');
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  const me = dashboard.me;

  if (me.kind === 'AD') {
    return (
      <Page>
        <PageTitle>비밀번호 변경</PageTitle>
        <Notice value={{ intent: 'info', text: '그룹웨어 계정의 비밀번호는 그룹웨어에서 바꿉니다.' }} />
      </Page>
    );
  }

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setNotice(null);
    if (!sameInput(next, confirm)) {
      setNotice({ intent: 'error', text: '새 비밀번호 확인이 일치하지 않습니다.' });
      return;
    }
    setBusy(true);
    try {
      // 현재 · 새 비밀번호는 로그인과 같은 봉투로 (§4-4)
      const sealed = await sealFor('/api/password/change', { current, next, confirm });
      const r = await post<{ message: string }>('/api/password/change', { sealed });
      setCurrent('');
      setNext('');
      setConfirm('');
      setNotice({ intent: 'success', text: r.message || '비밀번호를 바꿨습니다.' });
      const was = me.mustChangePassword;
      await reload();
      if (was) router.replace(me.role === 'AUDITOR' ? '/audit' : '/');
    } catch (err) {
      setCurrent('');
      setNotice({ intent: 'error', text: messageOf(err) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <Page>
      <PageTitle>비밀번호 변경</PageTitle>
      {me.mustChangePassword && <Notice value={{ intent: 'warning', text: '비밀번호를 바꿔야 다른 기능을 쓸 수 있습니다.' }} />}
      <Notice value={notice} />
      <Card className="w-full max-w-[30rem]">
        <form className="flex flex-col gap-4" onSubmit={(e) => void submit(e)} noValidate aria-label="비밀번호 변경">
          <PasswordInput label="현재 비밀번호" required value={current} onChange={(e) => setCurrent(e.currentTarget.value)} autoComplete="current-password" />
          <PasswordInput label="새 비밀번호" required value={next} onChange={(e) => setNext(e.currentTarget.value)} autoComplete="new-password" aria-describedby="password-rule" />
          <PasswordRuleGuide value={next} id="password-rule" />
          <PasswordInput label="새 비밀번호 확인" required value={confirm} onChange={(e) => setConfirm(e.currentTarget.value)} autoComplete="new-password" />
          <div className="flex justify-end">
            <Button variant="primary" type="submit" loading={busy}>
              바꾸기
            </Button>
          </div>
        </form>
      </Card>
    </Page>
  );
}
