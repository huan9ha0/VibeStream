package com.vibestream.social.service;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.media.service.MediaUrlService;
import com.vibestream.social.dto.FollowListResponse;
import com.vibestream.social.mapper.FollowMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

@Service
@RequiredArgsConstructor
public class FollowListService {
    private static final int PAGE_SIZE = 12;

    private final FollowMapper followMapper;
    private final MediaUrlService mediaUrlService;

    public FollowListResponse following(Instant lastRelatedAt, Long lastId) {
        LocalDateTime boundary = pageBoundary(lastRelatedAt, lastId);
        Long userId = StpUtil.getLoginIdAsLong();
        List<FollowMapper.ListRow> rows = followMapper.listFollowing(userId, boundary, lastId, PAGE_SIZE + 1);
        return response(rows, false);
    }

    public FollowListResponse followers(Instant lastRelatedAt, Long lastId) {
        LocalDateTime boundary = pageBoundary(lastRelatedAt, lastId);
        Long userId = StpUtil.getLoginIdAsLong();
        List<FollowMapper.ListRow> rows = followMapper.listFollowers(userId, boundary, lastId, PAGE_SIZE + 1);
        return response(rows, true);
    }

    private FollowListResponse response(List<FollowMapper.ListRow> rows, boolean includeFollowing) {
        boolean hasNext = rows.size() > PAGE_SIZE;
        List<FollowMapper.ListRow> page = rows.stream().limit(PAGE_SIZE).toList();
        List<FollowListResponse.Item> items = page.stream().map(row -> {
            String avatarUrl = row.bucket() == null || row.objectKey() == null
                    ? null
                    : mediaUrlService.createReadUrl(row.bucket(), row.objectKey()).url();
            return new FollowListResponse.Item(Long.toString(row.id()), row.nickname(), avatarUrl,
                    includeFollowing ? Boolean.TRUE.equals(row.following()) : null);
        }).toList();
        FollowListResponse.Next next = null;
        if (hasNext) {
            FollowMapper.ListRow tail = page.get(page.size() - 1);
            next = new FollowListResponse.Next(tail.relatedAt().toInstant(ZoneOffset.UTC), Long.toString(tail.id()));
        }
        return new FollowListResponse(items, next);
    }

    private LocalDateTime pageBoundary(Instant lastRelatedAt, Long lastId) {
        if ((lastRelatedAt == null) != (lastId == null) || (lastId != null && lastId <= 0)) {
            throw new InvalidArgumentException("分页游标无效");
        }
        if (lastRelatedAt == null) return null;
        if (lastRelatedAt.isBefore(Instant.parse("1000-01-01T00:00:00Z"))
                || lastRelatedAt.isAfter(Instant.parse("9999-12-31T23:59:59.999Z"))
                || lastRelatedAt.getNano() % 1_000_000 != 0) {
            throw new InvalidArgumentException("分页时间无效");
        }
        return LocalDateTime.ofInstant(lastRelatedAt, ZoneOffset.UTC);
    }
}
