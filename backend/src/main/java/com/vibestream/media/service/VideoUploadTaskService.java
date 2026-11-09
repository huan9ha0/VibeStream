package com.vibestream.media.service;

import com.vibestream.media.dto.CreateUploadTaskRequest;
import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.VideoUploadTaskMapper;
import com.vibestream.user.mapper.AppUserMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.UUID;

@Service
public class VideoUploadTaskService {
    private static final long MAX_BYTES = 100L * 1024 * 1024;
    private final VideoUploadTaskMapper tasks;
    private final AppUserMapper users;
    private final String bucket;

    public VideoUploadTaskService(VideoUploadTaskMapper tasks, AppUserMapper users,
                                  @Value("${storage.bucket:vibestream-media}") String bucket) {
        this.tasks = tasks;
        this.users = users;
        this.bucket = bucket;
    }

    // 内部结果，供 Controller 区分首次创建 201 和重复请求 200。
    public record Creation(VideoUploadTaskMapper.Task task, boolean created) {}

    // 不包在长事务中：单条 INSERT 原子提交，冲突后重新查询已提交的任务。
    public Creation create(long userId, CreateUploadTaskRequest request) {
        validate(request);
        var actor = users.findProfileById(userId);
        if (actor == null || !Integer.valueOf(0).equals(actor.getStatus())) {
            throw new SubmissionException(403, "ACCOUNT_DISABLED", "账号不可用");
        }
        String requestId = request.requestId().toString();
        var existing = tasks.findByRequest(userId, requestId);
        if (existing != null) return reuse(existing, request);

        var task = new VideoUploadTaskMapper.Task();
        task.setUserId(userId);
        task.setRequestId(requestId);
        task.setFileName(request.fileName());
        task.setExpectedSize(request.sizeBytes());
        task.setBucket(bucket);
        task.setObjectKey("uploads/tasks/" + userId + "/" + UUID.randomUUID() + ".mp4");
        try {
            if (tasks.insert(task) != 1) throw new IllegalStateException("上传任务未写入");
        } catch (DuplicateKeyException exception) {
            existing = tasks.findByRequest(userId, requestId);
            // 只有相同请求的唯一键冲突才能复用，不能吞掉其他唯一键冲突。
            if (existing == null) throw exception;
            return reuse(existing, request);
        }
        var saved = tasks.findByRequest(userId, requestId);
        if (saved == null) throw new IllegalStateException("新建上传任务无法读取");
        return new Creation(saved, true);
    }

    private Creation reuse(VideoUploadTaskMapper.Task task, CreateUploadTaskRequest request) {
        if (!request.fileName().equals(task.getFileName())
                || !request.sizeBytes().equals(task.getExpectedSize())) {
            throw new SubmissionException(409, "UPLOAD_REQUEST_CONFLICT", "相同请求编号不能用于不同文件");
        }
        if ("CANCELLED".equals(task.getStatus())) {
            throw new SubmissionException(409, "UPLOAD_TASK_CANCELLED", "上传任务已取消，请重新创建");
        }
        if ("EXPIRED".equals(task.getStatus())
                || (task.getExpiresAt() != null
                && !task.getExpiresAt().isAfter(LocalDateTime.now(ZoneOffset.UTC)))) {
            throw new SubmissionException(410, "UPLOAD_TASK_EXPIRED", "上传任务已过期，请重新创建");
        }
        // 仅返回原任务，不重置状态、尝试次数或过期时间。
        return new Creation(task, false);
    }

    private void validate(CreateUploadTaskRequest request) {
        if (request == null || request.requestId() == null) {
            throw new SubmissionException(400, "INVALID_ARGUMENT", "请求编号不能为空");
        }
        String name = request.fileName();
        if (name == null || name.isBlank() || name.length() > 255
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.chars().anyMatch(Character::isISOControl)) {
            throw new SubmissionException(400, "INVALID_ARGUMENT", "文件名无效");
        }
        if (!name.toLowerCase(Locale.ROOT).endsWith(".mp4")) {
            throw new SubmissionException(422, "MEDIA_INVALID", "当前只支持 MP4 视频");
        }
        if (request.sizeBytes() == null || request.sizeBytes() <= 0) {
            throw new SubmissionException(400, "INVALID_ARGUMENT", "文件大小必须大于0");
        }
        if (request.sizeBytes() > MAX_BYTES) {
            throw new SubmissionException(413, "FILE_TOO_LARGE", "视频不能超过 100 MiB");
        }
    }
}
