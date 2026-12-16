-- 접근 IP 관리 화면에서 더한 허용 IP (docs/01. 접근 통제.md §1-5). 설정 파일의 기본 목록에 더해 허용한다
-- 넣고 지우는 것은 primary-owner 만, 기록은 감사 로그(IP_ALLOW_ADD · IP_ALLOW_DELETE)에 남는다
CREATE TABLE bo_ip_allow (
    entry         TEXT    PRIMARY KEY,                -- 적은 그대로(앞뒤 공백만 뺌): IP · CIDR · 10.1.2.* · 10.1.*.*
    memo          TEXT    NOT NULL,                   -- 설명 1 ~ 50자
    created_by    TEXT    NOT NULL,                   -- 등록한 계정 ID
    created_at    TEXT    NOT NULL
);
