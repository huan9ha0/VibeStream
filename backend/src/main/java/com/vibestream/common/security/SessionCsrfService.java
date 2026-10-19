package com.vibestream.common.security;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.exception.CsrfInvalidException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;

@Service
public class SessionCsrfService {

    private static final String CSRF_KEY = "csrfToken";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_-]{43}");

    public String rotate() {
        StpUtil.checkLogin();

        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);

        String csrfToken = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(bytes);

        StpUtil.getTokenSession().set(CSRF_KEY, csrfToken);
        return csrfToken;
    }

    public String currentToken() {
        StpUtil.checkLogin();
        SaSession tokenSession = StpUtil.getStpLogic().getTokenSession(false);
        Object value = tokenSession == null ? null : tokenSession.get(CSRF_KEY);
        if (!(value instanceof String token) || !isTokenValid(token)) {
            throw new CsrfInvalidException();
        }
        return token;
    }

    /** 调用方在进入该方法前已验证登录，避免重复访问登录存储。 */
    public void verify(String submittedToken) {
        if (!isTokenValid(submittedToken)) {
            throw new CsrfInvalidException();
        }
        SaSession tokenSession = StpUtil.getStpLogic().getTokenSession(false);
        Object value = tokenSession == null ? null : tokenSession.get(CSRF_KEY);
        if (!(value instanceof String currentToken) || !MessageDigest.isEqual(
                currentToken.getBytes(StandardCharsets.UTF_8),
                submittedToken.getBytes(StandardCharsets.UTF_8))) {
            throw new CsrfInvalidException();
        }
    }

    private boolean isTokenValid(String token) {
        return token != null && TOKEN_PATTERN.matcher(token).matches();
    }
}