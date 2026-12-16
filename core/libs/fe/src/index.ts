// @backoffice/fe — 백오피스 공통 화면 라이브러리. 서버와의 약속은 ../API.md
export { LoginPage } from './LoginPage';
export { AppShell, useShell, type Approval, type Dashboard, type MenuView } from './shell';
export { DashboardPage } from './DashboardPage';
export { ApprovalPage } from './ApprovalPage';
export { DevicesPage } from './DevicesPage';
export { IpGeoPage } from './IpGeoPage';
export { SystemSettingsPage } from './SystemSettingsPage';
export { AttachmentsPage } from './AttachmentsPage';
export { UsersPage } from './UsersPage';
export { AuditPage } from './AuditPage';
export { PiiAccessPage } from './PiiAccessPage';
export { IpAllowPage } from './IpAllowPage';
export { IpBlockPage } from './IpBlockPage';
export { PasswordChangePage } from './PasswordChangePage';
export { OssPage } from './OssPage';
export { HelpPage } from './HelpPage';
export { LoginNotices } from './LoginNotices';
export { BlockPage, MaintenancePage, NoticeListPage, NoticeViewPage, NoticeWritePage } from './NoticePages';
export { ServiceBlockListPage, ServiceBlockViewPage, ServiceBlockWritePage } from './ServiceBlockPages';
export { PiiBreachListPage, PiiBreachSubjectPage, PiiBreachViewPage, PiiBreachWritePage } from './PiiBreachPages';
export { CrudScreen, type FieldType, type ScreenFeature, type ScreenField, type ScreenSpec } from './CrudScreen';
export { ApiError, post, postFile, saveFile, sealFor, type PageOf } from './api';
// 공통 화면 부품 — Atlas 디자인(Tailwind) 부품 전부와 예전 이름(Notice · Popup · Pager …). 목록은 src/ui/MIGRATION.md
export * from './ui';
export { BrandingProvider, useBranding } from './branding';
export { DEFAULT_BRANDING, type Branding } from './brandingValue';
