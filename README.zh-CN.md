<p align="center">
  <a href="README.md">English</a> · <b>简体中文</b>
</p>

# RexPocket

终端多路复用器 [Rex](https://rex.app) 的 Android 客户端。它把你自己的 Rex 服务器上的所有会话一直列到标签页，
点开任意窗格就是一个全屏终端，直接输入。它只和你的 Rex 通信，不经过任何第三方——可以走局域网、
通过 App 内置的 Tailscale 节点走你的 tailnet，或者走电脑自己的 SSH 服务。

| 主页 | 终端 | 夜间终端 |
| --- | --- | --- |
| ![主页](docs/screenshots/home-zh.png) | ![终端](docs/screenshots/terminal-zh.png) | ![夜间终端](docs/screenshots/terminal-dark-zh.png) |

在平板（包括 OPPO Pad mini）或桌面窗口里，列表常驻在打开的窗格旁边——切换会话或标签页不必离开正在看的终端，底部的按键栏也只是一手可及的宽度。

| 平板：列表与窗格并排 | 平板：设置面板 |
| --- | --- |
| ![平板](docs/screenshots/tablet-panes.png) | ![平板上的设置面板](docs/screenshots/tablet-sheet.png) |

| 设置 | 配色主题 | 标签页 |
| --- | --- | --- |
| ![设置](docs/screenshots/settings-zh.png) | ![配色主题](docs/screenshots/themes-zh.png) | ![标签页](docs/screenshots/tabs-zh.png) |

设置按主题分成一页页，列表下面是搜索框；配色主题是三套终端调色板，每条用它带来的颜色显示；
一个会话的标签页以预览卡片组成的网格打开。

| 切换窗格：这个窗格在标签页的哪儿 |
| --- |
| ![窗格位置](docs/screenshots/pane-hint-zh.png) |

手机上一次只显示一个窗格，两种分屏看起来一样。切换后的一瞬间，角落会按比例画出这个标签页的布局，
正在看的窗格填色——形状取自 Rex 随窗口上报的布局树，跨两行的窗格就画成跨两行。

## 功能

- **所有主机、会话、标签页都在一个页面。** 每个标签页显示里面跑的是什么——pi、Claude、Codex、其他编程
  Agent、编辑器还是 shell——配上各自的图标和程序设置的标题；有程序在运行或在等你时，图标上会有一个蓝点。
  所有已保存的主机默认同时保持监听，支持按主机单独断开或重连（手动断开会在重启后保留），每台主机也可以选配一个图标。
- **真正的终端。** 窗格由 Ghostty 的终端模拟器绘制，数据来自 Rex 自己的流：先是整个终端的快照，
  之后是实时输出。颜色、回滚历史、全屏程序都和桌面上一模一样，还支持内联 Kitty 图形（例如 `pi` 渲染的图片）、
  清晰的几何制表符与方块元素、SGR 下划线样式与颜色、OSC 52 / 5522 剪贴板集成、OSC 133 提示符跳转与整段输出选中、
  程序启用时的 DEC 1004 焦点上报，以及高延迟链路（`>= 80 ms`，如 DERP）主屏幕下的自适应本地 ASCII 回显预测。
- **为手机设计。** 默认直接输入进窗格；也可从按键栏展开可选的多行**消息输入框**，方便中文输入法、语音输入或较长的
  Agent 提示词。底部浮动的 dock 分为三组胶囊：左侧是**命令面板**和**消息输入框**；中间是可横滑的快捷键栏
  （默认包含 `esc`、`Tab`、`ctrl`、`C-c`、回车、`/`、`-`、`|`、`~`、粘贴和回形针）；右侧是方向摇杆
  （轻点固定十字方向键，拖到边缘可连发）和键盘开关。按键栏可在「设置 → 键盘 → 自定义按键栏」里增删和排序，
  包括 `Shift`、`Alt` 等内置按键以及自定义文本或快捷键。按住 `ctrl` 可选 `C-c` `C-d` `C-z` `C-r` `C-l`
  `C-a` `C-e` `C-w` `C-j`。分屏一次显示一个窗格，用下方的切换条在窗格之间切换，切换后窗格角落会短暂显示小图，
  告诉你它在标签页的哪个位置。**主屏幕窗格只滑动、不改尺寸**——窗格只往上挪到让最底一行内容留在键盘之上，
  顶部提示符不会被顶出屏幕，里面的程序也不会因为键盘进出而重画；而在剩余行数足够（至少 10 行）时，由手机接管的
  备用屏幕程序（如 `vim`、`htop` 或全屏 TUI）会自动调整尺寸以适应软键盘上方空间。**接上实体键盘时 dock 会收起**，
  因为那些键它本来就有；粘贴和发文件仍在菜单里，也可在「设置 → 键盘」里设为始终显示。
- **命令面板与快捷指令。** 从终端 dock 打开命令面板，可运行保存的快捷指令/代码片段（在「设置 → 键盘 → 快捷指令」管理）、
  切换会话或标签页、执行终端操作（如跳转提示符或滚到顶部/底部），以及调用服务端提供的动作（如 Lua 或 Leaf 动作）。
  服务端发起的交互提示（`rex.ui`）会以原生面板呈现。
- **链接。** 长按程序输出的链接（包括程序设置的超链接），可以打开、复制或分享。
- **文件和图片。** 从手机选择任意文件，发送到正在看的窗格。Rex 把文件存在电脑上，并自己输入它的路径，所以截图可以直接送进 Agent 的提示词。
- **配色主题。** 三套终端调色板——跟随外观、Slate 深色、Dracula——在「设置 → 配色主题」里选，
  每条用它自己的背景和光标颜色显示；跟随外观时窗格跟着 App 一起变。
- **字体与光标。** 在「设置 → 终端」里可以使用内置的 Roboto Mono Nerd Font，下载 JetBrains Mono Nerd Font，
  或导入本地的 `.ttf`/`.otf` 等宽字体；内置霞鹜文楷等宽轻便版（LXGW WenKai Mono Lite）
  作为 CJK 回退字体。同时可设置光标样式（方块、竖线或下划线）、闪烁，以及开启**强制样式**以忽略远端程序的修改请求。
- **标签页网格。** 一个会话的标签页以卡片网格打开：最前面的程序、工作目录、每个窗格一行（程序和状态），
  以及这个标签页在等什么。末尾的卡片新建标签页，长按卡片是这个标签页的操作，长按切换条上的窗格胶囊是那个窗格的操作。
- **后台提醒。** 可选：App 在后台时保持连接，程序等你批准、回答、登录或出错时发通知，点通知直接打开那个窗格。
- **和桌面同时用。** 手机只占它正在显示的那个窗格，并按手机尺寸显示；桌面停在它自己的标签页上。
  **交还** 把窗格还给桌面，直到你再 **接管**。
- **无论是否安装 Tailscale 都能上 tailnet。** App 默认自带一个 `tsnet` Tailscale 节点，用 MagicDNS 名字或
  `100.x` 地址就能连到主机，也不占手机唯一的 VPN 位置。如果已经在使用官方 Tailscale App，可在「设置 → Tailscale」
  切换为**外部 Tailscale**模式。
- **通过 SSH 添加主机。** 填 `ssh://host`，再填用户名并使用 App 唯一的 SSH 密钥（在「设置 → 远程主机 →
  SSH 密钥」管理：生成 Ed25519 密钥或导入已有密钥，或留空以使用 Tailscale SSH），就能通过机器本来就在跑的 SSH 服务连到 Rex，不用对外开放 Rex 端口。
  第一次连接会显示并记住主机密钥；密钥变了会停下，等你确认。使用内置 Tailscale 节点时，tailnet 地址仍然走内置节点。
- **知道自己旧了。** 每天启动时（以及点设置 › 关于时）去 GitHub releases 查有没有新版本，有就提示；
  你不点就不下载，安装前 Android 只会问一次权限。更新通道决定什么算新版本：**稳定**只收正式版，**尝鲜**收
  最新发布的构建，alpha 和 beta 也算；没选过的安装跟着自己来源那条通道走。
- **浅色与深色**默认跟随手机，也可在「设置 → 外观」中选择浅色或深色。界面支持英文和简体中文。

## 电脑端设置

Rex 要能从手机访问到：局域网、tailnet，或者 SSH 都可以。

**局域网。** 用明文端口启动 Rex：

```sh
rex server start --extra-listen :7297 --allow-anonymous
```

能访问这个端口的人就能完全控制这个 Rex，所以只在你信任的网络里打开它。

**tailnet。** 在电脑上打开 Rex 内置的 Tailscale，它会用自己的 MagicDNS 名字通过 HTTPS 提供 Rex，
路由器上什么都不用开。

**SSH。** 在电脑上装好 Rex（`rex server install` 就会装好），让非交互登录也能运行 `rex`
（App 也会去 `~/.local/bin` 找）。路由器上什么都不用开：App 通过机器自己的 SSH 服务连进去。 传输层的完整设计见
[docs/design/ssh-hosts.md](docs/design/ssh-hosts.md)。

## 使用

1. **添加主机。** 列表下面的 **添加主机**，或者设置 › 远程主机，填地址以及可选的别名和图标就行：
   - `192.0.2.10`——明文，7297 端口
   - `192.0.2.10:7300`——换个端口
   - `my-mac.tail1234.ts.net` 或 `100.x` 地址——走 Tailscale，443 端口，TLS
   - `ssh://192.0.2.10` 或 `ssh://my-mac.tail1234.ts.net`——走那台机器的 SSH 服务，
     填用户名（在设置 › 远程主机 › SSH 密钥里配置 App 的 SSH 密钥，或走 Tailscale SSH）；第一次连接会让你确认主机密钥

   输入框下面那行会显示 App 打算怎么连。
2. **tailnet 主机要先加入 tailnet。** 设置 › Tailscale，给手机起一个节点名并保存。App 会打开一次
   登录页，之后内置节点随 App 启动。如果已经在使用官方 Tailscale App，改为切换为**外部 Tailscale**即可。
3. **打开标签页。** 在主页点一个标签页。会话旁边的加号新建标签页，主机的菜单里可以新建会话。
4. **终端里：**
   - 点窗格开始输入。拖动查看回滚，双指缩放改字号，长按选中（点**整段**可选中 OSC 133 命令的输出）；长按链接可以打开它。
     使用实体键盘时，按 `Ctrl+Shift+Up/Down` 可在 OSC 133 提示符间跳转。
   - 横滑中间的快捷键栏查看其余按键，或在「设置 → 键盘 → 自定义按键栏」里自定义和排序。轻点方向摇杆可固定十字方向键，
     拖到边缘可连发方向键。点闪电图标打开命令面板，点输入图标展开多行消息输入框。点一次修饰键用于下一键，快速点两次锁定，
     再点解除。长按回车换行；按住 Ctrl 滑选组合键。锁定 Shift 会作用于所有连发方向键；单次 Shift 仅作用于第一个。
   - 标题左侧的分页按钮打开这个会话的标签页网格，会话名打开会话列表。
   - 左右滑动，或用窗格下方的切换条，在分屏的窗格之间切换。
   - 菜单里是发送文件、粘贴、下方分屏、重命名会话和结束会话。窗格条上的 `+` 在你正在看的窗格右侧分屏；
     长按窗格胶囊可以重命名或关闭那个窗格。
5. **主页上，** 主机筛选按钮可在**全部主机**、**在线主机**或手动**已选主机**之间切换（隐藏主机不会断开连接）；
   眼睛按钮只保留有程序在运行或在等你的标签页；搜索可以过滤主机、会话和标签页。通过主机菜单可单独断开或重连主机，
   手动断开会在重启后记住。
6. **后台提醒：** 设置 › 通用 › 后台提醒，并允许通知。监听期间会有一条静默通知，点其中的 **停止** 可关闭提醒。
   重启手机后 App 不会自己启动；Android 的省电策略可能让提醒延迟。

## 反馈问题

App 会把最近几小时的日志留在手机上，所以问题发生之后再报也没问题。

1. **设置 › 开发者与诊断。** 行尾显示 `关闭` 时，App 只保留最近几小时的日志；显示 `记录中` 说明正在录制。
2. 问题已经出现过，就点 **分享报告**，把文件附到 issue 里。只有在操作时才出现的问题，点 **开始记录**，
   复现一次，再回来点 **停止并分享**。
3. **查看报告** 会显示报告的末尾部分，与发送出去的一致，发之前可以先读一遍。
4. **提交 issue** 会把同一份报告复制到剪贴板并打开 issue 页面：粘贴进去，写一下当时在做什么，
   如果分享了文件就一起附上。

报告里有 App 版本、手机、你的主机、连接做了什么，以及 App 自己的日志——最近几小时的，加上你录制的那一段。
地址和主机名会替换成 `<hidden>`；标签页标题、窗格里打印的内容、你输入的内容都不会出现。它是纯文本，
发之前可以先看一眼。

## 工作原理

- **控制连接。** 一条 WebSocket 连 `/api/control`（`rex.control.v1`）。App 订阅 Rex 的事件，会话的
  标签页、每个程序的状态、标题和 shell 所在目录都在变化时推送过来；全部加载完成后挂起等待新事件（仅在有
  缺失视图或状态时按 30 秒间隔重试）。请求并行发送；键盘输入单独排一个队，按下的键会按顺序到达程序。
- **窗格。** 第二条 WebSocket 连 `/api/data`（`rex.data.terminal.v1`），先传终端的 `GHOSTSNP` 快照，
  再传输出。流断开后从最后一个字节续传；空闲的窗格不产生流量。在往返延迟 `>= 80 ms` 的链路上，当主屏幕开启远端回显时，
  会用不修改终端状态的覆盖层预测 ASCII 输入，并在每帧到达时校对。
- **窗格归属。** 手机只用 `session.own_block` 占住屏幕上的那个窗格，于是 Rex 按手机的尺寸显示它。
  在标签页和窗格之间切换只发生在手机上，Rex 的当前标签页仍然归桌面。桌面接管正在显示的窗格时，
  手机会主动让渡（不会反复抢回）；交还的窗格一直归桌面，直到你手动点 **接管**。
- **SSH。** 每条 HTTP 或 WebSocket 连接都是一条 SSH exec 通道，在里面运行
  `rex __internal dial-stdio`，把标准输入输出接到那台机器上 Rex 自己的 Unix socket。App 记住第一次
  看到的主机密钥，之后每次连接都比对；密钥变了就不再重试，等你确认新的。主机直连，地址在 tailnet 上且处于内置模式时
  走内置的 Tailscale 节点。
- **Tailscale。** 默认使用官方的 `tailscale.com/tsnet` 库，跑在用户态，前面是回环地址上的 SOCKS5 代理，
  只有 App 自己的连接走它。节点的 UDP 绑定在手机的 Wi-Fi 或移动网络上，在 VPN 允许 App 绕过时会绕开 Clash
  这类代理 VPN，这样才能打通直连。切换到**外部 Tailscale**模式后，流量会改走系统里的官方 Tailscale App。

### 让 tailnet 更快

从移动网络连到家里路由器后面的电脑时，Tailscale 常常退回到国外的 DERP 中转，每次往返要几百毫秒。
要么让电脑能被直接访问（路由器开 UPnP 或 NAT-PMP，或者给它的 Tailscale UDP 端口做端口映射），
要么在离你近的地方自建一个 DERP 服务器或 peer relay 并加进 tailnet。App 不需要任何改动。

## 构建

需要 JDK 17 和 Android SDK（platform 37.2）。

```sh
./gradlew :core:test :app:assembleDebug
```

每次推送到 `master` 和每个 pull request 都会跑
[.github/workflows/ci.yml](.github/workflows/ci.yml)：单元测试、lint、debug 构建、16 KB 对齐检查和 `tailnet/` 的 Go 测试。

APK 在 `app/build/outputs/apk/debug/`；`:app:assembleDev` 会构建可与签名正式版并存的开发版 APK
（`me.leaver.rexpocket.dev`，已禁用自更新）；`:app:assembleRelease` 会构建一个用发布密钥签名的版本（见下文「发布」）。只构建
arm64-v8a。`app/libs/tailnet.aar` 已经放在仓库里，它由 `tailnet/` 这个 Go 模块构建，`tailscale.com` 的版本
由其 `go.mod` 锁定；要重新构建，运行 [tools/build-tailnet.sh](tools/build-tailnet.sh)。`core` 里的集成测试连接 `127.0.0.1:7297` 上的 Rex
（可用 `REX_TEST_HOST` / `REX_TEST_PORT` 修改），没有 Rex 时会跳过。 SSH 测试需要 `REX_SSH_HOST`、`REX_SSH_USER` 指向一台机器，并用 `REX_SSH_KEY` 给出私钥文件才会运行；`REX_SSH_PORT`、`REX_SSH_HOST_KEY`、`REX_SSH_KEY_PASSPHRASE`、`REX_SSH_SOCKS` 可选。

### 发布

应用从自己的 GitHub release 自更新，而 Android 只允许用和已安装应用同一把密钥签名的更新覆盖安装。所以**无论在哪台电脑构建，每个版本都用同一把密钥签名**；用其他密钥签的版本不能覆盖安装，只能先卸载，而卸载会清除应用里的主机和 tailnet 登录。

1. 在未跟踪的 `local.properties`（或 Gradle 属性、环境变量）里告诉 Gradle 密钥在哪，相对路径从项目根目录算：
   ```properties
   REXPOCKET_KEYSTORE=release.keystore
   REXPOCKET_KEYSTORE_PASSWORD=...
   REXPOCKET_KEY_ALIAS=...
   REXPOCKET_KEY_PASSWORD=...
   ```
2. 在 `app/build.gradle.kts` 里提高 `versionCode` 和 `versionName`，以 `build: release <version>` 提交。
3. 推送标签：`git tag v<version> && git push origin v<version>`。`Release` 工作流在 GitHub 上构建并签名 APK，然后发布带 `RexPocket-<version>.apk` 的 GitHub release；release 正文取自发布提交的提交说明。带预发布后缀的版本（`-alpha1`、`-beta2`、`-rc1`）会标为 pre-release：已安装的正式版只接受正式版。不要替换已发布 release 的 APK，修复就发新版本；标签上已经有 release 时工作流会中止，只有手动运行并勾选 `replace` 才能越过。
4. 工作流从仓库 secrets 取密钥，在 Settings → Secrets and variables → Actions 里设置一次：`REXPOCKET_KEYSTORE_BASE64`（密钥库文件的 base64）、`REXPOCKET_KEYSTORE_PASSWORD`、`REXPOCKET_KEY_ALIAS` 和 `REXPOCKET_KEY_PASSWORD`，再加一个 `REXPOCKET_CERT_SHA256` 变量存放证书的 SHA-256。标签与 `versionName` 不一致会中止，APK 证书与该摘要不一致也不会发布，所以不可能用一把无法覆盖安装的密钥发版。在自己电脑上构建发布版仍按第 1 步。

## 致谢

- [Rex](https://rex.app)，由 [Superlogical](https://superlogical.com) 开发——多路复用器本身、它的 API
  和会话模型。
- [Ghostty](https://ghostty.org)，由 Mitchell Hashimoto 及贡献者开发，MIT——终端模拟器：App 构建的是它
  官方的 libghostty-vt，许可证见 `app/src/main/assets/licenses/Ghostty-MIT.txt`。
- [Tailscale](https://github.com/tailscale/tailscale)，Tailscale Inc. 及贡献者，BSD-3-Clause——App 内的
  Tailscale 节点就是它的 tsnet 库。
- [JSch](https://github.com/mwiede/jsch)，JCraft, Inc. 及贡献者，Revised BSD——SSH 客户端。
  [eddsa](https://github.com/str4d/ed25519-java)，Str4d 及贡献者，CC0——Android 自带的安全提供者
  没有给 JSch 的 Ed25519 实现。
- [Material Symbols](https://github.com/google/material-design-icons)（Rounded），Google，Apache
  License 2.0——界面图标。内置的程序图标用于标识支持的编程 Agent，常见工具和 shell 使用自绘图标，其余程序回退为首字母。
