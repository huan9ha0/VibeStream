package com.vibestream.video.controller;

import com.vibestream.video.service.FavoriteService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import com.vibestream.common.ApiResponse;
import com.vibestream.video.exception.VideoNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/videos")
@RequiredArgsConstructor
public class FavoriteController {

    private final FavoriteService favoriteService;

    @ExceptionHandler(VideoNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> notFound(VideoNotFoundException error, HttpServletRequest request) {
        return ResponseEntity.status(404).cacheControl(CacheControl.noStore()).body(
                new ApiResponse<>("VIDEO_NOT_FOUND",error.getMessage(),null,(String)request.getAttribute("requestId")));
    }

    @PutMapping("/{videoId}/favorite")
    public ResponseEntity<Void> favorite(@PathVariable Long videoId) {
        favoriteService.setFavorite(videoId, true);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @DeleteMapping("/{videoId}/favorite")
    public ResponseEntity<Void> unfavorite(@PathVariable Long videoId) {
        favoriteService.setFavorite(videoId, false);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
