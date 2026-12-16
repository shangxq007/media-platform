# 剪辑与交付

在工作区的项目列表打开项目摘要，选择视频编辑。已有项目从当前编辑分支的服务器版本打开。新项目先初始化时间线，再从素材区添加有使用权限的音视频。图文编辑保留独立入口。

## 剪辑

- 用时间尺或预览滑块定位。Previous frame 和 Next frame 按编辑帧率移动，Precise seek 可输入 1/24 等分数。Timeline zoom 只调整时间尺。
- 拖动片段主体，松手后服务端验证移动。橙色边缘可拖动，也可聚焦后按方向键逐帧向内收短。确认裁剪前可取消，拖动中按 Esc 可放弃。Snap 可切换吸附。Lock placement 是当前会话的移动和裁剪保护，不会锁住其他用户或禁止更改效果。
- 在 Move track 逐轨勾选画面和声音，输入同一偏移，预览全部目标，确认一次即可联动移动。该选择只用于这次编辑。负起点、重叠和依赖转场的移动可能被拒绝。单片段换轨使用 Destination track。定位到片段内部后用 Set split at playhead 设置切点，再确认 Split clip。删除并合拢间隙前先检查 Preview ripple delete 列出的受影响片段。
- 在片段检查器调整关键帧。可用 Compare with saved picture and sound 对照保存版本，再点 Show draft。镜头替换和创意提案均需单独确认。历史修订只读，返回编辑头后再改动。

## 声音、字幕与导出

Monitor only 的静音和独听仅供监听。要改变导出请用片段混音、增益曲线和淡入淡出。替换配音选择目标片段、素材、音轨和精确起点，试听后确认。字幕使用时间线秒数，起点包含、终点不包含。确认字幕后才会进入保存版本。

出现冲突时重新加载 HEAD，核对素材版本与区间，恢复可用草稿，重新预览并确认。响应不明时只重放同一已确认请求，随后核对版本历史。不要重复创建相同的编辑。

在 Render and delivery 核对版本、毫秒范围、尺寸和帧率。Submit RenderJob 会先检查能力。任务完成后选择 Create delivery 和 Download output video。导出绑定提交时的修订，不含监听设置和未确认草稿。当前字幕输出为烧录，其他组合以实际能力检查为准。

## 笔记本操作

视频编辑默认收起外侧面板，可用页面上方的面板按钮重新展开。左侧预览，右侧用 Go to 切换检查工具，下方时间尺可横向滚动。播放头吸附保留精确分数。关闭 Snap 后自由拖动按百分之一秒定位。锁定组选中的任一轨会取消待确认的移动，解锁后请重做预览。需要单独换轨时先取消联动选择，再用 Destination track 和 Exact time。向外拖动裁剪手柄不会延长素材。

在 Keyframes and transform 选择 Opacity，用 Add key at playhead 创建关键帧。关键帧时间相对于片段起点，不能重复或落在终点。编辑后先 Preview 再 Confirm。Undo 和 Redo 需核对当前修订。

### Pointer editing at short durations

Press the clip body to select and move it. Below 40 CSS pixels the orange start grip sits at the upper left and the end grip at the lower right. The middle band stays available for movement, even at one frame. Focus an edge and use the arrow keys for frame steps. Escape cancels a drag.

Changing the active clip, operation, zoom, lock or linked membership retires a pending placement. A new inspector selection leaves linked membership intact. Submitted requests retain their original retry identity.
