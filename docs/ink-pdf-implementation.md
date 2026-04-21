# 笔迹模块实现说明

## 1. 总体架构

主画布的笔迹系统不是单一控件，而是一个由 Compose、Android View、Ink SDK 和本地持久化拼起来的链路。当前实现主要分成四层：

- `CanvasScreen.kt`：负责画布页面的总编排、触控分流、图层顺序和提交时机。
- `InkBackendFactory` / `AndroidxInkBackend`：负责把原始触点数据和当前 InProgressStrokesView 包装到统一的 AndroidX Ink 管线里，后续厂商 SDK 只替换采集适配层。
- `InProgressStrokesView`：负责当前正在书写的笔迹预览和 AndroidX Ink 级别的 stroke 收束。
- `HistoryCanvasView`：负责已提交笔迹的历史渲染，内部通过 AndroidX Ink renderer 绘制。
- `StrokeManager`：负责把原始触点数据整理成应用内部的 `Stroke`，并在需要时转换成 Ink SDK 所需的数据结构。

笔迹和数学页共用同一块工作区，但它们的触控职责被拆开了：数学页负责图元选择和几何操作，笔迹层负责连续书写。这个拆分很重要，因为一旦交互层互相抢事件，就会表现成“能点不能写”或者“写第一笔会丢”。

## 2. 画布层级

当前画布层级大致是：

1. 页面底图层，Compose 画出的白纸分页背景。
2. 历史笔迹层 `HistoryCanvasView`，使用 AndroidX Ink renderer 直接绘制已提交笔迹。
3. 数学层 `MathOverlayView`。
4. 当前笔迹层 `InProgressStrokesView`。
5. 选择层 `SelectionOverlayView`。
6. 额外的手势/工具入口层，例如套索相关的 `pointerInteropFilter`。

其中历史层负责已经落盘的内容，当前笔迹层负责正在写的内容，选择层只在真的有选区、预览或变换时才显示。空闲时如果仍然把选择层挂在最上层，就可能把触控命中抢走，所以现在它是“有内容才可见”。

数学层现在也被改成了非交互式覆盖层：它只负责绘制，不负责吃 touch 或 hover。这样做是为了避免它在笔迹场景下意外抢到 S Pen 的命中。

## 3. 触控入口

笔迹入口主要在 `CanvasScreen.kt` 的 `InProgressStrokesView.setOnTouchListener`。事件进入后，处理流程是：

1. 先复制原始 `MotionEvent`，再用 viewport 的逆矩阵把坐标转换到文档空间。
2. 根据 `actionIndex`、`toolCheckIndex`、`toolType`、设备名和 source 信息做输入分类。
3. 先处理数学模式下的手指路由，再处理数学编辑器的逐步选点。
4. 再做 palm rejection、套索/橡皮等工具分支。
5. 最后才进入真正的写字状态机：`AndroidxInkBackend` 先把事件归一化，再把采样同时送入 `StrokeManager` 和 `InProgressStrokesView`，`ACTION_DOWN` 创建 stroke，`ACTION_MOVE` 持续加点，`ACTION_UP` 或 `ACTION_CANCEL` 收束并提交。

实时层现在会先做页内起笔判定：只有第一笔落点在当前页矩形内时，`InProgressStrokesView` 才会开始收笔；开始后则继续采样，页外部分会通过宿主裁剪和实时视图的 `maskPath` 页外遮罩一起隐藏，不会因为碰到边界而中断书写。

大致可以理解成下面这条管线：

```text
raw MotionEvent
  -> viewport 坐标变换
  -> stylus / finger / eraser / mouse 分类
  -> 数学模式路由或笔迹路由
  -> AndroidxInkBackend.startStroke / addToStroke / finishStroke
  -> InProgressStrokesView 收束 AndroidX stroke
  -> commitFinishedStroke
  -> HistoryCanvasView + repository 持久化
```

## 4. 输入分类

当前输入分类不是只看 `toolType`，而是同时看三个信号：

- Android 的 `toolType`。
- `InputDevice.SOURCE_STYLUS`。
- 设备名，比如 Samsung / S Pen 相关名字。

现在用于写字的“stylus-like”判定会把这些情况都纳进来：

- `TOOL_TYPE_STYLUS`
- `TOOL_TYPE_ERASER`
- `TOOL_TYPE_MOUSE`
- `SOURCE_STYLUS`
- Samsung / S Pen 风格设备名

这么做是为了兼容部分机型上系统误报成 finger 的情况。对于这类设备，如果只看 `TOOL_TYPE_STYLUS`，S Pen 会被误判成普通触摸，结果要么被 palm rejection 拦掉，要么被路由到别的手势逻辑里。

`StrokePredictionController.isSamsungSpenLike(...)` 也走了同样的思路：优先看设备名，再看 tool type 和 source。`AndroidxInkBackend` 在构造 Ink 输入时会把这些 stylus-like 事件映射成 `InputToolType.STYLUS`，这样预测和正式落点能保持一致。

## 5. palm rejection 和 viewport 手势

现在的 palm rejection 只在 `ACTION_DOWN` / `ACTION_POINTER_DOWN` 时生效，而且只会拦截明确不是 stylus-like 的输入。这样可以避免把一整笔的 `MOVE` / `UP` 过程误杀掉。

画布根部还有一层 `pointerInput`，专门处理 viewport 的平移和缩放。它只在下面这些情况下接管：

- 多指手势。
- 开启 palm rejection 时的单指手指平移。

如果是 stylus-like 输入，这层不会把事件当 viewport 手势消费掉。这样笔迹层和视图变换层就不会互相干扰。

## 6. 当前笔迹状态机

笔迹状态通过几个状态变量串起来：

