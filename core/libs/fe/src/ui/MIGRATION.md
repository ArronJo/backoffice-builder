# Mantine → Atlas 부품 옮기기 (작업 메모)

화면을 옮기는 사람을 위한 짧은 메모. 부품 원본은 이 폴더(`ui/*.tsx`), 토큰은 `../styles/atlas.css`.

## 1. 불러오기

| 위치 | 쓰는 법 |
|---|---|
| 라이브러리 화면(`core/libs/fe/src/*.tsx`) | `import { Button, TextField, … } from './ui';` |
| 업무 앱(`server/fe/src`) | `import { Button, … } from '@backoffice/fe';` |
| 아이콘 | `@fluentui/react-icons` 의 `*20Regular` (작은 곳 `*16Regular`), `aria-hidden="true"` |

## 2. 대응표

| Mantine | 새 부품 · 클래스 |
|---|---|
| `Stack gap="md"` | `<div className="flex flex-col gap-4">` |
| `Group gap="xs" justify="flex-end"` | `<div className="flex flex-wrap items-center justify-end gap-2">` |
| `Paper withBorder p="lg"` | `Card` (rule 테두리 · `rounded-surface` · `p-6`) |
| 절(`c.section` + `SectionTitle`) | `Section title=… description=… actions=…` |
| 찾기 줄(`c.toolbar`) | `Toolbar` |
| 화면 몸통(`c.page`) | `Page` (세로 `gap-6`, 폭 `max-w-wide`) |
| `Title order={1}` / 화면 제목 | `PageTitle description=…` |
| `Title order={2..4}` | `SectionTitle` (`large` = 28px, `as="h3"`) |
| `Text size="sm" c="dimmed"` | `<p className="text-caption text-graphite">` |
| `Text size="xs"` | `text-micro` |
| `Button` (filled) | `Button variant="primary"` |
| `Button variant="default"` | `Button` (기본 `outline`) |
| `Button variant="subtle"` | `Button variant="quiet"` |
| `Button color="red"` | `Button variant="danger"` (표 안 덜 강한 삭제: `dangerOutline`) |
| `Button size="xs"` | `size="sm"` (32px). 기본 `md` 36px |
| `Button loading` · `leftSection` | `loading` · `leftIcon` / `rightIcon` |
| `Button component={Link} href` | `Button href=…` |
| `ActionIcon` | `IconButton label="클릭하시면 하는 일"` |
| `Anchor` | `TextLink href` (외부 `external`) · 동작만: `LinkButton` |
| `UnstyledButton` | `<button type="button" className="…">` |
| `TextInput` | `TextField` (`label` · `description` · `error` · `required` · `size="sm"`) |
| `PasswordInput` | `PasswordField` (`PasswordInput` 이름도 그대로 동작) |
| `Textarea` | `Textarea` |
| `NativeSelect` · `Select` | `Select data={[…]}` (브라우저 기본 select, `placeholder` = 빈 첫 항목) |
| `TagsInput` | `TagInput value onChange validate max` |
| `DateTimePicker` · 날짜 칸 | `DateTimeInput kind="datetime-local"\|"date"` |
| 찾기 칸 | `SearchField onClear` |
| `Input.Wrapper` | `Field` + `useFieldIds` (직접 만든 입력에 이름표 · 설명 · 오류) |
| `Checkbox` | `Checkbox label checked onChange` (또는 `onCheckedChange`) |
| `Checkbox.Group` · `Radio.Group` | `CheckboxGroup` · `RadioGroup` (`options`, `orientation`) |
| `Switch` | `Switch label description checked onCheckedChange` (`inline` = 스위치 옆 이름표) |
| `SegmentedControl` | `SegmentedControl label options value onChange` (고른 것 marker) |
| `Tabs` + `Tabs.List/Tab/Panel` | `Tabs label items=[{value,label,content}] value onChange` (content 없으면 탭 줄만) |
| `Table` + `Table.Thead/Th/Td` | `TableWrap` > `Table` > `<thead><tr><Th>` / `<tbody><tr><Td>` (`numeric`, `wrap`) |
| 빈 줄 | `EmptyRow colSpan` 또는 `EmptyState inline` |
| 정렬 머리 칸 | `SortTh` (그대로) · 직접: `SortHeader dir onClick` |
| `Pagination` | `Pager` (그대로) · 번호만: `Pagination page pageCount onChange label` |
| `Modal` | `Popup` (그대로) · 새로: `Modal open onClose size actions dismissible closeOnBackdrop` |
| 확인 팝업 | `ConfirmDialog` (그대로, `danger` · `busy`) |
| `Popover` | `Popover label trigger={(p) => <Button {...p}>…</Button>}` |
| `Menu` | `DropdownMenu label items=[{label,onSelect,icon,danger}] trigger={(p) => …}` |
| `Tooltip` | `Tooltip label` (자식은 초점 받는 요소 하나) |
| `Badge` (상태) | `StatusDot tone` · `StatusBadge` (그대로) |
| `Badge` (분류) | `Tag tone="neutral"\|"outline"\|"marker"\|…` |
| 숫자 배지 | `Badge count` |
| `Alert` | `Notice` (그대로) · `AlertBanner tone title onClose` · 본문 속: `Callout tone="note"\|"tip"\|"warning"` |
| `Loader` | `Spinner` (`label`, 글자와 함께: children) |
| `Progress` | `ProgressBar value label` |
| `Skeleton` | `Skeleton className="h-4 w-40"` |
| `Kbd` · `Avatar` | `Kbd` · `Avatar name` |
| `Divider` | `Divider` |
| `useMantineColorScheme` · 모드 버튼 | `ThemeToggle` · `useTheme()` |
| `useStyles()` 의 `c.*` | 옮기면서 위 부품 · Tailwind 클래스로 바꾼다 (ui.module.css 는 옮기기 끝나면 지운다) |

