# 剧本、分镜、镜头意图与跨域版本

本次为 OD-032 的 **New comparison**。新模型定义创作镜头版本、连续镜头内画格和版本化采用。OD-033 将已采用的素材与仍可修改的计划连接起来。单纯调整分镜按钮间距可填 **Outside scope**，原因是作者数据、依赖与编辑命令均不变。以后只增加显示同一版本字段的客户端可填 **Reuse**，并链接本比较和仍成立的身份、时间假设。[Owner 决策](../../governance/OWNER_DECISIONS.md)

## 创作模型决策

下表“可转换”仅表示在给定条件下的设计可行性。N90 读写平台自己的契约。本次没有增加外部格式转换工具、运行时依赖或转发作品。文末列出实际查阅的上游定义及样例，使用固定提交链接。各行对平台的适配及损失是本项目的设计判断。

| 平台需求 | 当前权威及上游表示 | 两个方向与条件 | 采用或保留的理由 | 例子、损失或未知 |
|---|---|---|---|---|
| 剧本及独立叙事场景 | 项目内不可变规划快照存储原文和有序场景 UUID。Fountain 的 FNElement 有类型、文本、场号和双对白等语义，强制元素及双对白有文本样例。 | 原文原样保存可保留字节所表达的文本。抽取标题、场号、对白到结构可能近似。仅由平台标题与正文反推排版、双对白、原标记或稳定 UUID 缺乏依据。 | 作者可用自由文本，场景标识不依赖标题或行位置。Fountain 的表述允许重复场名及无几何场景。 | 两次“室内”可共享名字，独立重排。写回精确换行及文本编码需保留原始文件。 |
| 一个连续镜头中的若干姿态 | Storyboarder 的 boards 有 uid、newShot、duration、图层。updateSceneTiming 按 newShot 推进镜头号，按 boardDuration 累加时间。平台 occurrence 下有独立有序 panel，时长属于 occurrence。 | 已知边界、毫秒时长的板序列可转换为有理秒的局部标记和一段总时长。反向投影到整数毫秒受精度限制，未注明的面板节奏、默认持续时间和文件图层不能凭空恢复。 | 按连续镜头分组，保留画格 UUID、图像版本、注记和可选局部时间。不同 occurrence 可以复用同一 intent。相邻图不触发剪切。 | 长 5/2 的起、中、终三个画格在 0、1、5/2。总长 5/2，最后一张是概念终点；正式源的半开末端无帧。 |
| 多版本素材与多次放置 | OTIO Clip 的 media references 和 active key、source_range、ExternalReference 和 available_range，opentime 的 end_time_exclusive。平台 N89 证明源流覆盖，N87 批次和 Timeline 定义实际放置，N88 审批。 | 简单正向定速剪辑、已知有理速率及精度范围内，起点与时长可双向对应。OTIO RationalTime 的 value/rate 使用浮点；任意精度有理数或经过重定时的效果不能一概无损。 | 采用半开区间、分离素材可用区间、请求 trim 与时间线起点。明确选择候选后才生成放置。一个外部 URL 或 active key 无法证明 digest、授权或采用。 | 同源两处独立放置。静帧、倒播、速度和保持沿用编辑时间映射；hold 没有唯一逆映射。 |
| 资产、版本与制作交付 | AYON Folder → Product → Version → Representation 各有实体标识，representation 可包含文件。N74 的 shot rendition、N75 的 delivery/run、N89 的 artifact、stream 与 digest 分工明确。 | 已知管理项目、实际不可变文件和流可建立有条件的对应。仅目录、版本号或同字节的 representation 不能反推出创作身份、采用或制作因果。反向投影可能需要额外版本与文件清单。 | 一个创作版本可有多个独立候选。保存候选自己的 ID、确切内容和源区间，已有制作回执另行引用。 | PREVIS 和 FINAL 可共享像素。导入既有素材时相机与制作来源可未知。 |
| 跨应用解析 | OpenAssetIO EntityReference 不透明，ManagerInterface 按 context、traits、access 解析；示例管理数据使用逻辑引用。平台按租户、项目及当前权限读不可变版本。 | 若外部管理器能解析确切不可变版本，校验身份与 digest 后可有条件链接。仅凭引用字符串或 latest 无法无损重建历史依赖。平台权限和审批没有通用反向映射。 | 采用逻辑身份与解析分离的原则。采用时重新核验授权，读取旧版本显式指定版本。 | 同名、更名和相同字节都不授权关联。 |
| 空间环境独立复用 | USD 引用指定资产及 prim，组合中的引用、variant 和层共同决定 stage。N90 的环境是带独立 UUID 的可选规划描述，occurrence 可各自关联叙事场景和空间环境。 | 可记录外部原件及版本供后续引用。规划用“车站”无法导出可解析的三维场景。把完整 composed stage 折叠为名字丢失层、variant、解析上下文及资产闭包。 | 独立引用减少叙事与空间的耦合。N92 才有真实场景执行及依赖闭包。 | 两个叙事场景可发生在同一空间；同一叙事场景可以跨空间。 |

