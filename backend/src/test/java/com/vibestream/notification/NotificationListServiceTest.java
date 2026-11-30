package com.vibestream.notification;

import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.notification.mapper.NotificationMapper;
import com.vibestream.notification.service.NotificationListService;
import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NotificationListServiceTest {
    private final NotificationMapper mapper = mock(NotificationMapper.class);
    private final NotificationListService service = new NotificationListService(mapper, mock(org.springframework.context.ApplicationEventPublisher.class));

    @Test void openingMarksEntireCutoffAndNextPageKeepsOldBoundary() {
        when(mapper.lockLastSeq(7)).thenReturn(25L);
        when(mapper.list(7, 25)).thenReturn(IntStream.range(0, 21)
                .mapToObj(i -> row(25 - i)).toList());
        var first = service.open(7);
        verify(mapper).markOpened(7, 25);
        assertEquals(20, first.items().size());
        assertTrue(first.hasMore());
        assertEquals("6", first.items().getLast().seq());

        clearInvocations(mapper);
        when(mapper.readSeq(7)).thenReturn(30L); // 另一个标签页已经打开了更新的列表
        when(mapper.list(7, 5)).thenReturn(List.of(row(5)));
        var next = service.next(7, first.nextCursor());
        assertEquals("5", next.items().getFirst().seq());
        assertNull(next.nextCursor());
        assertFalse(next.hasMore());
        verify(mapper, never()).markOpened(anyLong(), anyLong());
    }

    @Test void rejectsForeignOrFutureCutoff() {
        when(mapper.readSeq(7)).thenReturn(25L);
        assertThrows(InvalidArgumentException.class, () -> service.next(7, "8:25:6"));
        assertThrows(InvalidArgumentException.class, () -> service.next(7, "7:26:6"));
        verify(mapper, never()).list(anyLong(), anyLong());
    }

    private NotificationMapper.ItemRow row(long seq) {
        return new NotificationMapper.ItemRow(seq, "VIDEO_PUBLISHED", 3L, 4L, null,
                LocalDateTime.of(2026, 11, 11, 0, 0));
    }
}
