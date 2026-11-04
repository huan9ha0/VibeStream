package com.vibestream.user.service;

import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.media.service.AvatarUploadService;
import com.vibestream.media.service.MediaUrlService;
import com.vibestream.user.exception.AccountDisabledException;
import com.vibestream.user.exception.UserNotFoundException;
import com.vibestream.user.mapper.ProfileEditMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
public class ProfileEditService {
    public record Result(String nickname, String bio, String avatarUrl) {}

    private final ProfileEditMapper profiles;
    private final AvatarUploadService uploads;
    private final MediaUrlService media;
    private final TransactionTemplate transactions;

    public Result edit(long userId, String nickname, String bio, MultipartFile avatar, boolean resetAvatar) {
        if (avatar != null && resetAvatar) throw new InvalidArgumentException("更换头像和恢复默认头像只能选一项");
        if (nickname == null && bio == null && avatar == null && !resetAvatar)
            throw new InvalidArgumentException("请至少修改一项资料");
        String name = validate(nickname, 1, 20, "昵称需要 1 至 20 个字");
        String introduction = validate(bio, 0, 100, "简介最多 100 个字");
        Long uploaded = avatar == null ? null : uploads.upload(userId, avatar);
        return transactions.execute(status -> {
            var account = profiles.lockAccount(userId);
            if (account == null) throw new UserNotFoundException("用户不存在");
            if (account.status() != 0) throw new AccountDisabledException();
            Long currentAvatar = resetAvatar ? null : account.avatarFileId();
            if (uploaded != null) {
                if (profiles.attach(uploaded, userId) != 1) throw new InvalidArgumentException("头像已过期，请重新选择");
                currentAvatar = uploaded;
            }
            String currentName = name == null ? account.nickname() : name;
            String currentBio = introduction == null ? account.bio() : introduction;
            profiles.save(userId, currentName, currentBio, currentAvatar);
            if ((resetAvatar || uploaded != null) && account.avatarFileId() != null)
                profiles.retire(account.avatarFileId(), userId);
            var image = currentAvatar == null ? null : profiles.image(currentAvatar, userId);
            String url = image == null ? null : media.createReadUrl(image.bucket(), image.objectKey()).url();
            return new Result(currentName, currentBio, url);
        });
    }

    private static String validate(String value, int min, int max, String message) {
        if (value == null) return null;
        String text = value.strip();
        int length = text.codePointCount(0, text.length());
        if (length < min || length > max) throw new InvalidArgumentException(message);
        return text;
    }
}