## 摄影机边界和 N91 需解决的问题

N74 的 camera-shot.v1 对镜头 ID、毫米起终点、水平视场毫度及持续时间按既有算法取指纹。N90 对创作要求使用独立摘要。确切毫米不证明机内标定、传感器尺寸、轨迹、畸变或每帧摄影机姿态。没有已知相机也可关联普通视频。

| 上游实查 | 单位、坐标或采样 | N91 转换条件及开放问题 |
|---|---|---|
| UsdGeomCamera 的 schema 和 USDA 样例 | 摄影机局部 +Y 向上、看向 −Z。focalLength 和 aperture 按场景单位的十分之一表达，世界尺度依赖 stage。 | 必须确定 stage 尺度、变换组合、时码率、孔径偏置和目标轴。中心投影时水平视角为 2 atan(水平孔径 / (2 焦距))。只知道视角不能反推任一实际焦距或传感器尺寸。 |
| OpenTrackIO classic schema、静态/动态样例及变换类型 | 变换列表有序，右手、米、Z 向上、零旋转时朝 +Y，内禀 ZXY 欧拉角以度计。样例区分设备时间戳、同步源、序列号和有理采样率。 | 先定义 stage→camera 或逆向的约定、轴转换、时钟原点和采样质量，再计算姿态。欧拉绕转次数可能在四元数投影中丢失。时间戳不等于剪辑局部时间。 |
| OpenLensIO（文件名 1.0.1，标题页 1.0.0）§§2–4、附录 B | 屏幕原点居中，物理平面以 mm 表示，区分投影与畸变中心，定义 Brown–Conrady 从畸变到去畸变的映射及 overscan。 | 记录映射方向、标定域、物理尺寸与有效区。仅凭相同的 k1 名字直接复制到按归一化坐标拟合的模型不成立。非对称或变形镜头仍需实测。 |
| Alembic CameraSample、XformSample、TimeSampling 及 CameraTest | 镜头焦距 mm，孔径 cm；变换有操作序列，时间采样可均匀、循环或非均匀。 | 只有已知采样时刻和变换栈才可转换同一时刻的姿态；从离散样本推原曲线及关键帧切线缺乏唯一解。需明确插值、快门与缺样策略。 |
| Blender DNA_camera、DNA_anim、DNA_action | 摄影机有 lens、sensor 尺寸和 sensor fit、shift 及多种投影；动画通道、曲线和驱动关联到属性，摄像机物体姿态在对象层。 | sensor fit、分辨率和像素宽高比影响水平视角。需采样求值后的依赖和对象世界矩阵；单看两个位置无法重建约束、驱动器或曲线。 |
| glTF 2.0 摄影机、channel target、sampler 及 Cameras、InterpolationTest | 透视 yfov 是弧度的垂直视角。局部相机看向 −Z，右手系；节点 TRS/矩阵与动画分开，采样输入以秒计，插值有 STEP、LINEAR 和 CUBICSPLINE。 | 已知显示宽高比且对称透视时可以转换水平/垂直视角。水平 90°、宽高比 2:1 对应垂直约 53.130102°。偏心镜头、畸变与物理孔径不能用一个 yfov 表达。 |
| OpenCV calib 接口和标定 YAML、COLMAP models.h 和模型文件格式 | 区分以像素计的 fx/fy、主点、模型特有畸变系数。COLMAP images 的四元数和平移描述世界到相机，局部 +X 向右、+Y 向下、+Z 向前。 | 先标注变换方向、坐标轴、像素原点和采样分辨率。相机中心是 −Rᵀt。单目重建无度量尺度时 mm 转换未知。不同模型的高阶畸变/鱼眼需要在校准域测残差，未经测量只能报告未知。 |

