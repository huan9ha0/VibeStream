package com.vibestream.media.service;

import com.vibestream.media.dto.UploadTaskEvent;
import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.VideoUploadTaskMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UploadTaskEventServiceTest {
    private final VideoUploadTaskMapper tasks = mock(VideoUploadTaskMapper.class);
    private final UploadTaskEventService events = new UploadTaskEventService(tasks, mock(VideoUploadTaskService.class));

    @Test void oldCallbackCannotRemoveReplacement() {
        var old = events.register(1);
        var current = events.register(1);
        events.remove(old);
        assertTrue(old.closed.get());
        assertEquals(1, events.snapshot().size());
        assertSame(current, events.snapshot().getFirst());
    }

    @Test void stateNeverMovesBackwardAndTerminalRemovesConnection() {
        var connection = events.register(1);
        events.publish(1, 4, new UploadTaskEvent("PROCESSING", null, null));
        events.publish(1, 3, new UploadTaskEvent("QUEUED", null, null));
        assertEquals(4, connection.lastVersion);
        events.publish(1, 5, new UploadTaskEvent("READY", "9", null));
        assertEquals(5, connection.lastVersion);
        assertTrue(events.snapshot().isEmpty());
    }

    @Test void foreignTaskCannotReplaceConnection() {
        var existing = events.register(1);
        assertThrows(SubmissionException.class, () -> events.subscribe(99, 1));
        assertSame(existing, events.snapshot().getFirst());
        assertFalse(existing.closed.get());
    }

    @Test void capacityAllowsReplacementButNotNewTask() {
        for (long id = 1; id <= 200; id++) events.register(id);
        events.register(1);
        assertEquals(200, events.snapshot().size());
        assertThrows(SubmissionException.class, () -> events.register(201));
        events.shutdown();
        assertTrue(events.snapshot().isEmpty());
    }
}
