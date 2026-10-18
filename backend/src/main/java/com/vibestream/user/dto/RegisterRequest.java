package com.vibestream.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RegisterRequest {

    @NotBlank(message = "账号不能为空")
    @Pattern(regexp = "[a-zA-Z0-9_]{4,32}", message = "账号须为4至32位字母、数字或下划线")
    private String username;

    @NotBlank(message = "密码不能为空")
    // 后续由业务层校验 Unicode 码点数及 BCrypt 支持的 UTF-8 字节长度。
    private String password;

    @NotBlank(message = "昵称不能为空")
    // 后续由业务层按 trim 后的 Unicode 码点数校验 1 至 20 位。
    private String nickname;
}