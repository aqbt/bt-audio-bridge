# BT 音频桥 (BtAudioBridge)

把**手机的任意系统音频**实时转发到 **OPPO Watch 3（Android 11）** 的扬声器播放。

> 因为手表的 A2DP Sink 被厂商关闭，无法当作标准蓝牙音响使用，本项目改用**自定义蓝牙 RFCOMM 数据通道**传输 AAC 音频流，**无需 root**。

---

## 功能

| 功能 | 说明 |
|---|---|
| 系统音频转发 | 手机端任意应用的声音（音乐/视频/播客/游戏）实时传到手表 |
| 双传输通道 | 蓝牙 RFCOMM（默认）/ WiFi TCP 可选 |
| AAC 硬件解码 | 手表端优先使用 `c2.qti.aac.hw.decoder`，省电 |
| 静音自动暂停 | 检测到无声时停止编码与发送，减少射频与功放功耗 |
| 音量调节 | 手表界面、通知栏均可调（控制 `STREAM_MUSIC`） |
| 通知栏控制 | 发送端「停止」；接收端「音量－/音量＋/停止」 |
| 记忆设备 | 记住上次连接目标，一键重连 |
| 状态回显 | 等待连接 / 已连接 / 播放中 / 已断开，含传输量统计 |

---

## 架构

```
手机端 (Sender)                          手表端 (Receiver)
──────────────────────                   ──────────────────────
MediaProjection 授权                      RFCOMM ServerSocket 监听
      ↓                                         ↓
AudioPlaybackCapture                      读取分帧数据
（采集系统音频 44.1kHz 立体声）                  ↓
      ↓                                   MediaCodec AAC 解码
静音检测 (VAD)                                    ↓
      ↓                                   AudioTrack → 扬声器
MediaCodec AAC-LC 编码 96kbps
      ↓
BluetoothSocket (RFCOMM)  ───────────→
```

### 帧协议

每个数据包 = `[1 字节类型][4 字节大端长度][负载]`

| 类型 | 值 | 含义 |
|---|---|---|
| `T_CONFIG` | 1 | AAC 的 AudioSpecificConfig（csd-0），连接后首包 |
| `T_FRAME` | 2 | 单个 AAC 音频帧 |

RFCOMM 使用自定义 UUID `8ce255c0-200a-11e0-ac64-0800200c9a66`，SDP 服务名 `BtAudioBridge`；TCP 模式监听 `8899` 端口。

---

## 为什么不用标准 A2DP

实测手表（OWW212 / Android 11）的蓝牙协议栈状态：

```
A2DP Source State: Enabled      ← 可以把手表声音发给耳机
A2DP Sink State:   Disabled     ← 不能接收手机声音当喇叭
Profile: A2dpService / HeadsetService / HeadsetClientService / PanService
```

`A2dpSinkService` 未注册，`profile_supported_a2dp_sink` 是 Bluetooth APK 的编译期配置，**无 root 无法开启**。

音频 HAL 层其实支持（`/vendor/etc/a2dp_audio_policy_configuration.xml` 中声明了 `BT A2DP In` 输入通路），但协议栈没开，等于有路无门。

---

## 限制

| 限制 | 原因 |
|---|---|
| 每次会话需授权一次「录制或投放」 | Android 10+ 的 `AudioPlaybackCapture` 强制要求 MediaProjection token，无法绕过（已验证 Shizuku / shell 权限也不可行） |
| 延迟约 200~400ms | 编码 + 蓝牙传输 + 解码缓冲，适合听歌，不适合看视频对口型 |
| 码率 96kbps | 受 RFCOMM 实际吞吐（约 1~1.5Mbps）与手表解码能力限制 |
| 部分应用无声 | 应用主动声明禁止被录制（`setAllowedCapturePolicy`），属系统级限制 |

### 关于 Shizuku

实测结论：**Shizuku 无法替代 MediaProjection**。

```
shell 持有 CAPTURE_AUDIO_OUTPUT = granted=true
AudioRecord(REMOTE_SUBMIX) 创建成功 state=1
但 read() 返回 0 字节 —— 无数据
shell 未持有 MODIFY_AUDIO_ROUTING（signature 级）
```

Android 10+ 采集系统音频依赖动态 `AudioMix`，注册该 Mix 需要 `MODIFY_AUDIO_ROUTING`，只有 system_server 持有；MediaProjection 的本质就是系统代你完成这次注册。

---

## 使用

### 1. 安装

从 [Releases](../../releases) 下载 `BtAudioBridge.apk`，手机与手表**都装同一个包**（单 APK 双角色）。

```bash
adb install -r BtAudioBridge.apk
```

### 2. 连接（顺序不能反）

1. **手表**：打开 App → `接收端（手表）` → `蓝牙接收`，显示 `等待手机连接(蓝牙)…`
2. **手机**：打开 App → `发送端（手机）` → 选择已配对的手表
3. 手机弹出「开始录制或投放」→ 允许

之后手机播放的任何声音都会从手表扬声器输出。

### 3. 音量

- 手表 App 底部音量行，或接收端页面
- 通知栏「音量－ / 音量＋」
- 手表实体按键（同一套 `STREAM_MUSIC`）

### 4. WiFi 模式

手表和手机连同一 WiFi：

- 手表：`接收端` → `WiFi 接收`，页面会显示本机 IP
- 手机：`发送端` → `WiFi 模式` → 输入该 IP

---

## 构建

需要 **JDK 17** + Android SDK（`platforms;android-33`、`build-tools;33.0.2`）。

```bash
# local.properties
sdk.dir=/path/to/android-sdk

./gradlew assembleDebug
# 产物: app/build/outputs/apk/debug/app-debug.apk
```

工程配置：

| 项 | 值 |
|---|---|
| minSdk | 29（Android 10） |
| targetSdk | 33 |
| AGP | 8.1.4 |
| Gradle | 8.7 |
| 依赖 | 无第三方库（纯 framework API） |

---

## 项目结构

```
app/src/main/java/com/btbridge/
├── MainActivity.java          角色选择、设备列表、音量 UI、授权流程
├── Link.java                  传输层抽象（BT RFCOMM / TCP）+ 分帧协议
├── AudioSenderService.java    采集 → VAD → AAC 编码 → 发送
├── AudioReceiverService.java  接收 → AAC 解码 → AudioTrack 播放
└── Prefs.java                 上次设备记忆
```

---

## 排错

**手机端报 `read failed, socket might closed`**
手表端没有处于监听状态。重新进入「接收端 → 蓝牙接收」。

**手表端报 `协议不匹配`**
两端 APK 版本不一致，重装同一版本。

**手机端报 `AudioRecord 初始化失败`**
该系统版本限制了音频采集，或授权被拒。

**完全没有声音**
先在手机播放音乐，确认播放器本身有声；再检查手表音量是否为 0。

日志：

```bash
adb -s <序列号> logcat | grep btbridge
```

---

## 免责声明

本项目仅用于个人设备间的音频传输。录制系统音频需经用户显式授权，请勿用于侵犯他人隐私或规避版权保护的用途。

## License

MIT
