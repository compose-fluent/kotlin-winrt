# Kotlin/WinRT 结构复评 · 7769efd78

基线为 `codex/kmp-projection-architecture` 的 `7769efd78`。与[上一轮评审](kmp-structure-review.md)相同，代码行数只统计提交中的文件。下文记录复评时的行为和建议，代码行号对应基线。实施结果见[架构演进计划](kmp-architecture-roadmap.md)和[定向验证记录](../winrt-benchmarks/results/kmp-review-7769efd78.md)。

**先修复已经复现的两处分歧，再减掉没有调用者的实现和反复搭建的测试环境。** 生产代码中更值得改的是同一条规则有多个实现、同一组输入被反复筛选，以及构建时生成了消费方用不到的明细。

## 规模和变化

1,589 个 Kotlin 文件共 343,938 行，较 `98a7b8772` 净减 2,810 行，其中主源码减少 1,344 行，测试减少 1,466 行。52 个千行以上文件占 145,671 行。主源码含样例和签入的生成资源，不含构建目录里的 SDK 投影、Kotlin DSL 和 XAML。

| 模块 | 主源码 | 测试 | 独立夹具及探针 |
| --- | ---: | ---: | ---: |
| Runtime 含 contracts | 58,521 | 53,872 | 78 |
| 编译器插件及调用点模块 | 28,269 | 7,839 | 0 |
| IDE 含 FIR 适配 | 18,348 | 10,710 | 0 |
| 生成器 | 25,757 | 31,993 | 0 |
| Windows 工具包 | 27,176 | 29,578 | 266 |
| 元数据 | 14,431 | 7,859 | 0 |
| Gallery | 18,537 | 593 | 0 |
| 基准、示例、构建约定、authoring 及投影 | 6,345 | 3,400 | 366 |
| **合计** | **197,384** | **145,844** | **710** |

测试占 42.4%。去掉空行、整行 `//` 注释、包名和 import，去首尾空白，比较连续 12 行完全相同的片段。排除首次出现和与其重叠的匹配，按后续覆盖行去重。主源码为 529 / 167,092 行（0.32%），测试为 7,470 / 129,713 行（5.76%）。两项上轮分别为 0.43% 和 7.06%。这个方法能找出重复准备代码，不能推算可删除行数，也识别不了不同写法的同一规则。

## 先修两处可观察的行为分歧

### Gallery 的签名设置改变了开发启动方式

