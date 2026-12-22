# Kotlin/WinRT 代码规模与结构评审

评审基线为 `codex/kmp-projection-architecture` 的 `98a7b8772`。本文保留实施前的统计、行号和建议，沿用 [PLAN.md](../PLAN.md) 的范围与模块顺序。实施结果见[架构演进计划](kmp-architecture-roadmap.md)和[定向验证记录](../winrt-benchmarks/results/kmp-structure-20261222.md)。历史行号可用 `git show 98a7b8772:仓库相对路径` 查看。

**建议先清理已退出主路径的私有实现，再减少重复的测试输入。生产代码优先解决类型注册、投影描述符和宿主清单的规则分散。** 单纯把大文件拆小，仍会留下同一字段改几处、同一场景搭几遍的问题。

## 代码在哪里

按提交中的 Git 对象统计，1,587 个 `.kt` 文件共 346,748 个物理行。测试占 42.48%。从上轮起点 `858d41048` 到本次提交，Kotlin 净增 2,279 行，主源码增 1,250 行，测试增 1,029 行。运行时净增 896 行，其中 503 行在测试中。这个区间只比较两个提交，未计入本地未提交改动。

| 归属 | 主源码 | 测试 | 独立夹具与探针 | 合计 |
| --- | ---: | ---: | ---: | ---: |
| winrt-runtime，含 contracts | 58,640 | 53,793 | 78 | 112,511 |
| winrt-generator | 26,175 | 33,000 | 0 | 59,175 |
| windows-toolkit-gradle-plugin，含 ide-model | 27,649 | 30,116 | 266 | 58,031 |
| winrt-compiler-plugin，含调用契约和 lowering | 28,537 | 7,839 | 0 | 36,376 |
| winrt-compiler-plugin/ide，含 FIR 适配 | 18,348 | 10,710 | 0 | 29,058 |
| winrt-metadata | 14,497 | 7,859 | 0 | 22,356 |
| winui-gallery | 18,537 | 593 | 0 | 19,130 |
| winrt-benchmarks | 2,689 | 847 | 0 | 3,536 |
| winrt-samples | 2,127 | 345 | 0 | 2,472 |
| kotlin-winrt-build-convention | 988 | 1,121 | 0 | 2,109 |
| winrt-authoring | 535 | 974 | 335 | 1,844 |
| winrt-projections | 6 | 113 | 31 | 150 |
| **合计** | **198,728** | **147,310** | **710** | **346,748** |

- 主源码包含示例和已签入的生成文件。Gallery 四个标明生成来源的文件共 6,921 行，其中 [动画](../winui-gallery/src/winuiMain/kotlin/io/github/composefluent/winrt/gallery/GalleryLottieSource.kt)占 5,008 行，[图标](../winui-gallery/src/winuiMain/kotlin/io/github/composefluent/winrt/gallery/GalleryIconData.kt)占 1,604 行。单独统计这些资源，避免把移动生成物当成简化了运行时。
- `winrt-projections` 的 150 行只代表版本库内的 Kotlin。构建时生成的 SDK 投影体积、编译耗时和最终二进制大小需要单独测量。另有 5,319 行 `.kts` 和 23,429 行 XAML，均未计入表中。
- 53 个至少千行的 Kotlin 文件占总行数的 43.09%。其中 [生成器测试](../winrt-generator/src/test/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionGeneratorTest.kt)与 [工具包测试](../windows-toolkit-gradle-plugin/src/test/kotlin/io/github/composefluent/windows/toolkit/gradle/WindowsToolkitPluginTest.kt)共 43,832 行，占全项目 Kotlin 的 12.64%。

### 相同文本集中在测试

| 分组 | 参与比较的行 | 至少连续 8 行相同 | 至少连续 12 行相同 | 至少连续 20 行相同 |
| --- | ---: | ---: | ---: | ---: |
| 主源码 | 168,346 | 3,076 | 726 | 236 |
| 测试 | 131,184 | 16,102 | 9,257 | 2,705 |

按 12 行窗口，测试重复覆盖率为 7.06%，主源码为 0.43%。其中生成器大测试文件内部重复 5,824 行，工具包大测试文件内部重复 1,641 行，合计占测试重复覆盖行的 80.64%。**重复覆盖行数不能作为净删减承诺。** 相同输入可能在验证不同结果，字段遗漏或策略分叉也未必产生相同文本。

