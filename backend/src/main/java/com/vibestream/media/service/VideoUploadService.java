package com.vibestream.media.service;

import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.UploadMapper;
import com.vibestream.user.mapper.AppUserMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.Semaphore;

@Slf4j
@Service
public class VideoUploadService {
    private static final long MAX_BYTES=100L*1024*1024;
    private final Semaphore slots=new Semaphore(3);
    private final VideoProbe probe;
    private final UploadMapper uploads;
    private final S3Client storage;
    private final String bucket;
    private final AppUserMapper users;

    public VideoUploadService(VideoProbe probe,UploadMapper uploads,S3Client storage,
                              @Value("${storage.bucket:vibestream-media}") String bucket,AppUserMapper users) {
        this.probe=probe; this.uploads=uploads; this.storage=storage; this.bucket=bucket; this.users=users;
    }
    public long upload(long owner,MultipartFile file) {
        var actor=users.findProfileById(owner);
        if(actor==null || !Integer.valueOf(0).equals(actor.getStatus()))
            throw new SubmissionException(403,"ACCOUNT_DISABLED","账号不可用");
        if(file==null || file.isEmpty()) throw new SubmissionException(422,"MEDIA_INVALID","请选择非空视频");
        if(file.getSize()>MAX_BYTES) throw new SubmissionException(413,"FILE_TOO_LARGE","视频不能超过 100 MiB");
        String name=file.getOriginalFilename();
        if(name==null) name="video.mp4";
        name=name.replace('\\','/');
        name=name.substring(name.lastIndexOf('/')+1).strip();
        if(name.isEmpty() || name.codePointCount(0,name.length())>255 || name.chars().anyMatch(Character::isISOControl))
            throw new SubmissionException(400,"INVALID_ARGUMENT","文件名无效");
        if(!slots.tryAcquire()) throw new SubmissionException(503,"BUSY","正在处理其他投稿，请稍后再试");

        Path temp=null;
        var upload=new UploadMapper.Upload(owner,bucket,"uploads/videos/"+owner+"/"+UUID.randomUUID()+".mp4",name);
        try {
            uploads.reserve(upload);
            temp=Files.createTempFile("vibestream-upload-",".mp4");
            file.transferTo(temp);
            var info=probe.inspect(temp);
            storage.putObject(b -> b.bucket(bucket).key(upload.getKey()).contentType("video/mp4"),RequestBody.fromFile(temp));
            if(uploads.ready(upload.getId(),Files.size(temp),info.durationMs(),info.width(),info.height())!=1)
                throw new SubmissionException(409,"MEDIA_EXPIRED","本次上传已过期，请重新上传");
            return upload.getId();
        } catch (IOException e) {
            abandon(upload);
            log.error("上传临时文件处理失败 fileId={}",upload.getId(),e);
            throw new SubmissionException(503,"SERVICE_UNAVAILABLE","暂时无法处理文件，请重试");
        } catch (SdkException e) {
            abandon(upload);
            log.error("视频对象写入失败 fileId={}",upload.getId(),e);
            throw new SubmissionException(503,"STORAGE_UNAVAILABLE","视频存储暂不可用，请稍后重试");
        } catch (RuntimeException e) {
            abandon(upload);
            throw e;
        } finally {
            if(temp!=null) try { Files.deleteIfExists(temp); } catch(IOException e) { log.warn("未能删除上传临时文件",e); }
            slots.release();
        }
    }
    private void abandon(UploadMapper.Upload upload) {
        if(upload.getId()==null) return;
        try { uploads.abandon(upload.getId()); }
        catch(RuntimeException e) { log.error("标记上传失败时数据库不可用，将由过期清理处理 fileId={}",upload.getId(),e); }
    }
}
