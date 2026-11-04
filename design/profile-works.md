# 主页与作品

登录后点「我的」，或点任意视频、评论或回复的作者，进入 `/index.html#user/{用户ID}`。两次 GET 并行：资料决定页头，作品列表决定网格。游客可访问正常用户的公开作品。

| 请求 | 用途 |
|---|---|
| `GET /api/v1/users/{userId}` | `data` 包含 `nickname, avatarUrl, bio, workCount`。没有头像时页面用昵称首字。 |
| `GET /api/v1/users/{userId}/videos` | `items` 每页最多 12 条，每条只含 `id, caption, coverUrl, publishedAt`。没有自定义封面时使用站点占位图。 |
| `GET /api/v1/videos/{videoId}/playback` | 点击作品时获取 `url, expiresAt, caption, author: {id,nickname,avatarUrl}, commentCount`，直接进入带评论面板的播放器。 |

作品按发布时间、ID 倒序。下一页把 `next` 返回的 `lastPublishedAt` 和 `lastId` 一起带回；`next=null` 表示结束。没有作品时返回空数组；不可用用户或点播已下架作品返回 404。

作品数和列表只计算已发布且视频文件已关联的作品。只有当前用户能在自己的空主页看到「去投稿」。当前页在内存中保留最近四个主页的作品、翻页位置和滚动位置；从播放器返回不会再次请求已加载页。
