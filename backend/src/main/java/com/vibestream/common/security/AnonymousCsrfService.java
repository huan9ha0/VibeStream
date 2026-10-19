package com.vibestream.common.security;

import com.vibestream.common.exception.CsrfInvalidException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class AnonymousCsrfService {

    public static final Duration TTL = Duration.ofMinutes(30);
    private static final String KEY_PREFIX = "vibestream:csrf:anonymous:";
    private static final Pattern URL_SAFE_32_BYTE_TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final StringRedisTemplate stringRedisTemplate;

    public CsrfContext issue(String contextId) {
        if (isTokenFormatValid(contextId)) {
            String existingToken = stringRedisTemplate.opsForValue().get(redisKey(contextId));
            if (existingToken != null) {
                return new CsrfContext(contextId, existingToken);
            }
        }

        String newContextId;
        do {
            newContextId = generateToken();
        } while (newContextId.equals(contextId));

        String csrfToken = generateToken();
        stringRedisTemplate.opsForValue().set(redisKey(newContextId), csrfToken, TTL);
        return new CsrfContext(newContextId, csrfToken);
    }

    public void verify(String contextId, String submittedToken) {
        if (!isTokenFormatValid(contextId) || !isTokenFormatValid(submittedToken)) {
            throw new CsrfInvalidException();
        }

        String expectedToken = stringRedisTemplate.opsForValue().get(redisKey(contextId));
        if (expectedToken == null || !MessageDigest.isEqual(
                expectedToken.getBytes(StandardCharsets.UTF_8),
                submittedToken.getBytes(StandardCharsets.UTF_8))) {
            throw new CsrfInvalidException();
        }
    }

    private boolean isTokenFormatValid(String value) {
        return value != null && URL_SAFE_32_BYTE_TOKEN.matcher(value).matches();
    }

    private String generateToken() {
        byte[] randomBytes = new byte[32];
        SECURE_RANDOM.nextBytes(randomBytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
    }

    private String redisKey(String contextId) {
        return KEY_PREFIX + contextId;
    }

    /** Internal result for application code; do not serialize this record directly to the frontend. */
    public record CsrfContext(String contextId, String csrfToken) {
    }
}