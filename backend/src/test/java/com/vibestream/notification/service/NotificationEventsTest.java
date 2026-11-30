package com.vibestream.notification.service;

import com.vibestream.notification.mapper.NotificationMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class NotificationEventsTest {
    @RestController
    static class Endpoint {
        final NotificationEvents events;
        Endpoint(NotificationEvents events) { this.events = events; }
        @GetMapping(value="/events/{owner}", produces=MediaType.TEXT_EVENT_STREAM_VALUE)
        SseEmitter open(@PathVariable long owner) { return events.subscribe(owner); }
    }

    @Test void twoTabsReceiveLiveResultsAndLateReadCannotClearNewBadge() throws Exception {
        var mapper = mock(NotificationMapper.class);
        when(mapper.position(7)).thenReturn(new NotificationMapper.Position(10, 10));
        var events = new NotificationEvents(mapper);
        var mvc = MockMvcBuilders.standaloneSetup(new Endpoint(events)).build();
        try {
            var first = mvc.perform(get("/events/7")).andReturn();
            var second = mvc.perform(get("/events/7")).andReturn();
            var other = mvc.perform(get("/events/8")).andReturn();
            for (var result : new MvcResult[]{first, second, other}) await(result, "false");
            events.afterCommit(new NotificationEvents.Change(7,12,false,"newer"));
            events.afterCommit(new NotificationEvents.Change(7,11,true,null));
            events.afterCommit(new NotificationEvents.Change(7,11,false,"earlier"));
            for (var result : new MvcResult[]{first, second}) {
                String body = await(result, "earlier");
                assertTrue(body.contains("newer"));
                assertTrue(body.contains("true"));
                assertEquals(body.indexOf("false"), body.lastIndexOf("false"));
            }
            assertFalse(other.getResponse().getContentAsString().contains("newer"));
            events.afterCommit(new NotificationEvents.Change(7,12,true,null));
            events.afterCommit(new NotificationEvents.Change(7,13,false,"marker"));
            String body = await(first, "marker");
            assertTrue(body.lastIndexOf("false") > body.indexOf("earlier"));
            verify(mapper, times(2)).position(7);
        } finally { events.shutdown(); }
    }

    private String await(MvcResult result, String text) throws Exception {
        long deadline = System.nanoTime() + 3_000_000_000L;
        do {
            String body = result.getResponse().getContentAsString();
            if (body.contains(text)) return body;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("缺少 SSE 内容 " + text);
    }
}
