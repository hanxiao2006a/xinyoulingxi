# 星有灵奇 v1.0.0 安卓端源码

远程控制软件「星有灵奇」安卓端：主控 + 被控一体，纯 Java（免 Kotlin 插件），
无第三方依赖（HttpURLConnection + org.json + MediaProjection + AccessibilityService）。
按钮全部等分对称（每行 LinearLayout weight 均分，单按钮拉满整行），无假按钮。

## 更新内容说明（v1.0.0 首版）

- 登录记住：账号 token 本地保存，授权一次后打开直连（不存明文密码）。
- 本机注册为被控设备（platform=android）+ 每 15 秒心跳保在线。
- 设备列表无上限，显示在线/离线，点设备开会话。
- 会话画面轮询拉帧显示；触摸按画面比例换算（扣除黑边）发 tap/swipe 命令；
  返回/主页/最近任务 key 命令；文字发送；文件选择上传。
- 被控：MediaProjection 截屏（宽≤720、JPEG、约 2 帧/秒）上传帧；
  轮询命令并用无障碍手势执行 tap/swipe/key/text。
- 热更新：启动静默 + 手动检查 /api/version，有新版弹窗打开 android_url 下载。
- 帮助与权限说明、联系作者（点按复制 QQ，长按开发者文档可复制/分享）、系统分享、复制信息。
- 外接键盘快捷键：F5 刷新设备、Ctrl+U 检查更新、Ctrl+L 聚焦账号。

## 目录结构

```
android/
├── settings.gradle / build.gradle / gradle.properties
├── gradle/wrapper/gradle-wrapper.properties   （Gradle 8.7；wrapper jar 需 Android Studio 导入时生成）
└── app/
    ├── build.gradle        （AGP 8.5.2，compileSdk/targetSdk 34，minSdk 26，Java 17）
    └── src/main/
        ├── AndroidManifest.xml
        ├── res/values/strings.xml
        ├── res/xml/accessibility_service_config.xml
        └── java/com/xingyoulingqi/remote/
            ├── MainActivity.java               主控+被控界面与全部交互
            ├── ApiClient.java                  中继 HTTP JSON 客户端
            ├── Store.java                      登录/设备身份持久化
            ├── CaptureService.java             被控截屏前台服务（帧上传+命令轮询+心跳）
            └── ControlAccessibilityService.java 被控命令执行（手势/global action/填字）
```

## 构建

1. 用 Android Studio 打开本目录（首次导入会生成 gradle-wrapper.jar 并下载 Gradle 8.7 / AGP 8.5.2），
   或本机装好 JDK 17 + Android SDK 34 后在 Android Studio 里 Build APK。
2. 命令行（wrapper jar 生成后）：`./gradlew assembleDebug`
   产物 `app/build/outputs/apk/debug/app-debug.apk`。
3. 正式分发建议固定签名 keystore 再出 release，否则每次 debug 包签名不同、无法覆盖安装。
   本源码未内置任何 keystore/密码。

## 中继协议（base 可填，如 http://192.168.1.10:8787 或 https://域名）

| 接口 | 鉴权 | 请求 | 返回 |
|---|---|---|---|
| POST /api/account/login | 无 | {username,password} | {token} |
| POST /api/device/enroll | Bearer 账号 token | {name,platform:"android"} | {device_id,device_token} |
| POST /api/device/heartbeat | 无（body 带 device_token） | {device_token} | — |
| GET /api/devices | Bearer | — | {devices:[{device_id,name,platform,online}]} |
| POST /api/session/open | Bearer | {device_id} | {session_id} |
| POST /api/command | Bearer | {session_id,type,payload} | — |
| GET /api/session/frame?session_id= | Bearer | — | {image(base64),w,h} |
| POST /api/device/frame | 无（body 带 device_token） | {device_token,session_id,image,w,h} | — |
| GET /api/device/commands?device_id=&device_token= | 无 | — | {commands:[{id,type,payload}]} |
| POST /api/file/upload | Bearer | {session_id,name,data(base64)} | — |
| GET /api/version | 无 | — | {version,android_url,notes} |

命令 payload 约定（本端发出/执行的格式）：

- `tap`：{x,y（0~1 比例）,px,py,frame_w,frame_h}；被控端 x/y>1 时按像素坐标执行，兼容两种。
- `swipe`：{x1,y1,x2,y2（0~1 比例）,duration_ms,frame_w,frame_h}
- `key`：{key:"back"|"home"|"recents"|"notifications"|"quick_settings"|"power_dialog"}
  （主控界面提供返回/主页/最近任务三个按钮，其余 key 被控端已支持、主控可按需加按钮）
- `text`：{text}，被控端填入当前焦点输入框（不支持设文本时走剪贴板粘贴）。
- 被控端另兼容 `mouse`（按 tap 执行）与 `session_start`（仅学习 session_id）。

## 权限说明

- INTERNET / ACCESS_NETWORK_STATE：连接中继。
- FOREGROUND_SERVICE / FOREGROUND_SERVICE_MEDIA_PROJECTION：被控截屏前台服务，
  运行期间通知栏常驻，用户随时可见可停。
- POST_NOTIFICATIONS（Android 13+）：显示被控运行通知，可拒绝。
- WAKE_LOCK：被控期间防 CPU 休眠冻结帧上传/命令轮询（最长 4 小时自动释放）。
- 截屏授权（MediaProjection）：每次开始被控系统弹窗确认，App 无法偷偷截屏。
- 无障碍服务：必须用户在系统设置手动开启；只执行点击/滑动/按键/填字，
  不采集屏幕文字上传；关掉开关即立即停止远程操作。
- 文件：只读取用户在系统文件选择器里亲手选中的文件，不申请存储/相册权限。
- usesCleartextTraffic=true：为了能填局域网 http 中继地址。公网请用 https，
  否则密码/token 明文传输。

## 诚实限制（未编译/协议/系统）

- **本源码未编译出 APK**：编写环境无 JDK/Gradle/Android SDK，只做了静态自查
  （括号配平、接口对照、清单核对）。需在 Android Studio 导入后首次构建验证，
  有编译报错按报错修，不要当作已真机验证。
- 画面是 JPEG 帧轮询（被控约 2 帧/秒、主控约 0.7 秒拉一帧），不是 WebRTC，
  延迟明显，适合操作类远程，不适合视频/游戏。
- 协议里被控端没有接口得知当前 session_id：本端从命令的 session_id /
  payload.session_id 学习，学到前帧上传 session_id 传空字符串、靠 device_token 路由；
  主界面也可手动填。**中继服务端需确认能按 device_token 把帧路由到对应会话**，
  否则开会话后可能看不到画面——这是协议层待确认项，不是安卓端能单独解决的。
- 协议无「关闭会话」接口：断开只是本机停止拉帧，服务器会话按服务端规则过期。
- 文件单次 JSON base64 上传，上限 20MB（超限明确报错，不假装能传）。
- 锁屏界面、银行/支付类 App 的安全页面，系统禁止截屏与无障碍操作，无解。
- 部分国产 ROM 杀后台：被控前需把本 App 设为电池不优化/允许自启动，
  否则息屏或切后台后可能掉线（心跳与帧上传停止，设备显示离线）。
- token 存在本机 SharedPreferences（私有模式，allowBackup=false）；
  root 设备上可被读出，介意者请勿在 root 机上登录重要账号。
