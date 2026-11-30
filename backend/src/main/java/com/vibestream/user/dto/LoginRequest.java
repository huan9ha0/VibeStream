package com.vibestream.user.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.vibestream.common.exception.InvalidArgumentException;
import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class LoginRequest {

    @NotBlank(message = "账号不能为空")
    @JsonDeserialize(using = StrictStringDeserializer.class)
    private String username;

    @NotBlank(message = "密码不能为空")
    @JsonDeserialize(using = StrictStringDeserializer.class)
    private String password;

    // 保持原接口行为：拒绝请求类之外的字段。
    @JsonAnySetter
    public void rejectUnknownField(String name, Object value) {
        throw new InvalidArgumentException("请求包含不支持的字段");
    }
}
