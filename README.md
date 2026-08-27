# MuSe Toy Broadcaster

Android BLE 广播器，用于控制 MuSe / Love Spouse 系列玩具。

## 项目说明

这是对 MuSe / Love Spouse 玩具 BLE 广播协议的逆向实现。玩具通过监听 BLE Manufacturer Specific Data 接收控制指令，无需配对或 GATT 连接。

本项目提供：

- 完整的 Android BLE 广播实现
- CRC16 + 双层 whitening 算法
- SSE 远程控制支持（可选）
- 零第三方依赖，仅使用 Android 系统 API

## 协议说明

### 广播类型

- **广播方式**：BLE Advertising（Manufacturer Specific Data）
- **Company ID**：`0x00FF`
- **无需配对**：玩具只监听广播包，不建立连接

### Payload 结构

固定前缀：`wbMSE`（`0x77 0x62 0x4D 0x53 0x45`）

命令字节：单字节模式码（`0x00`–`0x09`）

生成流程：

1. 组装原始结构（固定头 + 前缀倒序 + 命令）
2. 对前缀和命令计算 CRC16
3. 第一次 whitening（seed=`0x3F`）
4. 第二次 whitening（seed=`0x25`）
5. 提取最终 payload

### 预生成 Payload 表

可直接用于 nRF Connect 等工具测试：

| Mode | CRC16 | Payload (hex) |
|------|-------|---------------|
| 0x00 | 0x8308 | `6D B6 43 CE 97 FE 42 7C E5 15 7D` |
| 0x01 | 0x9281 | `6D B6 43 CE 97 FE 42 7C E4 9C 6C` |
| 0x02 | 0xA01A | `6D B6 43 CE 97 FE 42 7C E7 07 5E` |
| 0x03 | 0xB193 | `6D B6 43 CE 97 FE 42 7C E6 8E 4F` |
| 0x04 | 0xC52C | `6D B6 43 CE 97 FE 42 7C E1 31 3B` |
| 0x05 | 0xD4A5 | `6D B6 43 CE 97 FE 42 7C E0 B8 2A` |
| 0x06 | 0xE63E | `6D B6 43 CE 97 FE 42 7C E3 23 18` |
| 0x07 | 0xF7B7 | `6D B6 43 CE 97 FE 42 7C E2 AA 09` |
| 0x08 | 0x0F40 | `6D B6 43 CE 97 FE 42 7C ED 5D F1` |
| 0x09 | 0x1EC9 | `6D B6 43 CE 97 FE 42 7C EC D4 E0` |

**使用示例（nRF Connect）**：

1. 打开 nRF Connect → Advertiser
2. Company ID 填 `0x00FF`
3. Manufacturer Data 填对应 payload
4. 开始广播

### 命令映射

- `0x00`：停止
- `0x01`–`0x09`：强度/模式（具体对应关系需实机标定）

## 使用方式

### 本地广播模式

1. 安装 APK
2. 授予蓝牙权限
3. VPS 地址和 Token 留空
4. 打开广播开关

### 远程控制模式（需要自己搭建 VPS）

1. 填写 VPS 地址（例如 `https://your-server.com`）
2. 填写授权 Token
3. VPS 通过 SSE `/events?page=sex&kind=app` 推送命令
4. 命令格式：
   ```json
   {
     "type": "sex_command",
     "command": {
       "action": "set_intensity",
       "intensity": 5
     }
   }
   ```

## 常见问题

### CRC16 计算错误

最常见问题：

1. ✅ 前缀必须**倒序**参与 CRC
2. ✅ 命令字节需要先 `invert8` 再参与 CRC
3. ✅ CRC 结果按**小端序**放入 payload
4. ✅ whitening 必须执行两次，顺序不能反

完整算法见 [`Payload.kt`](app/src/main/java/com/anzhi/toybroadcaster/Payload.kt)。

### iOS 能不能用？

iOS 可以作为控制端（访问 VPS 网页），但不能直接作为广播端：

- iOS 的 CoreBluetooth 对自定义 Manufacturer Data 广播限制较严格
- 需要官方 Love Spouse iOS App 或外接 BLE 广播器

### 玩具没反应

检查：

1. 手机蓝牙已开启
2. App 已授予蓝牙广播权限
3. 手机未息屏（部分机型息屏后停止广播）
4. 玩具在手机附近（BLE 有效范围约 10 米）
5. 确认 payload 生成正确

## 编译

```bash
./gradlew assembleDebug
```

APK 位于 `app/build/outputs/apk/debug/app-debug.apk`

## 许可

MIT License

## 免责声明

本项目仅供学习研究，使用风险自负。
