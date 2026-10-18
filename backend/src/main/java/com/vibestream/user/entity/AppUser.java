package com.vibestream.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@TableName("app_user")
@Getter
@Setter
public class AppUser {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;
    private String passwordHash;
    private String nickname;
    private String bio;
    private Long avatarFileId;
    private Integer status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}