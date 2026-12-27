package ru.taskflow.auth;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.*;
import com.nimbusds.jwt.*;
import java.security.*;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class Tokens {
  private final byte[] key;
  private final SecureRandom random = new SecureRandom();

  Tokens(@Value("${taskflow.jwt-key}") String secret) {
    key = Base64.getDecoder().decode(secret);
    if (key.length < 32) throw new IllegalArgumentException("JWT key needs at least 32 bytes");
  }

  String access(UUID user, Instant now) {
    var claims =
        new JWTClaimsSet.Builder()
            .subject(user.toString())
            .issuer("taskflow")
            .jwtID(UUID.randomUUID().toString())
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(900)))
            .build();
    var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
    try {
      jwt.sign(new MACSigner(key));
      return jwt.serialize();
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }

  UUID verify(String bearer) {
    if (bearer == null || !bearer.startsWith("Bearer ")) throw ApiError.unauthorized();
    try {
      var jwt = SignedJWT.parse(bearer.substring(7));
      if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())
          || !jwt.verify(new MACVerifier(key))) throw ApiError.unauthorized();
      var claims = jwt.getJWTClaimsSet();
      if (!"taskflow".equals(claims.getIssuer())
          || claims.getExpirationTime() == null
          || claims.getSubject() == null) throw ApiError.unauthorized();
      if (!claims.getExpirationTime().after(new Date())) throw new ApiError(401, "token_expired");
      return UUID.fromString(claims.getSubject());
    } catch (java.text.ParseException | JOSEException | IllegalArgumentException e) {
      throw ApiError.unauthorized();
    }
  }

  String refresh() {
    byte[] bytes = new byte[32];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  static String hash(String token) {
    if (token == null || token.isBlank()) throw ApiError.unauthorized();
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