统计方法为按 Git 树顺序读取 `.kt`，先单列 `-fixture/` 与 `src/developmentPolicyProbe/`，再按源码集名称中是否包含 `test` 区分测试，忽略大小写。重复扫描分组进行，去掉行首尾空白、空行、包和导入声明、整行 `//` 注释，保留标识符和字面量。每个窗口与首次出现比较，同文件排除与首次出现重叠的窗口，对后续命中位置按行取并集。该方法会漏掉改名复制，也可能包含模板字符串。

## 可以先减掉什么

### 1. 移除已失去调用方的实现

以下 568 个物理行来自五个文件。已核对私有声明、块内互调和区间外引用，仍需在删除后编译并验证对应行为。表中行号固定在评审基线。

| 文件与区间 | 候选行数 | 内容与保留边界 |
| --- | ---: | --- |
| [WinRTMetadataLoader.kt](../winrt-metadata/src/main/kotlin/io/github/composefluent/winrt/metadata/WinRTMetadataLoader.kt) 2909–2948、2954–2969 | 56 | 旧 ASCII 和 GUID 字节扫描。现有 [GUID 解析](../winrt-metadata/src/main/kotlin/io/github/composefluent/winrt/metadata/WinRTMetadataLoader.kt)使用属性参数。保留 2950 行的 `readUInt16Le` |
| [WinRTMetadataSemanticHelpers.kt](../winrt-metadata/src/main/kotlin/io/github/composefluent/winrt/metadata/WinRTMetadataSemanticHelpers.kt) 1261–1267 | 7 | 两个失去调用方的属性访问器查询 |
| [KotlinProjectionSupportRenderer.kt](../winrt-generator/src/main/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionSupportRenderer.kt) 772–912、4539–4630 | 233 | 两条旧计划文件输出路径和四个专用辅助函数。[现有断言](../winrt-generator/src/test/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionGeneratorTest.kt)要求旧文件缺席。保留 TSV 输出和 authoring 仍使用的 `toArrowMapFunction` |
| [KotlinWinRTCompilerPlugin.kt](../winrt-compiler-plugin/src/main/kotlin/io/github/composefluent/winrt/compiler/KotlinWinRTCompilerPlugin.kt) 1681–1890、2493–2494、2570–2620 | 263 | 旧 IR 查询和符号、列表解析入口及 ASM 写入函数。[当前入口](../winrt-compiler-plugin/src/main/kotlin/io/github/composefluent/winrt/compiler/KotlinWinRTCompilerPlugin.kt)委托给调用点 lowering，[后端](../winrt-compiler-plugin/callsite-lowering/src/main/kotlin/io/github/composefluent/winrt/compiler/callsites/lowering/WinRTDirectCallBackend.kt)维护自己的符号。保留 1666–1679 行共享查询 |
| [KotlinWindowsToolkitPlugin.kt](../windows-toolkit-gradle-plugin/src/main/kotlin/io/github/composefluent/windows/toolkit/gradle/KotlinWindowsToolkitPlugin.kt) 4550–4558 | 9 | 未调用的生成源码挂载函数。保留仍有调用方的条件目录选择逻辑 |

运行时还有一条可单独清理的链。[对象包装](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/ComWrappersSupport.kt)和[参数封送](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/ComWrappersSupport.kt)都调用 `PlatformInspectableInterop.kt` 中的 `platformTryCreateProjectedReference`，经过[内置投影钩子](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/BuiltInInspectableProjectionHooks.kt)最终到达[唯一实现](../winrt-runtime/src/commonMain/kotlin/windows/foundation/FoundationBuiltInProjectionSupport.kt)，固定返回 `null`。可以删除两处空分支和转发，保留初始化、借用引用、可组合对象和缓存的原有顺序。此项未计入 568 行。

### 2. 让测试只描述场景的差异

- **生成器输入。** 同一份 6 行 [IWidget 接口](../winrt-generator/src/test/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionGeneratorTest.kt)出现 33 次，同一份 9 行 [Widget 默认接口](../winrt-generator/src/test/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionGeneratorTest.kt)出现 13 次。两者合计 315 行。用两个返回新实例的小函数即可把 46 处构造各缩成一行。让 IID、槽号、所有权等正在被测试的差异留在用例中。避免引入一套通用 WinMD 测试 DSL。
- **生成器断言。** [单个支持文件测试](../winrt-generator/src/test/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionGeneratorTest.kt)长 1,178 行，有 376 行用 `assertTrue` 或 `assertFalse` 直接检查 `.contains(`。按消费者需要检查公开签名、文件归属、注册记录和生命周期操作。保留没有其他检查能覆盖的源码形态约束。对局部变量拼写和重复模板断言，先指出替代它的行为检查再删除。一次生成，多组断言复用结果。
- **Gradle 环境。** [延迟生成](../windows-toolkit-gradle-plugin/src/test/kotlin/io/github/composefluent/windows/toolkit/gradle/WindowsToolkitPluginTest.kt)和[缓存恢复](../windows-toolkit-gradle-plugin/src/test/kotlin/io/github/composefluent/windows/toolkit/gradle/WindowsToolkitPluginTest.kt)共享 29 行准备代码。沿用 [writeMinimalGradleFixture](../windows-toolkit-gradle-plugin/src/test/kotlin/io/github/composefluent/windows/toolkit/gradle/WindowsToolkitPluginTest.kt)，再提取本地 NuGet 包与 WinMD 准备。两个场景分别保留，尤其保留删除输出后重新生成的验证。

