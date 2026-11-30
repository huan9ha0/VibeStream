package com.vibestream.user.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.vibestream.common.exception.InvalidArgumentException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RegisterRequest {

    @NotBlank(message = "账号不能为空")
    @Pattern(regexp = "[a-zA-Z0-9_]{4,32}", message = "账号须为4至32位字母、数字或下划线")
    @JsonDeserialize(using = StrictStringDeserializer.class)
    private String username;

    @NotBlank(message = "密码不能为空")
    // 业务层校验 Unicode 码点数及 BCrypt 支持的 UTF-8 字节长度。
    @JsonDeserialize(using = StrictStringDeserializer.class)
    private String password;

    @NotBlank(message = "昵称不能为空")
    // 业务层按 strip 后的 Unicode 码点数校验 1 至 20 位。
    @JsonDeserialize(using = StrictStringDeserializer.class)
    private String nickname;

    // 保持原接口行为：拒绝请求类之外的字段。
    @JsonAnySetter
    public void rejectUnknownField(String name, Object value) {
        throw new InvalidArgumentException("请求包含不支持的字段");
    }
}
