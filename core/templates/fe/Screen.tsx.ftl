// 생성된 파일 — 고치지 말 것, 정의: ${d.file} (docs/14. 빌더 구조.md §3-3)
'use client';
import { CrudScreen, type ScreenSpec } from '@backoffice/fe';

/** ${d.menuName?replace('*/','')} 화면의 모양 — 칸 · 검색 조건 · 목록 칸 (정의 파일에서) */
export const ${d.screenName}Spec: ScreenSpec = {
  id: '${d.menuId}',
  name: '${d.menuName?js_string}',
  features: [<#list d.featureNames as f>'${f}'<#sep>, </#sep></#list>],
  approval: [<#list d.features?filter(f -> f.approval) as f>'${f.name}'<#sep>, </#sep></#list>],
  hasPii: ${d.hasPii?c},
  attachments: ${d.attachments?c},
  fields: [
<#list d.fields as f>
    { name: '${f.name}', label: '${f.label?js_string}', type: '${f.type}', required: ${f.required?c}, maxLength: ${f.maxLength}, pii: <#if f.pii??>'${f.pii}'<#else>null</#if>, list: ${f.list?c}, search: ${f.search?c}<#if f.hasOptions>, options: [<#list f.options as o>{ value: '${o.value?js_string}', label: '${o.label?js_string}' }<#sep>, </#sep></#list>], multiple: ${f.multiple?c}<#if f.defaultValue??>, defaultValue: '${f.defaultValue?js_string}'</#if></#if><#if d.scoped && f.name == d.scopeField.name>, serverSet: true</#if> },
</#list>
  ],
};

export function ${d.entity}Screen() {
  return <CrudScreen spec={${d.screenName}Spec} />;
}
