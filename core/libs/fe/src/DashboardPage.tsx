'use client';
// 대시보드 — 등급마다 다르게 (docs/16. 화면.md §2)
// 생김새는 UI Pattern Atlas 의 dashboard-layout 패턴(지표 카드 줄 → 차트 판 → 상세)과 사이트 토큰을 따랐다 (MIT, THIRD_PARTY/ui-pattern-atlas.LICENSE).
// 차트는 recharts 를 바로 쓰고, 색은 토큰 변수(var(--color-*))로 칠해 다크 모드를 따른다
import { ArrowRight16Regular, Folder20Regular, Info16Regular, LockClosed20Regular, PersonAvailable20Regular, PersonProhibited20Regular } from '@fluentui/react-icons';
import NextLink from 'next/link';
import { useRouter } from 'next/navigation';
import { useEffect, useState, type ReactNode } from 'react';
import { Bar, CartesianGrid, ComposedChart, Legend, Line, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { ApprovalTable, decide, usePasswordAction } from './approvals';
import { ApprovalSections } from './ApprovalPage';
import { arrange, CardList, CustomizeDialog, useBusinessCards, type DashCard } from './DashboardCards';
import { formatTime, isOwner } from './labels';
import { useShell, type Dashboard, type LoginPoint } from './shell';
import { Button, Card, cx, DescriptionList, LoginWhen, Notice, Page, PageTitle, Section, SectionTitle, SegmentedControl, Spinner, TextLink, type NoticeValue } from './ui';

export function DashboardPage() {
  const router = useRouter();
  const { dashboard: d, reload } = useShell();
  const [notice, setNotice] = useState<NoticeValue>(null);
  // 승인 · 반려 앞의 비밀번호 확인 (docs/07. 개인정보 처리.md §4-12-1)
  const [askPassword, passwordDialog] = usePasswordAction();
  const [customizing, setCustomizing] = useState(false);
  const role = d.me.role;
  const businessCards = useBusinessCards(d.menus);

  // 감사인은 대시보드 없이 감사 로그 조회 화면이 첫 화면 (§2-3)
  useEffect(() => {
    if (role === 'AUDITOR') router.replace('/audit');
  }, [role, router]);
  // 들어올 때마다 새로 받는다 — 결재 대기 · 건수가 바뀌었을 수 있다
  useEffect(() => {
    void reload();
  }, [reload]);

  if (role === 'AUDITOR') return <Spinner>감사 로그 화면으로 가는 중입니다</Spinner>;

  const onDecide = (id: string, approve: boolean) =>
    askPassword({
      title: approve ? '승인' : '반려',
      text: `${id}번 요청을 ${approve ? '승인' : '반려'}합니다. 본인 확인을 위해 비밀번호를 입력하세요.`,
      confirm: approve ? '승인' : '반려',
      run: async (password) => {
        setNotice({ intent: 'success', text: await decide(id, approve, password) });
        await reload();
      },
    });

  const owner = isOwner(role);
  // 등급별 기본 구성(§2-5 ~ §2-7) — 이 순서가 기본값이다. 업무 카드는 업무 메뉴 바로가기 뒤에 놓인다
  const cards: DashCard[] = [
    ...(owner
      ? [
          { id: 'alerts', title: '경보', node: <Alerts d={d} /> },
          { id: 'counts', title: '계정 현황', node: <OwnerCounts d={d} /> },
          { id: 'login-stats', title: '접속 현황', node: <LoginStats d={d} /> },
        ]
      : []),
    ...(role === 'APPROVER' || owner
      ? [{ id: 'approvals', title: '결재 대기 · 최근 처리 내역', node: <ApprovalSections d={d} onDecide={(id, a) => void onDecide(id, a)} /> }]
      : []),
    ...(role === 'USER' || owner ? [{ id: 'shortcuts', title: '업무 메뉴', node: <Shortcuts d={d} /> }] : []),
    ...businessCards,
    ...(role === 'USER'
      ? [
          {
            id: 'my-requests',
            title: '내 결재 요청 현황',
            node: (
              <Section id="my-requests" title="내 결재 요청 현황">
                <ApprovalTable label="내 결재 요청" rows={d.myRequests} menus={d.menus} showRequester={false} />
              </Section>
            ),
          },
        ]
      : []),
    { id: 'common', title: '내 정보', node: <CommonInfo d={d} /> },
  ];
  const placed = arrange(cards, d.layout);
  return (
    <Page>
      <PageTitle
        actions={
          role !== null && (
            <Button variant="outline" onClick={() => setCustomizing(true)}>
              대시보드 꾸미기
            </Button>
          )
        }
      >
        {role === 'APPROVER' ? '결재 요약' : '대시보드'}
      </PageTitle>
      <Notice value={notice} />
      {passwordDialog}
      <CustomizeDialog
        open={customizing}
        items={placed}
        onClose={() => setCustomizing(false)}
        onSaved={(text) => {
          setCustomizing(false);
          setNotice({ intent: 'success', text });
          void reload();
        }}
      />
      {role === null && <Notice value={{ intent: 'warning', text: '지금 쓸 수 있는 권한이 없습니다. owner 에게 문의하세요.' }} />}
      <CardList cards={placed.filter((p) => p.visible).map((p) => p.card)} />
    </Page>
  );
}

/** 판 없이 제목 아래 카드가 바로 놓이는 절 (Atlas Dashboard Layout) */
function BareSection({ id, title, children }: { id: string; title: string; children: ReactNode }) {
  return (
    <section aria-labelledby={id} className="flex flex-col gap-4">
      <SectionTitle id={id}>{title}</SectionTitle>
      {children}
    </section>
  );
}

/** 경보 — owner 이상 (§2-2) */
function Alerts({ d }: { d: Dashboard }) {
  if (d.alerts.length === 0) return null;
  return (
    <Section id="alerts" title="경보">
      {d.alerts.map((a) => (
        <Notice key={`${a.code}-${a.raisedAt}`} value={{ intent: 'error', text: `${a.message} (${formatTime(a.raisedAt)})` }} />
      ))}
    </Section>
  );
}

/** 지표 카드의 이름 · 값 — 이름은 caption graphite, 값은 title 굵게 · 고정폭 숫자 */
function Metric({ label, value, unit, icon, warn }: { label: ReactNode; value: string; unit: string; icon?: ReactNode; warn?: boolean }) {
  return (
    <>
      <p className="flex items-center gap-1.5 text-caption text-graphite">
        {icon && (
          <span className="inline-flex shrink-0" aria-hidden="true">
            {icon}
          </span>
        )}
        {label}
      </p>
      <p className={cx('mt-1 text-title font-semibold tabular-nums', warn ? 'text-negative' : 'text-ink')}>
        {value}
        <span className="ml-1 text-caption font-normal text-graphite">{unit}</span>
      </p>
    </>
  );
}

/** 잠긴 계정 · 로그인 막힌 ID · 접속 중 사용자 — owner 이상 (§2-10) */
function OwnerCounts({ d }: { d: Dashboard }) {
  const items = [
    { label: '잠긴 계정', value: d.counts.locked, href: '/users?state=LOCKED', warn: true, icon: <LockClosed20Regular /> },
    { label: '로그인 막힌 ID', value: d.counts.blocked, href: '/users#blocked', warn: true, icon: <PersonProhibited20Regular /> },
    { label: '접속 중 사용자', value: d.counts.online, href: '/users?state=ONLINE', warn: false, icon: <PersonAvailable20Regular /> },
  ];
  return (
    <BareSection id="counts" title="계정 현황">
      <ul className="grid grid-cols-[repeat(auto-fill,minmax(14rem,1fr))] gap-4">
        {items.map((i) => (
          <li key={i.label}>
            <Card padded={false} className="flex h-full flex-col p-5">
              <Metric label={i.label} value={String(i.value ?? 0)} unit="건" icon={i.icon} warn={i.warn && Number(i.value ?? 0) > 0} />
              <TextLink href={i.href} className="mt-3 self-start text-caption">
                {i.label} 보기
              </TextLink>
            </Card>
          </li>
        ))}
      </ul>
    </BareSection>
  );
}

const WEEKDAYS = ['월', '화', '수', '목', '금', '토', '일'];
const MONTHS = Array.from({ length: 12 }, (_, i) => `${i + 1}월`);
const n = (v: number | string) => Number(v).toLocaleString('ko-KR');
type MetricKey = 'users' | 'logins';
const valueOf = (p: LoginPoint, m: MetricKey) => Number(m === 'users' ? p.users : p.logins);
const totalOf = (p: LoginPoint, m: MetricKey) => Number(m === 'users' ? p.totalUsers : p.totalLogins);

/** 차트 색 · 글자 — 토큰 변수. 그 칸 값은 옅게(subtle), 누적은 ink */
const AXIS_TICK = { fill: 'var(--color-graphite)', fontSize: 12 };
const TOOLTIP_BOX = {
  backgroundColor: 'var(--color-paper)',
  border: '1px solid var(--color-rule)',
  borderRadius: 12,
  boxShadow: 'var(--shadow-overlay)',
  fontSize: 12,
  color: 'var(--color-ink)',
};

/**
 * 접속 차트 하나 — 칸(slots)마다 그 칸 값과 처음 칸부터의 누적. 아직 오지 않은 칸은 비운다 (§2-11).
 * 주간은 누적을 선으로, 연간은 누적도 세로 막대로 그린다
 */
function LoginChart(props: {
  title: string;
  slots: string[];
  points: LoginPoint[];
  totalType: 'line' | 'bar';
  sub: (m: MetricKey, unit: string) => string;
  label: (slot: string, i: number) => string;
}) {
  const [metric, setMetric] = useState<MetricKey>('users');
  const unit = metric === 'users' ? '명' : '회';
  const last = props.points.at(-1);
  const data = props.slots.map((slot, i) => {
    const p = props.points.at(i);
    return { slot: props.label(slot, i), value: p ? valueOf(p, metric) : null, total: p ? totalOf(p, metric) : null };
  });
  const valueName = props.totalType === 'bar' ? '해당월' : '당일';
  return (
    <Card padded={false} className="flex min-w-0 flex-col gap-4 p-5">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <Metric label={`${props.title} ${metric === 'users' ? '접속 사용자' : '로그인'}`} value={last ? n(totalOf(last, metric)) : '0'} unit={unit} />
          <p className="mt-0.5 text-caption text-graphite tabular-nums">{props.sub(metric, unit)}</p>
        </div>
        <SegmentedControl
          size="sm"
          label={`${props.title} 차트 기준`}
          value={metric}
          onChange={setMetric}
          options={[
            { value: 'users', label: '사용자 수' },
            { value: 'logins', label: '로그인 수' },
          ]}
        />
      </div>
      <div className="h-60 w-full" role="img" aria-label={`${props.title} ${valueName} · 누적 ${metric === 'users' ? '접속 사용자' : '로그인'} 차트`}>
        <ResponsiveContainer width="100%" height="100%">
          <ComposedChart data={data} margin={{ top: 8, right: 8, bottom: 0, left: 0 }}>
            <CartesianGrid vertical={false} stroke="var(--color-rule)" />
            <XAxis dataKey="slot" tick={AXIS_TICK} tickLine={false} axisLine={{ stroke: 'var(--color-rule)' }} interval="preserveStartEnd" />
            <YAxis allowDecimals={false} tick={AXIS_TICK} tickLine={false} axisLine={false} width={40} tickFormatter={(v: number) => n(v)} />
            <Tooltip
              cursor={{ fill: 'var(--color-field)' }}
              contentStyle={TOOLTIP_BOX}
              labelStyle={{ color: 'var(--color-graphite)', marginBottom: 4 }}
              itemStyle={{ color: 'var(--color-ink)', padding: 0 }}
              formatter={(v) => `${n(Number(v))}${unit}`}
            />
            <Legend
              verticalAlign="bottom"
              iconType="circle"
              iconSize={8}
              wrapperStyle={{ fontSize: 12, paddingTop: 8 }}
              formatter={(v: string) => <span className="text-graphite">{v}</span>}
            />
            <Bar dataKey="value" name={valueName} fill="var(--color-subtle)" radius={[3, 3, 0, 0]} maxBarSize={props.totalType === 'bar' ? 14 : 28} isAnimationActive={false} />
            {props.totalType === 'bar' ? (
              <Bar dataKey="total" name="누적" fill="var(--color-ink)" radius={[3, 3, 0, 0]} maxBarSize={14} isAnimationActive={false} />
            ) : (
              <Line
                dataKey="total"
                name="누적"
                type="monotone"
                stroke="var(--color-ink)"
                strokeWidth={2}
                dot={{ r: 3, fill: 'var(--color-ink)', strokeWidth: 0 }}
                activeDot={{ r: 4 }}
                isAnimationActive={false}
              />
            )}
          </ComposedChart>
        </ResponsiveContainer>
      </div>
    </Card>
  );
}

/** 접속 현황 — owner 이상. 주간 · 연간 차트를 한 줄에 반씩. 사용자 수는 서로 다른 ID, 로그인 수는 중복 포함 (§2-11) */
function LoginStats({ d }: { d: Dashboard }) {
  if (d.loginWeek.length === 0) return null;
  const stat = (period: string, m: MetricKey) => {
    const p = d.loginStats.find((x) => x.period === period);
    return p ? n(m === 'users' ? p.users : p.logins) : '0';
  };
  const today = d.loginWeek.at(-1);
  const days = d.loginWeek.length;
  return (
    <BareSection id="login-stats" title="접속 현황">
      <div className="grid grid-cols-1 gap-4 min-[1100px]:grid-cols-2">
        <LoginChart
          title="이번 주"
          slots={WEEKDAYS}
          points={d.loginWeek}
          totalType="line"
          label={(w, i) => (i === days - 1 ? `${w} (오늘)` : i === days - 2 ? `${w} (어제)` : w)}
          sub={(m, unit) => `오늘 ${today ? n(valueOf(today, m)) : 0}${unit}`}
        />
        <LoginChart
          title="올해"
          slots={MONTHS}
          points={d.loginYear}
          totalType="bar"
          label={(mo) => mo}
          sub={(m, unit) => `이번 달 ${stat('month', m)}${unit} · 이번 분기 ${stat('quarter', m)}${unit}`}
        />
      </div>
      <p className="text-caption text-graphite">
        사용자 수는 같은 ID 를 한 번만 셉니다. 로그인 수는 같은 ID 도 매번 셉니다. 누적은 이번 주 월요일 · 올해 1월부터이고, 한국 시간 기준입니다.
      </p>
    </BareSection>
  );
}

/** 쓸 수 있는 업무 메뉴 바로가기 — 권한이 있는 메뉴만 (§2-7) */
function Shortcuts({ d }: { d: Dashboard }) {
  return (
    <BareSection id="shortcuts" title="업무 메뉴">
      {d.menus.length === 0 ? (
        <p className="text-caption text-graphite">쓸 수 있는 업무 메뉴가 없습니다.</p>
      ) : (
        <ul className="grid grid-cols-[repeat(auto-fill,minmax(14rem,1fr))] gap-4">
          {d.menus.map((m) => (
            <li key={m.id}>
              <NextLink
                href={`/${m.id}`}
                className="group flex items-center justify-between gap-3 rounded-surface border border-rule bg-paper px-4 py-3.5 text-body-sm font-medium text-ink transition-colors hover:bg-field motion-reduce:transition-none"
              >
                <span className="flex min-w-0 items-center gap-2">
                  <Folder20Regular aria-hidden="true" className="shrink-0 text-graphite" />
                  <span className="truncate">{m.name}</span>
                </span>
                <ArrowRight16Regular aria-hidden="true" className="shrink-0 text-graphite group-hover:text-ink" />
              </NextLink>
            </li>
          ))}
        </ul>
      )}
    </BareSection>
  );
}

/** 공통 정보 — 이번 · 직전 로그인, 실패 횟수, 비밀번호 만료까지 남은 날 (§2-9). 세션 남은 시간은 머리글에 있어 여기서는 뺐다 */
function CommonInfo({ d }: { d: Dashboard }) {
  const failures = Number(d.common.failuresBeforeLogin);
  const items: { term: ReactNode; value: ReactNode }[] = [
    { term: '이번 로그인', value: <LoginWhen l={d.common.logins?.[0]} inline /> },
    {
      term: '직전 로그인',
      value: (
        <>
          <LoginWhen l={d.common.logins?.[1]} inline />
          {/* 안내 — 직전 로그인 바로 아래, 값과 구분되게 작은 안내 상자로 (§2-9) */}
          <span className="mt-1.5 flex w-fit items-center gap-1 rounded-control bg-field px-2 py-0.5 text-micro text-graphite" role="note">
            <Info16Regular aria-hidden="true" className="shrink-0" />
            평소와 다른 IP 나 브라우저, OS 환경인 경우, owner 에게 알려주세요.
          </span>
        </>
      ),
    },
    { term: '전전 로그인', value: <LoginWhen l={d.common.logins?.[2]} inline /> },
    { term: '지난 로그인 뒤 비밀번호 실패', value: <span className={cx('tabular-nums', failures > 0 && 'font-semibold text-negative')}>{failures}회</span> },
  ];
  if (d.me.kind !== 'AD' && d.me.passwordDaysLeft !== null)
    items.push({
      term: '비밀번호 만료까지',
      value: (
        <span className={cx('tabular-nums', d.me.passwordExpiring && 'font-semibold text-negative')}>
          {String(d.me.passwordDaysLeft)}일{d.me.passwordExpiring ? ' — 만료 임박, 비밀번호를 바꾸세요' : ''}
        </span>
      ),
    });
  return (
    <Section id="common" title="내 정보">
      <DescriptionList items={items} termWidth="sm:grid-cols-[14rem_1fr]" />
    </Section>
  );
}
