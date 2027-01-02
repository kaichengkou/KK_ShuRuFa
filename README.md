# KK输入法

一款为中文、俄语和英语混合书写而做的安卓输入法。中文基于 [Rime](https://github.com/rime/librime) 引擎与[雾凇拼音](https://github.com/iDvel/rime-ice)词库，键盘、面板和动效全部自绘。所有输入处理都在手机本地完成；AI 相关功能均为可选，使用你自己的 API Key。

<table>
  <tr>
    <td><img src="docs/images/pinyin.png" alt="中文拼音输入" width="280"></td>
    <td><img src="docs/images/candidates.png" alt="展开的候选面板" width="280"></td>
    <td><img src="docs/images/russian.png" alt="俄语键盘与下一个词联想" width="280"></td>
  </tr>
  <tr>
    <td><img src="docs/images/math.png" alt="学术数学键盘" width="280"></td>
    <td><img src="docs/images/clipboard.png" alt="剪贴板" width="280"></td>
    <td><img src="docs/images/quick-dark.png" alt="快捷面板（深色）" width="280"></td>
  </tr>
</table>

## 功能

### 中文

- **[0.38 全拼改句、切分和专名](docs/design-0.38.md)**。输入完整拼音稍停，原本切成「我去先」的输入可以补出「我去西安」。整句重排会参考常用姓名、自定义短语和术语。打开整句增强后，还能复核同一句里多处同音字的替换。

- **[0.37 整句增强](docs/design-0.37.md)**。在「中文 → 离线整句重排 → 整句增强」点「下载并启用」，约 35 MB。输完全拼后稍停，键盘会结合整句找同音字词，包括原列表里没有的词。默认放第二位，不上传输入内容。

- **[0.36 停顿补句与重拼预览](docs/design-0.36.md)**。连续打字时保留 8 条整句，长句停顿后按需再搜 32 条。上滑改字时，可以在原句里预览局部重拼的结果。

- **[0.35 原生纠错与连续改字](docs/design-0.35.md)**。边缘落点直接参与拼音搜索。在候选上滑选字，可换同音词或重打局部拼音，改完多处再按空格上屏。

- **选中改词**。在普通输入框选中 1～8 个简体汉字，候选栏会给出同音词、常见改写和本地联想。点一下只换选中的部分，可撤销。输入框需要允许读取选区。
- **[0.34 长句纠错与流式听写](docs/design-0.34.md)**。落在键间的多个字母可以一起参与整句补救。松手时仍在计算的普通拼音续键可以稍后显示候选。手误补词只供点选。
- **[0.33 候选句局部改字](docs/design-0.33.md)**。在普通文本框里打完简体全拼，在候选句里从想改的字往上划，再左右滑动可选一段。松手看同音候选，点一个就把改好的整句送进输入框。点 × 保留原拼音。只改一个字也可以长按选「改」。
- **选词可以反悔**。长按中文候选选择「不再优先」，在下一次按键前有 3.5 秒可以点提示撤销。输入框拒绝接收中文候选时，留在原输入框可点提示重试。

- **离线整句重排**会在全拼候选里标出「整句」或「习惯」。遇到单个同音字的分歧，长按两个版本中的任一个，选「改第几字」即可定位到那一节拼音。默认保留空格首选。在中文设置里可以开启「允许整句成为首选」。[模型、隐私和评测](docs/sentence-ranking.md)
- **中俄英混输**支持直接点选专名和完整单词。例如在中文键盘输入 `latex`、`inse`、`ghbdtn` 或 `spasibo`，可点选 LaTeX、InSe、привет 或 спасибо。按已启用的语言提供提示。

- **逐字选与自动造词**：词库里没有的词（如「轻坦歼」），展开候选后按音节逐个选字；选出来或逐字打出来的词会学会，下次直接出现，简拼也认。
- **整句输入**：雾凇拼音词库，加上内置的八股文语法模型看词语怎么搭配，并参考光标前的字排第一个词（上文感知）；长句会多给一两种整句。支持中英混输、简拼、繁体输出和自定义短语。
- **按键纠错**覆盖邻键、跨排误触、字母颠倒、漏按与重复按键。Android 版会尝试补出整词，例如输入 `wejian` 时提供「文件」。原始拼音和空格首选保持不变。
- **延迟学习**会等上屏内容保留几秒再学习。同一处删掉并重选的词获得更多权重。单独删除不会给词降权。
- **联想与回选**会参考上文、常用搭配和输入框类型。长按中文联想词可以置顶或取消置顶。删掉刚上屏的字可按原拼音重新选择。
- 多按一个邻键时，例如 `wqenjian`，候选栏会尝试补出「文件」。长按整词纠错候选，选「只改拼音」，就能接着输入 `jia` 组成「文件夹」。
- Android 版的算法、测试方法和已知限制见[纠错与联想回放](docs/typing-replay.md)和[五款输入法的算法对照与 0.24 设计](docs/ime-algorithms.md)。
- **扩展词库**：可换成更准的万象语法模型（约 390 MB）、导入搜狗细胞词库、古诗文词库（约 3.8 万句，可按首字母打出整句，上屏后联想下一句）。
- **拼音模式**：输出带声调的拼音（nǐ hǎo），多音字按输入判断读音。

### 俄语与英语

- **英俄键位打反**时，`ghbdtn` 可以点「привет 换」改成俄语，`руддщ` 可以改成 hello。按删除能恢复原文。需要同时启用这两种语言和补全，可在「语言」单独关闭。

- ЙЦУКЕН 与 QWERTY 键盘，句首自动大写、双击空格输入句号、俄语元音上滑输入重音字母。
- **补全与下一个词联想**：俄语约 6.7 万词、英语约 5.4 万词，按口语频率排序，并记住你常用的词、名字和写法（Андрей Леонидович、физфак МГУ）。
- **自动纠错**只在按空格或标点时改正明显的失误（рпивет → привет、teh → the），会看前面的词搭不搭，拿不准就不改，按一次删除键即可撤销。Android 版根据当前词的字母选择已启用的英俄词库，混合字母、带数字的标识符和常见网址片段会跳过纠错。

### 面板与工具

- **数学键盘**提供标准、学术布局和计算器。学术布局新增「单位」页，支持 `9.81 m/s²` 和 `10^{-12}\,\mathrm{eV}`。连续上滑数字会合并同一组 LaTeX 上标或下标。
- **剪贴板**可识别链接、验证码、号码、公式和图片。新复制的验证码及 4 至 8 位纯数字默认只短暂提示，不进输入法历史，可在「剪贴板」调整。
- **表情**：按 Unicode 官方分类，长按查看名称和肤色，远拖取消。右侧四个键（查找、最近、删除、回车）和字母的四排对齐。
- **光标面板**里轻点开头或结尾到全文两端，长按只到这一行的两端。开启选择后保留原来的起点。带肤色的手势、组合表情和俄语组合重音可以一次移过或删除。
- **小鲨鱼**每天有一件自己的小事，会问你、记得你怎么答。睡着时点一下就醒。可以关掉主动闲聊，只在点它时回应。点亮喇叭能听到它说话：声音在手机上现场合成，听着像说话又听不懂，音色、音高和语速可调，无需配置 AI。
- **语音输入**：中文听写优先使用已有本机识别，可选系统服务、按需下载的 X-ASR 流式听写、SenseVoice 整句听写或已配置的云端转写。装齐两个包后可选「两路校对」，逐处比较结果。SenseVoice 可提供读音相近的备选，点下划线换字。APK 不含语音识别大模型。
- **翻译**：离线翻译（ML Kit）或 AI 翻译，可直接替换选中文字。
- **快捷面板**：临时模式、联想、纠错、繁体、拼音模式等开关，以及日期、时间、农历、金额大写等快捷插入。

### AI（可选）

填入 Claude、OpenAI、Gemini、DeepSeek、通义千问、Kimi、智谱等任一服务的 Key 后可用：

- **改写**：润色、纠错、改正式或口语、精简、扩写，或直接用一句话说明想怎么改。
- **AI 候选**和**云联想**可以独立开启。两项都开时，长拼音停顿后请求整句，提交后再请求接写。候选栏保留本地首选，空格照常选它。
- **小鲨鱼聊天**在默认提示词下可以接着刚才的摸头对白聊。线索只供 45 秒内的第一次主动聊天使用。临时模式和自定义提示词会跳过这条线索。

键盘自带请求限速，在服务提示额度不足时自动暂停。

### 隐私

- 密码框、地址栏和声明不学习的输入框里不会学习，也不会发出任何内容。
- **临时模式**开启后键盘换色，暂停学习和打字统计。Android 版也暂停使用个人联想、Rime 中文学习词和英俄语个人词表。
- 学习数据只保存在本机，可在设置里导出备份或一键清除。API Key 只保存在本机。

### 外观与手感

浅色、深色与纸张主题，多种主体色（含系统取色），键盘的底色和灰度跟着主体色走；回车键随输入框变成发送、搜索或下一项，能做事时才亮起。点在两个键之间时，会结合前面打的字母判断你想按哪个。设置支持搜索，可以直接跳到那一项。字体可选黑体、宋体、手机里的字体文件，或下载霞鹜文楷等五款。画面和算法的取舍见 [0.31](docs/design-0.31.md) 和 [0.32 说明](docs/design-0.32.md)。按键尺寸、字号、振动效果与强度均可调节；所有动画遵循系统的动画缩放设置。键盘布局使用 YAML 描述，每个键的滑动字符和长按选项都能在设置里修改。

## 安装

在 [Releases](../../releases) 页面下载正式版 APK，或在 [Actions](../../actions) 页面下载每次提交的 `kk-shurufa` 构建。安装后打开应用，按页面提示两步启用并切换为当前输入法。首次输入中文前会部署词库，约需一分钟，之后的更新只在词库内容变化时才重新部署。

需要 Android 8.0 或更高版本，目前提供 arm64 构建。

## 从源码编译

```bash
git clone --recursive https://github.com/kaichengkou/KK_ShuRuFa
cd KK_ShuRuFa
./gradlew assembleRelease        # 默认只编译 arm64；-PbuildAbi=all 编译全部架构
```

需要 JDK 17+、Android SDK 35、NDK 27.2.12479018 和 CMake 3.22.1。首次编译会下载 Boost 源码。

发版：改好 `app/build.gradle.kts` 里的 `versionName` 后推送同名 tag（如 `git tag v0.19.7 && git push origin v0.19.7`），CI 构建完会自动发布带 APK 的 Release。tag 与 `versionName` 不一致时发布会失败。 不用命令行的话：在 GitHub 的 Actions → Build APK 点 “Run workflow”，勾选“发布 Release”，会按 `versionName` 自动打 tag 并发布。

`./gradlew testDebugUnitTest` 运行全部单元测试，并将键盘、各面板与设置页的浅色和深色截图渲染到 `app/build/screens/`。

## 项目结构

| 路径 | 内容 |
| --- | --- |
| `app/src/main/java/com/kk/shurufa/ime` | 输入法服务：面板调度、候选栏、按键路由；表情、剪贴板、翻译、AI、语音各为独立模块 |
| `app/src/main/java/com/kk/shurufa/keyboard` | 自绘键盘、手势、候选栏与各面板；设计系统（字号、颜色、动效曲线、弹簧） |
| `app/src/main/java/com/kk/shurufa/rime` | Rime 引擎的启动、部署与词库管理 |
| `app/src/main/java/com/kk/shurufa/settings` | 设置界面（Jetpack Compose） |
| `app/src/main/assets/layouts` | 键盘布局（YAML） |
| `app/src/main/jni` | librime 及依赖的编译脚本与 JNI 桥 |
| `rime-data` | 雾凇拼音（子模块）与本项目的覆盖配置、Lua 过滤器 |
| `scripts` | 联想词表、声调表、表情与古诗文数据的生成脚本 |

## 致谢

本项目建立在以下开源项目和数据之上：

| 项目 | 用途 | 许可 |
| --- | --- | --- |
| [librime](https://github.com/rime/librime)、[librime-lua](https://github.com/hchunhui/librime-lua)、[librime-octagram](https://github.com/lotem/librime-octagram) | 中文输入引擎 | BSD-3-Clause / BSD-3-Clause / GPL-3.0 |
| [CyIME](https://github.com/Cyletix/CyIME) | 常用姓、名、称呼与输入法领域词表，见 [来源](app/src/main/assets/licenses/CyIME-data.txt) | GPL-3.0 |
| [雾凇拼音 rime-ice](https://github.com/iDvel/rime-ice) | 中文词库与方案 | GPL-3.0 |
| [八股文 rime-octagram-data](https://github.com/lotem/rime-octagram-data) | 语法模型与中文联想 | LGPL-3.0 |
| [OpenCC](https://github.com/BYVoid/OpenCC) | 简繁转换 | Apache-2.0 |
| [pinyin-data](https://github.com/mozillazg/pinyin-data) | 拼音声调 | MIT |
| [chinese-poetry](https://github.com/chinese-poetry/chinese-poetry) | 古诗文词库 | MIT |
| [FrequencyWords](https://github.com/hermitdave/FrequencyWords)、[Tatoeba](https://tatoeba.org) | 俄语、英语词频与联想 | CC-BY-SA-4.0 / CC-BY 2.0 FR |
| [X-ASR](https://github.com/Gilgamesh-J/X-ASR)、[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)、[CyIME](https://github.com/Cyletix/CyIME) | 可选流式模型和两路判断数据，触摸、听写与评测参考 | [版本和来源](docs/design-0.34.md) |
| [SenseVoice](https://github.com/FunAudioLLM/SenseVoice)、[Silero VAD](https://github.com/snakers4/silero-vad)、[ONNX Runtime](https://github.com/microsoft/onnxruntime) | 本地语音识别 | 见各项目 |
| [Unicode Emoji](https://unicode.org/emoji/) | 表情分类与名称 | Unicode License |
| [霞鹜文楷](https://github.com/lxgw/LxgwWenKai)、[霞鹜 975 圆体](https://github.com/lxgw/975Yuan)、[霞鹜新晰黑](https://github.com/lxgw/LxgwNeoXiHei)、[悠哉](https://github.com/lxgw/yozai-font)、[小赖](https://github.com/lxgw/kose-font) | 可选下载的字体，不在安装包里 | 见各项目 |
| [ML Kit Translation](https://developers.google.com/ml-kit/language/translation) | 离线翻译 | Google APIs Terms |

编译方案参考了 [Trime](https://github.com/osfans/trime)。
