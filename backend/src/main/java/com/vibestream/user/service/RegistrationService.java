package com.vibestream.user.service;

import com.vibestream.user.dto.RegisterRequest;
import com.vibestream.user.dto.RegisterResponse;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.user.entity.AppUser;
import com.vibestream.user.exception.UsernameTakenException;
import com.vibestream.user.mapper.AppUserMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

@Service
public class RegistrationService {

    private final AppUserMapper appUserMapper;
    private final PasswordEncoder passwordEncoder;

    public RegistrationService(AppUserMapper appUserMapper, PasswordEncoder passwordEncoder) {
        this.appUserMapper = appUserMapper;
        this.passwordEncoder = passwordEncoder;
    }

    public RegisterResponse register(RegisterRequest request) {
        if (request == null) {
            throw new InvalidArgumentException("注册信息不能为空");
        }

        String username = request.getUsername();
        String password = request.getPassword();
        String nickname = request.getNickname();

        if (username == null || username.isEmpty()) {
            throw new InvalidArgumentException("账号不能为空");
        }
        if (!username.matches("[a-zA-Z0-9_]{4,32}")) {
            throw new InvalidArgumentException("账号须为4至32位字母、数字或下划线");
        }
        if (password == null || password.isEmpty()) {
            throw new InvalidArgumentException("密码不能为空");
        }
        if (password.isBlank()) {
            throw new InvalidArgumentException("密码不能全为空白");
        }
        if (password.length() > 72) {
            throw new InvalidArgumentException("密码UTF-8编码不能超过72字节");
        }
        if (password.codePointCount(0, password.length()) < 8) {
            throw new InvalidArgumentException("密码至少需要8个字符");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new InvalidArgumentException("密码UTF-8编码不能超过72字节");
        }
        if (nickname == null || nickname.isEmpty()) {
            throw new InvalidArgumentException("昵称不能为空");
        }

        String normalizedNickname = nickname.strip();
        int nicknameLength = normalizedNickname.codePointCount(0, normalizedNickname.length());
        if (nicknameLength < 1 || nicknameLength > 20) {
            throw new InvalidArgumentException("昵称长度须为1至20个字符");
        }

        AppUser user = new AppUser();
        user.setUsername(username.toLowerCase(Locale.ROOT));
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setNickname(normalizedNickname);
        user.setBio("");
        user.setStatus(0);

        int inserted;
        try {
            inserted = appUserMapper.insert(user);
        } catch (DuplicateKeyException exception) {
            throw new UsernameTakenException(exception);
        }

        if (inserted != 1 || user.getId() == null) {
            throw new IllegalStateException("创建账号失败");
        }
        return new RegisterResponse(user.getId().toString());
    }
}