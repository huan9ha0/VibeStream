package com.vibestream.common.id;

import com.baomidou.mybatisplus.core.toolkit.Sequence;
import org.springframework.stereotype.Component;

@Component
public class VersionGenerator {

    private final Sequence sequence = new Sequence(1L, 1L);

    public long nextId() {
        return sequence.nextId();
    }
}