## 生产代码的设计优先级

### 1. 类型注册只维护一套字段合并规则

[结构体注册](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/ValueBoxingRegistration.kt)连续调用 `registerCustomAbiTypeMapping` 与 `registerMetadata`，[内置时间和异常映射](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/SystemProjections.kt)也有相同模式。两条路径都走 [update](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/WinRTTypeId.kt)，每次写索引后都触发[查找缓存失效](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/WinRTTypeId.kt)。更值得注意的是，[第一套合并](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/Projections.kt)保留 `enumEntries` 和 `isExceptionType`，[第二套合并](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/SystemProjections.kt)没有传这两个字段，会回到[默认值](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/WinRTTypeId.kt)。现有调用是否会覆盖已经填写过这两个字段的类型，还需定向复现。

建议由 `WinRTTypeRegistry` 负责增量合并，已有描述符只覆盖明确给出的字段。完整结构体一次发布，保留 helper 映射的首次写入语义、动态注册返回值、别名和生成代码的防重入路径。先用 [晚注册与替换](../winrt-runtime/src/commonTest/kotlin/io/github/composefluent/winrt/runtime/WinRTTypeIdTest.kt)和[缓存刷新](../winrt-runtime/src/commonTest/kotlin/io/github/composefluent/winrt/runtime/TypeProjectionCacheTest.kt)验证，再判断是否需要补一条字段保留用例。只在实际测量后评价初始化性能。

### 2. 投影描述符只定义一次字段

[Kotlin companion](../winrt-generator/src/main/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionEventRenderer.kt) 和 [TSV](../winrt-generator/src/main/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionSupportRenderer.kt) 分别从同一个计划提取 27 个同名字段，TSV 多出 `PROJECTION_VISIBILITY`。修改其中一端容易漏掉另一端。把字段选择和取值集中在一个遍历函数中，由 KotlinPoet 与 TSV 各自决定如何写出。无需为每个类型新建字段表或通用中间模型。

保留[输出模式选择](../winrt-generator/src/main/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionEventRenderer.kt)、空列表处理、TSV 的 U+001F 分隔符和可见性差异。用同一个小模型分别生成两种格式，与各自改动前的输出比较。无需把两种格式做成逐字相同。

### 3. Gradle 任务共享输入规则，各自保留输出和诊断

- **宿主清单。** 已有 [AuthoredHostManifestRecord](../windows-toolkit-gradle-plugin/src/main/kotlin/io/github/composefluent/windows/toolkit/gradle/GenerateWinRTIdentityTask.kt) 和结构化 JSON 读取。[构建宿主](../windows-toolkit-gradle-plugin/src/main/kotlin/io/github/composefluent/windows/toolkit/gradle/BuildWinRTAuthoringHostTask.kt)、[核对产物](../windows-toolkit-gradle-plugin/src/main/kotlin/io/github/composefluent/windows/toolkit/gradle/ValidateWinRTAuthoredCandidatesTask.kt)、[暂存运行时资产](../windows-toolkit-gradle-plugin/src/main/kotlin/io/github/composefluent/windows/toolkit/gradle/StageWindowsPackageRuntimeAssetsTask.kt)、[生成清单](../windows-toolkit-gradle-plugin/src/main/kotlin/io/github/composefluent/windows/toolkit/gradle/WinAppManifestGenerator.kt)仍各自读取相同字段。先在插件内共用一次字段解析，保留缺失、空值、非法类名各自的诊断。现有记录会过滤或归一化部分字段，不能把它的空结果直接用于所有任务。保留显式类映射优先、JAR 筛选，并区分宿主清单数组和 runtimeconfig 的同名映射。运行时和 authoring 可共用样例验证，避免引入对 Gradle 的依赖。
- **PRI 资源。** [第一处](../windows-toolkit-gradle-plugin/src/main/kotlin/io/github/composefluent/windows/toolkit/gradle/KotlinWindowsToolkitPlugin.kt)与[第二处](../windows-toolkit-gradle-plugin/src/main/kotlin/io/github/composefluent/windows/toolkit/gradle/KotlinWindowsToolkitPlugin.kt)的 1115–1178 行和 1298–1361 行逐行相同。提取 64 行配置涉及的文件筛选和延迟 Provider 绑定。保持两个任务的输入输出声明、包专属路径，以及缺少 makepri 时各自的警告和错误行为。
- **编译器版本。** [版本清单](../winrt-compiler-plugin/compiler-versions.properties)和[构建约定](../kotlin-winrt-build-convention/src/main/kotlin/winrt.compiler-plugin.gradle.kts)已经存在，但[根构建](../settings.gradle.kts)、[工具包设置](../windows-toolkit-gradle-plugin/settings.gradle.kts)、[工具包任务](../windows-toolkit-gradle-plugin/build.gradle.kts)与[IDE 打包](../winrt-compiler-plugin/ide/build.gradle.kts)分别列出两套非默认版本的编译器与 lowering 项目。由同一份清单派生项目对，保留每个补丁版本的独立编译和坐标。下一次增加编译器版本时，这项比合并四个短构建脚本更有价值。

