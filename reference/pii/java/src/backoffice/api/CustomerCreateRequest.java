package backoffice.api;

import backoffice.audit.pii.Pii;
import backoffice.audit.pii.PiiType;

import java.util.List;

/** 개인정보 필드에만 @Pii 를 붙인다. grade · memo · relation 은 그대로 남는다 */
public record CustomerCreateRequest(
        @Pii(PiiType.NAME_KO) String name,
        @Pii(PiiType.PHONE) String phone,
        @Pii(PiiType.ADDRESS) String address,
        String grade,
        String memo,
        List<Contact> contacts) {

    public record Contact(
            @Pii(PiiType.NAME_KO) String name,
            @Pii(PiiType.EMAIL) String email,
            String relation) {
    }
}
