# 推荐视频列表接口

已确认：每次最多返回5条，播放地址和过期时间随列表返回。本页只确定这一个接口的输入输出，字段命名等细节供审阅；尚未实现。

## 什么时候调用

进入推荐页时取第一批；快刷完时取下一批。切换已加载视频、打开评论区，不重复请求列表。

## 请求

`GET /api/v1/videos/feed`，游客可访问，无请求体。已登录时浏览器携带 Cookie，用于返回自己的点赞、收藏和关注状态。

| 查询参数 | 类型 | 说明 |
|---|---|---|
| lastPublishedAt | UTC时间字符串 | 上一批最后一条的发布时间，例如2026-10-18T06:00:00.000Z |
| lastId | 字符串 | 上一批最后一条的视频ID，正整数 |

第一次不传参数；之后两个参数一起传。不接受 limit、page 或 cursor，数量固定为5，不足5条就返回实际数量。

第一次：

```http
GET /api/v1/videos/feed
```

下一批示例（参数从响应的 next 中取）：

```http
GET /api/v1/videos/feed?lastPublishedAt=2026-10-18T06%3A00%3A00.000Z&lastId=101
```

按发布时间倒序，时间相同时按ID倒序；后续只查这个位置之后的数据。位置对应的视频被删除也不影响翻页。新发布的视频刷新后再展示。

## 成功返回

HTTP 200。下面演示最后一批只剩1条，且当前用户已登录：

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "items": [
      {
        "id": "100",
        "caption": "今天的日落",
        "author": {
          "id": "10",
          "nickname": "小林",
          "avatarUrl": "/images/default-avatar.png",
          "avatarExpiresAt": null
        },
        "coverUrl": "/images/default-cover.png",
        "coverExpiresAt": null,
        "durationMs": 18000,
        "publishedAt": "2026-10-18T05:50:00.000Z",
        "playbackUrl": "http://localhost:9000/vibestream-media/example.mp4?X-Amz-Signature=example",
        "playbackExpiresAt": "2026-10-18T06:20:00.000Z",
        "likeCount": 12,
        "favoriteCount": 3,
        "commentCount": 8,
        "viewer": {
          "liked": false,
          "favorited": true,
          "followingAuthor": false
        }
      }
    ],
    "hasMore": false,
    "next": null
  },
  "requestId": "req-feed-example"
}
```

示例图片路径和签名地址仅说明格式，不是可用资源。实际地址由后端返回。

| 返回字段 | 前端用途 |
|---|---|
| id、caption、publishedAt | 视频编号、文案、发布时间；所有ID均为字符串 |
| author | 作者信息，点击头像或昵称后根据id进入主页 |
| avatarUrl、coverUrl | 显示头像和封面；默认图片由站点提供 |
| avatarExpiresAt、coverExpiresAt | 自定义图片签名地址的过期时间；默认图片为null |
| durationMs | 视频时长，单位毫秒 |
| playbackUrl、playbackExpiresAt | 播放地址及UTC过期时间，前端直接播放；地址有效期暂建议10分钟 |
| likeCount、favoriteCount、commentCount | 三种互动数量，评论数包含回复 |
| viewer | 当前用户的点赞、收藏、关注状态；未登录或会话过期时整个viewer为null |
| hasMore、next | 是否还有下一批，以及下次请求需要带的两个值 |

还有下一批时，hasMore=true，next示例如下；其中的值取自本次实际返回的第5条，不取额外探测的第6条：

```json
{
  "lastPublishedAt": "2026-10-18T06:00:00.000Z",
  "lastId": "101"
}
```

没有视频时正常返回200：items=[]、hasMore=false、next=null。上一次还有数据、下一次被删光了，也按这个结果处理。

## 错误与边界

| 情况 | 返回与页面行为 |
|---|---|
| 翻页参数只传一个、时间格式错误、ID不合法，或传入limit等未定义参数 | 400 / INVALID_ARGUMENT，提示参数错误 |
| 数据库、会话查询等依赖故障 | 503 / SERVICE_UNAVAILABLE，保留当前已加载视频，显示重试入口 |
| 无法生成播放地址 | 503 / STORAGE_UNAVAILABLE，不把没有地址的视频当作成功结果返回 |
| 未预期的程序错误 | 500 / INTERNAL_ERROR，保留requestId用于排查 |

错误沿用统一的code、message、data:null和requestId格式。未登录不返回401，仍能刷视频；缺少会话时无需查询Redis，带会话但查询失败不能伪装成游客。

只返回已发布且媒体记录可用的视频；签名成功不代表存储服务一定可达。播放失败或地址到期时使用既有单视频播放地址接口刷新，本轮不展开该接口设计。整个响应使用Cache-Control: no-store，播放地址不写日志。

前端只加载当前及少量相邻视频，拿到5个地址不等于同时下载5个完整视频；按视频ID去重，翻页请求避免并发重复发送。
