# 把 Lunacia 部署到自己的云服务器

适用于一台全新的 Ubuntu Server 24.04 LTS 云服务器、一位用户和一个伙伴。部署完毕后，手机关机也不影响云端按计划运行。大模型通过 API 调用，聊天记录、记忆、日记和调度状态保存在服务器上。

**第一次安装按第 1 至 6 步操作。** 每个命令块单独执行，遇到报错先停下看[故障排查](#trouble)。需要帮忙替换地址时，可下载 [离线命令助手](deploy-helper.html)，保存后用浏览器打开。它只用公网 IP 和域名生成命令，无需账号、密码或令牌。

## 1. 选服务器

单人文字聊天和间歇自主活动，推荐 **2 核 CPU、4 GB 内存、60 GB SSD、一个公网 IPv4**。这是按工作量给出的起步建议，未做并发容量测试。模型推理由供应商完成，无需 GPU。程序自带 SQLite 和 HTTPS 网关，无需另购数据库或证书。

| 购买项 | 推荐选择 |
| --- | --- |
| 产品 | [腾讯云轻量应用服务器](https://buy.cloud.tencent.com/lighthouse)，先买 1 个月 |
| 地域 | 新加坡举例。先确认手机网络体验、用户和服务器所在地均符合所选模型服务的使用条件 |
| 镜像 | 系统镜像 → Ubuntu Server 24.04 LTS，64 位 x86，纯净系统 |
| 套餐 | Linux 入门型，2 核 4 GB，60 GB SSD，30 Mbps 峰值，月流量 1536 GB |
| 登录 | 保存登录信息，优先用 SSH 密钥。私钥仅保存在自己的电脑 |

[腾讯云中国站价格表](https://cloud.tencent.com/document/product/1207/73452)中上述套餐参考价为 42 元/月。预算更紧可先试 2 核 2 GB、40 GB 的 30 元/月档。不同地域的价格和库存会变化，以下单页为准。域名、独立备份、超额流量、模型和搜索调用另计。先确认实际延迟和首周费用，再决定续费。

## 2. 绑定域名并开放端口

准备一个你能修改 DNS 的域名。已有域名可以直接加一个子域名，无需把主站改到这台机器。下文用 `ai.example.com` 和文档示例 IP `203.0.113.10` 演示，**请全部替换成自己的地址**。

1. 在服务器详情中复制公网 IPv4。到域名的 DNS 控制台，选中自己的主域名，添加一条记录。主机记录填 `ai`，记录类型选 `A`，记录值填公网 IPv4，TTL 用默认。首次部署用直接解析，避免同名旧记录或指向别处的 AAAA 记录。参见 [DNS 解析设置](https://cloud.tencent.com/document/faq/302/105724)。
2. 在[轻量服务器防火墙](https://cloud.tencent.com/document/product/1207/136745)中向公网放行 TCP **80、443**。使用 SSH 时，TCP **22** 仅允许自己电脑当前出口公网 IP。更改来源前先确认有可用的控制台登录方式。主机如启用了防火墙也需允许相应连接。不要公开 8787。
3. 在电脑的 **Windows PowerShell** 检查解析。等 A 记录返回你的公网 IPv4 后继续。

~~~powershell
Resolve-DnsName ai.example.com -Type A
~~~

用云厂商控制台登录服务器，或在电脑的 PowerShell 执行下面这条命令。[腾讯云 Ubuntu 系统镜像](https://cloud.tencent.com/document/product/1207/44573)通常使用 `ubuntu` 用户。首次连接先通过可信渠道核对主机指纹。如果配置了非默认密钥，用 `ssh -i "你的私钥文件路径" ubuntu@203.0.113.10`。

~~~powershell
ssh ubuntu@203.0.113.10
~~~

**下文的 bash 命令都在服务器终端中运行。** 用有 sudo 权限的普通账号登录，避免用 root 初始化。每次重新登录后可执行 `cd ~/Lunacia/cloud` 回到项目配置目录。

## 3. 装 Docker，取回代码

以下使用 Ubuntu 24.04 自带的 [Docker](https://packages.ubuntu.com/noble/docker.io) 和 [Compose v2](https://packages.ubuntu.com/noble/docker-compose-v2) 软件包。已有 Docker 的机器先检查 `sudo docker compose version`，不要混装两套 Docker。

~~~bash
sudo apt-get update &&
sudo apt-get install -y git curl python3 ca-certificates docker.io docker-compose-v2 docker-buildx &&
sudo systemctl enable --now docker &&
sudo docker compose version
~~~

出现 Compose 版本号后，从 GitHub 下载。若目录已存在，先确认以前是否部署过，保留其中的配置和数据。

~~~bash
cd ~ &&
git clone --branch main https://github.com/iqifa/Lunacia.git &&
cd ~/Lunacia/cloud &&
python3 init.py
~~~

## 4. 按向导配置并启动

`init.py` 在本机生成 `.env` 和 `data/private.json`，并让容器使用你的用户 ID 访问数据目录。请先完成初始化，再启动 Docker。

| 向导提问 | 第一次怎么填 |
| --- | --- |
| HTTPS 域名 | 输入 `ai.example.com`，只写域名，不加协议、端口或路径。正式部署不能留空 |
| 现在设置云端模型 | 输入 `y`，按屏幕菜单选择服务商，例如 DeepSeek。没有 API Key 可回车跳过，之后再配置 |
| 模型 ID | 填服务商控制台中已开通的 ID。确认默认值有效时可回车 |
| 服务商 API Key | 只在私密终端粘贴，输入时不显示字符。旧版手机直连时使用的密钥不会自动同步 |
| 输入、输出价格 | 分别填每 **100 万** Token 的人民币价格，均需大于 0。外币请先换算，分档计价可填较高单价 |
| Tavily 搜索 | 可回车跳过。若选择使用 Tavily，请填写密钥和单次检索费用 |

看到「已保存」后执行以下命令。首次构建会下载容器镜像和 Python 依赖。Caddy 会为域名申请并续期证书，详见 [Caddy 自动 HTTPS](https://caddyserver.com/docs/automatic-https)。

~~~bash
cd ~/Lunacia/cloud &&
sudo docker compose config --quiet &&
sudo docker compose up -d --build &&
sudo docker compose ps
~~~

确认 `companion` 和 `gateway` 均在运行。在手机浏览器打开 `https://ai.example.com/health`，或在服务器终端检查。

~~~bash
curl -fsS --retry 8 --retry-all-errors --retry-delay 5 https://ai.example.com/health
~~~

看到 `{"ok":true}` 表示 HTTPS 和云端服务已接通。下一步用真实对话确认模型密钥、模型 ID 和额度。

## 5. 连接后台和安卓手机

在**自己的私密终端**按需单独读取令牌。避免录屏或共享剪贴板，切勿把结果、私钥或 `private.json` 发给他人。请保管好终端回滚记录。

**网页管理台**用下面的管理令牌登录 `https://ai.example.com/admin/`。只复制输出的一行令牌。

~~~bash
cd ~/Lunacia/cloud &&
python3 -c 'import json; print(json.load(open("data/private.json"))["ADMIN_TOKEN"])'
~~~

**安卓手机**打开 Lunacia，在首次连接页或「设置」中找到「云端连接」，服务器地址填 `https://ai.example.com`，末尾不要加 `/api` 或 `/admin/`。使用下面的设备令牌。

~~~bash
cd ~/Lunacia/cloud &&
python3 -c 'import json; print(json.load(open("data/private.json"))["DEVICE_TOKEN"])'
~~~

点击「保存并连接」。图中为安卓连接页，输入框中的示例域名请换成自己的地址。

<img src="cloud-setup.png" width="285" alt="Lunacia 云端连接页面，包含服务器地址、设备令牌和保存并连接按钮">

1. 先发送一句「你好，请回复一句话。」收到真实回复后再继续，这一步会调用付费模型。
2. 在管理台的「安全控制」确认「整理对话记忆」已开。在「记忆与记录」可以查看和修正记忆。程序通常每 6 轮尝试整理一次，单条聊天不会立刻变成长期记忆。
3. 如果只想聊天，到这里就完成了。管理令牌与设备令牌分开使用，服务器重启后不用重新配对。

## 6. 让伙伴自己活动

建议第一个月先设 **400 元总预算**。在「自动调度」里把「固定开销」默认的 60 元改为服务器、域名月均费用和备份等实际合计。若固定开销只有 42 元，剩余 358 元供对话、自主活动和检索使用。程序按你填的单价估算，实际费用以账单为准。也在服务商处设置消费限额或余额告警。

| 管理台入口 | 建议先这样设置 |
| --- | --- |
| 性格与动机 | 只填你在意的性格和边界，可留空自然发展 |
| 自动调度 | 每日自主调用上限先设 10 次，每日主动消息上限 1 条，唤醒间隔 30 至 120 分钟，夜间 23 时至次日 8 时 |
| 安全控制 | 按需打开「主动发消息」。阅读需先用手机导入书籍，检索会按配置尝试 Gemini 原生搜索、Tavily 和免费检索。「申请手机操作」先保持关闭 |
| 自动调度 | 确认各项开关、费用和时区后，再打开「自动运行」并保存 |

默认时区为 UTC+8。需要更改时，在 `cloud/.env` 中增加一行，例如 `UTC_OFFSET=0`，然后运行 `sudo docker compose up -d`。在手机「设置」里开启「后台实时连接与消息提醒」并允许通知。应用会保持实时连接，系统省电策略可能延迟提醒。日常聊天无需开启无障碍服务。

**暂停与急停。** 只想停止自主活动时关闭「自动运行」。需要连聊天一起暂停时用管理台右上角的「急停」或「安全控制」里的「暂停运行」。已发送到服务商的请求仍可能计费。

下图使用模拟数据。首次部署默认关闭自动运行，管理台右侧可以查看本月估算费用和今日调用次数。

![管理台运行总览和预算](admin.png)

## 日常维护

### 备份与恢复

重要记忆保存在 `cloud/data/life.db`，解密密钥 `DATA_KEY` 在 `cloud/data/private.json` 中。**丢失原密钥，旧记忆将无法解密。** 不要把数据目录或令牌传到 GitHub。

1. 备份前在后台关闭自动运行。在服务器执行下列命令短暂停服，将数据库复制到仅当前用户可访问的新目录，再启动服务。最后输出的路径用于下载。若中途断开，请重新登录并执行 `cd ~/Lunacia/cloud && sudo docker compose start`。
2. 用受信任的 SFTP 工具把备份目录下载到加密的离机存储。另行把 `~/Lunacia/cloud/data/private.json` 存到独立加密保管库，记录域名、时区和配置版本。密钥或令牌变更后刷新备份。本机副本无法防范服务器到期或磁盘损坏。
3. 恢复到新机时先安装依赖和取回代码，**在第一次启动前**，用普通用户把原来的 `life.db` 和 `private.json` 放回 `~/Lunacia/cloud/data/`。目录权限设为 700，两个文件设为 600。用同一用户运行 `python3 init.py`，输入域名，模型和搜索问题直接回车保留原配置。检查时区和域名解析，再按第 4 步启动、验证历史记录。迁移时避免两台机器同时自动运行。

~~~bash
(
  set -e
  cd ~/Lunacia/cloud
  umask 077
  backup=$(mktemp -d "$HOME/lunacia-backup-XXXXXXXX")
  sudo docker compose stop
  trap 'sudo docker compose start' EXIT
  cp data/life.db "$backup/"
  git rev-parse HEAD > "$backup/revision.txt"
  printf '数据库备份路径 %s\n' "$backup"
)
~~~

### 换模型或补填搜索密钥

在原目录再次运行向导，**域名直接回车**以保留现有 `.env`。重新填写域名会重写此文件，需补回自定义的 `UTC_OFFSET`。改动私密配置后重启后端。向导会保留原有令牌和数据库密钥。

~~~bash
cd ~/Lunacia/cloud &&
python3 init.py &&
sudo docker compose restart companion
~~~

如需更改域名，先更新 DNS，然后运行向导并改用 `sudo docker compose up -d --force-recreate` 重建容器，[只执行 restart 无法更新环境变量](https://docs.docker.com/reference/cli/docker/compose/restart/)。手机端同步更新地址。手机丢失时可运行 `python3 init.py --rotate-device`，重启后端后重新读取设备令牌。管理令牌可用 `--rotate-admin` 单独轮换。

### 更新代码

先备份并确认可恢复，再下载更新。确认无误后重新检查健康页、手机对话和自动运行开关。

~~~bash
cd ~/Lunacia &&
git pull --ff-only &&
cd cloud &&
sudo docker compose config --quiet &&
sudo docker compose up -d --build &&
sudo docker compose ps
~~~

<a id="trouble"></a>
## 故障排查

| 现象 | 先检查 |
| --- | --- |
| SSH 超时或拒绝登录 | 公网 IP、22 来源、用户名、密钥是否正确。先用云厂商控制台恢复登录 |
| 找不到 docker-compose-v2 | 核实系统是 Ubuntu 24.04，软件源启用了 universe，且 apt 更新成功 |
| 构建卡在拉取镜像 | 检查服务器访问 Docker Hub、PyPI 和 GitHub 的网络与 DNS。不要向陌生镜像服务上传密钥 |
| 提示 QINGYAN_HOST 缺失 | 到 `~/Lunacia/cloud` 再执行 `python3 init.py`，输入完整的裸域名。正式部署勿用 `--empty` |
| 证书错误或超时 | 检查 A 和 AAAA 记录、80 和 443 防火墙规则、现有 Web 服务是否占用端口。不要绕过证书校验 |
| 服务重启或数据目录不可写 | 检查当前账号的 `id -u`、`id -g` 是否与 `.env` 中 QY_UID、QY_GID 一致，确认 data 属于该账号。不要把权限改成 777 |
| 健康页正常但无法聊天 | 检查地址、设备令牌、后台是否已暂停，以及模型 ID、API Key、余额、预算、服务可用地区 |
| 没收到主动消息 | 分别检查自动运行、主动发消息权限、预算、时区、每日上限、手机通知和系统省电限制。伙伴也可能自行选择休息 |

查看容器状态和最近日志。分享报错前遮住凭据、地址和私人内容。

~~~bash
cd ~/Lunacia/cloud &&
sudo docker compose ps &&
sudo docker compose logs --tail=60 gateway companion
~~~

返回 [项目首页](../README.md) · [云端功能和限制](../cloud/README.md)
