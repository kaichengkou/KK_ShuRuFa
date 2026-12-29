# 给智能体的约定

在用户的电脑上工作时，先读上一层文件夹的 `AGENTS.md`：那里有用户定的规矩、编译环境和交付步骤。这一份只写和源码有关的。

## Android 测试版交付

每次交付可安装的 Android 测试版时，验证 ARM64 APK 和签名，把 APK 上传到本仓库的 GitHub Releases，并在交付消息中提供下载链接。

测试版标记为预发布版本，使用独立的 `kk-test-` 标签，标签指向构建所用的源码提交。记录该 APK 包含的改动和验证结果。

做法：先推标签 `kk-test-<版本>-<日期>`；再从标签拉一个提交，加上 `.github/kk-test-notes.md`（发布说明），推成分支 `codex/publish-kk-test-<版本>-<日期>`。`publish-android-test.yml` 会编译、验签并建好 Release。

## 写代码

- 小鲨鱼的像素图（`keyboard/Shark.kt`）不改。
- 新加或改名的设置项，登记到 `SettingsSearch.ALL`，`SettingsSearchTest` 会查。
- 画出来的按钮都要能被读屏读到（`KbView.readable`），触摸区用 `Hits`。
- 动画遵守系统的动画缩放和省电模式，停下来就不再重绘。
- 密码框、地址栏和临时模式里，不学习、不记录、不联网。
- 打字路径上不每个键都读输入框，不在主线程读文件。
- 改行为就加测试；取舍写进 `docs/design-<版本>.md`，进度写进 `docs/ROADMAP.md`。
- 仓库是公开的：不放密钥和个人信息。
