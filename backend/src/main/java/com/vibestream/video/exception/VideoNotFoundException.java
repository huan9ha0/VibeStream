package com.vibestream.video.exception;

public class VideoNotFoundException extends RuntimeException {
    public VideoNotFoundException() {
        super("视频不存在或不可见");
    }
}
