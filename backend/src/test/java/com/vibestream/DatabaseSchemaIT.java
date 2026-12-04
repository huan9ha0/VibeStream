package com.vibestream;

import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseSchemaIT {
    @Test
    void initializedDatabaseHasTheCurrentSchema() throws Exception {
        String url = System.getenv().getOrDefault("VIBESTREAM_JDBC_URL", "jdbc:mysql://127.0.0.1:3307/vibestream");
        String user = System.getenv().getOrDefault("VIBESTREAM_JDBC_USER", "vibestream");
        String password = System.getenv("MYSQL_PASSWORD");
        assertThat(password).as("MYSQL_PASSWORD must be set for the local MySQL integration test").isNotBlank();

        try (var connection = DriverManager.getConnection(url, user, password);
             var statement = connection.createStatement()) {
            Set<String> tables = new HashSet<>();
            try (var result = statement.executeQuery("SHOW TABLES")) {
                while (result.next()) {
                    tables.add(result.getString(1));
                }
            }
            // Existing local databases may still contain auxiliary tables from past versions.
            assertThat(tables).contains(
                    "app_user", "media_file", "video", "video_like", "video_favorite",
                    "comment", "comment_like", "user_follow", "video_economy_task", "video_play_daily",
                    "video_like_count_bucket", "video_like_relation_version", "video_upload_task",
                    "notification_state", "notification");

            try (var result = statement.executeQuery("SELECT trace_id, upload_mode FROM video_upload_task LIMIT 0")) {
                assertThat(result.getMetaData().getColumnCount()).isEqualTo(2);
            }
        }
    }
}
