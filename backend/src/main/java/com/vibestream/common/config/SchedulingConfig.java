package com.vibestream.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 启用定时任务（保留原先由汇总相关配置类顺带开启的开关）。 */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
