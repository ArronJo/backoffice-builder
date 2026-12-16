'use client';
// 대시보드 카드 — 업무별 카드(docs/14. 빌더 구조.md §6-14)와 꾸미기(docs/16. 화면.md §2-8).
// 무엇을 보여 줄지는 서버의 권한이 정한다 — 저장한 배치에 권한 밖의 카드가 있어도 여기 목록에 없으므로 그려지지 않는다
import { ArrowDown16Regular, ArrowUp16Regular } from '@fluentui/react-icons';
import NextLink from 'next/link';
import { Fragment, useEffect, useState, type ReactNode } from 'react';
import { post } from './api';
import type { LayoutItem, MenuView } from './shell';
import { Button, Card, Checkbox, IconButton, Modal, Notice, SectionTitle, Table, TableWrap, Td, Th, type NoticeValue } from './ui';

/** 대시보드에 놓이는 카드 하나 — [id] 는 공통 카드 이름(`alerts`) 또는 업무 카드(`menu:customer:0`) */
export type DashCard = { id: string; title: string; node: ReactNode; /** 작은 지표 카드 — 이어 놓인 것끼리 한 줄 격자로 묶는다 */ tile?: boolean };

type BusinessCard = { id: string; type: 'count' | 'recent'; label: string; count: number | string | null; rows: Record<string, unknown>[] | null };
type BusinessResponse = { cards: BusinessCard[]; columns: { key: string; label: string }[] };

/** 카드가 있는 업무 메뉴의 카드를 받는다. 받지 못한 메뉴(결재로 받은 권한이 끝남 등)는 카드 없이 둔다 */
export function useBusinessCards(menus: MenuView[]): DashCard[] {
  const [cards, setCards] = useState<DashCard[]>([]);
  const ids = menus
    .filter((m) => m.dashboard)
    .map((m) => m.id)
    .join(',');
  useEffect(() => {
    let alive = true;
    const targets = menus.filter((m) => m.dashboard);
    void Promise.all(
      targets.map((m) =>
        post<BusinessResponse>(`/api/${m.id}/dashboard`, {}).then(
          (r) => r.cards.map((c) => ({ id: c.id, title: `${m.name} · ${c.label}`, tile: c.type === 'count', node: <BusinessCardView menu={m} card={c} columns={r.columns} /> })),
          () => [],
        ),
      ),
    ).then((all) => {
      if (alive) setCards(all.flat());
    });
    return () => {
      alive = false;
    };
    // 메뉴 묶음이 바뀔 때만 다시 받는다
  }, [ids]);
  return cards;
}

