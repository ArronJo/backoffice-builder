// 라이선스 설명 — 오픈소스 라이선스 팝업의 "라이선스 종류" 에서 쓴다 (docs/16. 화면.md §1-7)
// 요약은 원문(SPDX 라이선스 목록 · Bouncy Castle 페이지)을 읽고 쓴 것이다. 법률 검토가 아니며 원문이 우선한다.
// 화면에 보이는 문구라 존댓말(~합니다)로 쓴다 (docs/16. 화면.md §5). 사내 기준 줄은 docs/15. 품질 검사.md §4-1 · §4-8 의 판정과 같다 — GPL · AGPL 금지, LGPL 은 고치지 않고 쓴다.

export type LicenseInfo = {
  name: string;
  /** 허용형 · 약한 카피레프트 · 카피레프트(예외) · 콘텐츠 */
  kind: string;
  points: string[];
  /** 사내 기준에서 어떻게 쓰는가 */
  policy: string;
  url: string;
};

const spdx = (id: string) => `https://spdx.org/licenses/${id}.html`;

const PERMISSIVE = '허용형 — 조건이 적어 자유롭게 쓸 수 있습니다';
const USE_FREELY = '그대로 씁니다. 오픈소스 고지 목록에 이름과 라이선스 원문을 싣습니다';

