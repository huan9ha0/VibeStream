package com.vibestream.user.service;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.user.dto.MeResponse;
import com.vibestream.user.entity.AppUser;
import com.vibestream.user.exception.AccountDisabledException;
import com.vibestream.user.exception.UserNotFoundException;
import com.vibestream.media.service.MediaUrlService;
import com.vibestream.user.mapper.AppUserMapper;
import com.vibestream.user.mapper.ProfileEditMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class UserProfileService {

    private final AppUserMapper appUserMapper;
    private final ProfileEditMapper profileEdits;
    private final MediaUrlService media;

    public MeResponse getMe() {
        Long userId = StpUtil.getLoginIdAsLong();
        AppUser user = appUserMapper.findProfileById(userId);
        if (user == null) {
            throw new UserNotFoundException("用户不存在");
        }
        if (!Integer.valueOf(0).equals(user.getStatus())) {
            throw new AccountDisabledException();
        }
        // 顶栏头像需要这个地址；之前只返回昵称，前端只能显示首字。
        String avatarUrl = null;
        if (user.getAvatarFileId() != null) {
            var image = profileEdits.image(user.getAvatarFileId(), userId);
            if (image != null && image.bucket() != null && image.objectKey() != null) {
                avatarUrl = media.createReadUrl(image.bucket(), image.objectKey()).url();
            }
        }
        return new MeResponse(
                user.getId().toString(),
                user.getUsername(),
                user.getNickname(),
                user.getBio(),
                avatarUrl
        );
    }
}