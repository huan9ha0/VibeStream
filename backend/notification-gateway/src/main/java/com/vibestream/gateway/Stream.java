package com.vibestream.gateway;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;

import java.nio.charset.StandardCharsets;

// Redis 回调与快照可能并发。每条连接最多挂一个待执行任务、一份状态和一个临时弹窗。
final class Stream {
    private final Channel channel;
    private long last, read, pendingSeq;
    private String pending;
    private boolean initialized, scheduled;
    private Boolean sentBadge;

    Stream(Channel channel) {
        this.channel = channel;
    }

    // Called on the channel EventLoop after authentication and snapshot lookup.
    synchronized void initialize(long latest, long opened) {
        var response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
        response.headers().set("Content-Type", "text/event-stream;charset=UTF-8")
                .set("Cache-Control", "no-store").set("X-Accel-Buffering", "no")
                .set("Transfer-Encoding", "chunked");
        channel.write(response);
        pendingSeq = Math.max(last, latest);
        initialized = true;
        merge(latest, opened, null);
    }

    synchronized void merge(long latest, long opened, String message) {
        last = Math.max(last, latest);
        read = Math.max(read, opened);
        if (initialized && message != null && latest > read && latest > pendingSeq) {
            pending = message;
            pendingSeq = latest;
        }
        if (pendingSeq <= read) pending = null;
        if (initialized && !scheduled && channel.isActive() && channel.isWritable()) {
            scheduled = true;
            channel.eventLoop().execute(this::drain);
        }
    }

    void writable() {
        merge(0, 0, null);
    }

    private void drain() {
        String message;
        long seq;
        boolean badge;
        synchronized (this) {
            scheduled = false;
            if (!channel.isActive() || !channel.isWritable()) return;
            message = pending;
            pending = null;
            seq = pendingSeq;
            badge = last > read;
        }
        StringBuilder frame = new StringBuilder();
        if (message != null) {
            frame.append("event:notification\ndata:{\"seq\":\"").append(seq)
                    .append("\",\"message\":\"").append(JsonStringEncoder.getInstance().quoteAsString(message))
                    .append("\"}\n\n");
        }
        if (sentBadge == null || sentBadge != badge) {
            frame.append("event:badge\ndata:{\"hasUnread\":").append(badge).append("}\n\n");
            sentBadge = badge;
        }
        if (!frame.isEmpty()) send(frame.toString());
    }

    void heartbeat() {
        if (initialized && channel.isWritable()) send(":heartbeat\n\n");
    }

    private void send(String data) {
        channel.writeAndFlush(new DefaultHttpContent(Unpooled.copiedBuffer(data, StandardCharsets.UTF_8)))
                .addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
    }
}
