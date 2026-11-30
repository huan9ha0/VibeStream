# 视频个人状态接口

## 请求

`GET /api/v1/videos/viewer-states?videoIds=100,101`，必须登录，无请求体。GET 无需 CSRF。

只允许一个 `videoIds` 参数，值为逗号分隔的1到5个正 Long ID。重复 ID 会去重；空项、重复参数、未知参数、非数字、溢出或非正数均返回 `400 INVALID_ARGUMENT`。

## 返回

```json
{
  "code": "OK",
  "message": "成功",
  "data": {
    "items": [
      { "videoId": "100", "liked": true, "favorited": false, "followingAuthor": true }
    ]
  },
  "requestId": "req-example"
}
```

HTTP 200；未登录返回401 `LOGIN_REQUIRED` 或 `SESSION_EXPIRED`；数据库等依赖故障返回503。响应使用 `Cache-Control: no-store`。ID以字符串返回；不存在或不可见的视频从 `items` 省略。客户端按 `videoId` 将状态合并到已加载视频，不依赖数组位置。

点赞请求异步处理，尚未落库时本接口可能仍返回旧状态。当前未实现缓存。