## 3. 토큰 (Tailwind 클래스 이름)

| 종류 | 클래스 |
|---|---|
| 색 | `bg-paper` 바탕 · `text-ink` 본문 · `text-graphite` 보조 · `text-subtle` 자리표시 · `border-rule` 선 · `border-rule-strong` 입력 테두리 · `bg-field` 면 · `bg-field-hover` · `bg-marker`/`text-marker-ink` 고른 것 · `text-positive` · `text-negative` · `text-warning` · `bg-scrim` |
| 글자 | `text-display` 40 · `text-title` 28 · `text-headword` 19 · `text-lead` 17 · `text-body` 16 · `text-body-sm` 15 · `text-caption` 14 · `text-micro` 12 |
| 굵기 | 본문 400 · `font-medium` 강조 · `font-semibold` 제목. 700 은 쓰지 않는다 |
| 모서리 | `rounded-tag` 3 · `rounded-control` 6(버튼) · `rounded-input` 10(입력) · `rounded-surface` 12(판 · 팝업 · 메뉴) |
| 그림자 | `shadow-overlay` — 떠 있는 것(메뉴 · 팝업 · 툴팁)만 |
| 폭 | `max-w-wide` 90rem(업무 화면) · `max-w-page` 72rem |

## 4. 간격

| 곳 | 값 |
|---|---|
| 절 사이 | `gap-6` (24px) — `Page` 가 준다 |
| 칸 · 입력 사이 | `gap-4` (16px) |
| 버튼 사이 | `gap-2` (8px) |
| 판 안쪽 | `p-6` (24px), 찾기 줄 `px-6 py-4` |
| 표 칸 | `px-4 py-2.5` (`Th` · `Td` 가 준다) |

## 5. 하는 것 · 하지 않는 것

| 한다 | 하지 않는다 |
|---|---|
| 토큰 이름(`text-graphite`)만 쓴다 | 색 값(`#5f6670`) · 기본 팔레트(`text-slate-500`) · 임의 글자 크기(`text-[13px]`) |
| 클래스는 글자 그대로 쓴다 (`cond ? 'bg-ink' : 'bg-field'`) | 이어 붙여 만들기(`` `bg-${tone}` ``) — Tailwind 가 찾지 못해 CSS 가 안 생긴다 |
| 다크는 토큰이 알아서 바뀐다 | `dark:` 로 색을 따로 칠하기 (필요한 역할만 예외) |
| 화면 문구는 존댓말 · "클릭하시면" | "누르면" · "~한다" (check-copy 가 하위 폴더까지 본다) |
| 아이콘 버튼은 `label` = 클릭하면 하는 일 | 아이콘만 두고 이름 없음 |
| 오류는 `Notice`/`AlertBanner tone="error"`(닫기 있음) | 색만으로 뜻 전하기 |
| 진행 · 긴급 팝업은 `Modal` 에 `onClose` 를 주지 않거나 `dismissible={false}` | 진행 팝업에 X · Esc · 배경 클릭 |
| 한 파일에서 Mantine → 새 부품으로 한꺼번에 바꾼다 | 한 화면 안에 Mantine 부품과 새 부품 섞기 (Mantine CSS 는 층 밖이라 Tailwind 보다 세다) |
