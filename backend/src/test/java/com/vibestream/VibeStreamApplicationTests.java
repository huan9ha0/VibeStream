package com.vibestream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class VibeStreamApplicationTests {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void shouldConnectToVibeStreamDatabase() {
        String database = jdbcTemplate.queryForObject(
                "SELECT DATABASE()", String.class
        );

        assertThat(database).isEqualTo("vibestream");

        var tables = jdbcTemplate.queryForList(
                "SHOW TABLES", String.class
        );

        assertThat(tables).containsExactlyInAnyOrder(
                "app_user",
                "media_file",
                "video",
                "video_like",
                "video_favorite",
                "comment",
                "comment_like",
                "user_follow"
        );
    }
}