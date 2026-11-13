package com.vibestream.video.playstats;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.regex.Pattern;

/**
 * 播放统计使用的北京时间自然日与保留期限。
 *
 * <p>支持窗口内的迟到事件仍可写入；窗口结束后不再接受新的播放事件。</p>
 */
final class PlayStatsDates {

    static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    /**
     * 自然日结束后至少保留 8 天，留给迟到事件继续累加。
     */
    static final int RETENTION_DAYS = 8;

    private static final Pattern MEMBER = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2}):([1-9]\\d*)"
    );

    private PlayStatsDates() {
    }

    static LocalDate dateOf(Instant instant) {
        return instant.atZone(BEIJING).toLocalDate();
    }

    /**
     * 绝对过期时间：北京时间次日零点后再保留 RETENTION_DAYS 天。
     */
    static Instant retentionDeadline(LocalDate playDate) {
        return playDate.plusDays(1)
                .atStartOfDay(BEIJING)
                .plusDays(RETENTION_DAYS)
                .toInstant();
    }

    static long retentionDeadlineEpochSecond(LocalDate playDate) {
        return retentionDeadline(playDate).getEpochSecond();
    }

    static String member(LocalDate playDate, long videoId) {
        return playDate + ":" + videoId;
    }

    /**
     * 解析 dirty ZSET 的全局成员，非法成员返回 null 由调用方清理。
     */
    static PlayStatsDirtyMember parseMember(String member) {
        if (member == null) {
            return null;
        }

        var matcher = MEMBER.matcher(member);
        if (!matcher.matches()) {
            return null;
        }

        try {
            LocalDate playDate = LocalDate.parse(matcher.group(1));
            long videoId = Long.parseLong(matcher.group(2));

            if (videoId <= 0) {
                return null;
            }

            return new PlayStatsDirtyMember(playDate, videoId);
        } catch (RuntimeException exception) {
            return null;
        }
    }
}
