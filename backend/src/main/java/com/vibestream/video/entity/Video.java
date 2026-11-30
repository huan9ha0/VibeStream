package com.vibestream.video.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@TableName("video")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Video {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long authorId;
    private Long videoFileId;
    private Long coverFileId;
    private String caption;

    // 0：已发布，1：已删除
    private Integer status;

    private Long likeCount;
    private Long favoriteCount;
    private Long commentCount;

    private LocalDateTime publishedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime deletedAt;
}