const INFO = new Map<string, LicenseInfo>([
  [
    'MIT',
    {
      name: 'MIT License',
      kind: PERMISSIVE,
      points: ['쓰기 · 고치기 · 배포 · 판매를 모두 허락합니다', '조건은 하나입니다. 저작권 표시와 허가 문구를 모든 사본에 함께 두어야 합니다', '보증은 없습니다'],
      policy: USE_FREELY,
      url: spdx('MIT'),
    },
  ],
  [
    'Apache-2.0',
    {
      name: 'Apache License 2.0',
      kind: PERMISSIVE,
      points: [
        '쓰기 · 고치기 · 배포를 허락하고, 기여자의 특허를 쓰는 것도 함께 허락합니다',
        '배포할 때 라이선스 사본을 주고, 고친 파일에는 고쳤다고 표시하고, NOTICE 파일이 있으면 그 내용을 함께 두어야 합니다',
        '그 프로그램을 두고 특허 소송을 걸면, 받은 특허 허락은 소송을 건 날 끝납니다',
      ],
      policy: USE_FREELY,
      url: spdx('Apache-2.0'),
    },
  ],
  [
    'BSD-2-Clause',
    {
      name: 'BSD 2-Clause License',
      kind: PERMISSIVE,
      points: ['소스 · 실행 파일로 배포할 때 저작권 표시 · 조건 · 면책 문구를 함께 두어야 합니다'],
      policy: USE_FREELY,
      url: spdx('BSD-2-Clause'),
    },
  ],
  [
    'BSD-3-Clause',
    {
      name: 'BSD 3-Clause License',
      kind: PERMISSIVE,
      points: ['BSD 2-Clause 의 조건에 하나를 더합니다', '저작자 · 기여자의 이름을 허락 없이 우리 제품 홍보에 쓸 수 없습니다'],
      policy: USE_FREELY,
      url: spdx('BSD-3-Clause'),
    },
  ],
  [
    'BSD-4-Clause',
    {
      name: 'BSD 4-Clause License (옛 BSD)',
      kind: PERMISSIVE,
      points: ['BSD 3-Clause 의 조건에 "광고 조항" 을 더합니다', '이 소프트웨어의 기능 · 사용을 언급하는 광고물에는 정해진 감사 문구를 넣어야 합니다'],
      policy: '그대로 씁니다. 이 소프트웨어를 광고물에 언급할 때는 감사 문구를 넣습니다',
      url: spdx('BSD-4-Clause'),
    },
  ],
  [
    'ISC',
    {
      name: 'ISC License',
      kind: PERMISSIVE,
      points: ['MIT 와 비슷합니다. 쓰기 · 고치기 · 배포를 허락합니다', '저작권 표시와 허가 문구를 모든 사본에 두어야 합니다'],
      policy: USE_FREELY,
      url: spdx('ISC'),
    },
  ],
  [
    '0BSD',
    {
      name: 'BSD Zero Clause License',
      kind: PERMISSIVE,
      points: ['어떤 목적으로든 쓰기 · 고치기 · 배포를 허락합니다', '저작권 표시를 남길 의무도 없습니다'],
      policy: USE_FREELY,
      url: spdx('0BSD'),
    },
  ],
  [
    'Bouncy Castle Licence',
    {
      name: 'Bouncy Castle Licence',
      kind: PERMISSIVE,
      points: ['MIT 와 같은 문구입니다. 쓰기 · 고치기 · 배포를 허락합니다', '저작권 표시와 허가 문구를 모든 사본에 두어야 합니다'],
      policy: USE_FREELY,
      url: 'https://www.bouncycastle.org/about/license/',
    },
  ],
  [
    'MPL-2.0',
    {
      name: 'Mozilla Public License 2.0',
      kind: '약한 카피레프트 — 파일 단위로, MPL 파일만 공개 대상입니다',
      points: [
        'MPL 이 붙은 파일을 고쳐서 배포하면, 고친 그 파일을 MPL 로 소스와 함께 내놓아야 합니다',
        '실행 파일로 배포할 때도 MPL 파일의 소스를 어디서 받을 수 있는지 알려야 합니다',
        'MPL 파일과 따로인 우리 파일은 원하는 라이선스로 둘 수 있습니다 (더 큰 저작물, 3.3조)',
        '그 프로그램을 두고 특허 소송을 걸면, 받은 권리가 끝납니다',
      ],
      policy: '고치지 않고 씁니다. 지금 쓰는 lightningcss 는 화면 CSS 를 만들 때만 쓰는 빌드 도구라 배포하는 실행 묶음에는 들어가지 않습니다',
      url: spdx('MPL-2.0'),
    },
  ],
  [
    'BlueOak-1.0.0',
    {
      name: 'Blue Oak Model License 1.0.0',
      kind: PERMISSIVE,
      points: [
        '쓰기 · 고치기 · 배포를 허락하고, 기여자의 특허를 쓰는 것도 함께 허락합니다',
        '조건은 하나입니다. 받는 사람이 이 라이선스 문구나 링크를 함께 받게 해야 합니다',
        '그 조건을 지키지 않았다고 서면으로 알림을 받아도, 30일 안에 바로잡으면 라이선스가 유지됩니다',
        '보증은 없습니다',
      ],
      policy: USE_FREELY,
      url: spdx('BlueOak-1.0.0'),
    },
  ],
  [
    'EPL-2.0',
    {
      name: 'Eclipse Public License 2.0',
      kind: '약한 카피레프트 — 고친 EPL 코드만 공개 대상입니다',
      points: [
        'EPL 코드를 고쳐서 배포하면, 고친 그 코드를 소스로도 내놓아야 합니다',
        'EPL 코드를 고치지 않고 함께 쓰는 우리 코드는 공개 대상이 아닙니다',
        '원작자가 지정하면 GPL 같은 "보조 라이선스" 로도 받을 수 있습니다',
      ],
      policy: '고치지 않고 씁니다',
      url: spdx('EPL-2.0'),
    },
  ],
  [
    'LGPL-2.1-only',
    {
      name: 'GNU Lesser General Public License 2.1',
      kind: '약한 카피레프트 — 라이브러리 자체만 공개 대상입니다',
      points: [
        '라이브러리를 고쳐서 배포하면, 고친 라이브러리를 LGPL 로 소스와 함께 내놓아야 합니다',
        '라이브러리를 고치지 않고 가져다 쓰는 우리 프로그램은 다른 라이선스로 둘 수 있습니다',
      ],
      policy: '고치지 않고 씁니다 (사내 기준 — LGPL 은 수정하지 않는 조건)',
      url: spdx('LGPL-2.1-only'),
    },
  ],
  [
    'LGPL-3.0-or-later',
    {
      name: 'GNU Lesser General Public License 3.0 이상',
      kind: '약한 카피레프트 — 라이브러리 자체만 공개 대상입니다',
      points: [
        '라이브러리를 고쳐서 배포하면, 고친 라이브러리를 LGPL 로 소스와 함께 내놓아야 합니다',
        '라이브러리와 우리 프로그램을 묶은 것(Combined Work)은 정해진 조건을 지키면 다른 라이선스로 둘 수 있습니다',
      ],
      policy: '고치지 않고 씁니다 (사내 기준 — LGPL 은 수정하지 않는 조건)',
      url: spdx('LGPL-3.0-or-later'),
    },
  ],
  [
    'GPL-2.0-with-classpath-exception',
    {
      name: 'GNU GPL 2.0 + Classpath 예외',
      kind: '카피레프트에 예외를 붙인 것',
      points: [
        '라이브러리 자체는 GPL 2.0 입니다. 고쳐서 배포하면 GPL 로 공개해야 합니다',
        '예외: 이 라이브러리와 독립된 모듈을 연결해 만든 실행 파일은 원하는 조건으로 배포할 수 있습니다',
      ],
      policy: 'EPL-2.0 과 둘 중 하나를 고르는 이중 라이선스 패키지라 EPL-2.0 쪽으로 씁니다 (사내 기준 — GPL 금지)',
      url: spdx('GPL-2.0-with-classpath-exception'),
    },
  ],
  [
    'OFL-1.1',
    {
      name: 'SIL Open Font License 1.1',
      kind: '글꼴 라이선스 — 글꼴 파일에 쓰입니다',
      points: [
        '글꼴을 쓰기 · 함께 배포하기 · 프로그램에 넣기를 허락합니다',
        '글꼴만 따로 팔 수는 없습니다',
        '글꼴을 고쳐서 배포하면 같은 OFL 로 내놓아야 하고, 예약된 글꼴 이름(Reserved Font Name)은 쓸 수 없습니다',
      ],
      policy: '고치지 않고 씁니다 (Pretendard 웹폰트 — 화면 글꼴)',
      url: spdx('OFL-1.1'),
    },
  ],
  [
    'CC-BY-4.0',
    {
      name: 'Creative Commons Attribution 4.0',
      kind: '콘텐츠 라이선스 — 프로그램이 아니라 자료 · 데이터에 쓰입니다',
      points: ['출처를 밝히면 자유롭게 쓰고 고치고 배포할 수 있습니다', '출처 표시: 만든 사람 · 라이선스 링크 · 고쳤는지 여부'],
      policy: USE_FREELY,
      url: spdx('CC-BY-4.0'),
    },
  ],
]);

