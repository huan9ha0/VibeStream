package com.vibestream.gateway;

import com.sun.net.httpserver.HttpServer;
import io.netty.channel.nio.NioEventLoopGroup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class GatewayTest {
    @Test @Timeout(15)
    void authenticatesBeforeStreamingAndIsolatesUsers() throws Exception {
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        var api = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        api.createContext("/api/v1/notifications/position", exchange -> {
            try (exchange) {
                if (!active.get() || !"vibestream_session=valid".equals(exchange.getRequestHeaders().getFirst("Cookie"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                byte[] body = """
                        {"data":{"userId":"7","lastSeq":"10","readSeq":"10"}}
                        """.getBytes();
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        api.start();
        var gateway = new Gateway(URI.create("http://127.0.0.1:" + api.getAddress().getPort()), 2, () -> 1);
        var group = new NioEventLoopGroup(2);
        try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            var server = gateway.bind(group, group, 0);
            int port = ((InetSocketAddress) server.localAddress()).getPort();
            var uri = URI.create("http://127.0.0.1:" + port + Gateway.PATH);
            var req = HttpRequest.newBuilder(uri);
            assertEquals(401, client.send(req.build(), HttpResponse.BodyHandlers.discarding()).statusCode());
            req.setHeader("Cookie", "vibestream_session=invalid");
            assertEquals(401, client.send(req.build(), HttpResponse.BodyHandlers.discarding()).statusCode());
            req.setHeader("Cookie", "other=value; vibestream_session=valid");
            var response = client.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
            assertEquals(200, response.statusCode());
            assertEquals("no", response.headers().firstValue("X-Accel-Buffering").orElseThrow());
            assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
            assertEquals("text/event-stream;charset=UTF-8", response.headers().firstValue("Content-Type").orElseThrow());
            var secondResponse = client.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
            assertEquals(200, secondResponse.statusCode());
            assertEquals("no-store", secondResponse.headers().firstValue("Cache-Control").orElseThrow());
            assertEquals("text/event-stream;charset=UTF-8", secondResponse.headers().firstValue("Content-Type").orElseThrow());
            try (var reader = new BufferedReader(new InputStreamReader(response.body()));
                 var secondReader = new BufferedReader(new InputStreamReader(secondResponse.body()))) {
                assertBadge(reader, false);
                assertBadge(secondReader, false);
                gateway.receive("""
                        {"version":1,"userId":"8","seq":"11","opened":false,"message":"private"}
                        """);
                gateway.receive("""
                        {"version":1,"userId":"7","seq":"11","opened":false,"message":"new"}
                        """);
                assertNotice(reader, "11", "new");
                assertBadge(reader, true);
                assertNotice(secondReader, "11", "new");
                assertBadge(secondReader, true);
                gateway.receive("""
                        {"version":1,"userId":"7","seq":"11","opened":true}
                        """);
                assertBadge(reader, false);
                assertBadge(secondReader, false);
                assertEquals(503, client.send(req.build(), HttpResponse.BodyHandlers.discarding()).statusCode());
                active.set(false);
                assertNull(reader.readLine(), "revoked session must stop streaming");
                assertEquals(401, client.send(req.build(), HttpResponse.BodyHandlers.discarding()).statusCode());
            }
            server.close().sync();
        } finally {
            api.stop(0);
            gateway.close();
            group.shutdownGracefully(0, 2, TimeUnit.SECONDS).sync();
        }
    }

    private static void assertBadge(BufferedReader reader, boolean unread) throws Exception {
        assertEquals("event:badge", reader.readLine());
        assertEquals("data:{\"hasUnread\":" + unread + "}", reader.readLine());
        assertEquals("", reader.readLine());
    }

    private static void assertNotice(BufferedReader reader, String seq, String message) throws Exception {
        assertEquals("event:notification", reader.readLine());
        assertEquals("data:{\"seq\":\"" + seq + "\",\"message\":\"" + message + "\"}", reader.readLine());
        assertEquals("", reader.readLine());
    }
}
