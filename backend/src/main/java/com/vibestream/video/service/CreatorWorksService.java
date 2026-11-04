package com.vibestream.video.service;

import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.media.service.MediaUrlService;
import com.vibestream.user.exception.UserNotFoundException;
import com.vibestream.video.mapper.CreatorWorksMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.List;

@Service
@RequiredArgsConstructor
public class CreatorWorksService {
    private final CreatorWorksMapper works;
    private final MediaUrlService media;
    private static final int PAGE_SIZE=12;
    public record Card(String id,String caption,Instant publishedAt,String coverUrl) {}
    public record Next(Instant lastPublishedAt,String lastId) {}
    public record Page(List<Card> items,Next next) {}
    public record Author(String id,String nickname,String avatarUrl) {}
    public record Playback(String url,Instant expiresAt,String caption,Author author,long commentCount) {}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page list(long uid,Instant time,Long last) {
        if(uid<=0 || (time==null)!=(last==null) || last!=null && last<=0)
            throw new InvalidArgumentException("用户编号或翻页位置无效");
        LocalDateTime boundary=null;
        if(time!=null) {
            if(time.isBefore(Instant.parse("1000-01-01T00:00:00Z")) || time.isAfter(Instant.parse("9999-12-31T23:59:59.999Z")) || time.getNano()%1000000!=0)
                throw new InvalidArgumentException("翻页时间无效");
            boundary=LocalDateTime.ofInstant(time,ZoneOffset.UTC);
        }
        if(!works.visibleUser(uid)) throw new UserNotFoundException("用户不存在或主页不可见");
        var rows=works.cards(uid,boundary,last);
        var items=rows.stream().limit(PAGE_SIZE).map(r -> new Card(Long.toString(r.id()),r.caption(),
                r.publishedAt().toInstant(ZoneOffset.UTC),r.bucket()==null ? null : media.createReadUrl(r.bucket(),r.objectKey()).url())).toList();
        Next next=null;
        if(rows.size()>PAGE_SIZE) {
            var tail=items.getLast();
            next=new Next(tail.publishedAt(),tail.id());
        }
        return new Page(items,next);
    }

    public Playback playback(long id) {
        if(id<=0) throw new InvalidArgumentException("视频编号无效");
        var row=works.playable(id);
        if(row==null) return null;
        var signed=media.createReadUrl(row.bucket(),row.objectKey());
        String avatar=row.avatarBucket()==null ? null : media.createReadUrl(row.avatarBucket(),row.avatarKey()).url();
        return new Playback(signed.url(),signed.expiresAt(),row.caption(),
                new Author(Long.toString(row.authorId()),row.nickname(),avatar),row.commentCount());
    }
}
