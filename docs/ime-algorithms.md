# KK 输入法 0.24 · 从一次误触到下一次联想

这里比较五种实现解决的具体问题。它们覆盖 Android、Windows、macOS 和 Linux，输入方案、词库、语料与硬件均有差异。没有在同一台设备上对五款成品做准确率或耗电排名。下文链接固定到本次核对的源码版本。

## 两个可以直接试的例子

1. 想写「文件夹」却打成 `wejian`。点「文件」直接上屏，长按这个整词纠错候选选「只改拼音」则把输入修成 `wenjian`。再打 `jia`，仍能整词选「文件夹」。如果直接按空格，继续采用 Rime 的首选。
2. 俄语键盘上误打 `руддщ`。没有本语言补全时，键盘按相同字母键的位置尝试英文 `hello`。只提示有足够词频的目标词，手动点选后才换词并加空格，紧接着按删除可以还原。不会替用户永久切换语言。

## 各家怎样处理歧义

### CyIME · 个人习惯要有分量，也要有上限

[联想入口](https://github.com/Cyletix/CyIME/blob/b00a36e/app/src/main/java/com/kingzcheung/xime/association/AssociationManager.kt)使用[融合引擎](https://github.com/Cyletix/CyIME/blob/b00a36e/app/src/main/java/com/kingzcheung/xime/association/NgramFusionEngine.kt)，把内置语料和用户观察放进同一张候选表，个人贡献与上下文的观测量有关。这样可以给冷启动用户提供常见搭配，重复使用后个人习惯才逐渐稳定。它的[九键整句处理](https://github.com/Cyletix/CyIME/blob/b00a36e/app/src/main/jni/cyime_rime/t9_sentence_rescore.cc)还区分原拼、纠错和模糊拼音。九键有数字到多个字母的歧义，这套权重不能直接套到全键盘。

KK 原来先放最多八条个人记录，剩余位置才轮到公共联想。现在 [ZhMemory](../app/src/main/java/com/kk/shurufa/ime/ZhMemory.kt) 给出匹配长度、衰减次数、当前会话最近选择和置顶状态，由 [ContextRanker](../app/src/main/java/com/kk/shurufa/ime/ContextRanker.kt) 合排。公共表只有名次，所以用启发式分数，个人加分在五次有效观察后封顶。置顶和当前会话相同上文的最近选择优先。仅末尾相同的短上下文降低权重。删后重选的旧搭配在本次同一上下文隐藏，避免从公共表又冒出来。

### Nova 星语 · 找到句中值得改的部分

[Windows 构建流程](https://github.com/nova-ime/nova-windows/blob/3b8970c/.github/workflows/release.yml)取用共享的 [nova-lm](https://github.com/nova-ime/nova-macos/blob/1fd6492/nova-lm/nova_lm.cc)。它给多条整句打分，还能在字符层搜索另一种切分。多个句子在某段文字上的一致程度可用于提示疑点。已打过的前缀用缓存复用，手选过的片段有保护。优势在于后文能帮前文消歧，用户也知道该改哪里。

KK 0.24 先落实可编辑的拼音和纠错标记。0.25 加入了[离线整句重排与个人语言模型](sentence-ranking.md)。参与比较的两句话只差一个字时，候选栏会在建议字下面画线。长按其中一个版本可以直接编辑相应音节。手机端使用单独训练的轻量模型，受现有候选覆盖率限制。

### 水杉 · 等模型时手指不必等

[全拼词格重排](https://github.com/metasequoiaime/msime-windows/blob/9d0b3c7/engine/quanpin/lattice_rerank.cpp)先返回原顺序，把评分交给后台。上文裁到模型有效长度并过滤不认识的字符。后台结果到达后再查，[刷新预算](https://github.com/metasequoiaime/msime-windows/blob/9d0b3c7/server/src/ipc/candidate_rescore_budget.h)还限制同一次输入能触发几次重新查询。优点是慢计算不会占住首屏，风险是异步换位时点错词。

KK 在英俄词表首次加载后只回查当前输入，关闭输入窗就废弃等待。候选内容相同则保留横向位置，内容改变时取消旧触点。云联想和 AI 候选离开输入框时清除缓存与等待任务。已发出的网络请求无法撤回，过期回包不再用于新输入框。

### 小狼毫 · 复用已存在的组句机制

[小狼毫](https://github.com/rime/weasel/tree/fc26b97)是 Windows 前端，组句核心在 [librime 的 Poet](https://github.com/rime/librime/blob/0825706/src/rime/gear/poet.cc)。它在词图上比较路径，有语法模型时可通过束搜索保留多个假设。优势是词典、输入方案、语法和前端可以分开改。

KK 的 [Grammar](../app/src/main/java/com/kk/shurufa/rime/Extensions.kt) 已经给八股文和万象开启上文感知并设置最多三条整句。继续复用这一层。整词纠错不会覆盖首选，已输入分隔符、已选中文前缀等情况仍沿用原引擎。不要拿 Windows 候选窗的变化当作 Android 算法收益。

### 小企鹅 · 先找足够多的词，再决定显示哪些

这里看 [Fcitx 5 中文拼音模块](https://github.com/fcitx/fcitx5-chinese-addons/blob/b3f3e77/im/pinyin/pinyin.cpp)及其 libime 引擎。[预测器](https://github.com/fcitx/libime/blob/edca63e/src/libime/core/prediction.cpp)从前缀树和历史二元搭配收集备选，再按语言模型状态打分截取。[拼音上下文](https://github.com/fcitx/libime/blob/edca63e/src/libime/pinyin/pinyincontext.cpp)合并新旧切分图，丢弃失效节点。[纠错映射](https://github.com/fcitx/libime/blob/edca63e/src/libime/pinyin/pinyincorrectionprofile.cpp)可按键盘邻接关系生成。

KK 将邻键多按作为兜底，仅在已有单次纠错都失败时处理词内多出的相邻键。后台读索引时提取左右字母组合的可行集合，常驻三张 4 KiB 的位表。查漏键和邻键时先淘汰词典里不可能出现的组合。英俄个人词本的单词上限仍为 6,000，另限制 1,024 个前词，每个前词保留最多 12 个后续词。格式化和落盘移到后台。

## 如何判断有没有变好

输入样本来自项目公开评测集。原有 4,026 条按 [固定菜单回放](typing-replay.md) 统计前三命中。新增样本对每个完整拼音的内部间隙逐一多按左右任一字母的邻键，排除重复键。新增样本没有对应的原生菜单，因此只统计 [RescueIndexTest](../app/src/test/java/com/kk/shurufa/RescueIndexTest.kt) 的独立词典结果。

| 指标 | 0.23.0 | 0.24.0 |
|---|---:|---:|
| 原拼前三 | 445 / 448 | 445 / 448 |
| 原有五类错拼前三 | 1,789 / 2,240 | 1,789 / 2,240 |
| 简拼与混拼前三 | 909 / 1,338 | 909 / 1,338 |
| 无个人记录的下词完全匹配 | 46 / 617 | 46 / 617 |
| 无个人记录的可用前缀 | 88 / 617 | 88 / 617 |

新增多按样本共 22,996 条。兜底返回 20,992 次，找回原拼 20,910 次，找回目标词 19,948 次，82 次返回了另一种拼写。拼写正确也可能挑错同音词。原有回放中没有任何一条触发多按兜底。以上数字不能推算真实用户的误触率。个人排序变化另由 [ZhMemoryTest](../app/src/test/java/com/kk/shurufa/ZhMemoryTest.kt) 检查，不能用关闭记忆的 617 条证明个性化准确率提升。

准备好仓库的 Android 构建依赖后运行 `./gradlew testDebugUnitTest`。查看 `app/build/test-results/testDebugUnitTest/` 中的 XML 和 `app/build/screens/candidate_bar.png`。下一轮真机测试应分别记录冷启动、连续打字和空闲时的功耗，按键到首屏及最后一次换位的 P95 耗时，同时检查低内存回收、滑动点选、系统读屏和小字号。
