package backoffice.api;

import backoffice.audit.pii.Pii;

/** 어노테이션이 실행 중에 읽히는지 확인한다 — 마스킹 코드가 이 값을 읽는다 */
public class CheckMain {
    public static void main(String[] args) {
        for (Class<?> dto : new Class<?>[]{CustomerCreateRequest.class, CustomerCreateRequest.Contact.class}) {
            for (var f : dto.getDeclaredFields()) {
                Pii pii = f.getAnnotation(Pii.class);
                System.out.println(dto.getSimpleName() + "." + f.getName() + ": " + (pii == null ? "@Pii 없음" : pii.value().label()));
            }
        }
    }
}
