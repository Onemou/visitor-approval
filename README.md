# visitor-approval

两个在真实项目里跑过、被抽出来复用的工程件：

1. **`android-keepalive`** — 四层保活的最小可运行示例：前台服务 + 看门狗 + 划掉自恢复 + 开机自启。附带一套**不用 Gradle** 的构建脚本。
2. **`licensing`** — 零依赖的授权后台：激活码生成、校验、停用、续期、在线统计，单个 Node 文件。

两者互不依赖，可以单独拿走用。

---

## 为什么会有这个仓库

这个仓库来自一个真实项目：需要在手机上 7×24 小时持续跑一个循环任务，中途不能断。

做完之后发现，真正困难的不是业务逻辑，而是三件所有"常驻类"安卓 App 都会撞上的事：

- 系统杀后台，把你精心写的循环一起杀掉
- 不用 Gradle 也能构建 APK，避免一堆依赖和插件版本地狱
- App 想收费，最轻量的授权体系长什么样

业务部分留在私有代码里，这三件抽出来放在这儿。

---

## android-keepalive

### 四层保活

| 层 | 机制 | 解决的问题 |
|---|---|---|
| 1 | **前台服务** + 常驻通知 | 进程优先级提到前台，常规内存回收不先动它 |
| 2 | **AlarmManager 看门狗**（60 秒） | 进程被杀后，系统仍会到点投递广播，把服务拉回来 |
| 3 | **`onTaskRemoved` 延迟 5 秒自恢复** | 用户从最近任务划掉 App 的瞬间抢一步 |
| 4 | **`BOOT_COMPLETED` 开机自启** | 手机重启后接着跑 |

外加一个兜底：`onDestroy` 里再排一次 10 秒后的恢复，防止服务被系统回收时链条断掉。

### 几个不显眼但关键的细节

**为什么看门狗必须用 AlarmManager，不能用 Handler/Timer？**
用户划掉 App 时整个进程被直接杀掉，内存里所有定时器一起消失。只有 `AlarmManager` 的闹钟由系统掌管——进程死了照样到点发广播，广播再把服务启动起来（冷启动）。这是唯一能跨进程死亡的机制。

**Android 12+ 精确闹钟要授权。**
`canScheduleExactAlarms()` 返回 false 时退化成 `setAndAllowWhileIdle`，仍然会响，只是不保证精确到秒。没有硬等权限。

**Android 13+ 通知要显式申请。**
不申请 `POST_NOTIFICATIONS`，前台服务的通知会被静默丢弃，用户看不到状态，会以为没在跑。

**国产 ROM 还有第三道门。**
小米、华为、OPPO、vivo 的"自启动 / 后台运行"开关不在标准 API 里，只能引导用户去应用详情页手动打开。代码里给了入口，剩下靠用户。

### 验证方法

装上去，点"开始守护"，然后把 App 从最近任务划掉。

**十秒内通知栏应该自己回来。** 不回来就是某一层没生效——通常是电池优化没关，或者 ROM 的自启动没允许。

### 构建（不用 Gradle）

```powershell
.\build.ps1 -Jdk "C:\path\to\jdk-17" -Sdk "C:\path\to\android-sdk"
```

需要什么：
- JDK 17 或更高（有 `javac`、`keytool`、`jar`）
- Android SDK（`build-tools` + 一个 `platforms/android-XX`）

脚本做四件事：`aapt2 compile/link` → `javac` → `d8` → `zipalign` + `apksigner`。

**平台和 build-tools 都自动取已装的最高版本**，不写死。版本号从 `AndroidManifest.xml` 读，不用改两处。

正式打包时：

```powershell
.\build.ps1 -Jdk ... -Sdk ... -Release -Ks "my.keystore" -KsPass "密码"
```

调试构建会自动生成 `debug.keystore`，仅限本地调试，**绝对不能用于上架**。

---

## licensing

零依赖 Node 授权后台，单文件，只用 `http` / `fs` / `crypto`。

```bash
node server.js
```

启动后打印管理页地址：

```
http://127.0.0.1:8088/?k=<自动生成的管理口令>
```

### 校验接口

```
GET /verify?code=VR-XXXX-XXXX-XXXX&acc=<用户的账号>
```

返回：

```json
{
  "ok": true,
  "msg": "正常",
  "plan": "trial",
  "expire": "2027-01-08",
  "left": 7,
  "sig": "d9a969eefaddcab4"
}
```

`sig` 是对 `code|ok|expire` 做 HMAC-SHA256 后取前 16 位。客户端核对它，**就能识别中间人伪造的响应**——改包容易，改对签名难。

### 四种状态

| 情况 | 返回 | 客户端应该怎么做 |
|---|---|---|
| 正常 | `ok:true` + 剩余天数 | 进付费功能 |
| 码不存在 | `ok:false「激活码不存在」` | 提示输错 |
| 已到期 | `ok:false「授权已到期」` | 引导续费 |
| 被停用 | `ok:false「授权已停用」` | 退回免费模式 |
| 绑了别的账号 | `ok:false「此码绑定的是另一个账号」` | 提示一码一账号 |

**停用不锁死。** 设计上刻意让它退回免费模式而不是弹窗崩溃——客户欠费时你希望他还能用基础功能，而不是跑去应用商店给你打一星。

### 设计上的几个取舍

**绑账号，不绑设备。** 换手机不该让客户来找你，借给别人用才该失效。设备指纹方案看着更严，实际上只会制造客服工单。

**密钥不进源码。** 首次启动随机生成并写入 `data.json`，也可以用环境变量 `VR_SECRET` 覆盖。源码公开不等于密钥公开。

**一个 `data.json` 就是全部数据。** 客户量在几百以内，数据库是过度设计。拷走这个文件就是备份。

**激活码不用 `I O 0 1`。** 客户会手抄、会电话报给你。少几个字符，少一堆"是零还是一"的沟通。

---

## 目录

```
visitor-approval/
├── android-keepalive/
│   ├── AndroidManifest.xml
│   ├── build.ps1
│   ├── java/com/example/keepalive/
│   │   ├── MainActivity.java      开关界面 + 权限引导
│   │   ├── LoopEngine.java        后台循环线程（业务插槽在这）
│   │   ├── LoopService.java       前台服务（第 1 层）
│   │   ├── Watchdog.java          闹钟看门狗（第 2 层）
│   │   ├── WatchdogReceiver.java  闹钟响应
│   │   ├── BootReceiver.java      开机自启（第 4 层）
│   │   └── Prefs.java             开关状态
│   └── res/
└── licensing/
    ├── server.js      单文件后台
    └── admin.html     管理控制台
```

---

## 已知限制

- **保活不是绝对的。** 系统级省电策略、厂商的激进清理都会突破这些机制。真要做到长期稳定，正规做法是引导用户加白名单，而不是跟系统对抗。
- **`data.json` 没有并发保护。** 单进程写完整个文件，几千个客户端以内没问题，再多该换真正的存储。
- **授权校验依赖网络。** 客户端应当做断网宽限（比如 7 天），否则用户在地铁里就被踢出付费功能，体验很差。
- **示例 App 的业务循环是假的**（每 5 秒心跳 +1）。换成真实业务时注意：网络请求别放在主线程，`LoopEngine` 的 tick 已经在工作线程上了。

---

## License

MIT，见 [LICENSE](LICENSE)。
