package com.vibestream.video.controller;

import com.vibestream.common.ApiResponse;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.video.playstats.PlayRanking;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class PlayRankingController {
    private final PlayRanking ranking;

    @GetMapping("/api/v1/videos/ranking")
    public ResponseEntity<ApiResponse<PlayRanking.Board>> list(
            @RequestParam(defaultValue="day") String period, HttpServletRequest request) {
        for (var parameter : request.getParameterMap().entrySet()) {
            if (!"period".equals(parameter.getKey()) || parameter.getValue().length != 1
                    || parameter.getValue()[0].isBlank())
                throw new InvalidArgumentException("榜单查询参数无效");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                new ApiResponse<>("OK", "成功", ranking.board(period), (String) request.getAttribute("requestId")));
    }
}
