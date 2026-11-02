# 视频评论面板 · 第一期接口契约

状态：一级评论列表和发表一级评论已实现。两个接口分别对应打开评论区和发表一级评论。下列 JSON 只展示通用响应里的 `data`；外层格式见[通用约定](api.md)。

## 1. 用户打开评论区

`GET /api/v1/videos/1/comments?sort=hot` · 游客可读，HTTP 200。

| 输入 | 约定 |
|---|---|
| `sort` | 默认 `hot`：按点赞数、创建时间、ID 从大到小。选 `latest`：按创建时间、ID 从大到小。 |
| `limit` | 默认 20，范围 1–50。 |
| `cursor` | 第一页省略。点“加载更多”时，原样传回上次的 `nextCursor`；换视频或换排序，从第一页开始。 |

最后一页只剩一条评论时：

```json
{
  "items": [{
    "id": "81",
    "content": "最后一秒那个转场太巧了",
    "createdAt": "2026-11-02T06:00:00.000Z",
    "author": {"id":"3","nickname":"小林","avatarUrl":"/images/default-avatar.png"},
    "likeCount": 12,
    "replyCount": 2
  }],
  "hasMore": false,
  "nextCursor": null
}
```

只列正常的一级评论。`replyCount` 是该条下面仍可见的回复数；点头像用 `author.id` 打开主页。视频存在但没有评论时返回空 `items`；还有下一页时，`hasMore=true` 并返回非空 `nextCursor`。

打开、排序、翻页都只更新评论面板，保持播放器实例、播放地址和进度。切换视频或排序后，丢弃旧请求的迟到响应。热度会变化，跨页按评论 ID 去重，刷新时重新取排名。

## 2. 用户发送评论

`POST /api/v1/videos/1/comments` · 已登录，携带会话 Cookie 和 `X-CSRF-Token`。请求体：

```json
{"content":"这段拍得好"}
```

正文去除首尾空白后为 1–300 个 Unicode 码点，按纯文本展示。作者取自会话。本期只接受 `content`；传其他字段返回 400，避免把用户本想发表的回复误发成一级评论。

校验视频仍可评论、插入评论、视频评论总数加一，在同一事务提交后返回 HTTP 201：

```json
{
  "comment": {
    "id": "82",
    "content": "这段拍得好",
    "createdAt": "2026-11-02T06:01:00.000Z",
    "author": {"id":"3","nickname":"小林","avatarUrl":"/images/default-avatar.png"},
    "likeCount": 0,
    "replyCount": 0
  },
  "commentCount": 9,
  "rootReplyCount": null
}
```

`comment` 与列表项同形，可以直接展示。`commentCount` 更新视频旁的评论数字，包含一级评论和回复；`rootReplyCount` 发表一级评论时为空，供以后发表回复时更新根评论上的数字。

| 页面状态 | 收到结果后怎么做 |
|---|---|
| 最新排序 | 发送中禁用按钮。成功后清空输入框，将新评论放到列表顶部，保留当前翻页位置。 |
| 热门排序 | 保持当前排序，在输入框上方显示“刚刚发布”。列表随后出现相同 ID 时合并，刷新后按正式排名展示。 |
| 发送期间已切视频 | 结果属于发起请求时的视频，别改新视频的评论数、列表或输入框。 |

## 3. 异常与后续扩展

| 情况 | 返回与页面动作 |
|---|---|
| 正文、排序或数量不合法；翻页位置无效 | 400，参数错用 `INVALID_ARGUMENT`，翻页位置错用 `INVALID_CURSOR`。正文错误保留输入，翻页位置错误重新取第一页。 |
| 视频不存在、已删除或不可公开查看 | 404 `VIDEO_NOT_FOUND`，提示作品不可用。 |
| 发布时会话无效 / CSRF 不匹配 | 401 引导登录并保留草稿；403 `CSRF_INVALID` 重新获取令牌，由用户决定是否再发。 |
| 发布超时或连接断开 | 保留草稿，提示“发送结果未确认，可刷新评论查看”。不自动重发，同样的正文可能是两条合法评论。 |

- **缓存**：以后可缓存公共热评第一页。读取前检查视频可见性；缓存正文和头像文件引用，响应时生成头像地址，删除评论后失效相关缓存。
- **评论点赞**：登录后调用 `GET /api/v1/comments/viewer-states?commentIds=81,82`，每次 1–50 个编号，返回可见评论的 `items: [{commentId, liked}]`。点赞/取消分别为 `PUT/DELETE /api/v1/comments/{id}/like`，需要 CSRF；成功返回 `{commentId, liked, likeCount}`，重复请求不重复计数。
- **二级回复**：以后点“展开回复”再请求 `GET /api/v1/comments/{id}/replies`。发表仍走本页 POST，新增 `replyToCommentId`，由服务端推导所属一级评论。一级评论删除时连同回复一起删除。

页面在内存中按视频和排序复用最近 6 个视频的评论页（含空列表、翻页与滚动位置），同视频共用个人状态。再次展开不请求已加载的数据；手动刷新重取当前排序，登录身份变化清除私人状态，发表评论或点赞成功同步更新本地缓存。
