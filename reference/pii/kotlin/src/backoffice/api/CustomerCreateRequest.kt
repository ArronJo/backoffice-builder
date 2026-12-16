package backoffice.api

import backoffice.audit.pii.Pii
import backoffice.audit.pii.PiiType

/** 개인정보 필드에만 @Pii 를 붙인다. grade · memo · relation 은 그대로 남는다 */
data class CustomerCreateRequest(
    @Pii(PiiType.NAME_KO) val name: String,
    @Pii(PiiType.PHONE) val phone: String,
    @Pii(PiiType.ADDRESS) val address: String,
    val grade: String,
    val memo: String,
    val contacts: List<Contact>,
) {
    data class Contact(
        @Pii(PiiType.NAME_KO) val name: String,
        @Pii(PiiType.EMAIL) val email: String,
        val relation: String,
    )
}
