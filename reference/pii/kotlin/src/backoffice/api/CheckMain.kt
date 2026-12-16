package backoffice.api

import backoffice.audit.pii.Pii

/** 어노테이션이 실행 중에 읽히는지 확인한다 — 마스킹 코드가 이 값을 읽는다 */
fun main() {
    for (dto in listOf(CustomerCreateRequest::class.java, CustomerCreateRequest.Contact::class.java)) {
        for (f in dto.declaredFields) {
            val pii = f.getAnnotation(Pii::class.java)
            println("${dto.simpleName}.${f.name}: " + (pii?.value?.label ?: "@Pii 없음"))
        }
    }
}