[Gallery 配置](../winui-gallery/build.gradle.kts#L207)在 WinUI 3 未签名时选无包、自包含部署。[根 README](../README.md#L36)要求默认开发命令保留 AppX 身份和资源访问能力。[包启动任务](../windows-toolkit-gradle-plugin/src/main/kotlin/io/github/composefluent/windows/toolkit/gradle/RunWinAppPackageTask.kt#L285)明确拒绝这组配置。

清空签名指纹后用离线 Gradle 探针读取 `:winui-gallery:runWinAppPackageWinuiJvmMain` 和 `:winui-gallery:runWinAppPackageMingwX64MainDebugExecutable`，两者均为 `packageType=None`、`selfContained=true`、`supportsDevelopmentRun=false`。两个直接启动任务均已启用。只读取任务配置，未启动 GUI。

建议让部署模式独立于签名。按现有文档默认使用有包身份、框架依赖的开发模式，明确选择自包含时使用直接启动任务。保留签名 MSIX 和 WinUI 2 UWP 分支。验证时分别检查两种目标的开发资格及 AppX 资源访问，单看签名资格会漏掉这次问题。

### 同一个宿主清单选出不同的 DLL

[工具包](../windows-toolkit-gradle-plugin/src/main/kotlin/io/github/composefluent/windows/toolkit/gradle/AuthoredHostManifest.kt#L28)读取结构化 JSON，[authoring](../winrt-authoring/src/jvmMain/kotlin/io/github/composefluent/winrt/authoring/WinRTAuthoringHostManifest.kt#L165)和[运行时](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/AuthoringHostManifestActivation.kt#L44)各自解析文本。上轮合并覆盖了工具包内部，仍有两个消费者使用不同的转义规则。

用已有 JVM 产物从隔离的 `windows-package-runtime-assets/demo.host.json` 查询 `Sample.App`。清单包含 `assemblyName=Demo`、`hostExportsClass=Demo.Exports`、`activatableClasses=["Sample.App"]` 和 `targetArtifact=Fallback.dll`，只改变 `activatableClassTargets` 中指向 `Lib.dll` 的键。

| JSON 中的键 | 工具包 | authoring 按类名查询 | Runtime 选中的候选 |
| --- | --- | --- | --- |
| `Sample.App` | Lib.dll | Lib.dll | Lib.dll |
| `Sample.\u0041pp` | Lib.dll | 未命中，键仍含转义文本 | Fallback.dll |

复现止于候选选择，未加载 DLL。建议共用类名、类到文件映射的解码和显式映射优先规则，保留工具包的格式诊断和运行时的文件发现。先让三个入口共用上述样例，再在 JVM 和 mingwX64 核验缺省目标及非法输入。引入通用 JSON 依赖前要比较 Native 链接体积，运行时保持独立于 Gradle。

## 优先减掉哪些代码

| 顺序 | 依据和改法 | 必须保留的边界 |
| --- | --- | --- |
| 1. 清理失去生产入口的引用包装 | 从 [ownedReference](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/ComWrappersSupport.kt#L2336) 追到私有 `OwnedCcwReference`、[createLease 和 wrapOwnedReference](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/ManagedReferenceHostSupport.kt#L4)、[borrowed](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/AbiReferenceLease.kt#L29)。候选区间合计 79 行主源码及 [74 行测试](../winrt-runtime/src/commonTest/kotlin/io/github/composefluent/winrt/runtime/ManagedReferenceHostSupportTest.kt#L23)。先核对引用，随删除编译双目标 | 保留 `detachReference`、`AbiReferenceLeaseSupport.create`、真实引用释放顺序、异常清理和重入测试 |
| 2. 清理私有编译器辅助代码 | [调用点插件](../winrt-compiler-plugin/callsite-lowering/src/main/kotlin/io/github/composefluent/winrt/compiler/callsites/lowering/WinRTProjectionCallSiteCompilerPlugin.kt#L659)有 5 个私有查询函数和 15 个私有限定名在本文件只出现一次。[后端](../winrt-compiler-plugin/callsite-lowering/src/main/kotlin/io/github/composefluent/winrt/compiler/callsites/lowering/WinRTDirectCallBackend.kt#L1371)另有 5 个私有常量，[元数据加载器](../winrt-metadata/src/main/kotlin/io/github/composefluent/winrt/metadata/WinRTMetadataLoader.kt#L1916)有 3 个布局常量。可按模块核对后清除 | 同名符号在其他文件仍有使用。保留插件入口、反射及代码生成所需符号，定向编译调用点和布局样例 |
| 3. 合并测试准备 | [工具包测试](../windows-toolkit-gradle-plugin/src/test/kotlin/io/github/composefluent/windows/toolkit/gradle/WindowsToolkitPluginTest.kt#L79)的 22 段 settings 仅工程名不同，另有 19 段 properties 完全相同，共 567 行。抽两个局部写入函数，预计净减约 490 行。[生成器测试](../winrt-generator/src/test/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionGeneratorTest.kt#L2611)第 2611 和 2677 行起有相同的 30 行基类模型 | 测试内保留输入差异，分别断言继承和重新声明去重。保留配置缓存恢复、变体错配和默认 SDK 的独立入口 |
| 4. 让断言能识别错误行为 | [异步测试](../winrt-runtime/src/commonTest/kotlin/io/github/composefluent/winrt/runtime/WinRTAsyncInteropTest.kt#L545)用 `launch` 和 `join()` 验证结果失败，子协程若意外取消，父协程可能继续通过。可共用失败和取消断言，让父协程取得异常并检查类型及资源清理 | 保留四种 await 入口、完成处理器释放、重入、并发和 GC 条件 |
| 5. 区分项目记录和公开功能 | [元数据辅助类](../winrt-metadata/src/main/kotlin/io/github/composefluent/winrt/metadata/WinRTMetadataSemanticHelpers.kt#L2051)将 33 条历史对照记录全部标为已完成，[测试](../winrt-metadata/src/test/kotlin/io/github/composefluent/winrt/metadata/WinRTMetadataModelTest.kt#L2539)再逐项复写名称并验证全为真。此断言无法发现实现退化。优先用实际投影语义验证 | 保留前面三项辅助表分类断言。该模块配置了发布任务，相关类型和函数是公开 API，历史接口按兼容策略处理，不凭仓内零调用直接删除 |

[生成器测试](../winrt-generator/src/test/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionGeneratorTest.kt#L2611)和[工具包测试](../windows-toolkit-gradle-plugin/src/test/kotlin/io/github/composefluent/windows/toolkit/gradle/WindowsToolkitPluginTest.kt#L79)共 42,584 行，两文件内部重复覆盖合计 6,017 行，占测试重复覆盖的 80.55%。生成器测试中有 2,818 行以 `assertTrue` 或 `assertFalse` 开头且同行调用 `.contains(`。优先合并同一语义的拼写检查，保留公开签名、槽位、资源归还以及禁止退回慢路径的断言。无需为此引入通用测试 DSL。

## 生产设计的四个切入点

1. **组件生成只筛选一次。** [支持文件生成器](../winrt-generator/src/main/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionSupportRenderer.kt#L147)入口已按组件过滤映射，后面有 11 处调用 [authoringEntryTypeNames](../winrt-generator/src/main/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionSupportRenderer.kt#L765) 重新建集合，8 处还筛选相同的非静态运行时类。按一次生成共享类型名和非静态类列表，局限在组件分支内。保留空集合代表全部映射的语义，先核对 wrapper 的 `StaticClass` 判断，再决定是否合并。比较组件、引用 SDK 类型和 Native 实现模式的输出及排序。
2. **ABI 分类由现有契约维护。** [调用点契约](../winrt-compiler-plugin/callsite-contract/src/main/kotlin/io/github/composefluent/winrt/compiler/callsites/WinRTAbiRecipeKinds.kt#L4)、[生成器](../winrt-generator/src/main/kotlin/io/github/composefluent/winrt/projections/generator/KotlinModulePlatformAbiCallSupport.kt#L835)和[编译器规划器](../winrt-compiler-plugin/callsite-lowering/src/main/kotlin/io/github/composefluent/winrt/compiler/callsites/lowering/WinRTProjectionCallSitePlanner.kt#L1550)分别定义同一组 7 种载体和 4 种转换，部分靠 `valueOf(name)` 对接。后两者直接使用契约枚举，KotlinPoet、IR 和具体类型映射留在各自模块。保留公开运行时注解，定向验证无符号枚举、布尔、字符和结构体。
3. **按消费需求生成描述文件。** [写入端](../winrt-generator/src/main/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionTypeShapeRenderer.kt#L34)输出可见性和完整 ABI 明细，[渲染器](../winrt-generator/src/main/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionSupportRenderer.kt#L480)先收集所有行再拼成字符串。仓内查到的[读取端](../windows-toolkit-gradle-plugin/src/main/kotlin/io/github/composefluent/windows/toolkit/gradle/GenerateWinRTIdentityTask.kt#L311)检查行格式后只提取类型名和 internal 标志。先试行内部构建精简输出，保留完整格式、[已有契约测试](../winrt-generator/src/test/kotlin/io/github/composefluent/winrt/projections/generator/KotlinProjectionGeneratorTest.kt#L19178)及旧文件读取。确认外部消费者后再考虑改默认值。
4. **避免生成器重复构造大字符串。** [缓存键](../winrt-generator/src/main/kotlin/io/github/composefluent/winrt/projections/generator/KotlinModulePlatformAbiCallSupport.kt#L798)按返回绑定、每个参数绑定等拼接字符串，未命中后登记计划时会再次构造。[两轮间移交](../winrt-generator/src/main/kotlin/io/github/composefluent/winrt/projections/generator/KotlinModulePlatformAbiCallSupport.kt#L287)还会浅拷贝 6 张表和 1 个集合。先复用单次查询的键，再根据 JVM 分配和峰值决定是否共享只读数据。保留出现次数和实际发射记录的区别，避免长时间持有完整计划对象。

第三项用 2026-12-18 已有的 Gallery WinUI 2 发布样本复核。文件位于 `winui-gallery/build/winui2/kotlin-winrt/native-demand/releaseExecutable/sources/0/kotlin-winrt-support/type-shape-descriptors.tsv`。在内存中仅保留表头及 `PROJECTION_VISIBILITY` 行，数据行从 27,929 降至 3,378，UTF-8 字节从 4,417,569 降至 258,887，减少 **94.1%**。逐项比较后，3,378 个类型和其中 1,965 个内部类型的集合均一致。样本来自既有构建，不能据此推断编译时间、峰值内存或最终程序大小。

## 暂缓的改造

- [内置类型索引](../winrt-runtime/src/commonMain/kotlin/io/github/composefluent/winrt/runtime/WinRTTypeClassifier.kt#L11)的 16 项描述各有两组别名集合。类型集合都是单元素，运行时名称只有 Char16、Object 和 TimeSpan 额外登记了 5 个别名。可以试验直接按主类型、主名称及额外名称建索引。先测 JVM 和 Native 常驻对象、冷启动与查找成本，保留数组名和 Duration 映射。
- IDE 的预览、热重载和调试有独立的生命周期，Gallery 也有签入的资源。暂不按文件大小拆模块或移动资源。优先消除会改变行为的重复决策，避免在运行时热路径加通用分发层。

## 验证范围

本次做了 Git 对象统计、调用点核对、离线 Gradle 配置探针、JVM 清单对照和已有 TSV 样本比较。未运行全量测试、Native 基准或重新生成 SDK。建议首批只做两处行为修复和前三项清理，分别验证。涉及生成器时再测输出一致性、分配和峰值。保持 Native 列表、数组解箱和 COM 快速路径现状，相关改动继续使用[现有性能基线](kmp-architecture-roadmap.md)。
