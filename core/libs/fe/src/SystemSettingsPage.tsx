'use client';
// 설정 > 시스템 설정 — 왼쪽 시스템 메뉴로 항목 하나씩 연다(계정 정책 · 회원 가입 · IP 차단 · 업로드 파일 형식). primary-owner 만 (docs/16. 화면.md §1-38 · docs/01. 접근 통제.md §1-9 · §1-10)
// 바꾸면 감사 로그 SYSTEM_SETTING_CHANGE · IP_POLICY_ADD · IP_POLICY_DELETE. 업로드 파일 형식 켜기 · 끄기도 SYSTEM_SETTING_CHANGE (docs/21. 파일 저장.md §4-8)
import { useCallback, useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { Code, Combobox, FilterBar, Muted, Sub } from './adminParts';
import { messageOf, post } from './api';
import { countryName } from './DevicesPage';
import { canSee, formatTime } from './labels';
import { useShell } from './shell';
import { systemMenuOf } from './systemMenu';
import { usePathname } from 'next/navigation';
import {
  Button,
  ConfirmDialog,
  Divider,
  EmptyRow,
  Notice,
  Page,
  PageTitle,
  SectionTitle,
  SegmentedControl,
  Switch,
  Table,
  TableWrap,
  Tag,
  Td,
  TextField,
  Th,
  type NoticeValue,
} from './ui';

type Item = { name: string; enabled: boolean; defaultEnabled: boolean; updatedBy: string; updatedAt: string };
/** 계정 정책 한 값 — 서버 AccountPolicy.Item. 범위(min · max)는 안내용, 판정은 서버가 한다 */
type PolicyItem = { name: string; value: number; defaultValue: number; min: number; max: number; updatedBy: string; updatedAt: string };
/** 첨부 형식 한 줄 — 서버 UploadType. check: CONTENT · PICTURE · TEXT · LIST · TYPE */
type UploadTypeItem = {
  key: string;
  exts: string[];
  group: string;
  label: string;
  check: string;
  checkLabel: string;
  enabled: boolean;
  defaultEnabled: boolean;
  updatedBy: string;
  updatedAt: string;
};
type View = {
  items: Item[];
  geoReady: boolean;
  myIp: string;
  myCountry: string | null;
  accountPolicy: { items: PolicyItem[]; dormantLockHour: number };
  uploadTypes: UploadTypeItem[];
};
type Rule = {
  id: number | string;
  kind: 'BLOCK' | 'ALLOW';
  target: 'IP' | 'GEO';
  entry: string;
  country: string;
  region: string;
  memo: string;
  createdBy: string;
  createdAt: string;
  range: string | null;
};
type Policy = { rules: Rule[]; countries: string[]; geoReady: boolean; ipBlock: boolean; foreignBlock: boolean; myIp: string; myCountry: string | null; myRegion: string | null };
type Asking = { name: string; enabled: boolean };

/** 절 판 — rule 테두리 · rounded-surface · 그림자 없음 */
const SECTION = 'flex flex-col gap-4 rounded-surface border border-rule bg-paper p-6';

/** 스위치마다 이름 · 설명 · 묻는 말 — 서버 SystemSettings.Switch 와 같은 이름 */
function describe(name: string, v: View): { title: string; text: string; onAsk: string; offAsk: string } {
  switch (name) {
    case 'signup':
      return {
        title: '회원 가입',
        text: '켜시면 로그인 화면에 "계정이 없으신가요? 회원 가입" 이 보이고 로그인 없이 가입을 요청할 수 있습니다. 요청은 결재 메뉴에서 primary-owner 가 승인 · 반려합니다. 끄셔도 이미 들어온 요청은 그대로 처리할 수 있습니다.',
        onAsk: '회원 가입을 켭니까? 로그인 화면에 회원 가입 버튼이 보이고, 누구나 요청을 보낼 수 있습니다.',
        offAsk: '회원 가입을 끕니까? 로그인 화면에서 버튼이 사라지고 새 요청을 받지 않습니다.',
      };
    case 'ip-block':
      return {
        title: 'IP 차단',
        text: '켜시면 아래 해외 IP 차단과 직접 등록한 차단을 적용합니다. 끄시면 둘 다 멈추고, 등록한 목록은 지우지 않고 남겨 둡니다. 지금 접속하신 IP 가 막히게 되면 켜지지 않습니다.',
        onAsk: 'IP 차단을 켭니까? 해외 IP 차단(켜져 있으면)과 직접 등록한 차단에 걸리는 IP 는 허용 IP 를 빼고 화면과 API 를 쓸 수 없게 됩니다. 모든 서버에 10초 안에 반영됩니다.',
        offAsk: 'IP 차단을 끕니까? 해외 IP 차단과 직접 등록한 차단이 모두 멈춥니다. 목록은 그대로 남습니다.',
      };
    case 'foreign-block':
      return {
        title: '해외 IP 차단',
        text: `${ipOn(v) ? '' : 'IP 차단이 꺼져 있어 지금은 적용되지 않습니다. '}켜시면 IP 위치 DB 로 나라가 한국이 아니라고 확인된 IP 를 모두 막습니다. 나라를 알 수 없는 IP(사내 · 사설 IP, DB 에 없는 IP)는 허용합니다. 아래 직접 등록한 차단은 켜든 끄든 함께 적용되고, 허용 IP 는 둘 다에서 빠집니다.${v.geoReady ? '' : ' — IP 위치 DB 가 없어 켤 수 없습니다. 설정 > IP 위치 DB 에서 먼저 넣으세요.'}`,
        onAsk: '해외 IP 차단을 켭니까? 한국이 아니라고 확인된 IP 에서는 허용 IP 를 빼고 화면과 API 를 쓸 수 없게 됩니다. 모든 서버에 10초 안에 반영됩니다.',
        offAsk: '해외 IP 차단을 끕니까? 직접 등록한 차단만 남습니다.',
      };
    default:
      return { title: name, text: '', onAsk: `${name} 을(를) 켭니까?`, offAsk: `${name} 을(를) 끕니까?` };
  }
}

/** 처음 값 — 제목 바로 오른쪽. 지금 상태(켜짐 · 꺼짐 스위치)와 헷갈리지 않게 테두리 꼬리표. 값은 서버 SystemSettings.Switch.defaultOn */
const DefaultBadge = ({ on }: { on: boolean }) => <Tag tone="outline">기본값 {on ? '켜짐' : '꺼짐'}</Tag>;

/** 스위치 이름표 — 보이는 글자는 켜짐 · 꺼짐, 화면 낭독기에는 기능 이름을 앞에 붙인다 */
const switchLabel = (title: string, on: boolean) => (
  <>
    <span className="sr-only">{title} </span>
    {on ? '켜짐' : '꺼짐'}
  </>
);

/** IP 차단 묶음 전체 스위치가 켜져 있나 */
const ipOn = (v: View) => v.items.some((it) => it.name === 'ip-block' && it.enabled);

/** 켜기 · 끄기 표 — 스위치 · 이름 · 설명 · 마지막으로 바꾼 사람 */
function SwitchTable({ items, view, label, onToggle }: { items: Item[]; view: View; label: string; onToggle: (a: Asking) => void }) {
  return (
    <TableWrap>
      <Table aria-label={label} className="table-fixed">
        <thead>
          <tr>
            <Th className="w-32">켜기 · 끄기</Th>
            <Th className="w-auto">기능</Th>
            <Th className="w-56">마지막으로 바꾼 사람 · 시각</Th>
          </tr>
        </thead>
        <tbody>
          {items.map((it) => {
            const t = describe(it.name, view);
            const locked = it.name === 'foreign-block' && !it.enabled && !view.geoReady;
            return (
              <tr key={it.name}>
                <Td className="py-4 align-top">
                  <Switch
                    inline
                    checked={it.enabled}
                    disabled={locked}
                    onCheckedChange={(on) => onToggle({ name: it.name, enabled: on })}
                    label={switchLabel(t.title, it.enabled)}
                  />
                </Td>
                {/* 설명은 줄을 바꾼다 */}
                <Td wrap className="min-w-[22.5rem] py-4 align-top">
                  <div className="flex items-center gap-2 font-semibold">
                    {t.title}
                    <DefaultBadge on={it.defaultEnabled} />
                  </div>
                  <p className="mt-1 text-caption text-graphite">{t.text}</p>
                </Td>
                <Td className="py-4 align-top">
                  <div>{it.updatedBy}</div>
                  <Sub>{formatTime(it.updatedAt)}</Sub>
                </Td>
              </tr>
            );
          })}
        </tbody>
      </Table>
    </TableWrap>
  );
}

/**
 * 기능 전체를 켜고 끄는 절의 머리 — 제목 오른쪽에 스위치, 아래에 설명 · 마지막으로 바꾼 사람.
 * 해외 IP 차단처럼 절 안의 세부 항목은 [SwitchTable] 로 둔다 (사용자 결정, 2026-11-30)
 */
function SwitchHeading({ id, item, view, onToggle }: { id: string; item: Item; view: View; onToggle: (a: Asking) => void }) {
  const t = describe(item.name, view);
  return (
    <>
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div className="flex items-center gap-2">
          <SectionTitle id={id} large>
            {t.title}
          </SectionTitle>
          <DefaultBadge on={item.defaultEnabled} />
        </div>
        <Switch checked={item.enabled} onCheckedChange={(on) => onToggle({ name: item.name, enabled: on })} label={switchLabel(t.title, item.enabled)} />
      </div>
      <Muted>{t.text}</Muted>
      <p className="w-fit rounded-control bg-field px-2.5 py-1 text-micro text-graphite tabular-nums">
        마지막으로 바꾼 사람 · 시각: {item.updatedBy} · {formatTime(item.updatedAt)}
      </p>
    </>
  );
}

export function SystemSettingsPage() {
  const { dashboard: d } = useShell();
  // 왼쪽 시스템 메뉴에서 고른 항목 — 주소 /system-settings/<key> (src/systemMenu.ts)
  const menu = systemMenuOf(usePathname());
  const [view, setView] = useState<View | null>(null);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [asking, setAsking] = useState<Asking | null>(null);
  const [busy, setBusy] = useState(false);
  // 스위치를 바꾸면 IP 차단 묶음도 다시 읽는다
  const [version, setVersion] = useState(0);

  const load = useCallback(async () => {
    try {
      setView(await post<View>('/api/system-settings'));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, []);
  useEffect(() => {
    void load();
  }, [load]);

  if (!canSee.systemSettings(d.me.role)) return <Notice value={{ intent: 'error', text: '권한이 없습니다.' }} />;

  const save = async () => {
    if (!asking) return;
    setBusy(true);
    try {
      setView(await post<View>('/api/system-settings/save', asking));
      setVersion((v) => v + 1);
      const t = view ? describe(asking.name, view).title : asking.name;
      setNotice({ intent: 'success', text: `${t}을(를) ${asking.enabled ? '켰습니다' : '껐습니다'}.` });
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setBusy(false);
      setAsking(null);
    }
  };

  const ask = asking && view ? describe(asking.name, view) : null;
  const signup = view?.items.find((it) => it.name === 'signup');
  return (
    <Page>
      <PageTitle description="primary-owner 만 바꿀 수 있고, 바꾸신 기록은 감사 로그에 남습니다. 왼쪽 메뉴에서 항목을 고르세요.">
        {menu ? `시스템 설정 · ${menu.label}` : '시스템 설정'}
      </PageTitle>
      <Notice value={notice} />
      {!menu && <Notice value={{ intent: 'error', text: '없는 메뉴입니다. 왼쪽 메뉴에서 항목을 고르세요.' }} />}
      {view && menu?.key === 'account-policy' && (
        <AccountPolicySection key={view.accountPolicy.items.map((it) => `${it.name}=${it.value}`).join(',')} view={view} setView={setView} setNotice={setNotice} />
      )}
      {view && menu?.key === 'signup' && signup && (
        <section className={SECTION} aria-labelledby="signup">
          <SwitchHeading id="signup" item={signup} view={view} onToggle={setAsking} />
        </section>
      )}
      {view && menu?.key === 'ip-block' && <IpBlock view={view} version={version} setNotice={setNotice} onToggle={setAsking} />}
      {view && menu?.key === 'upload-types' && <UploadTypesSection view={view} setView={setView} setNotice={setNotice} />}
      <ConfirmDialog
        open={asking !== null}
        title={ask?.title ?? ''}
        confirmText={asking?.enabled ? '켜기' : '끄기'}
        busy={busy}
        danger={(asking?.name === 'foreign-block' || asking?.name === 'ip-block') && asking.enabled}
        onCancel={() => setAsking(null)}
        onConfirm={() => void save()}
      >
        {asking?.enabled ? ask?.onAsk : ask?.offAsk}
      </ConfirmDialog>
    </Page>
  );
}

/** 계정 정책 — 일수를 바꿔 저장한다 (docs/04. 비밀번호.md §3 · docs/06. 사용자 관리.md §2-1). 범위는 안내용 사본이고 판정은 서버 AccountPolicy.check */
function AccountPolicySection({ view, setView, setNotice }: { view: View; setView: (v: View) => void; setNotice: (n: NoticeValue) => void }) {
  const p = view.accountPolicy;
  // 서버 값이 바뀌면 부모가 key 를 바꿔 이 절을 새로 그린다 — 입력칸도 새 값에서 시작한다
  const current = new Map(p.items.map((it) => [it.name, String(it.value)]));
  const [draft, setDraft] = useState<Map<string, string>>(current);
  const [asking, setAsking] = useState(false);
  const [busy, setBusy] = useState(false);

  const val = (name: string) => draft.get(name) ?? '';
  const changed = p.items.filter((it) => val(it.name).trim() !== String(it.value));
  const hour = p.dormantLockHour;
  const action = new Map<string, string>([
    [
      'password-max-days',
      `비밀번호를 마지막으로 바꾼 날부터 이 일수가 지나면 로그인한 뒤 비밀번호 변경 외의 기능을 쓸 수 없습니다. 바꾸지 않고 계속 쓰는 방법은 없습니다. 사내 그룹웨어(AD) 계정은 그룹웨어 정책을 따릅니다.`,
    ],
    ['password-warn-days', `비밀번호 만료 이 일수 전부터 대시보드에 만료 임박으로 표시하고, 사용자 관리의 상태 골라 보기에 씁니다. 변경 주기보다 작아야 합니다.`],
    [
      'dormant-warn-days',
      `마지막으로 로그인한 날(로그인한 적이 없으면 계정을 만든 날, 관리자가 잠금 해제 · 비밀번호 초기화를 했으면 그날 중 늦은 날)부터 이 일수가 지나면 잠그지 않고 사용자 관리 목록에 장기 미사용 배지를 붙입니다. 자동 잠금보다 작아야 합니다.`,
    ],
    [
      'dormant-lock-days',
      `마지막으로 로그인한 날(로그인한 적이 없으면 계정을 만든 날, 관리자가 잠금 해제 · 비밀번호 초기화를 했으면 그날 중 늦은 날)부터 이 일수가 지나면 계정을 잠그고 접속 중인 세션을 끊습니다. 매일 ${hour}시(한국 시각)에 배치가 잠그고, 그 전에 로그인을 시도해도 비밀번호를 확인하기 전에 잠급니다. primary-owner 를 포함한 모든 계정에 적용됩니다. 잠금 해제는 사용자 관리에서 합니다.`,
    ],
  ]);
  const title = new Map<string, string>([
    ['password-max-days', '비밀번호 변경 주기'],
    ['password-warn-days', '만료 임박 알림'],
    ['dormant-warn-days', '장기 미사용 표시'],
    ['dormant-lock-days', '장기 미사용 자동 잠금'],
  ]);

  const save = async () => {
    setBusy(true);
    try {
      setView(await post<View>('/api/system-settings/account-policy', { values: Object.fromEntries(p.items.map((it) => [it.name, val(it.name).trim()])) }));
      setNotice({ intent: 'success', text: '계정 정책을 저장했습니다. 모든 서버에 10초 안에 반영됩니다.' });
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setBusy(false);
      setAsking(false);
    }
  };

  return (
    <section className={SECTION} aria-labelledby="account-policy">
      <SectionTitle id="account-policy" large>
        계정 정책
      </SectionTitle>
      <Muted>모든 계정에 같게 적용됩니다. 일수를 바꾸고 저장을 클릭하시면 모든 서버에 10초 안에 반영되고, 바꾸신 기록은 감사 로그에 남습니다.</Muted>
      <TableWrap>
        <Table aria-label="계정 정책" className="table-fixed">
          <thead>
            <tr>
              <Th className="w-44">항목</Th>
              <Th className="w-48">일수</Th>
              <Th className="w-auto">처리</Th>
              <Th className="w-56">마지막으로 바꾼 사람 · 시각</Th>
            </tr>
          </thead>
          <tbody>
            {p.items.map((it) => {
              const name = title.get(it.name) ?? it.name;
              return (
                <tr key={it.name}>
                  <Td wrap className="py-4 align-top">
                    <div className="font-semibold">{name}</div>
                    <div className="mt-1">
                      <Tag tone="outline">기본값 {it.defaultValue}일</Tag>
                    </div>
                  </Td>
                  <Td className="py-4 align-top">
                    <TextField
                      aria-label={`${name} 일수`}
                      inputMode="numeric"
                      size="sm"
                      value={val(it.name)}
                      onChange={(e) => {
                        const v = e.currentTarget.value;
                        setDraft((d) => new Map(d).set(it.name, v));
                      }}
                      rightSection={<span className="pr-2 text-caption text-graphite">일</span>}
                      className="w-32"
                      inputClassName="text-right tabular-nums"
                    />
                    <Sub>
                      {it.min}일 ~ {it.max}일
                    </Sub>
                  </Td>
                  <Td wrap className="py-4 align-top text-graphite">
                    {action.get(it.name) ?? ''}
                  </Td>
                  <Td className="py-4 align-top">
                    <div>{it.updatedBy}</div>
                    <Sub>{it.updatedAt ? formatTime(it.updatedAt) : '처음 값'}</Sub>
                  </Td>
                </tr>
              );
            })}
          </tbody>
        </Table>
      </TableWrap>
      <div className="flex flex-wrap gap-2">
        <Button variant="primary" disabled={changed.length === 0} onClick={() => setAsking(true)}>
          저장
        </Button>
        <Button disabled={changed.length === 0} onClick={() => setDraft(current)}>
          입력 취소
        </Button>
        <Button onClick={() => setDraft(new Map(p.items.map((it) => [it.name, String(it.defaultValue)])))}>기본값 넣기</Button>
      </div>
      <ConfirmDialog open={asking} title="계정 정책 저장" confirmText="저장" busy={busy} danger onCancel={() => setAsking(false)} onConfirm={() => void save()}>
        <div className="flex flex-col gap-2">
          <ul className="flex flex-col gap-1">
            {changed.map((it) => (
              <li key={it.name} className="tabular-nums">
                {title.get(it.name) ?? it.name}: {it.value}일 → <span className="font-semibold">{val(it.name).trim()}일</span>
              </li>
            ))}
          </ul>
          <p className="text-caption text-graphite">
            저장하시면 모든 계정에 바로 적용됩니다. 비밀번호 변경 주기를 줄이시면 기간이 지난 계정은 다음 요청부터 비밀번호 변경만 쓸 수 있고, 자동 잠금 일수를 줄이시면 다음 {hour}
            시 배치에서 기준을 넘은 계정이 잠깁니다.
          </p>
        </div>
      </ConfirmDialog>
    </section>
  );
}

/** 정책 한 줄의 대상 — IP · 범위, 또는 나라 · 지역 */
function targetText(r: Rule): ReactNode {
  if (r.target === 'IP')
    return (
      <>
        <Code className="text-ink">{r.entry}</Code>
        {r.range && r.range !== r.entry && (
          <Sub>
            <Code>{r.range}</Code>
          </Sub>
        )}
      </>
    );
  return (
    <>
      <div>{countryName(r.country)}</div>
      <Sub>{r.region || '나라 전체'}</Sub>
    </>
  );
}

/**
 * IP 차단 — 해외 IP 차단 스위치 · 직접 등록한 차단(IP · IP 범위 · DB-IP 나라/지역) · 허용 IP(차단의 예외) (docs/01. 접근 통제.md §1-9 · §1-10).
 * 허용은 이 묶음의 차단만 푼다 — 공격 대응(설정 > 차단 IP 관리)과 접근 IP 허용 목록은 그대로다
 */
function IpBlock({ view, version, setNotice, onToggle }: { view: View; version: number; setNotice: (n: NoticeValue) => void; onToggle: (a: Asking) => void }) {
  const [policy, setPolicy] = useState<Policy | null>(null);
  const [removing, setRemoving] = useState<Rule | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      setPolicy(await post<Policy>('/api/ip-policy/list'));
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    }
  }, [setNotice]);
  useEffect(() => {
    void load();
  }, [load, version]);

  const add = async (body: Record<string, string>, done: string) => {
    try {
      setPolicy(await post<Policy>('/api/ip-policy/add', body));
      setNotice({ intent: 'success', text: `${done} 모든 서버에 10초 안에 반영됩니다.` });
      return true;
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
      return false;
    }
  };
  const remove = async () => {
    if (!removing) return;
    setBusy(true);
    try {
      setPolicy(await post<Policy>('/api/ip-policy/delete', { id: String(removing.id) }));
      setNotice({ intent: 'success', text: removing.kind === 'ALLOW' ? '허용 IP 를 뺐습니다.' : '차단을 풀었습니다.' });
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setBusy(false);
      setRemoving(null);
    }
  };

  const master = view.items.find((it) => it.name === 'ip-block');
  const foreign = view.items.find((it) => it.name === 'foreign-block');
  const off = !ipOn(view);
  const blocks = policy?.rules.filter((r) => r.kind === 'BLOCK') ?? [];
  const allows = policy?.rules.filter((r) => r.kind === 'ALLOW') ?? [];
  const where = policy ? `${policy.myIp} · ${policy.myCountry ? countryName(policy.myCountry) : '나라 모름'}${policy.myRegion ? ` · ${policy.myRegion}` : ''}` : view.myIp;

  const table = (rows: Rule[], label: string) => (
    <TableWrap>
      <Table aria-label={label}>
        <thead>
          <tr>
            <Th>빼기</Th>
            <Th>종류</Th>
            <Th>대상</Th>
            <Th>사유</Th>
            <Th>더한 사람 · 시각</Th>
          </tr>
        </thead>
        <tbody>
          {rows.length === 0 && <EmptyRow colSpan={5}>없습니다.</EmptyRow>}
          {rows.map((r) => (
            <tr key={String(r.id)}>
              <Td>
                <Button size="sm" onClick={() => setRemoving(r)} aria-label={`${r.entry || r.country} ${r.region} 빼기`}>
                  {r.kind === 'ALLOW' ? '빼기' : '풀기'}
                </Button>
              </Td>
              <Td>
                <Tag tone="neutral">{r.target === 'IP' ? 'IP · 범위' : '나라 · 지역'}</Tag>
                {r.kind === 'BLOCK' && r.target === 'GEO' && policy?.ipBlock && policy.foreignBlock && r.country !== 'KR' && <Sub>해외 IP 차단으로 이미 막힘</Sub>}
              </Td>
              <Td>{targetText(r)}</Td>
              <Td wrap className="min-w-40">
                {r.memo}
              </Td>
              <Td>
                <div>{r.createdBy}</div>
                <Sub>{formatTime(r.createdAt)}</Sub>
              </Td>
            </tr>
          ))}
        </tbody>
      </Table>
    </TableWrap>
  );

  return (
    <section className={SECTION} aria-labelledby="ip-block">
      {master ? (
        <SwitchHeading id="ip-block" item={master} view={view} onToggle={onToggle} />
      ) : (
        <SectionTitle id="ip-block" large>
          IP 차단
        </SectionTitle>
      )}
      <Muted>
        접속 위치로 화면 · API 를 막습니다. 막힌 사람에게는 &quot;접속이 허용되지 않은 위치입니다&quot; 화면이 보입니다. 공격으로 보이는 요청을 막는 목록은 따로 있습니다(설정 &gt;
        차단 IP 관리). 지금 접속하신 위치: <span className="text-ink">{where}</span>
      </Muted>
      {off && <Notice value={{ intent: 'warning', text: 'IP 차단이 꺼져 있어 아래 해외 IP 차단과 직접 등록한 차단은 적용되지 않습니다. 목록은 미리 등록해 두실 수 있습니다.' }} />}

      <Divider className="my-2" />
      <SectionTitle as="h3">해외 IP 차단</SectionTitle>
      <Muted>IP 차단의 부가 기능입니다. 나라를 하나씩 등록하지 않고 한국 밖의 IP 를 한 번에 막습니다.</Muted>
      {foreign && <SwitchTable label="해외 IP 차단" items={[foreign]} view={view} onToggle={onToggle} />}

      <Divider className="my-2" />
      <SectionTitle as="h3">
        직접 등록한 차단 <span className="font-normal text-graphite tabular-nums">({blocks.length}건)</span>
      </SectionTitle>
      <Muted>
        IP · IP 범위(CIDR, 예: 203.0.113.0/24)를 적거나, IP 위치 DB(DB-IP)에서 나라 · 지역을 골라 막습니다. IP 차단이 켜져 있으면 해외 IP 차단을 켜든 끄든 함께 적용됩니다.
      </Muted>
      {policy && <BlockForm policy={policy} onAdd={add} />}
      {table(blocks, '직접 등록한 차단')}

      <Divider className="my-2" />
      <SectionTitle as="h3">
        허용 IP <span className="font-normal text-graphite tabular-nums">({allows.length}건)</span>
      </SectionTitle>
      <Muted>위 차단(해외 IP 차단 포함)에 걸려도 들여보낼 IP · IP 범위입니다. 예: 막은 나라에 있는 협력사 한 곳. 공격 대응 차단과 접근 IP 허용 목록은 풀지 않습니다.</Muted>
      <AllowForm onAdd={add} />
      {table(allows, '허용 IP')}

      <ConfirmDialog
        open={removing !== null}
        title={removing?.kind === 'ALLOW' ? '허용 IP 빼기' : '차단 풀기'}
        confirmText={removing?.kind === 'ALLOW' ? '빼기' : '풀기'}
        busy={busy}
        danger={removing?.kind === 'ALLOW'}
        onCancel={() => setRemoving(null)}
        onConfirm={() => void remove()}
      >
        {removing?.kind === 'ALLOW'
          ? `${removing.entry} 을(를) 허용 IP 에서 뺍니까? 그 IP 가 차단에 걸리면 접속할 수 없게 됩니다.`
          : removing
            ? `${removing.target === 'IP' ? removing.entry : `${countryName(removing.country)} · ${removing.region || '나라 전체'}`} 의 차단을 풉니까?`
            : ''}
      </ConfirmDialog>
    </section>
  );
}

