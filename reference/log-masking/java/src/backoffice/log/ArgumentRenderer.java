package backoffice.log;

import backoffice.audit.pii.Pii;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.StringJoiner;

/**
 * 로그 바인딩 값 하나를 문자열로 바꾼다. 우리 DTO 는 필드를 하나씩 읽어 `@Pii` 필드를 가린다
 * — DTO 의 toString() 은 쓰지 않는다 (toString 은 개인정보를 그대로 찍는다).
 */
final class ArgumentRenderer {

    private final String ownPackagePrefix;

    ArgumentRenderer(String ownPackagePrefix) {
        this.ownPackagePrefix = ownPackagePrefix;
    }

    String render(Object value) {
        return render(value, null, new IdentityHashMap<>());
    }

    private String render(Object value, Pii pii, Map<Object, Boolean> visiting) {
        if (value == null) return "null";
        if (value instanceof Collection<?> c) {
            StringJoiner j = new StringJoiner(", ", "[", "]");
            for (Object e : c) j.add(render(e, pii, visiting));
            return j.toString();
        }
        if (value.getClass().isArray()) {
            StringJoiner j = new StringJoiner(", ", "[", "]");
            for (int i = 0; i < Array.getLength(value); i++) j.add(render(Array.get(value, i), pii, visiting));
            return j.toString();
        }
        if (pii != null) return PiiMasker.mask(pii.value(), String.valueOf(value));
        if (isOwnDto(value.getClass())) return renderDto(value, visiting);
        return String.valueOf(value); // 알 수 없는 값 — 문장 전체의 패턴 검사(PiiPatterns)에 맡긴다
    }

    private String renderDto(Object dto, Map<Object, Boolean> visiting) {
        if (visiting.put(dto, Boolean.TRUE) != null) return dto.getClass().getSimpleName() + "{…}"; // 자기 참조
        StringJoiner j = new StringJoiner(", ", dto.getClass().getSimpleName() + "{", "}");
        for (Field f : dto.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) continue;
            Object v;
            try {
                f.setAccessible(true);
                v = f.get(dto);
            } catch (ReflectiveOperationException | RuntimeException e) {
                v = PiiMasker.REPLACEMENT; // 읽을 수 없으면 값 대신 대체 텍스트
            }
            j.add(f.getName() + "=" + render(v, f.getAnnotation(Pii.class), visiting));
        }
        visiting.remove(dto);
        return j.toString();
    }

    private boolean isOwnDto(Class<?> c) {
        return c.getName().startsWith(ownPackagePrefix) && !c.isEnum();
    }
}