### 4. 热路径只合并确实相同的步骤

[IMapView](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/WinRTCollectionProjections.kt) 与 [IMap](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/WinRTCollectionProjections.kt) 的读取流程各 70 行，同一相对位置有 63 行相同。可以抽私有内联函数处理空指针、延迟类型句柄和已有包装器复用。可变性、IID、键值映射、借用或接管所有权、具体包装工厂仍由两端明确选择。若引入额外捕获、分配或破坏内联，就保留现状。

## 有意保留的边界

- [公共声明](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/ComVtableInvoker.kt)、[JVM](../winrt-runtime/src/jvmMain/kotlin/io/github/composefluent/winrt/runtime/ComVtableInvoker.jvm.kt) 和 [Native](../winrt-runtime/src/mingwX64Main/kotlin/io/github/composefluent/winrt/runtime/ComVtableInvoker.mingwX64.kt) 各有 24 个 `invokeArgs` 重载。保留类型化调用和[旧二进制链接入口](../winrt-runtime/src/jvmMain/kotlin/io/github/composefluent/winrt/runtime/WinRTJvmFfmDowncallHandles.jvm.kt)。将来若签名经常漂移，可由一份签名清单生成声明。避免为了少写源码而引入 `vararg Any?`、装箱和运行时分派。
- Native 的[弱读取](../winrt-runtime/src/mingwX64Test/kotlin/io/github/composefluent/winrt/runtime/RcwIdentityMapNativeTest.kt)与[携带前值读取](../winrt-runtime/src/mingwX64Test/kotlin/io/github/composefluent/winrt/runtime/RcwIdentityMapNativeTest.kt)虽然用例相似，后者有额外的前值与见证对象。保留 GC、重新进入、地址复用和最终释放检查。上轮列表与数组结果不能替代 Map 的实测。
- IDE 在仓库目录结构上隶属编译器插件，单独占 29,058 行。[IDE 构建](../winrt-compiler-plugin/ide/build.gradle.kts)已有隔离 FIR 与共用字节码的约束。按职责分别统计 IDE、编译器和调用点后端，暂时保持发布边界。拆出新模块前先证明能去掉依赖或重复构建。

## 建议的最小验证

| 变更 | 定向验证 |
| --- | --- |
| 私有实现和测试输入清理 | 按模块编译，过滤受影响的元数据、生成器与 lowering 测试。核对旧文件仍缺席、现行生成输出不变，测试场景仍独立 |
| 注册和 CCW | 在 JVM 与 mingwX64 验证注册替换、缓存失效、组合对象、借用与最终释放。新增验证只覆盖已有用例缺失的行为 |
| 描述符与工具包 | 同一小模型分别检查两种输出。用一个显式覆盖默认目标的清单核对各阶段，再运行受影响的 PRI 和配置缓存用例 |
| Map 读取 | 先跑[读者所有权](../winrt-runtime/src/commonTest/kotlin/io/github/composefluent/winrt/runtime/WinRTCollectionProjectionTest.kt)及 Native 重新进入用例。用相同输入对照上一版的耗时、分配和最终释放，保留 JVM 对照 |

上述数字只描述评审基线。实施后的规模、测试范围和性能结果单独记录，便于逐项复核。
