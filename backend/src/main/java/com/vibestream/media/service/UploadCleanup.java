package com.vibestream.media.service;

import com.vibestream.media.mapper.UploadMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Component
@RequiredArgsConstructor
public class UploadCleanup {
    @org.springframework.beans.factory.annotation.Value("${vibestream.jobs.media-enabled:true}")
    private boolean mediaJobsEnabled = true;
    private final UploadMapper uploads;
    private final S3Client storage;
    private final AtomicBoolean running=new AtomicBoolean();
    @Scheduled(fixedDelay=60000,initialDelay=60000)
    public void tick() {
        if (!mediaJobsEnabled) return;
        if(!running.compareAndSet(false,true)) return;
        Thread.startVirtualThread(()->{
            try {
                uploads.expire();
                for(var file:uploads.due()) {
                    try {
                        storage.deleteObject(b->b.bucket(file.bucket()).key(file.objectKey()));
                        uploads.cleaned(file.id());
                    } catch(RuntimeException e) {
                        log.warn("清理媒体对象失败 fileId={}",file.id(),e);
                        uploads.defer(file.id());
                    }
                }
            } catch(RuntimeException e) { log.error("扫描过期媒体上传失败",e); }
            finally { running.set(false); }
        });
    }
}
