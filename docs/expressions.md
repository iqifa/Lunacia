# Lunacia 3.2.4 · 随心情变化的头像

**请同时更新云端和 Android。** 聊天页左上角显示她当下的表情，消息旁边则保留她说那句话时的表情。点任一头像可以放大查看，点空白、关闭或按返回键退出。桌面图标和首次连接页沿用原来的插画。

## 表情从哪里来

她在原有的回复里选择平静、开心、生气、委屈、好奇、困倦、害羞、沉思或兴奋。模型可随每条消息选择不同的表情。分条发送时，表情随每一条实际发出的消息更新，撤销的内容和没有发出的草稿不会改变头像。

云端只接受约定的表情名称，图片随 APK 安装。选择表情不需要新的模型调用或手机权限，提示词和返回内容会略有增加。

她主动选择的表情默认维持 15 分钟。期间有新回复时可提前切换，分条消息没有新表情时沿用当前表情。时间到了，顶部头像随愉悦度、精力和动机变化，在下一次同步时刷新。比如同样心情低落，精力较高时可能表现为生气，精力较低时可能表现为委屈。模型未指定有效表情时也使用这套规则。

旧消息缺少表情记录时显示默认头像，放大后标为「未记录」。只更新手机时，顶部可以沿用旧云端提供的心情。只更新云端时，旧手机仍能正常聊天。

## 更新已有服务

1. 停服并备份原工程、`cloud/data` 和 `cloud/.env`，妥善保管 `data/private.json` 和解密密钥。保留原实例和令牌。
2. 使用 Git 部署时，在原仓库检查本地修改，确认无冲突后执行 `git pull --ff-only origin main`。使用更新包时，将 `Lunacia-3.2.4-cloud.zip` 解压到单独目录，把其中的 `cloud` 文件按路径**合并**到现有的 `~/Lunacia/cloud`，包括隐藏文件 `.dockerignore` 和 `Dockerfile`。保留原有网关、数据、私有配置和可选向量模型目录，避免用更新包替换整个目录。
3. 按原部署方式重启。下面的 Docker 命令假定网关仍在运行。若备份时停了网关，先执行 `cd ~/Lunacia/cloud && sudo docker compose start gateway`。直接运行 Python 的服务可按原方式重新启动。

**普通版**

```bash
cd ~/Lunacia/cloud &&
sudo docker compose up -d --build --no-deps companion &&
sudo docker compose ps
```

**本地向量增强版**

```bash
cd ~/Lunacia/cloud &&
test -s embeddings/model.onnx && test -s embeddings/tokenizer.json &&
sudo docker compose -f compose.yaml -f compose.vectors.yaml up -d --build --no-deps companion &&
sudo docker compose -f compose.yaml -f compose.vectors.yaml exec -T companion python -B check_vectors.py
```

4. 检查 `/health` 和管理台。覆盖安装与原渠道相同的 `Lunacia-3.2.4.apk` 或 `Lunacia-3.2.4-preview.apk`。签名不一致时请保留原应用并核对安装来源。
5. 聊几句，点开她新回复旁边的头像。等表情变化后，点开之前的消息核对当时的表情。她会根据对话自行选择，提到「开心」或「生气」不会强制她摆出对应表情。
