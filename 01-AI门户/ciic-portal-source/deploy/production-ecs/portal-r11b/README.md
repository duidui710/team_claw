# 门户 R11b 发布脚本

从仓库根目录执行构建脚本。依赖已编译的 JDK 21 后端类、以 /portal/ 构建的前端资源，以及已经核对摘要的历史离线镜像。

build_delta.py 使用 .runtime/ciic-prod-20261215-r8/full.oci.tar 作为基线。package.py 还读取 R9、R10、R11 的 control/images.json，以生成各版本专用升级包。这些镜像和构建产物保留在本机或制品库，不进入 Git。

```bash
python3 deploy/production-ecs/portal-r11b/build_delta.py
python3 deploy/production-ecs/portal-r11b/package.py
```

部署前按部署说明核对当前版本，选择对应 control 包。check-domain.py 在 control 节点执行只读域名检查，check-domain.sql 在生产库执行只读配置检查。已发布压缩包的摘要以原发布目录中的 SHA256SUMS 为准。

本目录的脚本从已验证的 R11b 构建目录移入。classfiles.py 改为从仓库根目录定位编译产物，部署包未重新生成。
