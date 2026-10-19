package com.vibestream.user.service;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.user.dto.LoginRequest;
import com.vibestream.user.entity.AppUser;
import com.vibestream.user.exception.AccountDisabledException;
import com.vibestream.user.exception.InvalidCredentialsException;
import com.vibestream.user.mapper.AppUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class LoginService {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("[a-zA-Z0-9_]{4,32}");

    private final AppUserMapper appUserMapper;
    private final PasswordEncoder passwordEncoder;

    public AppUser login(LoginRequest request) {
        AppUser user = verifyCredentials(request);
        StpUtil.login(user.getId());
        return user;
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
