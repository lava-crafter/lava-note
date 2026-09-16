<!--
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
-->

# 数学模块实现说明

## 1. 总体架构

数学模块被拆成四层：

- `app/src/main/java/com/lavacrafter/notes/math/`：数学域模型、表达式解析、几何构造、渲染、触摸路由和编辑对话框。
- `app/src/main/java/com/lavacrafter/notes/data/`：数学快照持久化与笔记文件读取。
- `CanvasScreen.kt` 和 `canvas/`：主画布中的数学嵌入、状态协调和 UI 层。

## 2. 数据模型

### 数学对象

`MathModels.kt` 中定义了：

- `GeoObject.Point`
- `GeoObject.LineSegment`
- `GeoObject.Circle`
- `GeoObject.FunctionGraph`

每个对象都可以返回：

- 锚点列表。
- 边界框。
- 测量结果。
- 平移或变换后的副本。

### 数学子画布

`MathWidget` 表示一个数学子画布，包含：

- 图元列表。
- 子画布边界。
- 内容视口。
- 显示状态，例如网格、坐标轴、颜色和标签。

数学工作区本身就是一个平面直角坐标系，页面上的点、线、圆、函数图像和由几何运算生成的结果图元都带有明确坐标。这个坐标系只受工作区相机影响，不依赖屏幕布局本身。

数学层使用独立的 `math/math_snapshot.bin` 快照保存，不再和笔迹操作日志混在一起。

快照版本仍为 7。旧 Float 图元和依赖字段保持原有 wire 顺序，新版本同时追加 `preciseGeoObjects` 与 `preciseDependency`；读取时优先使用精确字段并回退旧字段，写入时双写两种表示。

## 3. 表达式解析

`MathExpressions.kt` 负责：

- 去掉 `$...$`、`\(...\)`、`\[...\]` 这类常见公式包裹。
- 把 LaTeX 形式的 `\frac`、`\sqrt` 等转换为 exp4j 可理解的表达式。
- 支持常见函数和常量。
- 编译表达式并缓存编译结果。
- 按变量求值。

常量数值字段使用同一套规范化器和 `evaluateMathConstant(...)`，拒绝变量、方程和非有限结果。exp4j 求值保持为 Double，只有进入 Android/Compose 坐标与 Canvas 绘制边界时才转换为 Float。

## 4. 几何构造

`MathGeometry.kt` 提供纯数学函数：

- 中点和 n 等分点。
- 平行线、垂线、中垂线、延长线。
- 圆切线。
- 角平分线。
- 旋转、轴对称、中心对称。
- 交点、零点、极值搜索。

这些函数都尽量保持独立，不依赖 UI。

## 5. 渲染

`MathRendering.kt` 使用 Canvas 直接绘制：

- 子画布背景。
- 网格。
- 坐标轴。
- 图元本体。
- 锚点和测量信息。

函数图像使用 exp4j 逐步采样，并对跳变区域进行断线处理，以避免把渐近线误连成一条线。函数图像直接绘制在坐标系上，编辑层只收集解析式和变量名，不再要求单独输入宽高来定义图像形状。

当前渲染链路在缩放场景下有两点关键实现：

- `MathWidgetRenderer.drawBody(...)` 会接收当前可见的 document 视口，并映射到 widget 的 content 视口，得到本次渲染使用的可见采样范围。
- `drawFunctionGraph(...)` 会先把函数定义域与可见采样范围求交，再根据缩放倍率重算采样步长，同时限制单帧最大采样点数，确保放大后清晰且不会无限过采样。

`MathOverlayView.kt` 统一通过 `MathWidgetRenderer.drawBody(...)` 实时矢量重绘，
并传入当前可见视口，避免缓存位图在缩放时与文档网格发生坐标漂移。

## 6. 触摸与编辑

`MathTouchRouter.kt` 负责：

- 命中测试。
- 图元拖拽。
- 锚点拖动。
- 框选后的交互入口。
- 数学页里只保留移动和旋转手柄，缩放和拉伸手柄不再参与交互。

`MathEditorFlow.kt` 负责把编辑请求、逐步选择和提示文案统一起来：

- 编辑器气泡共享一份 `MathEditorRequest`。
- 画布上的 stylus 选择会回写到同一份 request。
- 预览和正式生成共用 request 里的定义字段。
- 线段、圆和几何变换类操作会按步骤推进选择状态，spen 点下去后就会确认当前一步并切换到下一步。

`MathTouchRouter.kt` 现在还提供了 `pickTargetAt(...)` 一类的非破坏性命中查询，页面可以在不启动拖拽的情况下把选点结果写回编辑器。

路由器向页面返回稳定 widget ID，并提供 `cancelInteraction()`。`MathPageScreen` 以 note、workspace 和 workspace-page 三元身份管理处理器及临时状态，换页时先取消旧手势并在新列表加载完成前关闭命中测试，避免处理器继续捕获旧页面集合。

`MathEditorDialog.kt` 负责：

- 收集输入参数。
- 根据当前操作构造新的图元或新子画布。
- 统一从编辑层调用纯数学构造函数。

当前编辑器已经缩成左上角气泡，不再遮住整个工作区。它不是独立的模态输入框，而是一个和页面状态同步的控制面板：你可以在气泡开着的时候继续观察坐标系、选图元和预览结果。

当前编辑层把定义值和显示值分开：点、线段、圆会直接记录工作区坐标；交点、零点和极值会记录猜测点与搜索范围；函数只记录表达式和变量名。这样做可以让定义系统在重建时不依赖屏幕布局。

## 7. 主画布集成

`CanvasScreen.kt` 中增加了：

- 数学页入口按钮。
- 数学层状态和预览渲染。
- 数学层持久化触发。
- 左上角数学气泡的嵌入式编辑入口。

说明：与数学无关的画布状态、历史/选择/PDF/工具/UI 职责已拆分到 `canvas/` 下，`CanvasScreen.kt` 现在主要保留入口组合和数学层接入。

`MathPageScreen.kt` 提供了独立的数学页面：

- 全屏坐标系背景。
- 专用数学工具栏。
- 数学图层的单独保存与预览更新。
- 更大的触摸命中范围，适合手指拖拽和缩放。
- 左上角气泡保持打开时，手指可以继续做平移/缩放，触控笔可以逐步点选定义所需的图元。
- 工具栏里的“坐标轴”菜单可以直接切换工作区视角缩放，便于查看函数图像的单位变化。
- 触控笔选点会在整数坐标附近自动吸附，悬浮只预览，按下才提交。
- 数值标签统一通过 `MathNumberFormatter` 格式化，精度来自 `AppPreferences.mathDecimalPlaces`。

数学层显示顺序是：

1. 历史笔迹层。
2. 数学层。
3. 选择层和其它交互层。

## 8. 已知注意点

- 某些高级几何操作依赖“当前选中的数学子画布”。如果没有选中对象，对话框会返回空结果。
- 函数图像在缩放时会实时重采样；当可见区域非常大且函数数量较多时，CPU 开销仍会明显上升。
- 旋转、镜像、平行、垂线等操作目前更偏向“生成新的结果图元”，不是复杂的图元拓扑约束编辑器。
