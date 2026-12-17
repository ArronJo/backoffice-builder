// gen-secret-key.sh 가 만든 JWK 를 nimbus-jose-jwt 가 읽는지, alg · key_ops 를 동작에 쓰는지 확인한다.
// 실행 방법 · 결과: docs/10. 암호화/06. 키 발급.md §3-5
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.*;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.source.*;
import com.nimbusds.jose.proc.*;
import java.nio.file.*;
import java.util.*;

public class JoseCheck {
  static OctetSequenceKey load(String json) throws Exception {
    return OctetSequenceKey.parse(json);
  }

  // 메타데이터만 바꾼 사본 (키 값은 그대로)
  static OctetSequenceKey tamper(OctetSequenceKey k, String member, Object value) throws Exception {
    Map<String, Object> m = new HashMap<>(k.toJSONObject());
    m.put(member, value);
    return OctetSequenceKey.parse(m);
  }

  static String sign(OctetSequenceKey k, JWSAlgorithm a) {
    try {
      JWSObject o = new JWSObject(new JWSHeader(a), new Payload("x"));
      o.sign(new MACSigner(k));
      return "서명됨";
    } catch (Exception e) {
      return "거부 — " + e.getMessage();
    }
  }

  static String select(OctetSequenceKey k, JWSAlgorithm a) throws Exception {
    var sel = new JWSVerificationKeySelector<SecurityContext>(a, new ImmutableJWKSet<>(new JWKSet(k)));
    return "선택된 키 " + sel.selectJWSKeys(new JWSHeader(a), null).size() + "개";
  }

  public static void main(String[] args) throws Exception {
    OctetSequenceKey h = load(Files.readString(Path.of(args[0])));
    OctetSequenceKey a = load(Files.readString(Path.of(args[1])));
    for (OctetSequenceKey k : List.of(h, a)) {
      System.out.printf("[1 파싱] kty=%s alg=%s key_ops=%s 길이=%d비트%n", k.getKeyType(), k.getAlgorithm(), k.getKeyOperations(), k.size());
    }

    OctetSequenceKey algTampered = tamper(h, "alg", "HS512");
    OctetSequenceKey opsTampered = tamper(h, "key_ops", List.of("encrypt"));
    System.out.println("[2 직접 사용] 원본 HMAC 키, HS384 서명: " + sign(h, JWSAlgorithm.HS384));
    System.out.println("[2 직접 사용] alg 를 HS512 로 바꾼 키, HS384 서명: " + sign(algTampered, JWSAlgorithm.HS384));
    System.out.println("[2 직접 사용] key_ops 를 [encrypt] 로 바꾼 키, HS384 서명: " + sign(opsTampered, JWSAlgorithm.HS384));
    System.out.println("[2 직접 사용] 원본 키(384비트), HS512 서명: " + sign(h, JWSAlgorithm.HS512));

    System.out.println("[3 키 선택기] 원본 키, HS384: " + select(h, JWSAlgorithm.HS384));
    System.out.println("[3 키 선택기] alg 를 바꾼 키, HS384: " + select(algTampered, JWSAlgorithm.HS384));
    System.out.println("[3 키 선택기] key_ops 를 바꾼 키, HS384: " + select(opsTampered, JWSAlgorithm.HS384));

    JWEObject o = new JWEObject(new JWEHeader(JWEAlgorithm.DIR, EncryptionMethod.A256GCM), new Payload("pii"));
    o.encrypt(new DirectEncrypter(a));
    System.out.println("[4 AES] A256GCM 직접 암호화: 성공");
  }
}