- `activePointerId`
- `inProgressInkId`
- `inProgressStrokeId`
- `activeStrokePageIndex`
- `activeStrokePageBounds`
- `inProgressOverlayVisible`
- `activePredictionSession`
- `pendingStrokesByInkId`
- `committedInkIds`

流程是：

- `ACTION_DOWN` 时，如果当前没有 active stroke，就调用 `strokeManager.startStroke(...)` 和 `inProgressView.startStroke(...)`。
- `ACTION_MOVE` 时，把事件送给 `StrokePredictionSession` 和 `StrokeManager.addToStroke(...)`，同时更新 `InProgressStrokesView`。
- `ACTION_UP` 时，先 `finishStroke(...)`，再 `commitAndDrainFinishedSdkStrokes(...)`。
- `ACTION_CANCEL` 时，做同样的收尾，但会走取消分支。

`commitFinishedStroke(...)` 会把最终 `Stroke` 写回 `drawingData`、undo 栈和 `HistoryCanvasView`，然后再通过 `contentRepository.appendAdd(...)` 持久化。

`commitAndDrainFinishedSdkStrokes(...)` 则负责把 `InProgressStrokesView` 产出的 SDK stroke 收回来。如果应用内部已经留了 `pendingStroke`，就把它和 SDK stroke 合并；如果没有，就用当前 brush 和当前页位点生成 fallback stroke。

## 7. 历史渲染

`HistoryCanvasView` 不会直接重放触摸事件，而是从 `drawingData.strokes` 重建历史层。当前实现通过 `TiledInkHistoryRenderer` 按缩放级别生成并缓存位图 tile，再由 AndroidX Ink 的 `CanvasStrokeRenderer` 绘制每个 tile 内的已提交 stroke：

- `rebuildHistory()` 只触发重绘，不再维护 RenderNode 树。
- tile 以文档坐标为基准，根据 `viewportTransform.safeScale` 选择 scale bucket，所以放大后会重建更高精度的历史位图。
- 缩放进行中会冻结历史层的渲染桶，并把它限制在一个较低的预览上限，这样缩小时能用更少的 tile 覆盖更大的文档区域；缩放结束后才切回当前 scale 并重绘高清历史位图。
- 缩放结束后会在后台预热当前 scale 附近的几个 bucket，减少下一次放大或缩小时的 tile cache miss。
- 历史层的输出和当前写字层共用同一套 Ink stroke 数据，因此不同设备的视觉结果更一致。

屏幕旋转或其他尺寸变化时，画布不会回到初始居中位置，而是以当前可见区域中心对应的文档点作为锚点重新计算 offset，这样屏幕上的内容会尽量保持原地。

这样做的好处是历史层可以在所有设备上统一使用 AndroidX Ink 的渲染路径，并让宿主层只负责硬件合成和视口变换，减少历史层自身的状态分叉。

### 重建 stroke 时的 shape 刷新

历史层在重建已保存的笔迹时，不能只把采样点重新喂给 `InProgressStroke` 然后直接 `toImmutable()`。这样得到的 stroke 可能只有输入批次，没有完成 shape 计算，最后会表现成“仓库里有笔迹，但画布是空白的”。

当前实现里，`StrokeManager.buildStrokeFromPoints(...)` 和 `StrokeManager.finishStroke(...)` 都会在 `finishInput()` 之后显式调用 `updateShape()`，再转成 immutable stroke。这样 `HistoryCanvasView` 和 `CanvasStrokeRenderer` 才能拿到可渲染的 mesh 数据。

## 8. 交互层的特殊处理

`SelectionOverlayView` 和 `MathOverlayView` 现在都被改成了非交互视图：

- `dispatchHoverEvent(...)` 返回 `false`。
- `onTouchEvent(...)` 返回 `false`。
- 空闲时不保持可见。

这是为了避免它们在不需要的时候仍然占住命中测试。尤其是 S Pen 场景，hover 很容易让上层视图提前拿到焦点或命中，导致后续 down 事件没有进入写字层。

## 9. 这次修复最终落到哪里

这次问题最终不是单点 bug，而是三层叠加：

- S Pen 输入的分类不够稳，会出现 tool type / source 误报。
- 覆盖层在空闲时仍然长期挂在最上层，可能抢命中。
- 一次异常的笔势之后，写字状态没有被彻底清空，下一笔第一下可能被旧状态挡住。

当前版本已经把这三层都处理掉，所以最新 retest 能恢复正常书写。

## 10. 笔迹样式持久化

主笔记现在把实时层的样式输入直接落到历史层，仍然走 AndroidX Ink 的采样和重建链路，不再手写一套替代渲染。

- `StrokeData` 现在带有 `epsilon`，用于让重建时的 Ink brush 和实时层保持一致。
- `PointData` 和运行时 `StrokePoint` 现在会保留 `tiltRadians` 和 `orientationRadians`，这样 stylus 轨迹在回放时还能保留笔触质感。
- `StrokeData` 现在也会保存 `strokeUnitLengthCm`，这样粗细和压感在回放与选区变换后仍能保持和实时层一致的物理尺度。
- `CanvasScreen.kt` 构造当前笔刷时显式使用和 Ink backend 一致的 epsilon，避免实时层和历史层的笔划形态漂移。
- `StrokeManager` 负责把 `MotionEvent` 采样直接转换成 `StrokeInput`，保存时也直接从这些样式字段反推 `StrokeData`，保证历史层重建仍然经过 AndroidX Ink。
- `NoteSnapshot` 已升级到 version 4；旧笔记因为字段有默认值，仍然可以继续加载。

这个方向的原则很简单：几何和样式都尽量交给 AndroidX Ink，仓库里只保存重建所需的最小数据，不存完整 mesh，也不把历史渲染再分叉成另一套专用格式。