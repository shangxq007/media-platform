# BMF 图、算子和物理执行

时间线与配方固定平台操作、素材版本、有理时间、显示坐标和合成规则。Render 将修订与正式输出绑定到原件，执行规划生成物理单元和 ProviderBindingPin。BMF 注册通过已有 Capability Registry 进入候选选择。BmfCpuTranscodeLowerer 核对绑定、成员、窗口和输入后生成 BmfCpuTranscodePlan。BmfCpuRuntimeAdapter 编码私有 v1 调用。Worker 逐项核验参数、素材身份、打包模块和资源要求，随后在 bubblewrap 内启动固定 Python 和 BMF。只有成功的任务产物才进入原有 Artifact、Delivery 和质量回执。

## 可执行资源

Gradle 从 `src/main/python/gbmf_v1` 收集模块，Linux 构建同时编译 `picture_sampling.c`。provider JAR 的 `bmf/operators-v1/manifest.sha256` 按相对路径排序。manifest 和每一项都进入已有 provider-content 索引。Worker 从类路径读入字节，逐项核验 SHA-256，然后把本次调用的私有目录只读挂载。入口使用绝对沙箱路径；Python 库和原生 BMF 分发单独固定。正常退出、拒绝和取消都由原有命令作用域释放这些文件。

| 阶段 | v1 算子与输入输出 | 时间、空间、颜色和内存 |
| --- | --- | --- |
| 视频解码、表示与编码 | single、representation、concat 构图。实际使用固定 BMF 0.2.0 / FFmpeg 4.3.7 的软件编解码 | 延用源时钟和项目帧率。SAR、旋转、原生奇数边使用已有绑定的显示网格。4:4:4 无损中间面与最终 4:2:0 交付分别固定。CPU 主存 |
| 图片通道、形状蒙版与混合 | multitrack 组合 PictureChannels、ShapeMask、LayerBlend。8 位 RGBA 采样使用 native CPU 或 NumPy 参考实现 | 项目帧驱动本地有理时钟。在逻辑栅格执行变换和边缘规则，按已有 alpha 语义合成。Linux 原生核接收步长与尺寸；身份载入失败将终止本次调用 |
| 音频与时间映射 | audio 中的 AuthoredAudioTrim、SourceClockAudio、ReverseSourceClockAudio 处理两声道；图执行原有 gain、pan、fade、mix 与 AAC 编码 | 固定 48 kHz 样本、本地相位和有理取整。PCM 位于主存。reverse 与 freeze 的画面选择在 temporal，反向缓存使用独立的任务级界限 |
| 硬件解码、计算、编码 | 三种独立的可选物理阶段。此版本的实际固定分发只提供软件实现 | 受控混合用例记录 host/device 边界，仅验证选择与拷贝计划。产品设备清单和公开时间线均不发布模拟结果 |

原生奇数栅格的倒放在写临时文件前将图的已规范画面转为完整 4:4:4 平面。这样末行和末列的色度也有确定样本。按每个选中源像素三个字节进行准入与写入限额检查；相同的临时磁盘限额可容纳的全色度画面数相应减少。未绑定全色度中间面的历史映射继续使用原有 4:2:0 计算。

## 绑定、证据与取消

API 和 Worker 从同一宿主配置 `platform.bmf.stage-policy` 读取按阶段指定的 CPU、PREFER 或 REQUIRE，例如 `picture=PREFER,encode=CPU`。空配置选择 CPU。固定分发、已打包代码和资源以及部署阶段策略共同生成物理 profile。REQUIRE 把对应能力放进现有 Worker 硬件要求，在该部署声明的资源约束下筛选 Worker。命令准备还逐阶段验证。PREFER 遇上不可用实现时留下原因，执行同一质量规则的 CPU 版本。图内阶段可以独立选择；生产执行允许的加速实现集合目前为空。

Worker 的内部 BMF_STAGE_PLAN 与既有 PROCESS_SPEC、进程完成和输出回执用 task 与 attempt 关联。前者给出实现版本、bundle 和分发摘要、所用资源和传输边界。RSS、耗时和重试属于观测。正式交付继续报告绑定素材、修订和成品摘要。内容或策略改变后新绑定拥有独立物理身份；历史 snapshot 和原回执按原身份读取。

## 新增算子

1. 先确定现有平台操作、窗口、坐标、颜色和 alpha 的契约，并选一个可以独立解码验证的输入。把实现选择限制在 provider 内部。
2. 在版本化 Python 包中新增可导入模块，在相应图入口连接输入输出。复用现有 CPU 参考实现。若需原生库，将实际字节纳入构建 manifest、只读挂载与物理身份。
3. 在对应阶段声明所需能力、内存位置、可接受回退和传输。将资源要求交给现有 Worker admission，记录每次选取的实际实施路径。
4. 比较完整解码画面和双声道 PCM，测试拒绝、取消及干净重试；改动输出语义时单独声明兼容边界并验证旧交付可读。

下一次 GPU 实验应在明确授权的可用设备上实现一个 RGBA 采样算子。同一固定参数、源网格和相位与 CPU 参考逐帧比较，分别测主机到设备、内核和回传耗时及字节，记录显存峰值。执行中断开设备，验证 REQUIRE 停止且零交付，PREFER 按已固定策略重新开始并只发布一次。硬解与硬编各自需要后续实测。