/** 차단 더하기 — IP · 범위, 또는 DB-IP 나라 · 지역 */
function BlockForm({ policy, onAdd }: { policy: Policy; onAdd: (body: Record<string, string>, done: string) => Promise<boolean> }) {
  const [target, setTarget] = useState<'IP' | 'GEO'>('IP');
  const [entry, setEntry] = useState('');
  // '' 은 고르지 않음
  const [country, setCountry] = useState('');
  const [regions, setRegions] = useState<string[]>([]);
  const [region, setRegion] = useState('');
  const [memo, setMemo] = useState('');
  const [busy, setBusy] = useState(false);
  // 지역을 고르지 않으면 나라 전체가 막힌다 — 지역을 치기만 하고 고르지 않은 때도 그렇다. 한 번 더 확인한다
  const [confirming, setConfirming] = useState(false);
  const [regionError, setRegionError] = useState(false);
  useEffect(() => {
    let alive = true;
    setRegion('');
    setRegions([]);
    setRegionError(false);
    if (!country) return;
    void post<string[]>('/api/ip-policy/regions', { country }).then(
      (r) => {
        if (alive) setRegions(r);
      },
      () => {
        if (alive) setRegionError(true);
      },
    );
    return () => {
      alive = false;
    };
  }, [country]);
  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (target === 'GEO' && country && !region) setConfirming(true);
    else void add();
  };
  const add = async () => {
    setBusy(true);
    const done = target === 'IP' ? `${entry.trim()} 을(를) 차단에 더했습니다.` : `${country ? countryName(country) : ''} · ${region || '나라 전체'} 을(를) 차단에 더했습니다.`;
    const ok = await onAdd({ kind: 'BLOCK', target, entry, country, region, memo }, done);
    setBusy(false);
    setConfirming(false);
    if (ok) {
      setEntry('');
      setCountry('');
      setMemo('');
    }
  };
  return (
    <>
      <FilterBar onSubmit={submit} noValidate label="차단 더하기">
        <SegmentedControl<'IP' | 'GEO'>
          label="차단 대상"
          value={target}
          onChange={(v) => setTarget(v === 'GEO' ? 'GEO' : 'IP')}
          options={[
            { value: 'IP', label: 'IP · 범위' },
            { value: 'GEO', label: '나라 · 지역 (DB-IP)', disabled: !policy.geoReady },
          ]}
        />
        {target === 'IP' ? (
          <TextField
            label="IP 또는 범위"
            placeholder="203.0.113.7 · 203.0.113.0/24"
            value={entry}
            onChange={(e) => setEntry(e.currentTarget.value)}
            className="w-64"
            inputClassName="font-mono"
          />
        ) : (
          <>
            <Combobox
              label="나라"
              clearable
              placeholder="나라 고르기"
              value={country}
              onChange={setCountry}
              options={policy.countries.map((code) => ({ value: code, label: countryName(code) }))}
              className="w-56"
            />
            <Combobox
              label="지역 (시 · 도)"
              error={regionError ? '지역 목록을 받지 못했습니다. 나라를 다시 고르세요.' : undefined}
              clearable
              placeholder={country ? '나라 전체' : '나라를 먼저 고르세요'}
              disabled={!country}
              value={region}
              onChange={setRegion}
              options={regions}
              className="w-56"
            />
          </>
        )}
        <TextField label="사유" required value={memo} onChange={(e) => setMemo(e.currentTarget.value)} maxLength={200} className="w-64" />
        <Button type="submit" variant="primary" loading={busy}>
          차단에 더하기
        </Button>
      </FilterBar>
      <ConfirmDialog open={confirming} title="나라 전체 차단" confirmText="나라 전체 차단" danger busy={busy} onConfirm={() => void add()} onCancel={() => setConfirming(false)}>
        {`지역을 고르지 않아 ${country ? countryName(country) : ''} 전체를 차단합니다. 한 지역만 막으려면 취소하고 목록에서 지역을 고르세요.`}
      </ConfirmDialog>
    </>
  );
}

