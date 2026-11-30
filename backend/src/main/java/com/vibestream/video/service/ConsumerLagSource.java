package com.vibestream.video.service;

/** 消费组积压采样源；抽成接口便于状态机单测。 */
public interface ConsumerLagSource {

    /** lag = 尚未消费的消息数；ratePerSecond = 最近区间的消费速率；lag < 0 表示采样失败。 */
    record Sample(long lag, double ratePerSecond) {
    }

    Sample sample();
}
