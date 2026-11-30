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
    public record Playback(String url,Instant expiresAt,String caption,Author author,long commentCount,long likeCount,Instant publishedAt,MediaUrlService.SignedUrl economy) {}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page list(long uid,Instant time,Long last) {
        if(uid<=0) throw new InvalidArgumentException("用户编号无效");
        LocalDateTime boundary = pageBoundary(time,last);
        if(!works.visibleUser(uid)) throw new UserNotFoundException("用户不存在或主页不可见");
        var rows=works.cards(uid,boundary,last);
        var items=rows.stream().limit(PAGE_SIZE).map(r -> new Card(Long.toString(r.id()),r.caption(),
                r.publishedAt().toInstant(ZoneOffset.UTC),coverUrl(r.bucket(),r.objectKey()))).toList();
        Next next=null;
        if(rows.size()>PAGE_SIZE) {
            var tail=items.getLast();
            next=new Next(tail.publishedAt(),tail.id());
        }
        return new Page(items,next);
    }

    public record LibraryCard(String id,String authorId,String caption,Instant publishedAt,String coverUrl) {}
    public record LikedNext(Instant lastLikedAt,String lastId) {}
    public record FavoriteNext(Instant lastFavoritedAt,String lastId) {}
    public record LikedPage(List<LibraryCard> items,LikedNext next) {}
    public record FavoritePage(List<LibraryCard> items,FavoriteNext next) {}

    public LikedPage likedVideos(long viewerId,Instant time,Long last) {
        var rows = works.libraryCards(viewerId,pageBoundary(time,last),last,false);
        var tail = rows.size() > PAGE_SIZE ? rows.get(PAGE_SIZE - 1) : null;
        return new LikedPage(libraryCards(rows),tail == null ? null :
                new LikedNext(tail.relatedAt().toInstant(ZoneOffset.UTC),Long.toString(tail.id())));
    }

    public FavoritePage favoriteVideos(long viewerId,Instant time,Long last) {
        var rows = works.libraryCards(viewerId,pageBoundary(time,last),last,true);
        var tail = rows.size() > PAGE_SIZE ? rows.get(PAGE_SIZE - 1) : null;
        return new FavoritePage(libraryCards(rows),tail == null ? null :
                new FavoriteNext(tail.relatedAt().toInstant(ZoneOffset.UTC),Long.toString(tail.id())));
    }

    private List<LibraryCard> libraryCards(List<CreatorWorksMapper.LibraryRow> rows) {
        return rows.stream().limit(PAGE_SIZE).map(row -> new LibraryCard(
                Long.toString(row.id()),Long.toString(row.authorId()),row.caption(),
                row.publishedAt().toInstant(ZoneOffset.UTC),coverUrl(row.bucket(),row.objectKey()))).toList();
    }

    private static LocalDateTime pageBoundary(Instant time,Long last) {
        if ((time==null)!=(last==null) || last!=null && last<=0)
            throw new InvalidArgumentException("翻页位置无效");
        if (time==null) return null;
        if (time.isBefore(Instant.parse("1000-01-01T00:00:00Z")) ||
                time.isAfter(Instant.parse("9999-12-31T23:59:59.999Z")) || time.getNano()%1_000_000!=0)
            throw new InvalidArgumentException("翻页时间无效");
        return LocalDateTime.ofInstant(time,ZoneOffset.UTC);
    }

    private String coverUrl(String bucket,String key) {
        return bucket==null ? null : media.createReadUrl(bucket,key).url();
    }

    public MediaUrlService.SignedUrl economy(CreatorWorksMapper.Play row) {
        return row.economyKey()==null ? null : media.createReadUrl(row.economyBucket(),row.economyKey());
    }

    public CreatorWorksMapper.Play playable(long id) {
        if(id<=0) throw new InvalidArgumentException("视频编号无效");
        return works.playable(id);
    }

    public Playback playback(long id) {
        var row=playable(id);
        if(row==null) return null;
        var signed=media.createReadUrl(row.bucket(),row.objectKey());
        String avatar=row.avatarBucket()==null ? null : media.createReadUrl(row.avatarBucket(),row.avatarKey()).url();
        return new Playback(signed.url(),signed.expiresAt(),row.caption(),
                new Author(Long.toString(row.authorId()),row.nickname(),avatar),row.commentCount(),row.likeCount(),row.publishedAt().toInstant(ZoneOffset.UTC),economy(row));
    }
}
