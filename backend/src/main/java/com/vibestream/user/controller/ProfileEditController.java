package com.vibestream.user.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.ApiResponse;
import com.vibestream.user.service.ProfileEditService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequiredArgsConstructor
public class ProfileEditController {
    private final ProfileEditService profiles;

    @PatchMapping(value = "/api/v1/me", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<ProfileEditService.Result>> edit(
            @RequestParam(required = false) String nickname, @RequestParam(required = false) String bio,
            @RequestParam(required = false) MultipartFile avatar, @RequestParam(defaultValue = "false") boolean resetAvatar,
            HttpServletRequest request) {
        var result = profiles.edit(StpUtil.getLoginIdAsLong(), nickname, bio, avatar, resetAvatar);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                new ApiResponse<>("OK", "保存成功", result, (String) request.getAttribute("requestId")));
    }
}