/** 허용 IP 더하기 — IP · 범위만 */
function AllowForm({ onAdd }: { onAdd: (body: Record<string, string>, done: string) => Promise<boolean> }) {
  const [entry, setEntry] = useState('');
  const [memo, setMemo] = useState('');
  const [busy, setBusy] = useState(false);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    const ok = await onAdd({ kind: 'ALLOW', target: 'IP', entry, memo }, `${entry.trim()} 을(를) 허용 IP 에 더했습니다.`);
    setBusy(false);
    if (ok) {
      setEntry('');
      setMemo('');
    }
  };
  return (
    <FilterBar onSubmit={(e) => void submit(e)} noValidate label="허용 IP 더하기">
      <TextField
        label="IP 또는 범위"
        placeholder="198.51.100.7 · 198.51.100.0/28"
        value={entry}
        onChange={(e) => setEntry(e.currentTarget.value)}
        className="w-64"
        inputClassName="font-mono"
      />
      <TextField label="사유" required value={memo} onChange={(e) => setMemo(e.currentTarget.value)} maxLength={200} className="w-64" />
      <Button type="submit" loading={busy}>
        허용 IP 에 더하기
      </Button>
    </FilterBar>
  );
}

/** 검사 수준 꼬리표 — 형식만 확인하는 것은 경고색으로 눈에 띄게 */
const CHECK_TONE = new Map<string, 'positive' | 'neutral' | 'warning'>([
  ['CONTENT', 'positive'],
  ['LIST', 'neutral'],
  ['PICTURE', 'neutral'],
  ['TEXT', 'neutral'],
  ['TYPE', 'warning'],
]);

