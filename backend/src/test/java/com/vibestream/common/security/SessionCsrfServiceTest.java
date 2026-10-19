package com.vibestream.common.security;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.exception.CsrfInvalidException;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionCsrfServiceTest {

    private static final String TOKEN = "A".repeat(43);
    private final SessionCsrfService service = new SessionCsrfService();

    @Test
    void verifiesCurrentTokenWithoutLoginCheckOrSessionMutation() {
        StpLogic logic = mock(StpLogic.class);
        SaSession session = mock(SaSession.class);
        when(logic.getTokenSession(false)).thenReturn(session);
        when(session.get("csrfToken")).thenReturn(TOKEN);
        try (MockedStatic<StpUtil> stp = org.mockito.Mockito.mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getStpLogic).thenReturn(logic);
            service.verify(TOKEN);
            stp.verify(StpUtil::checkLogin, never());
        }
        verify(logic).getTokenSession(false);
        verify(session).get("csrfToken");
        verify(session, never()).set("csrfToken", TOKEN);
    }

    @Test
    void rejectsWrongTokenAndMissingSessionWithoutCreatingOne() {
        StpLogic logic = mock(StpLogic.class);
        SaSession session = mock(SaSession.class);
        when(logic.getTokenSession(false)).thenReturn(session).thenReturn(null);
        when(session.get("csrfToken")).thenReturn(TOKEN);
        try (MockedStatic<StpUtil> stp = org.mockito.Mockito.mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getStpLogic).thenReturn(logic);
            assertThrows(CsrfInvalidException.class, () -> service.verify("B".repeat(43)));
            assertThrows(CsrfInvalidException.class, () -> service.verify(TOKEN));
        }
        verify(logic, org.mockito.Mockito.times(2)).getTokenSession(false);
        verify(session, never()).set("csrfToken", TOKEN);
    }

    @Test
    void currentTokenRequiresLoginAndReturnsExistingValue() {
        StpLogic logic = mock(StpLogic.class);
        SaSession session = mock(SaSession.class);
        when(logic.getTokenSession(false)).thenReturn(session);
        when(session.get("csrfToken")).thenReturn(TOKEN);
        try (MockedStatic<StpUtil> stp = org.mockito.Mockito.mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getStpLogic).thenReturn(logic);
            assertEquals(TOKEN, service.currentToken());
            stp.verify(StpUtil::checkLogin);
        }
        verify(logic).getTokenSession(false);
        verify(session, never()).set("csrfToken", TOKEN);
    }
}