function BusinessCardView({ menu, card, columns }: { menu: MenuView; card: BusinessCard; columns: { key: string; label: string }[] }) {
  const headingId = `card-${card.id.replace(/:/g, '-')}`;
  if (card.type === 'count') {
    return (
      <section aria-labelledby={headingId}>
        <Card padded={false} className="flex h-full flex-col p-5">
          <p id={headingId} className="text-caption text-graphite">
            {menu.name} · {card.label}
          </p>
          <p className="mt-1 text-title font-semibold tabular-nums text-ink">
            {Number(card.count ?? 0).toLocaleString('ko-KR')}
            <span className="ml-1 text-caption font-normal text-graphite">건</span>
          </p>
          <NextLink href={`/${menu.id}`} className="mt-3 self-start text-caption text-ink underline decoration-rule-strong underline-offset-4 hover:decoration-ink">
            {menu.name} 목록 보기
          </NextLink>
        </Card>
      </section>
    );
  }
  const rows = card.rows ?? [];
  const canOpen = menu.features.includes('detail');
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-4">
      <SectionTitle id={headingId}>
        {menu.name} · {card.label}
      </SectionTitle>
      <TableWrap>
        <Table aria-label={`${menu.name} ${card.label}`}>
          <thead>
            <tr>
              <Th>번호</Th>
              {columns.map((c) => (
                <Th key={c.key}>{c.label}</Th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.length === 0 ? (
              <tr>
                <Td colSpan={columns.length + 1} className="text-graphite">
                  아직 없습니다.
                </Td>
              </tr>
            ) : (
              rows.map((r) => {
                const number = String(r.number ?? '');
                return (
                  <tr key={number}>
                    <Td>
                      {canOpen ? (
                        <NextLink
                          href={`/${menu.id}?open=${encodeURIComponent(number)}`}
                          className="text-ink underline decoration-rule-strong underline-offset-4 hover:decoration-ink"
                        >
                          {number}
                        </NextLink>
                      ) : (
                        number
                      )}
                    </Td>
                    {columns.map((c) => (
                      <Td key={c.key}>{text(r[c.key])}</Td>
                    ))}
                  </tr>
                );
              })
            )}
          </tbody>
        </Table>
      </TableWrap>
    </section>
  );
}

const text = (v: unknown) => (v === null || v === undefined || v === '' ? '—' : typeof v === 'boolean' ? (v ? '예' : '아니오') : String(v as string));

/**
 * 저장한 배치를 적용한다 — 저장한 순서대로 놓고, 저장한 뒤 새로 생긴 카드는 맨 뒤에 보이는 상태로 더한다.
 * 저장한 것 중 지금 없는 카드(권한이 빠짐 등)는 버린다
 */
export function arrange(cards: DashCard[], layout: LayoutItem[] | null | undefined): { card: DashCard; visible: boolean }[] {
  if (!layout) return cards.map((card) => ({ card, visible: true }));
  const byId = new Map(cards.map((c) => [c.id, c]));
  const placed = layout.flatMap((l) => {
    const card = byId.get(l.id);
    return card ? [{ card, visible: l.visible }] : [];
  });
  const known = new Set(layout.map((l) => l.id));
  return [...placed, ...cards.filter((c) => !known.has(c.id)).map((card) => ({ card, visible: true }))];
}

/** 꾸미기 팝업 — 보이기 · 숨기기와 순서만. 크기는 바꾸지 않는다 (§2-8) */
export function CustomizeDialog({
  open,
  items,
  onClose,
  onSaved,
}: {
  open: boolean;
  items: { card: DashCard; visible: boolean }[];
  onClose: () => void;
  onSaved: (text: string) => void;
}) {
  const [draft, setDraft] = useState<{ id: string; title: string; visible: boolean }[]>([]);
  const [notice, setNotice] = useState<NoticeValue>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    if (open) {
      setDraft(items.map((i) => ({ id: i.card.id, title: i.card.title, visible: i.visible })));
      setNotice(null);
    }
    // 열 때 한 번만 지금 배치를 옮겨 담는다
  }, [open]);

  const move = (index: number, by: number) =>
    setDraft((d) => {
      const next = [...d];
      const [it] = next.splice(index, 1);
      next.splice(index + by, 0, it);
      return next;
    });
  const run = async (path: string, body: unknown, text: string) => {
    setBusy(true);
    try {
      await post(path, body);
      onSaved(text);
    } catch (e) {
      setNotice({ intent: 'error', text: e instanceof Error ? e.message : '저장하지 못했습니다.' });
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal
      open={open}
      title="대시보드 꾸미기"
      description="카드를 보이거나 숨기고, 위 · 아래 버튼으로 순서를 바꿉니다."
      onClose={onClose}
      size="lg"
      actions={
        <>
          <Button variant="outline" disabled={busy} onClick={() => void run('/api/dashboard/layout/reset', {}, '대시보드를 기본값으로 되돌렸습니다.')}>
            기본값으로 되돌리기
          </Button>
          <Button variant="outline" disabled={busy} onClick={onClose}>
            취소
          </Button>
          <Button
            variant="primary"
            disabled={busy}
            onClick={() => void run('/api/dashboard/layout/save', { cards: draft.map(({ id, visible }) => ({ id, visible })) }, '대시보드 배치를 저장했습니다.')}
          >
            저장
          </Button>
        </>
      }
    >
      <Notice value={notice} />
      <ol aria-label="대시보드 카드" className="flex flex-col divide-y divide-rule overscroll-contain">
        {draft.map((d, i) => (
          <li key={d.id} className="flex items-center justify-between gap-3 py-2">
            <Checkbox label={d.title} checked={d.visible} onCheckedChange={(v) => setDraft((all) => all.map((x) => (x.id === d.id ? { ...x, visible: v } : x)))} />
            <span className="flex shrink-0 gap-1">
              <IconButton label={`${d.title} 위로 올리기`} size="sm" disabled={i === 0} onClick={() => move(i, -1)}>
                <ArrowUp16Regular aria-hidden="true" />
              </IconButton>
              <IconButton label={`${d.title} 아래로 내리기`} size="sm" disabled={i === draft.length - 1} onClick={() => move(i, 1)}>
                <ArrowDown16Regular aria-hidden="true" />
              </IconButton>
            </span>
          </li>
        ))}
      </ol>
    </Modal>
  );
}

/** 보이는 카드를 그린다 — 이어 놓인 지표 카드는 '계정 현황' 과 같은 격자 한 줄로 묶는다 */
export function CardList({ cards }: { cards: DashCard[] }) {
  const groups: DashCard[][] = [];
  for (const c of cards) {
    const last = groups[groups.length - 1];
    if (c.tile && last?.[0]?.tile) last.push(c);
    else groups.push([c]);
  }
  return (
    <>
      {groups.map((g) =>
        g[0].tile ? (
          <div key={g[0].id} className="grid grid-cols-[repeat(auto-fill,minmax(14rem,1fr))] gap-4">
            {g.map((c) => (
              <Fragment key={c.id}>{c.node}</Fragment>
            ))}
          </div>
        ) : (
          <Fragment key={g[0].id}>{g[0].node}</Fragment>
        ),
      )}
    </>
  );
}