/** 라이선스 표기(예: `EPL-2.0 · LGPL-2.1-only`, `A OR B`)를 낱낱의 이름으로 나눈다 */
export function splitLicenses(license: string): string[] {
  return license
    .split(/\s+(?:OR|AND|WITH)\s+| · /)
    .map((p) => p.replace(/^\(+|\)+$/g, '').trim())
    .filter((p) => p.length > 0);
}

export function licenseInfo(id: string): LicenseInfo | undefined {
  return INFO.get(id);
}

/** 패키지가 아니라 코드를 옮겨 온 출처 — npm · Gradle 목록(SBOM)에 잡히지 않으므로 오픈소스 고지 화면이 따로 싣는다 */
export type CopiedSource = {
  name: string;
  version: string;
  license: string;
  url: string;
  /** 디자인을 볼 수 있는 사이트 */
  site?: string;
  /** 저작권자 */
  holder: string;
  files: string;
  /** 가져온 것 */
  taken: string[];
  /** 원본과 다르게 한 점 — MIT 는 고친 사실을 적으라고 요구하지 않지만, 원본과 헷갈리지 않게 적는다 */
  changes: string[];
  text: string;
};

/** 화면 디자인의 출처 — 도움말 화면의 "화면 디자인 출처" 가 쓴다. 버전은 server/fe 의 package.json 과 같아야 한다 */
export type DesignSource = { part: string; name: string; version: string; license: string; holder: string; url: string; use: string };

export const DESIGN_SOURCES: readonly DesignSource[] = [
  {
    part: '디자인',
    name: 'UI Pattern Atlas',
    version: '8e896a3',
    license: 'MIT',
    holder: 'ydj515',
    url: 'https://ui-pattern-atlas.pages.dev/',
    use: '색 · 글자 크기 · 모서리 · 그림자 값과 버튼 · 입력 칸 · 표 · 팝업의 생김새, 라이트 · 다크 모드를 이 사이트에서 가져왔습니다.',
  },
  {
    part: '글꼴',
    name: 'Pretendard',
    version: '1.3.9',
    license: 'OFL-1.1',
    holder: 'Kil Hyung-jin (orioncactus)',
    url: 'https://github.com/orioncactus/pretendard',
    use: '화면의 모든 글자에 씁니다. 글꼴 파일은 이 서비스가 직접 내보내며, 다른 사이트에서 받아 오지 않습니다.',
  },
  {
    part: '스타일 도구',
    name: 'Tailwind CSS',
    version: '4.3.5',
    license: 'MIT',
    holder: 'Tailwind Labs, Inc.',
    url: 'https://tailwindcss.com',
    use: '위 디자인 값을 화면에 입히는 데 씁니다.',
  },
  {
    part: '아이콘',
    name: 'Fluent UI System Icons',
    version: '2.0.346',
    license: 'MIT',
    holder: 'Microsoft Corporation',
    url: 'https://github.com/microsoft/fluentui-system-icons',
    use: '메뉴와 버튼의 아이콘에 씁니다.',
  },
];

export const COPIED_SOURCES: readonly CopiedSource[] = [
  {
    name: 'UI Pattern Atlas',
    version: '8e896a3',
    license: 'MIT',
    url: 'https://github.com/ydj515/ui-pattern-atlas',
    site: 'https://ui-pattern-atlas.pages.dev/',
    holder: 'ydj515',
    files: '화면 디자인 토큰 · 공통 화면 부품 (core/libs/fe/src/styles/atlas.css · src/ui/)',
    taken: ['색 · 글자 크기 · 모서리 · 그림자 값(디자인 토큰)', '버튼 · 입력 칸 · 탭 · 표 · 팝업 같은 공통 부품의 생김새', '라이트 · 다크 모드를 바꾸는 방식과 버튼'],
    changes: [
      '업무 화면에 맞게 부품을 다시 짰습니다. 원본 파일을 그대로 쓰지 않습니다',
      '화면 제목은 원본보다 작은 28px 로 씁니다',
      '로고 · 서비스 이름 · 화면 구성은 이 서비스의 것입니다',
    ],
    text: `MIT License

Copyright (c) 2026 ydj515

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.`,
  },
];
