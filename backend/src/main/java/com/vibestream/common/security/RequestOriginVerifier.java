package com.vibestream.common.security;

import com.vibestream.common.exception.CsrfInvalidException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

@Service
public class RequestOriginVerifier {

    private final Set<Origin> allowedOrigins;

    public RequestOriginVerifier(
            @Value("${app.security.allowed-origins:http://localhost:8080}") String configuredOrigins) {
        this.allowedOrigins = parseAllowedOrigins(configuredOrigins);
    }

    public void verify(HttpServletRequest request) {
        String origin = singleHeader(request, "Origin");
        if (origin != null) {
            if (origin.isBlank()) {
                throw new CsrfInvalidException();
            }
            Origin parsed = parseOriginHeader(origin);
            if (!allowedOrigins.contains(parsed)) {
                throw new CsrfInvalidException();
            }
            return;
        }

        String referer = singleHeader(request, "Referer");
        if (referer == null || referer.isBlank()) {
            throw new CsrfInvalidException();
        }
        Origin parsed = parseReferer(referer);
        if (!allowedOrigins.contains(parsed)) {
            throw new CsrfInvalidException();
        }
    }

    private Set<Origin> parseAllowedOrigins(String configuredOrigins) {
        Set<Origin> result = new HashSet<>();
        for (String value : configuredOrigins.split(",", -1)) {
            if (value.isBlank()) {
                throw new IllegalArgumentException("app.security.allowed-origins配置无效");
            }
            try {
                result.add(parseOrigin(value.trim(), true));
            } catch (RuntimeException exception) {
                throw new IllegalArgumentException("app.security.allowed-origins配置无效", exception);
            }
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException("app.security.allowed-origins配置不能为空");
        }
        return Set.copyOf(result);
    }

    private String singleHeader(HttpServletRequest request, String name) {
        Enumeration<String> values = request.getHeaders(name);
        if (values == null || !values.hasMoreElements()) {
            return null;
        }
        String value = values.nextElement();
        if (values.hasMoreElements()) {
            throw new CsrfInvalidException();
        }
        return value;
    }

    private Origin parseOriginHeader(String value) {
        try {
            return parseOrigin(value, true);
        } catch (RuntimeException exception) {
            throw new CsrfInvalidException();
        }
    }

    private Origin parseReferer(String value) {
        try {
            URI uri = new URI(value);
            if (!uri.isAbsolute() || uri.getRawUserInfo() != null || uri.getHost() == null
                    || uri.getRawFragment() != null) {
                throw new CsrfInvalidException();
            }
            return originOf(uri);
        } catch (URISyntaxException | IllegalArgumentException exception) {
            throw new CsrfInvalidException();
        }
    }

    private Origin parseOrigin(String value, boolean requireOriginShape) {
        try {
            URI uri = new URI(value);
            if (!uri.isAbsolute() || uri.getRawUserInfo() != null || uri.getHost() == null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || (requireOriginShape && uri.getRawPath() != null && !uri.getRawPath().isEmpty())) {
                throw new IllegalArgumentException("Invalid origin");
            }
            return originOf(uri);
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("Invalid origin", exception);
        }
    }

    private Origin originOf(URI uri) {
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("Unsupported scheme");
        }
        int port = uri.getPort();
        if (port == -1) {
            port = scheme.equals("https") ? 443 : 80;
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Invalid port");
        }
        return new Origin(scheme, uri.getHost().toLowerCase(Locale.ROOT), port);
    }

    private record Origin(String scheme, String host, int port) {
    }
}