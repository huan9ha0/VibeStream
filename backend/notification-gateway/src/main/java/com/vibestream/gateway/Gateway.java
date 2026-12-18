package com.vibestream.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.*;
import io.netty.handler.timeout.WriteTimeoutHandler;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.IntSupplier;

public final class Gateway {
    static final String PATH = "/api/v1/notifications/events";
    static final String TOPIC = "vibestream:notification:v1";
    private final ConcurrentMap<Long, Set<Stream>> clients = new ConcurrentHashMap<>();
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final ThreadPoolExecutor lookups = new ThreadPoolExecutor(8, 8, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), Thread.ofPlatform().daemon().name("session-check-", 0).factory());
    private final URI position;
    private final Semaphore slots;
    private final IntSupplier refreshSeconds;

    Gateway(URI backend, int limit) {
        this(backend, limit, () -> ThreadLocalRandom.current().nextInt(45, 61));
    }

    Gateway(URI backend, int limit, IntSupplier refreshSeconds) {
        this.refreshSeconds = refreshSeconds;
        position = backend.resolve("/api/v1/notifications/position");
        slots = new Semaphore(limit);
    }

    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        var gateway = new Gateway(URI.create(env.getOrDefault("BACKEND_URL", "http://backend:8080")),
                Integer.parseInt(env.getOrDefault("MAX_CONNECTIONS", "200")));
        var redis = RedisClient.create(RedisURI.Builder.redis(env.getOrDefault("REDIS_HOST", "redis"))
                .withPassword(env.get("REDIS_PASSWORD").toCharArray()).build());
        var boss = new NioEventLoopGroup(1);
        var workers = new NioEventLoopGroup();
        try (var subscription = redis.connectPubSub()) {
            subscription.addListener(new RedisPubSubAdapter<String, String>() {
                @Override public void message(String topic, String body) { gateway.receive(body); }
            });
            subscription.sync().subscribe(TOPIC);
            gateway.bind(boss, workers, 8080).closeFuture().sync();
        } finally {
            gateway.close();
            boss.shutdownGracefully();
            workers.shutdownGracefully();
            redis.shutdown();
        }
    }

    Channel bind(EventLoopGroup boss, EventLoopGroup workers, int port) throws InterruptedException {
        return new ServerBootstrap().group(boss, workers).channel(NioServerSocketChannel.class)
                .childOption(ChannelOption.WRITE_BUFFER_WATER_MARK, new WriteBufferWaterMark(8192, 32768))
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override protected void initChannel(SocketChannel ch) {
                        ch.pipeline().addLast(new HttpServerCodec(), new HttpObjectAggregator(1024),
                                new WriteTimeoutHandler(10), new Session());
                    }
                }).bind(port).sync().channel();
    }

    void close() {
        lookups.shutdownNow();
        http.shutdownNow();
    }

    void receive(String body) {
        if (body.length() > 2048) return;
        try {
            var event = json.readTree(body);
            if (event.required("version").asInt() != 1) return;
            var group = clients.get(Long.parseLong(event.required("userId").asText()));
            if (group == null) return;
            long seq = Long.parseLong(event.required("seq").asText());
            boolean opened = event.required("opened").asBoolean();
            String message = opened ? null : event.required("message").asText();
            for (var stream : group) stream.merge(seq, opened ? seq : 0, message);
        } catch (Exception invalid) {
            System.getLogger("gateway").log(System.Logger.Level.WARNING, "Invalid notification event");
        }
    }

    record Position(long userId, long lastSeq, long readSeq) {}

    private Position lookup(String cookie) throws Exception {
        var request = HttpRequest.newBuilder(position).timeout(Duration.ofSeconds(4))
                .header("Cookie", cookie).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 401) return null;
        if (response.statusCode() != 200) throw new java.io.IOException("Session service unavailable");
        return json.treeToValue(json.readTree(response.body()).required("data"), Position.class);
    }

    // Session fields are owned by the channel's EventLoop.
    private final class Session extends SimpleChannelInboundHandler<FullHttpRequest> {
        private Stream stream;
        private String cookie;
        private long owner;
        private boolean ready;
        private ScheduledFuture<?> timer;
        private ScheduledFuture<?> stalled;
        private ScheduledFuture<?> refresh;

        @Override public void channelActive(ChannelHandlerContext ctx) {
            timer = ctx.executor().schedule(() -> { if (!ready) ctx.close(); }, 12, TimeUnit.SECONDS);
        }

        @Override protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
            if (stream != null) { ctx.close(); return; }
            if (!request.decoderResult().isSuccess() || request.method() != HttpMethod.GET
                    || !PATH.equals(request.uri())) { reject(ctx, 404); return; }
            String cookies = request.headers().get(HttpHeaderNames.COOKIE);
            if (cookies != null) {
                for (String item : cookies.split(";")) {
                    if (item.strip().startsWith("vibestream_session=")) {
                        if (cookie != null) { reject(ctx, 401); return; }
                        cookie = item.strip();
                    }
                }
            }
            if (cookie == null) { reject(ctx, 401); return; }
            if (!slots.tryAcquire()) { reject(ctx, 503); return; }
            stream = new Stream(ctx.channel());
            check(ctx);
        }

        private void check(ChannelHandlerContext ctx) {
            String credentials = cookie;
            try {
                lookups.execute(() -> {
                    if (!ctx.channel().isActive()) return;
                    try {
                        Position state = lookup(credentials);
                        ctx.executor().execute(() -> checked(ctx, state));
                    } catch (Exception unavailable) {
                        ctx.executor().execute(() -> reject(ctx, 503));
                    }
                });
            } catch (RejectedExecutionException busy) {
                reject(ctx, 503);
            }
        }

        private void checked(ChannelHandlerContext ctx, Position state) {
            if (!ctx.channel().isActive()) return;
            if (state == null || state.userId <= 0 || (owner != 0 && owner != state.userId)) {
                reject(ctx, 401);
                return;
            }
            if (owner == 0) {
                owner = state.userId;
                var group = clients.compute(owner, (id, existing) -> {
                    if (existing == null) existing = ConcurrentHashMap.newKeySet();
                    if (existing.size() < 8) existing.add(stream);
                    return existing;
                });
                if (!group.contains(stream)) { reject(ctx, 429); return; }
                // Re-read after registration to cover commits between authentication and registration.
                check(ctx);
                return;
            }
            if (!ready) {
                ready = true;
                timer.cancel(false);
                stream.initialize(state.lastSeq, state.readSeq);
                timer = ctx.executor().scheduleAtFixedRate(stream::heartbeat, 15, 15, TimeUnit.SECONDS);
            } else {
                stream.merge(state.lastSeq, state.readSeq, null);
            }
            // Bounded, staggered reconciliation also repairs missed Pub/Sub events.
            refresh = ctx.executor().schedule(() -> check(ctx),
                    refreshSeconds.getAsInt(), TimeUnit.SECONDS);
        }

        @Override public void channelWritabilityChanged(ChannelHandlerContext ctx) {
            if (ctx.channel().isWritable()) {
                if (stalled != null) stalled.cancel(false);
                if (stream != null) stream.writable();
            } else {
                stalled = ctx.executor().schedule(() -> { ctx.close(); }, 10, TimeUnit.SECONDS);
            }
        }

        private void reject(ChannelHandlerContext ctx, int status) {
            if (ready) {
                ctx.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT).addListener(ChannelFutureListener.CLOSE);
                return;
            }
            var response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.valueOf(status));
            response.headers().set("Cache-Control", "no-store").set("Content-Length", 0);
            ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
        }

        @Override public void channelInactive(ChannelHandlerContext ctx) {
            if (timer != null) timer.cancel(false);
            if (refresh != null) refresh.cancel(false);
            if (stalled != null) stalled.cancel(false);
            if (stream != null) slots.release();
            clients.computeIfPresent(owner, (id, group) -> {
                group.remove(stream);
                return group.isEmpty() ? null : group;
            });
        }

        @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) { ctx.close(); }
    }
}
