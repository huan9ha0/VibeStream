package com.vibestream.gateway;

import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.HttpContent;
import io.netty.util.ReferenceCountUtil;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StreamTest {
    @Test
    void initializeSendsBadgeFromPersistedPosition() {
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            Stream stream = new Stream(channel);
            stream.initialize(8, 5);

            List<String> frames = drain(channel);
            assertTrue(frames.stream().anyMatch(frame -> frame.contains("event:badge")
                    && frame.contains("\"hasUnread\":true")));
            assertFalse(frames.stream().anyMatch(frame -> frame.contains("event:notification")));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void outOfOrderMergeDoesNotMovePositionBackOrRedeliverOldNotification() {
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            Stream stream = new Stream(channel);
            stream.initialize(10, 10);
            drain(channel);

            stream.merge(11, 10, "new notice");
            stream.merge(9, 1, "old notice");

            List<String> frames = drain(channel);
            assertTrue(frames.stream().anyMatch(frame -> frame.contains("event:notification")
                    && frame.contains("\"seq\":\"11\"") && frame.contains("new notice")));
            assertFalse(frames.stream().anyMatch(frame -> frame.contains("\"seq\":\"9\"")
                    || frame.contains("old notice")));
            assertFalse(frames.stream().anyMatch(frame -> frame.contains("\"hasUnread\":false")));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void mergeBeforeInitializeOnlyAffectsInitialBadge() {
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            Stream stream = new Stream(channel);
            stream.merge(6, 2, "do not replay as popup");
            stream.initialize(3, 3);

            List<String> frames = drain(channel);
            assertTrue(frames.stream().anyMatch(frame -> frame.contains("event:badge")
                    && frame.contains("\"hasUnread\":true")));
            assertFalse(frames.stream().anyMatch(frame -> frame.contains("event:notification")
                    || frame.contains("do not replay as popup")));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void heartbeatWritesAnSseComment() {
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            Stream stream = new Stream(channel);
            stream.initialize(0, 0);
            drain(channel);
            stream.heartbeat();

            List<String> frames = drain(channel);
            assertTrue(frames.stream().anyMatch(frame -> frame.startsWith(":")
                    || frame.toLowerCase().contains("heartbeat")));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void slowClientCoalescesChangesWhileOtherClientContinues() {
        var slow = new EmbeddedChannel();
        var fast = new EmbeddedChannel();
        try {
            var blocked = new Stream(slow);
            var healthy = new Stream(fast);
            blocked.initialize(0, 0);
            healthy.initialize(0, 0);
            drain(slow);
            drain(fast);
            var buffer = slow.unsafe().outboundBuffer();
            buffer.setUserDefinedWritability(1, false);
            for (int i = 1; i <= 10000; i++) blocked.merge(i, 0, "update-" + i);
            blocked.heartbeat();
            assertTrue(drain(slow).isEmpty());
            healthy.merge(1, 0, "immediate");
            assertTrue(drain(fast).getFirst().contains("immediate"));
            buffer.setUserDefinedWritability(1, true);
            blocked.writable();
            var frames = drain(slow);
            org.junit.jupiter.api.Assertions.assertEquals(1, frames.size());
            assertTrue(frames.getFirst().contains("update-10000"));
            assertTrue(frames.getFirst().contains("\"hasUnread\":true"));
        } finally {
            slow.finishAndReleaseAll();
            fast.finishAndReleaseAll();
        }
    }

    private static List<String> drain(EmbeddedChannel channel) {
        channel.runPendingTasks();
        List<String> frames = new ArrayList<>();
        Object outbound;
        while ((outbound = channel.readOutbound()) != null) {
            try {
                if (outbound instanceof HttpContent content) {
                    ByteBuf bytes = content.content();
                    frames.add(bytes.toString(StandardCharsets.UTF_8));
                }
            } finally {
                ReferenceCountUtil.release(outbound);
            }
        }
        return frames;
    }
}
