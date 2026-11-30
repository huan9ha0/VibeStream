package com.vibestream.user.service;

import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.security.SessionCsrfService;
import com.vibestream.user.dto.LoginRequest;
import com.vibestream.user.dto.LoginResponse;
import com.vibestream.user.entity.AppUser;
import com.vibestream.user.exception.AccountDisabledException;
import com.vibestream.user.exception.InvalidCredentialsException;
import com.vibestream.user.mapper.AppUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class LoginService {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("[a-zA-Z0-9_]{4,32}");

    private final AppUserMapper appUserMapper;
    private final PasswordEncoder passwordEncoder;
    private final SessionCsrfService sessionCsrfService;

    public LoginResponse login(LoginRequest request) {
        AppUser user = verifyCredentials(request);
        StpLogic stp = StpUtil.getStpLogic();

        // 先创建服务端会话，暂时不写登录 Cookie。
        String token = stp.createLoginSession(user.getId());
        stp.setTokenValueToStorage(token);

        String csrfToken = sessionCsrfService.rotate();
        long remainingSeconds = stp.getTokenTimeout(token);
        if (remainingSeconds <= 0) {
            throw new IllegalStateException("登录会话有效期异常");
        }

        LoginResponse result = new LoginResponse(
                new LoginResponse.User(user.getId().toString(), user.getNickname()),
                Instant.now().plusSeconds(remainingSeconds),
                csrfToken
        );

        // CSRF 凭证和返回数据准备好后，再设置登录 Cookie。
        stp.setTokenValue(token);
        return result;
    }

    public AppUser verifyCredentials(LoginRequest request) {
        if (request == null) {
            throw new InvalidCredentialsException();
        }

        String username = request.getUsername();
        String password = request.getPassword();
        if (username == null || !USERNAME_PATTERN.matcher(username).matches()
                || password == null || password.isBlank()
                || password.length() > 72
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new InvalidCredentialsException();
        }

        AppUser user = appUserMapper.findByUsername(username.toLowerCase(Locale.ROOT));
        if (user == null || !passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }
        if (!Integer.valueOf(0).equals(user.getStatus())) {
            throw new AccountDisabledException();
        }
        return user;
    }
}
