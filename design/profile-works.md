# 主页与作品

登录后点「我的」，或点任意视频、评论或回复的作者，进入 `/index.html#user/{用户ID}`。两次 GET 并行：资料决定页头，作品列表决定网格。游客可访问正常用户的公开作品。

| 请求 | 用途 |
|---|---|
| `GET /api/v1/users/{userId}` | `data` 包含 `nickname, avatarUrl, bio, workCount, followingCount, followerCount`。没有头像时页面用昵称首字。 |
| `GET /api/v1/users/{userId}/videos` | `items` 每页最多 12 条，每条只含 `id, caption, coverUrl, publishedAt`。没有自定义封面时使用站点占位图。 |
| `GET /api/v1/videos/{videoId}/playback` | 点击作品时获取 `url, expiresAt, caption, author: {id,nickname,avatarUrl}, commentCount, likeCount, publishedAt`，直接进入带评论面板的播放器。 |

作品按发布时间、ID 倒序。下一页把 `next` 返回的 `lastPublishedAt` 和 `lastId` 一起带回；`next=null` 表示结束。没有作品时返回空数组；不可用用户或点播已下架作品返回 404。

作品数和列表只计算已发布且视频文件已关联的作品。只有当前用户能在自己的空主页看到「去投稿」。当前页在内存中保留最近四个主页的作品、翻页位置和滚动位置；从播放器返回不会再次请求已加载页。

## 编辑自己的资料

在「我的主页」点「编辑资料」，可以改昵称、清空简介、换头像或恢复默认头像。选择图片后先在本地预览，点保存时再上传。

`PATCH /api/v1/me` 使用登录 Cookie 和 `X-CSRF-Token`。表单只传修改项：`nickname`、`bio`、`avatar` 文件或 `resetAvatar=true`。昵称 1–20 字，简介最多 100 字；头像支持 JPEG、PNG，最大 5 MiB，每边最多 4096 像素。

成功返回的 `data` 包含 `nickname`、`bio`、`avatarUrl`。页面直接更新资料，保留已加载的作品。头像替换成功后，旧文件交给后台清理。

## 我的喜欢

只有本人主页有「喜欢」入口。选中后请求 `GET /api/v1/me/liked-videos`，后端从登录会话取用户 ID。每次最多 12 条，按点赞时间、视频 ID 倒序，只列仍可播放的作品。

卡片返回 `id, authorId, caption, coverUrl, publishedAt`，播放地址在点开视频时获取。有下一页时将 `next` 中的 `lastLikedAt, lastId` 原样带回。列表读取已落库的点赞关系，刚被接收的点赞可能暂时看不到。

推荐页和作品点播共用视频爱心。点赞或取消时，页面数字立即加一或减一。接口返回 202 后，同一页面内的「我的喜欢」随之更新；请求失败则恢复爱心和数字，可点击重试。刷新页面后重新读已落库的状态。
