'use client';
// 로그인 공지 팝업 (docs/22. 공지사항.md). 본문은 React 글자로만 그린다 — HTML 로 해석하지 않는다
import { useEffect, useState } from 'react';
import { isRedirected, messageOf, post, postFile } from './api';
import { RichDocView } from './RichDocView';
import { Button, Checkbox, Notice, Popup, type NoticeValue } from './ui';

type PopupItem = { number: string; kind: string; title: string; content: string };

const IMAGE_TYPES = new Set(['image/jpeg', 'image/png']);

/** 그림은 한 장씩 차례로 받는다 — 서버는 한 계정에 내려받기 자리를 하나만 준다 (docs/21. 파일 저장.md §5-12) */
let lastImage: Promise<unknown> = Promise.resolve();
function inOrder<T>(work: () => Promise<T>): Promise<T> {
  const next = lastImage.then(work);
  lastImage = next.catch(() => undefined);
  return next;
}

/**
 * 서버가 검사 · 재인코딩한 이미지만 그린다. POST 로 받아 data: 주소로 바꾼다 —
 * 화면 보안 정책(CSP)에 blob: 을 더하지 않고, 형식이 JPEG · PNG 가 아니면 그리지 않는다.
 */
export function SecureImage({ path, number, id, alt, fill }: { path: string; number: string; id: string; alt: string; fill?: boolean }) {
  const [src, setSrc] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    let alive = true;
    void inOrder(() => (alive ? postFile(path, { number, id }) : Promise.reject(new Error('closed'))))
      .then(({ blob }) => {
        if (!IMAGE_TYPES.has(blob.type)) throw new Error('image type');
        const reader = new FileReader();
        reader.onload = () => {
          if (alive && typeof reader.result === 'string') setSrc(reader.result);
        };
        reader.onerror = () => {
          if (alive) setFailed(true);
        };
        reader.readAsDataURL(blob);
      })
      .catch(() => {
        if (alive) setFailed(true);
      });
    return () => {
      alive = false;
    };
  }, [path, number, id]);
  if (failed) return <p className="text-caption text-graphite">이미지를 불러오지 못했습니다.</p>;
  if (!src) return <p className="text-caption text-graphite">이미지를 불러오는 중입니다.</p>;
  // fill — 작성자가 정한 가로 폭을 채운다. 세로는 비율대로 따라간다
  return (
    <img
      src={src}
      alt={alt}
      className={fill ? 'block h-auto w-full max-w-full rounded-control object-contain' : 'block h-auto max-h-[40vh] w-auto max-w-full rounded-control object-contain'}
    />
  );
}

/** 팝업이 열릴 때 포커스를 받는 보이지 않는 자리 — 본문 상자에 포커스링이 뜨지 않게 한다. Tab 을 누르면 본문으로 간다 */
export function PopupFocusStart() {
  return <span data-autofocus tabIndex={-1} className="absolute outline-none" />;
}

export function LoginNotices({ base }: { base: string }) {
  const [queue, setQueue] = useState<PopupItem[]>([]);
  const [hideToday, setHideToday] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<NoticeValue>(null);

  useEffect(() => {
    let alive = true;
    void post<PopupItem[]>(`${base}/popup/list`)
      .then((items) => {
        if (alive) setQueue(items);
      })
      .catch(() => {
        // 공지를 받지 못해도 업무 화면은 막지 않는다
      });
    return () => {
      alive = false;
    };
  }, [base]);

  const current = queue[0];
  if (!current) return null;
  const urgent = current.kind === 'URGENT';

  const finish = async () => {
    setBusy(true);
    setNotice(null);
    try {
      if (urgent) await post(`${base}/popup/ack`, { number: current.number });
      else await post(`${base}/popup/close`, { number: current.number, hideToday });
      setHideToday(false);
      setQueue((q) => q.slice(1));
    } catch (e) {
      if (!isRedirected(e)) setNotice({ intent: 'error', text: messageOf(e) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <Popup
      key={current.number}
      opened
      size="lg"
      title={`${urgent ? '[긴급] ' : '[공지] '}${current.title}`}
      // 긴급공지는 X · Esc · 배경 클릭이 없다. 닫기 버튼으로만 닫고, 오늘 하루 보지 않기가 없다
      progress={urgent}
      onClose={urgent ? undefined : () => void finish()}
      actions={
        <>
          {!urgent && <Checkbox className="mr-auto self-center" label="오늘 하루 보지 않기" checked={hideToday} onCheckedChange={setHideToday} />}
          <Button variant="primary" onClick={() => void finish()} loading={busy}>
            닫기
          </Button>
        </>
      }
    >
      <PopupFocusStart />
      <div className="flex flex-col gap-3">
        <Notice value={notice} />
        {/* 본문이 길어도 확인 · 닫기 버튼이 화면 밖으로 밀리지 않게 이 영역만 스크롤한다 */}
        {/* eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- 스크롤 영역을 키보드로 내릴 수 있게 초점을 받는다 */}
        <div tabIndex={0} role="region" aria-label="공지 내용" className="flex max-h-[55vh] flex-col gap-3 overflow-y-auto overscroll-contain">
          <RichDocView json={current.content} imagePath={`${base}/popup/image`} number={current.number} />
        </div>
      </div>
    </Popup>
  );
}
