package com.vibestream.video.service;

import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.UploadMapper;
import com.vibestream.user.mapper.AppUserMapper;
import com.vibestream.video.mapper.VideoPublishMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class VideoPublishService {
    private final UploadMapper uploads;
    private final VideoPublishMapper videos;
    private final AppUserMapper users;

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public boolean publish(long owner,long fileId,String rawCaption) {
        String caption=rawCaption.strip();
        int length=caption.codePointCount(0,caption.length());
        if(length<1 || length>300) throw new InvalidArgumentException("文案须为 1 至 300 个字符");
        var actor=users.findProfileById(owner);
        if(actor==null || !Integer.valueOf(0).equals(actor.getStatus()))
            throw new SubmissionException(403,"ACCOUNT_DISABLED","账号不可用");
        var file=uploads.lockForPublish(fileId,owner);
        if(file==null) throw new SubmissionException(404,"MEDIA_NOT_FOUND","上传文件不存在");
        var existing=videos.existing(fileId,owner);
        if(existing!=null) {
            if(existing.status()==0 && caption.equals(existing.caption())) return false;
            throw new SubmissionException(409,"MEDIA_ALREADY_PUBLISHED","此文件已经发布过");
        }
        if(file.status()>=3 || !file.fresh()) throw new SubmissionException(409,"MEDIA_EXPIRED","文件已过期，请重新上传");
        if(file.status()!=1) throw new SubmissionException(409,"MEDIA_NOT_READY","文件尚未准备好");
        if(uploads.associate(fileId)!=1) throw new SubmissionException(409,"MEDIA_EXPIRED","文件已过期，请重新上传");
        if(videos.publish(fileId,owner,caption)!=1) throw new IllegalStateException("作品未写入");
        videos.enqueueEconomy(fileId);
        return true;
    }
}
