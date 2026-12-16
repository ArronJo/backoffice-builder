-- 차단 IP (docs/01. 접근 통제.md §2). 허용 목록 안이어도 여기 있으면 모든 화면 · API 를 거절한다
-- 자동 차단은 서버가(created_by = system:ip-block), 수동 차단 · 해제는 primary-owner 가. 기록은 감사 로그(IP_BLOCK · IP_UNBLOCK)
CREATE TABLE bo_ip_block (
    entry         TEXT    PRIMARY KEY,                -- 자동: IP 하나. 수동: IP · CIDR · 10.1.2.* (허용 목록과 같은 꼴)
    reason        TEXT    NOT NULL,                   -- BURST · LOGIN_FAILURES · ABNORMAL · RATE_LIMITED · ADMIN
    detail        TEXT    NOT NULL,                   -- 자동: 판정 근거 (예: /api/auth/login 1000ms 안 10회). 수동: 관리자가 적은 설명
    created_by    TEXT    NOT NULL,                   -- system:ip-block 또는 차단한 계정 ID
    created_at    TEXT    NOT NULL
);