N91 可给同一意图附加独立版本的轨迹、标定及时间映射，需验证已知点的往返和不可逆情形。N92 可引用镜头和场景闭包产出有制作来源的预演。N93 可读取相同约束，按消费者报告 exact、approximate、unsupported 或 unknown。未评估的硬约束保留 unknown；执行不可满足时须显式报告。以后若按需采样三维源，需固定场景、相机、求值版本、预演或正式表示、采样时刻与输出绑定。N90 使用已物化且有实际流和覆盖事实的候选。

## 固定版本的一手资料

以下链接分组列出已读取的定义、规范或样例。研究没有引入依赖、复制实现或在产品及交付包中再分发第三方素材。上游格式的实测读写属于后续转接任务。

- **Fountain** (c09b65e9d4bf) [FNElement.h](https://github.com/nyousefi/Fountain/blob/c09b65e9d4bf6cb1c672501f793b9b3f2becd452/Fountain/FNElement.h), [ForcedElements.fountain](https://github.com/nyousefi/Fountain/blob/c09b65e9d4bf6cb1c672501f793b9b3f2becd452/FountainTests/ForcedElements.fountain), [DualDialogue.fountain](https://github.com/nyousefi/Fountain/blob/c09b65e9d4bf6cb1c672501f793b9b3f2becd452/FountainTests/DualDialogue.fountain).

- **Storyboarder** (8b81a25c71d5) [board.js](https://github.com/wonderunit/storyboarder/blob/8b81a25c71d5f7ca46e8d5b8e3d4f7b3968f95c2/src/js/models/board.js), [fountain-data-parser.js](https://github.com/wonderunit/storyboarder/blob/8b81a25c71d5f7ca46e8d5b8e3d4f7b3968f95c2/src/js/fountain-data-parser.js), [example.storyboarder](https://github.com/wonderunit/storyboarder/blob/8b81a25c71d5f7ca46e8d5b8e3d4f7b3968f95c2/test/fixtures/example/example.storyboarder), [ducks.storyboarder](https://github.com/wonderunit/storyboarder/blob/8b81a25c71d5f7ca46e8d5b8e3d4f7b3968f95c2/test/fixtures/ducks/ducks.storyboarder), [shot-generator.storyboarder](https://github.com/wonderunit/storyboarder/blob/8b81a25c71d5f7ca46e8d5b8e3d4f7b3968f95c2/test/fixtures/shot-generator/shot-generator.storyboarder), [main-window.js](https://github.com/wonderunit/storyboarder/blob/8b81a25c71d5f7ca46e8d5b8e3d4f7b3968f95c2/src/js/window/main-window.js).

- **OpenTimelineIO** (802d79bf2d92) [timeRange.h](https://github.com/AcademySoftwareFoundation/OpenTimelineIO/blob/802d79bf2d924c846d37e131fca35e8b2d0b270e/src/opentime/timeRange.h), [clip.h](https://github.com/AcademySoftwareFoundation/OpenTimelineIO/blob/802d79bf2d924c846d37e131fca35e8b2d0b270e/src/opentimelineio/clip.h), [externalReference.h](https://github.com/AcademySoftwareFoundation/OpenTimelineIO/blob/802d79bf2d924c846d37e131fca35e8b2d0b270e/src/opentimelineio/externalReference.h), [simple_cut.otio](https://github.com/AcademySoftwareFoundation/OpenTimelineIO/blob/802d79bf2d924c846d37e131fca35e8b2d0b270e/tests/sample_data/simple_cut.otio).

- **AYON** (05172bb6cf33) [folder.py](https://github.com/ynput/ayon-backend/blob/05172bb6cf332fe9f03ab025aaaf6f4254322135/ayon_server/entities/models/folder.py), [product.py](https://github.com/ynput/ayon-backend/blob/05172bb6cf332fe9f03ab025aaaf6f4254322135/ayon_server/entities/models/product.py), [version.py](https://github.com/ynput/ayon-backend/blob/05172bb6cf332fe9f03ab025aaaf6f4254322135/ayon_server/entities/models/version.py), [representation.py](https://github.com/ynput/ayon-backend/blob/05172bb6cf332fe9f03ab025aaaf6f4254322135/ayon_server/entities/models/representation.py).

- **OpenAssetIO** (452a6aea5810) [EntityReference.hpp](https://github.com/OpenAssetIO/OpenAssetIO/blob/452a6aea5810a5757dfe13bc216abbdcba5c20d1/src/openassetio-core/include/openassetio/EntityReference.hpp), [ManagerInterface.hpp](https://github.com/OpenAssetIO/OpenAssetIO/blob/452a6aea5810a5757dfe13bc216abbdcba5c20d1/src/openassetio-core/include/openassetio/managerApi/ManagerInterface.hpp), [bal_animals.json](https://github.com/OpenAssetIO/OpenAssetIO/blob/452a6aea5810a5757dfe13bc216abbdcba5c20d1/examples/host/simpleResolver/bal_animals.json).

- **OpenUSD** (72d7fe3b8e67) [schema.usda](https://github.com/PixarAnimationStudios/OpenUSD/blob/72d7fe3b8e67828e8d8f1d7c80ffe22b1536a16c/pxr/usd/usdGeom/schema.usda), [authorReferences.py](https://github.com/PixarAnimationStudios/OpenUSD/blob/72d7fe3b8e67828e8d8f1d7c80ffe22b1536a16c/extras/usd/tutorials/referencingLayers/authorReferences.py), [HelloWorld.usda](https://github.com/PixarAnimationStudios/OpenUSD/blob/72d7fe3b8e67828e8d8f1d7c80ffe22b1536a16c/extras/usd/tutorials/referencingLayers/HelloWorld.usda), [camera.usda](https://github.com/PixarAnimationStudios/OpenUSD/blob/72d7fe3b8e67828e8d8f1d7c80ffe22b1536a16c/pxr/usd/pcp/testenv/testPcpDependencies.testenv/BasicVariantWithConnections/camera.usda), [references.h](https://github.com/PixarAnimationStudios/OpenUSD/blob/72d7fe3b8e67828e8d8f1d7c80ffe22b1536a16c/pxr/usd/usd/references.h).

- **CamDKit** (0362321d0372) [complete_dynamic_example.json](https://github.com/SMPTE/ris-osvp-metadata-camdkit/blob/0362321d03721a07029329cfc6f9e1e47bfa2bdf/src/test/resources/classic/examples/complete_dynamic_example.json), [complete_static_example.json](https://github.com/SMPTE/ris-osvp-metadata-camdkit/blob/0362321d03721a07029329cfc6f9e1e47bfa2bdf/src/test/resources/classic/examples/complete_static_example.json), [schema.json](https://github.com/SMPTE/ris-osvp-metadata-camdkit/blob/0362321d03721a07029329cfc6f9e1e47bfa2bdf/src/test/resources/classic/schema.json), [transform_types.py](https://github.com/SMPTE/ris-osvp-metadata-camdkit/blob/0362321d03721a07029329cfc6f9e1e47bfa2bdf/src/main/python/camdkit/transform_types.py), [timing_types.py](https://github.com/SMPTE/ris-osvp-metadata-camdkit/blob/0362321d03721a07029329cfc6f9e1e47bfa2bdf/src/main/python/camdkit/timing_types.py), [OpenLensIO_v1-0-1.pdf](https://github.com/SMPTE/ris-osvp-metadata-camdkit/blob/0362321d03721a07029329cfc6f9e1e47bfa2bdf/src/main/resources/res/OpenLensIO_v1-0-1.pdf), [OpenCV_to_OpenTrackIO.tex](https://github.com/SMPTE/ris-osvp-metadata-camdkit/blob/0362321d03721a07029329cfc6f9e1e47bfa2bdf/src/main/resources/lyx/OpenCV_to_OpenTrackIO.tex).

- **Alembic** (2ebcd3c27dca) [TimeSampling.h](https://github.com/alembic/alembic/blob/2ebcd3c27dca64930fc8e631d3d275a1d92eb8c0/lib/Alembic/AbcCoreAbstract/TimeSampling.h), [CameraSample.h](https://github.com/alembic/alembic/blob/2ebcd3c27dca64930fc8e631d3d275a1d92eb8c0/lib/Alembic/AbcGeom/CameraSample.h), [CameraTest.cpp](https://github.com/alembic/alembic/blob/2ebcd3c27dca64930fc8e631d3d275a1d92eb8c0/lib/Alembic/AbcGeom/Tests/CameraTest.cpp), [XformSample.h](https://github.com/alembic/alembic/blob/2ebcd3c27dca64930fc8e631d3d275a1d92eb8c0/lib/Alembic/AbcGeom/XformSample.h).

- **Blender** (7236b0c1dec0) [DNA_camera_types.h](https://github.com/blender/blender/blob/7236b0c1dec05c37bd303a6885b2afa1f119a2f8/source/blender/makesdna/DNA_camera_types.h), [DNA_anim_types.h](https://github.com/blender/blender/blob/7236b0c1dec05c37bd303a6885b2afa1f119a2f8/source/blender/makesdna/DNA_anim_types.h), [DNA_action_types.h](https://github.com/blender/blender/blob/7236b0c1dec05c37bd303a6885b2afa1f119a2f8/source/blender/makesdna/DNA_action_types.h).

- **glTF** (9c901fa53d79) [camera.perspective.schema.json](https://github.com/KhronosGroup/glTF/blob/9c901fa53d7931ea7b41631f2a360d00546dc728/specification/2.0/schema/camera.perspective.schema.json), [animation.sampler.schema.json](https://github.com/KhronosGroup/glTF/blob/9c901fa53d7931ea7b41631f2a360d00546dc728/specification/2.0/schema/animation.sampler.schema.json), [animation.channel.target.schema.json](https://github.com/KhronosGroup/glTF/blob/9c901fa53d7931ea7b41631f2a360d00546dc728/specification/2.0/schema/animation.channel.target.schema.json), [Specification.adoc](https://github.com/KhronosGroup/glTF/blob/9c901fa53d7931ea7b41631f2a360d00546dc728/specification/2.0/Specification.adoc).

- **glTFSamples** (e124e8d8d733) [Cameras.gltf](https://github.com/KhronosGroup/glTF-Sample-Assets/blob/e124e8d8d7330a5372bc2b4d00d39a4a9d7997ea/Models/Cameras/glTF/Cameras.gltf), [InterpolationTest.gltf](https://github.com/KhronosGroup/glTF-Sample-Assets/blob/e124e8d8d7330a5372bc2b4d00d39a4a9d7997ea/Models/InterpolationTest/glTF/InterpolationTest.gltf).

- **OpenCV** (44d43ef1f137) [calib.hpp](https://github.com/opencv/opencv/blob/44d43ef1f13720e987e328bec2886b4e1182c7ad/modules/calib/include/opencv2/calib.hpp), [out_camera_data.yml](https://github.com/opencv/opencv/blob/44d43ef1f13720e987e328bec2886b4e1182c7ad/samples/cpp/tutorial_code/calib3d/camera_calibration/out_camera_data.yml).

- **COLMAP** (950bddb2a43a) [models.h](https://github.com/colmap/colmap/blob/950bddb2a43a62f0c20c2c6cf1f83fa1614950ab/src/colmap/sensor/models.h), [format.rst](https://github.com/colmap/colmap/blob/950bddb2a43a62f0c20c2c6cf1f83fa1614950ab/doc/format.rst).

## N90 版本、依赖和采用

| 关系 | 事实及所有者 | 查询、变更与边界 |
|---|---|---|
| script → scene → occurrence → panel | 同一项目的 storyboard_version 按版本和内容摘要保存完整快照。场景、空间、镜头、画格及候选均有单独逻辑 ID。 | 草稿可以无素材或未知时长。移动画格只改变规划。shot 的独立摘要覆盖 subject、action、framing、motion、duration、keywords、参考图、约束和可选 N74 描述；改脚本文字不重算其他镜头的身份。 |
| candidate → intent / media / observed production | 候选固定创作版本、artifactId、内容、流及半开可用窗口。N89 的源事实支持媒体可行性。N74 既有 rendition 与选择的 N75 delivery 用精确输出 pin 验证，并作为采用时可重读的依赖保存。 | 同版本可有多候选，一个源可有多个用途。创作参考与已记录的生产输入分开。没有制作证明时，manifest 返回空工作流列表。后来发现一个相同内容的工作流不改变旧 manifest。 |
| candidate → observed placement | 作者可把当前选中放置的修订 ID、内容哈希和 clip ID 记在候选上，服务端核对该放置实际的源、流和摘要。 | 后补关联只说明作者查看过哪个放置。trace 将其单列。旧工程和只有原件的分镜都可以编辑。 |
| adoption → ordered operations → revision | N88 proposal version 固定 board ID、版本、摘要、CURRENT 或 PINNED_HISTORY、选择、遗漏和目标。N87 普通批次核对 HEAD、actor、输入、目标及操作版本，原提交回执记录新的修订。 | 空图片轨可进行多卡组装。替换命令保留正向单位速率剪辑的时长、效果与空间变换，要求独立音频。多个明确目标可一次确认。两种失败均由同一事务回滚。缺少源、覆盖不足、当前规划变化或归档时需重新查看。 |
| revision → actual placement → adoption | 权威成员与范围来自所查修订的 canonical snapshot。沿 parent 或恢复源读取带 digest 的批次回执，核验对应 proposal 已采用的版本与实际结果修订。明确的 splitLineage 连接新分支。 | 查询按当前租户、项目和资产读取授权。trace 返回所有画面放置与当前规划比较，按 clip、intent、candidate 或 asset 过滤。无证据显示 NO_PROVEN_ADOPTION；手工换源后只保留历史采用事实。旧 split 缺乏足够证据时不按相同像素猜测。计划引用与回执留在规划、编辑域。 |
| formal output → pinned revision | 通过 RenderJob、result、delivery 和提交请求中的 revisionId 追踪 Revision；再查 trace 与源依赖。 | 一个修订中含有该放置，仅证明提交输入。画面范围、遮挡、变换与裁切是否真的进入特定样本需解码测量。 |

追溯接口读取单个已授权项目的指定 revision。在同一数据库读快照中查版本、放置和回执，未建立异步索引或项目间遍历。比较采用时与当前相关子项，分别列出原选择、源或窗口变化、可选新候选、叙事/空间关联、画格与排序变化。可用的新选择只提供复核机会。未重新测量媒体时报告 NOT_REMEASURED。父版本变化且相关子项一致时报告 OTHER_BOARD_CONTENT_CHANGED。单次查询、草稿保存、候选变化和预览不会发起时间线写入、渲染或制作。

历史查询在保有读取权限时可访问归档版本。首次采用归档规划会失败。已确认后精确重试须满足现有授权和审批摘要，返回原回执。Undo 和 Redo 由时间线的恢复操作办理，规划版本计数保持独立。针对模型的建议只能作为新草案。跨域关系遵循已经采纳的 PROVENANCE_LINEAGE_V1、既有版本治理、artifact pin、N71/N73 回执、N74–76 镜头交付及 N87–89 的接口。[架构登记册](../governance/project-state/architecture-registry.yaml)

机器可读的解析结果保留 occurrence 顺序、相关环境、候选依赖、约束的重要性与保真度，关联 boardDigest、独立 intentVersion、旧 cameraVersion 和 manifestDigest。无交付回执时不提供推断的制作来源。同一创作版本可在不同剧本上下文下得到不同的 manifest。N91–93 消费固定版本，新的轨迹、生产、渲染和生成分别需要单独的范围及授权。[真实序列化样例](../../../contracts/http/media-api/resolved-shot-v1.example.json) · [解析镜头 JSON Schema](../../../contracts/http/media-api/resolved-shot-v1.schema.json)

### 放置在当前分镜中的对应关系

`storyboard.trace` 从指定时间线修订读取实际放置和采用回执，保留原始板、occurrence、shot、意图、候选版本、素材和范围。对同一板，在同一读事务取得当前版本及摘要，再以稳定的 occurrence ID 查找卡片。`currentBinding` 为 BOUND、UNASSIGNED 或 REMOVED。仅 BOUND 提供当前 shot 和创作版本。独立字段 `latestAdoptedShotVersion` 描述历史采用镜头在所查板版本中的创作版本。比较链接同时固定原始修订和 clip，使同一镜头的多次放置可以分别重开。

当前候选沿当前绑定和精确意图版本解析。`availableCandidates` 给出 ID、版本和相对采用板的变化。ARRIVED 表示原板没有该 ID，REVISED 表示该记录的版本改变，NEWLY_RELEVANT 表示原有记录因绑定或意图版本改变而进入这次出现的候选集，RETAINED 表示原有可选记录继续适用。`additionalCandidates` 列出 ARRIVED 的 ID。素材可用窗口、覆盖、授权和批准仍在显式提案流程校验。单改 occurrence 的备注记录为 OCCURRENCE_NOTES_CHANGED，媒体可行性保持 NOT_REMEASURED。

浏览器按追溯中指明的板版本和摘要读取比较与选择。遇到更新的板，操作者重新检查当前 HEAD，再选择放置与候选。切换比较时仅最后一次选择可显示。外部客户端可以用相同的版本与身份重建此过程。

## 操作指南

1. 在已授权项目中打开 **Script** 或 **Storyboard**。填写剧本，添加叙事场景、可选环境和镜头。为每次镜头使用创建 occurrence，在里面添加连续画格。镜头局部时间以秒为单位，例如 5/2。保存后按 v1、v2 等版本重开，检查时间累计、未知时长和源绑定。
2. 上传获准的参考图、视频，或选择已有源、已登记相机镜头及现有放置。保存镜头后为该创作版本添加候选，明确选择可用窗口。用 Board preview 步进检查或按规划节奏预览。历史版本仍可读取，冲突保存保留本地草案，可显式重载或逐项合并。
3. 选择目标画面轨、候选和起点，核对遗漏卡及独立音频。打开 shared proposal，在同一个项目下保存调整、Preview，再 Confirm。编辑器展示操作、基线与结果摘要。查询已采用放置可打开原镜头、回执和当前版本对照。后续仅勾选需要替换的放置，其他放置继续使用其原素材。
4. 从空白时间线开始剪普通素材时，保留原 editing 工作流。需要补充规划时才新建板，在“Inspect existing placements and deliveries”中选用现有版本，之后可只替换目标放置。未知相机保持未知。
5. 个人 Agent 从认证后的 MCP tools/list 开始，使用 storyboard.list/read/shot/create/revise/trace。proposal.context 提供目标的当前修订与源 pin，通过 proposal.create/revise/preview 保存供其他客户端复核的版本。具备权限的主体通过已有确认、结果、Undo 流程继续。HTTP 的 storyboards、creative-proposals 和 OpenAPI 提供相同记录。浏览器中的修改可由独立会话继续，批准绑定实际 actor。

N91 候选给出上述问题的具体取舍、可执行交换及面向 N92 的接续条件。[机位、镜头与运镜](versioned-camera-motion.md)