/**
 * 업로드 파일 형식 — 시스템이 판별할 수 있는 형식만 목록에 있고, 형식마다 켜고 끈다 (docs/21. 파일 저장.md §4-8).
 * 목록에 없는 형식(실행 파일 등)은 더할 수 없다. 판정은 업로드 때 서버가 한다
 */
function UploadTypesSection({ view, setView, setNotice }: { view: View; setView: (v: View) => void; setNotice: (n: NoticeValue) => void }) {
  const [asking, setAsking] = useState<(UploadTypeItem & { next: boolean }) | null>(null);
  const [busy, setBusy] = useState(false);
  const groups = [...new Set(view.uploadTypes.map((t) => t.group))];
  const extsOf = (t: UploadTypeItem) => t.exts.map((e) => `.${e}`).join(' · ');

  const save = async () => {
    if (!asking) return;
    setBusy(true);
    try {
      setView(await post<View>('/api/system-settings/upload-type', { name: asking.key, enabled: asking.next }));
      setNotice({ intent: 'success', text: `${asking.label}(${extsOf(asking)}) 올리기를 ${asking.next ? '켰습니다' : '껐습니다'}.` });
    } catch (e) {
      setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setBusy(false);
      setAsking(null);
    }
  };

  return (
    <section className={SECTION} aria-labelledby="upload-types">
      <SectionTitle id="upload-types" large>
        업로드 파일 형식
      </SectionTitle>
      <Muted>
        첨부로 올릴 수 있는 형식입니다. 켜신 형식만 올릴 수 있고, 모든 서버에 10초 안에 반영됩니다. 확장자와 파일 내용이 맞지 않으면 형식을 켜도 거절합니다. 실행 파일은 목록에 없어
        켤 수 없습니다. 이미 올린 파일은 형식을 꺼도 그대로 남습니다.
      </Muted>
      <ul className="flex flex-col gap-1 text-caption text-graphite">
        <li>내용 검사 — 파일을 열어 매크로 · 스크립트 같은 실행 내용을 막거나 그림을 다시 만듭니다.</li>
        <li>안의 목록 검사 — 압축 안의 파일 이름을 읽어 실행 파일 · 다른 압축 파일 · 암호가 있으면 거절합니다. 이름을 바꾼 실행 파일은 막지 못합니다.</li>
        <li>그림으로 열리는지 확인 · 글자 파일인지 확인 — 그 형식이 맞는지만 봅니다.</li>
        <li>형식만 확인 — 파일 안의 악성 내용은 검사하지 못합니다. 필요할 때만 켜세요.</li>
      </ul>
      <TableWrap>
        <Table aria-label="업로드 파일 형식" className="table-fixed">
          <thead>
            <tr>
              <Th className="w-32">켜기 · 끄기</Th>
              <Th className="w-28">종류</Th>
              <Th className="w-auto">형식</Th>
              <Th className="w-52">검사</Th>
              <Th className="w-56">마지막으로 바꾼 사람 · 시각</Th>
            </tr>
          </thead>
          <tbody>
            {groups.flatMap((g) =>
              view.uploadTypes
                .filter((t) => t.group === g)
                .map((t, i) => (
                  <tr key={t.key}>
                    <Td className="py-3 align-top">
                      <Switch inline checked={t.enabled} onCheckedChange={(on) => setAsking({ ...t, next: on })} label={switchLabel(`${t.label} ${extsOf(t)}`, t.enabled)} />
                    </Td>
                    <Td className="py-3 align-top text-graphite">{i === 0 ? g : ''}</Td>
                    <Td wrap className="py-3 align-top">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="font-semibold">{t.label}</span>
                        <Code>{extsOf(t)}</Code>
                        <DefaultBadge on={t.defaultEnabled} />
                      </div>
                    </Td>
                    <Td className="py-3 align-top">
                      <Tag tone={CHECK_TONE.get(t.check) ?? 'neutral'}>{t.checkLabel}</Tag>
                    </Td>
                    <Td className="py-3 align-top">
                      <div>{t.updatedBy}</div>
                      <Sub>{t.updatedAt ? formatTime(t.updatedAt) : '처음 값'}</Sub>
                    </Td>
                  </tr>
                )),
            )}
          </tbody>
        </Table>
      </TableWrap>
      <ConfirmDialog
        open={asking !== null}
        title={asking ? `${asking.label} 올리기 ${asking.next ? '켜기' : '끄기'}` : ''}
        confirmText={asking?.next ? '켜기' : '끄기'}
        busy={busy}
        danger={asking?.next === true && asking.check === 'TYPE'}
        onCancel={() => setAsking(null)}
        onConfirm={() => void save()}
      >
        {asking &&
          (asking.next
            ? `${extsOf(asking)} 파일을 올릴 수 있게 합니까? 검사: ${asking.checkLabel}.${asking.check === 'TYPE' ? ' 이 형식은 파일 안의 악성 내용을 검사하지 못합니다.' : ''}`
            : `${extsOf(asking)} 파일을 더 올릴 수 없게 합니까? 이미 올린 파일은 그대로 남습니다.`)}
      </ConfirmDialog>
    </section>
  );
}
