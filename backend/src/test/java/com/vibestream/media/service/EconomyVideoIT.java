package com.vibestream.media.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class EconomyVideoIT {
    @Test
    @EnabledIfEnvironmentVariable(named = "VIBESTREAM_TRANSCODE_SAMPLE", matches = ".+")
    void encodeRealVideo() throws Exception {
        var probe = new VideoProbe("ffprobe", new ObjectMapper(), 8_000_000L, 60);
        var processor = new SubmittedVideoProcessor(null, probe, null, "");
        Path source = Path.of(System.getenv("VIBESTREAM_TRANSCODE_SAMPLE"));
        var original = probe.inspect(source);
        Path output = processor.makeEconomyCopy(source, original).orElseThrow();
        try {
            var reduced = probe.inspect(output);
            assertEquals(480, Math.min(reduced.width(), reduced.height()));
            assertTrue(Math.abs(original.durationMs() - reduced.durationMs()) < 200);
            assertTrue(Files.size(output) < Files.size(source));
            assertTrue(processor.makeEconomyCopy(output, reduced).isEmpty());
            System.out.printf("%dx%d %d bytes -> %dx%d %d bytes%n", original.width(),
                    original.height(), Files.size(source), reduced.width(), reduced.height(), Files.size(output));
            String preview = System.getenv("VIBESTREAM_SAVE_PREVIEW");
            if (preview != null) Files.copy(output, Path.of(preview));
        } finally {
            Files.deleteIfExists(output);
        }
    }
}
