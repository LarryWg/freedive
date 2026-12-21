<h1 align="center">
  <img src="docs/media/logo.png" width="112" height="112" alt="Pip 和珍珠白光标"><br>
  Freedive
</h1>

<p align="center">
  <strong>告诉 Pip，你想用手机做什么。</strong><br>
  说出或输入目标，跟着珍珠白的小光标看进度。轻点红色方块，随时停止。
</p>

<p align="center">
  <a href="https://larrywg.github.io/freedive/">官网</a> ·
  <a href="https://github.com/LarryWg/freedive/releases/latest/download/Freedive-Control.apk">下载 APK</a> ·
  <a href="docs/custom-models.md">选择模型</a> ·
  <a href="README.md">English</a>
</p>

<p align="center">
  <img src="docs/media/freedive.webp" width="100%" alt="毛茸茸的 Pip 和珍珠白光标，旁边的 Pixel 9 上正在画一条鲸鱼。">
</p>

## 快速上手

在 Android 12 或更高版本的手机上安装 [**Freedive 控制**](https://github.com/LarryWg/freedive/releases/latest)，也可以[从源码构建](docs/ANDROID.md)。

1. 打开 Freedive，轻点**选择模型**。可以登录已有账号、输入 API 密钥、连接自己的服务器或在支持的手机上使用 Gemini Nano。如需在自己的电脑上免费运行模型，请参阅[在电脑上运行模型](docs/local-models.md)（英文）。
2. 轻点**设置 Pip**，在 Android 无障碍设置中启用 **Freedive 控制**。
3. 在 Freedive 设置中打开**智能体模式**，允许模型查看屏幕上可见的文字和控件。Android 14 及以上版本还可单独开启截屏分享。两项功能默认关闭。
4. 轻点**显示 Pip**，打开另一个应用，再轻点悬浮的 Pip。输入“打开我的通讯录”，或轻点麦克风说出这句话。也可以通过[快捷设置中的「问问 Pip」或助理手势](docs/ANDROID.md#optional-assistant)唤起 Pip。

首次启动时，设置向导会带你完成第 1、2 步并试一个请求。之后可在**设置 → 设置向导**中再次打开。

[观看 GPT](https://larrywg.github.io/freedive/#run) · [观看 Qwen](https://larrywg.github.io/freedive/#qwen) · 两段 Android 模拟器录屏均以原速播放。

要连续说出多个指令，请开启**[任务完成后继续聆听](docs/ANDROID.md#voice)**，然后轻点一次麦克风。每条指令都是独立的新任务。轻点停止即可结束。

如需实时共享屏幕和语音，打开**设置 → [实时会话](docs/custom-models.md#live-sessions)**，使用 OpenAI API 密钥与 GPT-Live 共享屏幕和麦克风，或打开 Joyride 使用 Skydive。原有的[实时模式](docs/custom-models.md#live-mode)会发送语音转写和屏幕更新。

Pip 会观察当前画面，预览下一步并在执行后检查结果。快速导航可以自动搜索和点按普通控件，修改内容前会请你确认。如果应用失去焦点或操作结果无法核实，Pip 会提醒你。

试着问“什么是单圈时间？”Pip 会用一张[可以移动的卡片](https://larrywg.github.io/freedive/#answer)显示答案。拖动卡片或轻点卡片上的小横条，就能调整位置。

![两段 Pixel 9 真机录屏，Pip 一笔一笔画出一只小猫和一头鲸鱼。](docs/media/ink.gif)

如果模型支持流式输出，Pip 收到最先生成的几笔就能开始画。轻点**保存**就能留下这幅画。也可以[看看 Pip 如何在 Slate 里画画](https://larrywg.github.io/freedive/#cabin)。

[真机测试记录](docs/device-testing.md) · [速度测试](docs/performance.md)

[Android 指南](docs/ANDROID.md) · [屏幕控制](docs/control-commands.md) · [网站](website/) · [Blender 模型](art/pip/) · [参与开发](.github/CONTRIBUTING.md) · [安全](.github/SECURITY.md) · [MIT](LICENSE)
