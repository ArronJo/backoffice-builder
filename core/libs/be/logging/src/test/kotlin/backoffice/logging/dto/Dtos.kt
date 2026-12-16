package backoffice.logging.dto

import backoffice.pii.Pii
import backoffice.pii.PiiType

data class Contact(
    @Pii(PiiType.NAME_KO) val name: String,
    @Pii(PiiType.EMAIL) val email: String,
    val relation: String,
)

data class CustomerCreateRequest(
    @Pii(PiiType.NAME_KO) val name: String,
    @Pii(PiiType.PHONE) val phone: String,
    @Pii(PiiType.ADDRESS_DETAIL) val address: String,
    val grade: String,
    val memo: String,
    val contacts: List<Contact>,
)
