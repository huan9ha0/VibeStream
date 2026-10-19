package com.vibestream.common.security;

import cn.dev33.satoken.stp.StpUtil;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.Base64;

@Service
public class SessionCsrfService {

    private static final String CSRF_KEY = "csrfToken";
    private static final SecureRandom RANDOM = new SecureRandom();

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
}
