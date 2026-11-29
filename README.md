# IME — 纯离线苹果风格安卓智能输入法 (v1.4.1)

一款**零联网权限**、专为隐私安全与防误触设计的 Android 全键盘输入法（兼容 Android 8.0 / API 26 及以上），采用苹果 iOS 分组圆角卡片界面，菜单内置**跟随系统 / 浅色 / 深色**切换与**按键震动强弱调节**。

## 核心特性

- **绝对离线零联网**：清单已彻底移除 `INTERNET` 权限，仅保留 `VIBRATE` 震动权限；应用既无法访问网络，也不能被网络访问。
- **内置常用词库（编译打包）**：基础中英文词库与「古诗词精选」「互联网与科技热词」「股市与金融专业词库」「常用成语与职场沟通」均在编译时打包进 APK `assets/`，在设置页中按需一键启用/停用/移除。
- **严格隐私保护**：
  - 密码框自动切换英文、锁定不切拼音、**禁用按键放大预览气泡**、不查个人词、不写入任何学习记录。
  - 无痕（`IME_FLAG_NO_PERSONALIZED_LEARNING`）、无建议、邮箱、网址等字段同步禁用个人词库查询与学习写入；切换输入框自动重置 Bigram 上下文。
  - 关闭 `allowBackup`、`fullBackupContent` 并在 `data_extraction_rules.xml` 中排除本地数据库与偏好设置；词典管理页支持**一键清空所有学习词与联想记录**。
- **大间距防误触与触觉调节**：
  - 菜单实时调节键位左右/上下间距、键盘总高度、**按键震动开关与 10%–100% 震动强弱（松手即时试震）**。
  - 支持逐键无障碍节点（`ExploreByTouchHelper`）、分词键 `'` 精准切分、部分选词保留剩余拼音、候选异步代次校验与 Caps Lock 保留。
- **Android 8/9 完整兼容**：全库读写均采用 SQLite 3.18 兼容事务写法（无 `ON CONFLICT` UPSERT），导入采用不降级个人词的安全合并与流式限额校验。

## 正式签名构建 `IME.apk`

1. 在 GitHub 仓库 `Settings -> Secrets and variables -> Actions` 配置固定签名密钥：
   - `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`
2. 推送到 `main` 分支或打 `v*` 标签，Actions 工作流（所有 Action 均已锁定 40 位 commit SHA）将运行单元测试并构建 R8 混淆签名的正式 **`IME.apk`**（附 `IME.apk.sha256`）。主分支/标签构建若缺少固定签名会自动中止，避免临时签名导致无法覆盖升级。
3. 本离线压缩包未内置二进制 `gradle-wrapper.jar`；CI 使用 `setup-gradle` 8.9 直接构建，本地如需 wrapper 可执行 `gradle wrapper --gradle-version 8.9`。
