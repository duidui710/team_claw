# 门户公告与平台视频学习

## 使用方式

- 公告栏仍提供历史公告和每用户、每条公告一次的自动弹出。全局管理员可在「公告管理」新建草稿，填写标题、正文，上传最多 8 张图片（每张 8 MiB，JPG、PNG、WebP、GIF），然后发布。公告正文保留换行，不执行 HTML。已发布公告需要更正时，撤回后新建。
- 「使用说明 → 平台视频学习」以封面、标题和简介卡片展示内部视频，点击打开播放器，支持拖动进度，不自动播放。所有登录用户都能观看已经上传的视频。
- 全局管理员可新增视频或编辑已有条目的标题、简介、封面和视频文件。支持 MP4 和 WebM，建议 H.264/AAC 的 MP4。首次上传未完成的条目只有管理员可见，可以继续上传；替换已有视频失败时，原视频仍可播放。也可以选择已放到服务器的视频，不必重复上传。
- 旧公告的视频不再显示，原始录像没有迁移或删除。需要继续展示时，在视频学习页选择服务器上已有的录屏并填写标题、简介与封面。

## 存储与部署

- 新媒体写入当前后端工作目录的 `data/portal-media`（子目录 `images`、`videos`），可用 `MATECLAW_PORTAL_MEDIA_ROOT` 覆盖。容器内默认是 `/app/data/portal-media`，需确认该目录持久化且应用 UID 可写；多个副本须能访问同一份媒体。不要把原文件放进镜像或数据库。
- 旧录屏目录通过 `MATECLAW_LEARNING_VIDEOS_EXISTING_ROOT` 配置（仍兼容原来的 `MATECLAW_ANNOUNCEMENTS_MEDIA_ROOT`），默认 `./data/announcement-media`。原有只读挂载可继续使用，不需要改动录像文件。对于已经使用单节点本地卷的部署，勿假定其它节点能访问该目录。
- 视频正文通过单独的 `PUT /portal/api/v1/learning-videos/admin/{id}/video` 上传，后端默认限制 2 GiB（`MATECLAW_LEARNING_VIDEOS_MAX_BYTES`）；还需核对网关的请求体上限、超时、缓冲及路由权限。大文件可以继续使用 SFTP 上传至旧录屏目录，完成后再改成正式扩展名。
- 网关继续转发 `/portal/api/v1/announcements/**`，并须转发 `/portal/api/v1/learning-videos/**`；保留路径前缀和 `Cookie`、`Set-Cookie`、`Range`，不缓存鉴权响应。不新增公共静态媒体目录。播放授权绑定视频与原登录会话，cookie 默认 Secure、HttpOnly、SameSite=Strict。仅本地 HTTP 调试可关闭 Secure（`MATECLAW_LEARNING_VIDEOS_SECURE_COOKIE=false`）；生产保持默认。
- 公告已有 V182。此次新增各数据库方言的 V183，创建 `mate_learning_video`。按既有公司 DMS/Flyway 流程审批变更并核对迁移历史，不手动跳过迁移校验。

生产升级前核对现网镜像、数据库备份及已执行的迁移。若 V74 仍存在此前手动恢复留下的校验差异，请与 DBA 核对，不要直接 repair 或删除迁移历史。需要复用以前通过 SFTP 上传的录屏时，以现网实际挂载点为准；合并卷配置前先核对后端所在节点、文件读取权限和校验和。

上线验收：分别使用管理员和普通账号检查上传/编辑权限；公告发布图片并确认可查看；上传一个有封面的视频和选用一条旧录屏，在生产路径下确认预览、拖动（Range 返回 206）和退出后无法继续授权请求。
