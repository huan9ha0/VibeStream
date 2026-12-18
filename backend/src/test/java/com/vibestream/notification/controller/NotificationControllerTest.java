package com.vibestream.notification.controller;

import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.exception.GlobalExceptionHandler;
import com.vibestream.common.exception.SecurityExceptionHandler;
import com.vibestream.common.interceptor.SecurityInterceptor;
import com.vibestream.common.security.AnonymousCsrfService;
import com.vibestream.common.security.RequestOriginVerifier;
import com.vibestream.common.security.SessionCsrfService;
import com.vibestream.notification.service.NotificationListService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class NotificationControllerTest {
    private final NotificationListService lists = mock(NotificationListService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new NotificationController(lists))
            .addInterceptors(new SecurityInterceptor(mock(AnonymousCsrfService.class),
                    mock(SessionCsrfService.class), new RequestOriginVerifier("http://localhost:8080")))
            .setControllerAdvice(new SecurityExceptionHandler(), new GlobalExceptionHandler())
            .build();

    @Test
    void snapshotRequiresAnAuthenticatedSession() throws Exception {
        try (var auth = mockStatic(StpUtil.class)) {
            auth.when(StpUtil::checkLogin).thenThrow(new NotLoginException(
                    "not logged in", "login", NotLoginException.NOT_TOKEN));

            mvc.perform(get("/api/v1/notifications/position"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("LOGIN_REQUIRED"));

            auth.verify(StpUtil::checkLogin);
            auth.verify(StpUtil::getLoginIdAsLong, never());
            verifyNoInteractions(lists);
        }
    }

    @Test
    void snapshotUsesTheAuthenticatedOwnerWithoutMarkingAnythingRead() throws Exception {
        when(lists.position(42)).thenReturn(new NotificationListService.Position("42", "12", "9"));
        try (var auth = mockStatic(StpUtil.class)) {
            auth.when(StpUtil::getLoginIdAsLong).thenReturn(42L);
            mvc.perform(get("/api/v1/notifications/position").param("userId", "99"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.userId").value("42"))
                    .andExpect(jsonPath("$.data.lastSeq").value("12"))
                    .andExpect(jsonPath("$.data.readSeq").value("9"));
            auth.verify(StpUtil::checkLogin);
            verify(lists).position(42);
            verifyNoMoreInteractions(lists);
        }
    }
}
