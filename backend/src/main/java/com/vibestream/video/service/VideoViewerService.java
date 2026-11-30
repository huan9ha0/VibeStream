package com.vibestream.video.service;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.video.dto.VideoViewerResponse;
import com.vibestream.video.mapper.viewer.VideoViewerMapper;
import com.vibestream.video.mapper.viewer.VideoViewerRow;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class VideoViewerService {

    private final VideoViewerMapper videoViewerMapper;

    public VideoViewerResponse getViewerStates(List<Long> videoIds) {
        if (videoIds == null || videoIds.isEmpty() || videoIds.size() > 5
                || videoIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new InvalidArgumentException("videoIds必须包含1到5个正整数");
        }

        List<Long> distinctIds = new ArrayList<>(new LinkedHashSet<>(videoIds));
        Long userId = StpUtil.getLoginIdAsLong();
        List<VideoViewerRow> rows = videoViewerMapper.selectViewerStates(userId, distinctIds);
        Map<Long, VideoViewerRow> rowsByVideoId = new HashMap<>();
        for (VideoViewerRow row : rows) {
            rowsByVideoId.put(row.getVideoId(), row);
        }

        List<VideoViewerResponse.Item> items = distinctIds.stream()
                .map(rowsByVideoId::get)
                .filter(row -> row != null)
                .map(row -> new VideoViewerResponse.Item(
                        row.getVideoId().toString(),
                        Boolean.TRUE.equals(row.getLiked()),
                        Boolean.TRUE.equals(row.getFavorited()),
                        Boolean.TRUE.equals(row.getFollowingAuthor())
                ))
                .toList();
        return new VideoViewerResponse(items);
    }
}
