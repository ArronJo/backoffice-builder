-- 시스템 설정 > IP 차단 전체 스위치 (docs/01. 접근 통제.md §1-10). 해외 IP 차단은 이 묶음의 부가 기능이다.
-- 꺼져 있으면 해외 IP 차단 · 직접 등록한 차단(bo_ip_policy) 모두 적용하지 않는다. 처음 값 꺼짐 (사용자 결정, 2026-11-30)
INSERT INTO bo_system_setting (name, enabled, updated_by, updated_at) VALUES
    ('ip-block', 0, 'system', strftime('%Y-%m-%dT%H:%M:%fZ', 'now'));
