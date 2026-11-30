package com.vibestream.media;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.interceptor.SecurityInterceptor;
import com.vibestream.common.security.*;
import com.vibestream.media.controller.VideoUploadTaskController;
import com.vibestream.media.dto.UploadCredentials;
import com.vibestream.media.mapper.VideoUploadTaskMapper;
import com.vibestream.media.service.VideoUploadTaskService;
import com.vibestream.user.mapper.AppUserMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.time.Instant;
import java.util.Map;

import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class VideoUploadTaskControllerTest {
    private static final String BODY = """
        {"requestId":"550e8400-e29b-41d4-a716-446655440000","fileName":"test.mp4","sizeBytes":123}
        """;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void createReturnsMinimalCredentialsAndChecksSecurity(boolean created) throws Exception {
        var service = spy(new VideoUploadTaskService(mock(VideoUploadTaskMapper.class),
                mock(AppUserMapper.class), "private-bucket", mock(S3Presigner.class), mock(software.amazon.awssdk.services.s3.S3Client.class)));
        var task = new VideoUploadTaskMapper.Task();
        task.setId(42L);
        task.setStatus("UPLOADING");
        task.setBucket("private-bucket");
        var upload = new UploadCredentials("http://localhost:9000/signed", Instant.parse("2026-11-09T00:00:00Z"),
                Map.of("Content-Type", "video/mp4"));
        doReturn(new VideoUploadTaskService.Creation(task, created, upload)).when(service).create(eq(7L), any());
        var csrf = mock(SessionCsrfService.class);
        var origins = mock(RequestOriginVerifier.class);
        var interceptor = new SecurityInterceptor(mock(AnonymousCsrfService.class), csrf, origins);
        var mvc = MockMvcBuilders.standaloneSetup(new VideoUploadTaskController(service, mock(com.vibestream.media.service.UploadTaskEventService.class)))
                .addInterceptors(interceptor).build();
        try (var login = mockStatic(StpUtil.class)) {
            login.when(StpUtil::getLoginIdAsLong).thenReturn(7L);
            mvc.perform(post("/api/v1/media/upload-tasks").contentType("application/json")
                    .header("X-CSRF-Token", "csrf").content(BODY))
                    .andExpect(status().is(created ? 201 : 200))
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.data.taskId").value("42"))
                    .andExpect(jsonPath("$.data.upload.headers.Content-Type").value("video/mp4"))
                    .andExpect(jsonPath("$.data.bucket").doesNotExist())
                    .andExpect(jsonPath("$.data.videoFileId").doesNotExist())
                    .andExpect(jsonPath("$.data.error").doesNotExist());
            login.verify(StpUtil::checkLogin);
            verify(csrf).verify("csrf");
            verify(origins).verify(any());
        }
    }

    @Test
    void invalidBodyDoesNotCreateTask() throws Exception {
        var service = mock(VideoUploadTaskService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new VideoUploadTaskController(service, mock(com.vibestream.media.service.UploadTaskEventService.class))).build();
        mvc.perform(post("/api/v1/media/upload-tasks").contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
        verifyNoInteractions(service);
    }
}
