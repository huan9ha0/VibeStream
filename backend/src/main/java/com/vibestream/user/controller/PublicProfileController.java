package com.vibestream.user.controller;

import com.vibestream.common.ApiResponse;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.media.service.MediaUrlService;
import com.vibestream.user.exception.UserNotFoundException;
import com.vibestream.user.mapper.PublicProfileMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class PublicProfileController {
    private final PublicProfileMapper profiles;
    private final MediaUrlService media;
    public record Profile(String nickname,String avatarUrl,String bio,long workCount,long followingCount,long followerCount) {}

    @GetMapping("/api/v1/users/{userId}")
    public ResponseEntity<ApiResponse<Profile>> profile(@PathVariable long userId,HttpServletRequest request) {
        if(userId<=0) throw new InvalidArgumentException("用户编号无效");
        var row=profiles.profile(userId);
        if(row==null) throw new UserNotFoundException("用户不存在或主页不可见");
        String avatar=row.bucket()==null ? null : media.createReadUrl(row.bucket(),row.objectKey()).url();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ApiResponse<>("OK","成功",
                new Profile(row.nickname(),avatar,row.bio(),row.workCount(),row.followingCount(),row.followerCount()),(String)request.getAttribute("requestId")));
    }
}
