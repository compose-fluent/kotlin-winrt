# XAML runtime contract

The shared metadata and managed lifecycle contracts serve WinUI and UWP XAML.
Existing `WinUIXaml` lifecycle/model names remain compatible; neutral
`XamlTypeDefinition` and `registerXamlTypeDefinition` names use the same implementation.
Generic ABI, projection and marshaling support retains `WinRT` names. Windows App
SDK deployment and Appx packaging are separate responsibilities.

Hosts call `XamlRuntime.initialize(XamlFramework.WinUI)` or
`XamlRuntime.initialize(XamlFramework.UWP)` before registering projections or invoking
user code. Repeating the same selection is allowed; changing it after explicit
initialization or first projection use fails. Without explicit initialization,
`KOTLIN_WINRT_USE_WINDOWS_UI_XAML_PROJECTIONS` supplies the existing process default.
This follows CsWinRT's `Configuration/FeatureSwitches.cs` and `Projections.cs` mapping
boundary. Shared XAML ABI helpers use `XamlInterfaceIds`; existing `WinUIXamlInterfaceIds`
and `WinUIXamlMetadataProvider` retain their fixed WinUI behavior.

The Windows SDK's UWP `IXamlType` omits WinUI's inline `BoxedType` member and exposes
it on `IXamlType2` instead. `XamlTypeAbi` adapts the shared method bodies at the ABI
boundary, including inherited calls. Application CCWs expose the selected
`IXamlMetadataProvider`, and their member/type results use that framework's IIDs.
UWP consults registered component providers without activating the Windows App SDK
controls provider. No external providers yields an empty namespace array; unknown
type lookup yields a null result with success. `UWPXamlRuntimeTest` verifies the
real SDK interface identities and slots on synthetic COM objects. This runtime
coverage does not establish packaged UWP application or AppContainer compatibility.

Executable callback memory follows Windows SDK `memoryapi.h`'s APP wrapper at
the final platform boundary. Both targets use `VirtualAllocFromApp` and
`VirtualProtectFromApp` from the SDK's `api-ms-win-core-memory-l1-1-3.dll` import
contract; these functions also support desktop processes. The shared path writes
RW memory, changes it to RX, flushes the instruction cache and frees allocation
failures. AppContainer requires the
`codeGeneration` capability for RX, so a development tool's AppContainer sandbox
without that capability cannot substitute for desktop or packaged UWP validation.
Desktop executable-memory smoke covers allocation, protection and invocation;
packaged UWP smoke must additionally exercise the capability and the bundled JVM's
own executable memory, which is outside the Kotlin callback allocator.

Generated sources and compiler/runtime artifacts must be rebuilt together after
the `WinRTXaml` to `WinUIXaml` symbol rename and the `WinUi`/`Uwp` to `WinUI`/`UWP`
capitalization change. Public Kotlin APIs and enum entries use `WinUI` and `UWP`;
consumers must update their imports and references and regenerate compiled bindings.

Ownership follows `.cswinrt/src/WinRT.Runtime/ComWrappersSupport.cs` (`GetInterfaceTableEntries`), `.cswinrt/src/cswinrt/code_writers.h` (`write_composable_constructors`), and `.cswinrt/src/WinRT.Runtime/Interop/EventSource{TDelegate}.cs`.

- Generated `IComponentConnector` is another interface in the page type CCW definition. `createComposableCCWForObject` constructs that outer before invoking the native factory. The connector must never be a separate object substituted for the page.
- `Connect` receives a borrowed inspectable. Use existing `WinRTObjectMarshaller.fromAbi` and the normal typed projection conversion; do not attach ownership to the incoming pointer or release it. Store the resolved control in a generated instance field.
- `GetBindingConnector` returns a caller-owned interface pointer when a binding scope exists. Without such a scope, initialize the out pointer to null and return success. Reuse normal interface marshaling for non-null scopes.
- The actual native Page aggregation and `Application.LoadComponent` call must be verified in Gallery. An ABI-shaped synthetic host only proves outer interface identity and callback mechanics.
- As in CsWinRT `MarshalInspectable<T>.CreateMarshaler2`, a derived page crosses `Object`/`IInspectable` boundaries as its controlling managed outer. The nondelegating native inner implements inherited SDK ABI calls and must not replace that object identity in activation results or component loading.
- Generated event code uses projected event add/remove APIs, `EventSource` and existing delegate/reference tracking. It must not maintain an independent global callback registry. Any generated unsubscribe hook must retain the same handler instance used for subscription.
- Named controls and initialization state are fields on each page. Kotlin constructor calls are lowered to `initializeWinUIXamlComponent(constructorCall)` after the complete constructor returns, including secondary constructor bodies. Delegating base-constructor calls are not wrapped. Kotlin 2.4 rich constructor references contain invocation bodies and follow the same lowering. The managed `WinUIXamlComponent` interface carries the contract across compilation boundaries; it has no IID or CCW entry.
- User code overrides `initializeComponent()`, calls `super.initializeComponent()` to execute the generated guarded load, and then accesses named controls. There is no separate initialized callback. Repeated base calls preserve the loaded tree and subscriptions; arbitrary user override statements are ordinary Kotlin code and are not automatically idempotent. Constructor exceptions skip initialization; initialization exceptions propagate before the call returns an instance.
- A separate generated construction guard owns the automatic call to the user override. Authoring's activation boundary ensures completion before marshaling the result; if a compiled constructor call already completed it, the activation check does nothing. This also covers factories supplied by callers that do not use compiler lowering. Failure is retained and no partially initialized result is published by the activation factory.
- This is the user-requested C++/WinRT lifecycle alignment: `strings/base_implements.h` owns `create_and_initialize`, and `nuget/readme.md#initializecomponent` documents construction followed by initialization. CsWinRT remains the ABI/composition reference. The plugin must be enabled in consuming Kotlin modules; reflection bypassing compiled Kotlin call sites must explicitly use `initializeWinUIXamlComponent` after construction. Native target validation remains a separate gate.
- XamlCompiler `CSharpPagePass1.tt` guards reentrant loading before `LoadComponent`; Kotlin keeps this guard. To satisfy the approved failure contract, final generated code distinguishes loading, loaded and failed: successful repeat and synchronous reentry do nothing; failure propagates and subsequent attempts fail with the original cause rather than duplicate partially installed subscriptions. This is a narrow documented difference from the C# boolean guard. No thread-safe background XAML loading is implied.

`XamlConnectorIdentityTest` verifies same outer IUnknown, same managed receiver, per-instance dispatch, borrowed target ownership and null connector output using a synthetic connector-shaped interface (its GUID is not the WinUI IID). `EventRuntimeInfrastructureCommonTest` verifies existing token/handler ownership. Native execution and real WinUI loading remain separate integration gates.

## Exclusive content ownership

`WinUIXamlContentHost` manages a slot whose previous contents are permanently discarded.
Create it on the UI thread and close it on that thread when the window closes. For a WinUI
Frame the host can be set up with the projected types from the application.

```kotlin
val pages = WinUIXamlContentHost<UIElement>(
    readContent = { frame.content },
    install = { frame.content = it },
    enqueue = { action -> queue.tryEnqueue { action() } },
    rendering = CompositionTarget.rendering,
    observeUnload = { element, signal ->
        val root = element.asWinRT<FrameworkElement>()
        if (!root.isLoaded) null else {
            val event = root.unloaded
            val token = event.addUnscoped { _, _ -> signal() }
            AutoCloseable { event.remove(token) }
        }
    },
)
window.closed.add { _, _ -> pages.close() }
pages.replace { DetailPage() }
```

The factory runs synchronously inside a fresh `WinRTLifetime`. It covers nested constructors
and XAML load, including children created before their parent loads. Failed construction
releases what was already registered. If the setter throws, the host uses the mounted
instance to determine which lifetime to keep. Check `pages.content` when updating history.
Before replacing a loaded root, the host observes its Unloaded event. Only a committed
replacement can retire that root. XAML can deliver descendant Unloaded events in later
dispatcher callbacks. A one-shot rendering listener batches detached generations before
posting releases on the UI queue. Each root must have detached before that frame.
A failed attempt disarms its observer. A root that never loaded can skip observation.
If the application omits these hooks, its dispatcher must provide the same ordering.
Closing cancels any pending listener and drains even roots whose event hasn't arrived.

Generated components register typed event and binding state. Reconnecting a template slot
uses both the connection ID and the publisher instance. Template references held by the
parent are weak. Temporary Unloaded, StopTracking and template recycling preserve the
ability to reattach. A cache that reuses instances should keep a separate `WinRTLifetime`
per entry, call `capture` for construction and close the lifetime on eviction.

If a publisher throws during a temporary disconnect, the connection keeps the original
error as the cause of a rejected reconnect. Permanent close releases that error and
drains the remaining slots. A removal that closes the component and then throws still
reports its error to the caller. It cannot reopen the component.

In a capture, `element.click.add(handler)` and `+=` on projected XAML instance events
automatically register a removal. Explicit `addClick` tokens, static events and non-XAML
events remain caller-owned. For shared resources use `WinRTLifetime.withoutCapture`.
Removing a captured subscription explicitly by its token or matching handler
also releases the lifetime's removal action. The lifetime still owns any other
subscriptions, including further registrations of the same handler.
For other resources use `own` or `onClose` for an explicit transfer. Jobs and application
callbacks do not inherit the thread-local owner. Enter the lifetime again explicitly for
late work. Cleanup runs once in reverse order and reports subsequent failures as suppressed
exceptions. Ordinary COM references, borrowed inputs and other subscribers retain their
usual ownership.

Generated bindings keep a weak handle to the original owner. Binding updates and deferred
assignments re-enter it on the UI thread while it is open. Each managed template realization
has a separate lifetime for components created during these callbacks. Recycling an item
invalidates its old write-back callbacks before disconnecting subscriptions. The realized
controls can accept another item. Closing the realization ends its lifetime.
Refreshing a phase revokes the copied listeners for that phase before the first
native unsubscribe can reenter managed code. Other phases keep their listeners.
A full update, stop or close revokes every phase. A callback rechecks its
generation after resolving the weak receiver.

## Cross-heap ownership and release

The generated `DependencyObject` projection joins eligible owned results to the XAML
reference tracker during capture. A late typed connection can enroll an existing
wrapper before publishing the connection. Enrollment never gives a mount permission
to close that wrapper. A caller holding a separate COM reference can continue using it
after retirement. An independent raw reference outside the protocol can keep a native
subtree reachable until its owner releases it.

For a composed object, the instance reference and a separately retained tracker reference
each require a tracker-source notification. A borrowed pointer carries no release obligation
of its own. Aggregated interfaces share the nondelegating inner lifetime. A managed alias
keeps the discovered targets of its COM identity reachable while the alias is live.
Neither its cleaner nor the registry holds that graph strongly. Closing one alias unlinks
only that source.

The runtime services XAML tracking requests on both targets. After an asynchronous content
retirement it can also request one walk when both the number of registrations and the
net increase in outstanding identities and targets pass their thresholds. An early,
successful host walk can extend the next registration budget by at most half. Unused
allowances never accumulate. These thresholds are internal scheduling decisions.
Synchronous dispatch, a rejected enqueue and host shutdown skip this extra work. During a
walk the runtime publishes managed edges before removing global pins and restores the pins
before XAML unlocks the graph. The JVM requests a collection. Kotlin/Native waits for its
collection and cleaners. COM returns delayed by the walk resume after the graph unlocks.
The application does not need to traverse controls or force a collection.

A final call lease can delay a close without changing who requested it. A successful
explicit disconnect leaves the last return available to the XAML host. A cleaner can
complete its own registration even if the host never flushes. A synchronous flush and
the normal return path claim the same registration at most once. These boundaries do
not guarantee any particular collection time or rendering interval.

## Authored XAML types

`WinUIXamlTypeDefinition` and `WinUIXamlMemberDefinition` correspond to the
`XamlUserType` activator and `XamlMember` getter/setter delegates emitted by
XamlCompiler's `CSharpTypeInfoPass2.tt`. CsWinRT owns the underlying CCW/RCW
identity and inspectable marshaling; Kotlin reuses those runtime responsibilities.
Generated accessors perform direct Kotlin calls. The runtime does not reflect
over properties, interpret markup, or duplicate value-type classification.
The generated registration includes Kotlin `KClass` values for the native base
and member types. When the SDK metadata provider has no IXamlType for one of
those system types, Kotlin supplies the `XamlSystemBaseType` identity and
underlying type that XamlCompiler's C# output would put in its type table.

Registered definitions extend the existing authored identity provider with
`IsConstructible`, `ActivateInstance`, `ContentProperty`, and `GetMember`.
Activation completes the two-phase XAML construction contract before publishing
the owned inspectable result. Getter outputs are owned by the caller; setter
inputs are borrowed. Members not declared on the type delegate to its base.
Identity-only registrations retain their existing nonconstructible behavior.
Unsupported activation/member lookup and failed literal parsing leave their
ABI result pointers null, following CsWinRT's `write_out_initialize` rule.

The Kotlin source scanner now emits an application-only WinMD before
XamlCompiler pass 1. It recognizes adjacent same-basename Kotlin/XAML classes,
their WinRT bases, constructors callable without arguments, and explicitly typed public or
internal instance properties. An explicitly declared type is required for a
property exposed to XAML because the first compiler pass precedes Kotlin IR.
The scanner emits Kotlin registration sources with direct constructors and
getter/setter calls. The page's generated load method registers all application
types before invoking `Application.LoadComponent`. Kotlin semantic compilation
then emits the authoritative application WinMD for pass 2.

Application-only XAML model activators accept constructors whose parameters all
have Kotlin defaults, matching semantic export's direct `Type()` factory. Public
WinRT component authoring retains CsWinRT's separate zero-parameter ABI rule.

Gallery pages and shared controls use the pre-analysis WinMD, isolated semantic
compilation, final XAML compilation, and main Kotlin compilation stages.
Compiled bindings use generated calls with template scopes, phase tracking,
deferred elements, converters and binding updates. JVM and Native execution
remain separate integration checks, recorded in the Gallery migration inventory.
Template connector construction prepares the data root without updating child
targets. DataTemplate updates run through the SDK's processing/context callbacks;
ControlTemplate initialization waits for the template's completion connection,
as in `CSharpPagePass2.GetBindingConnector` and `Connect`.
The temporary DataContext listener holds the connector weakly. Phase zero of
`ProcessBindings` disconnects it before applying the item. If the SDK reenters
processing or closes the realization during the add operation, removal waits
for the returned token. A copied handler cannot reinitialize the previous item.
ControlTemplate scopes use the SDK's `Microsoft.UI.Xaml.Controls.ControlTemplate`
identity. Their data source is the templated parent, while deferred element
lookups use the realized template visual root's namescope.
Replaying a deferred target value is a source update and suppresses TwoWay
write-back, matching XamlCompiler's assignment-before-listener connection order.
A failed update, deferred setter or write-back stops tracking, discards pending
assignments and attempts every subscription removal before propagating the
original error. Cleanup errors are attached to that original error.
`FallbackValue` and `TargetNullValue` literals use the target member type and the
same SDK, mapped-type and `CreateFromString` conversion bridge as `x:Property`
defaults. Numeric function arguments and indexes become constants of their
declared parameter type, preserving unsigned bits and floating precision on
both targets without parsing strings during binding updates.

The semantic compilation exports representable instance properties into the
application-only `KotlinXaml.winmd`. It uses Kotlin IR types and accessor
visibility, excludes generated `x:Name` properties, and preserves nullable value
types as `IReference<T>`. Private binding inputs remain in this compiler-only
schema and are excluded from runtime member registration and component ABI export. This
schema is separate from authored component ABI export. The metadata writer
owns Property/MethodSemantics encoding, following CsWinRT
`WinRTTypeWriter.AddPropertyDefinition`. The initial XAML analysis consumes
the scanner's application declaration WinMD. `@WinUIXamlContentProperty` maps
implicit child content to an explicitly typed property in both passes and in
the generated runtime metadata.

Writable Kotlin map properties expose the same dictionary contract as
XamlCompiler's `XamlUserType`: `IsDictionary`, `KeyType`, `ItemType`, and a
generated typed `AddToMap` callback. Writable lists expose `IsCollection` and
`AddToVector`. Both use the shared container type lookup, including XBF type
queries before `IXamlMember.Type` is requested. Read-only maps do not advertise
an insertion callback.

Closed arrays, nullable values and collections carry explicit compiled type shapes.
`FullName` uses XBF's standard names (for example `Int32[]` and
``Windows.Foundation.IReference`1<Int32>``), while `UnderlyingType`, `BoxedType`,
`ItemType` and `KeyType` preserve the corresponding metadata identity. Nested
type arguments cannot be reconstructed from an erased Kotlin `KClass`.
Nullable string conversion delegates to the inner type's converter; system type
fallbacks leave SDK-owned parsing to the SDK metadata provider, as in C#.
Classes implementing projected list or map interfaces carry the same typed
insertion contract. Their schema uses closed InterfaceImpl TypeSpec signatures,
following `WinRTTypeWriter.GetTypeSpecification`.

Attached members retain the getter's target type, allow getter-only access, and
advertise a dependency property only when its static DependencyProperty exists.
Content properties can refer to inherited members. A definition's initializer
initializes its own companion or object, and ordinary model classes receive
bindable metadata without being registered as Windows Runtime components.

`@WinUIXamlCreateFromString("Parse")` names a public companion/object factory
accepting one String and returning the represented value. A fully qualified
factory on another type is also supported. Both schema passes emit WinUI's
`CreateFromStringAttribute.MethodName`, and the owning module compiles the typed
factory delegate for `IXamlType.CreateFromString`. No runtime method reflection
is used. Factory results that are XAML components complete initialization before
being marshaled, just as activation results do. Private companions do not export
public static members, while representable private inputs remain available to
the page's compiled bindings.

XAML libraries publish their declaration schema in the existing library identity's
`xamlSchemaRecords`, separately from `authoredMetadataRecords`. Consumers materialize
these records only for XAML header analysis and compilation; they do not generate
projections or activation hosts for the application schema. Each library uses a
`<module>.KotlinXaml` assembly identity and a matching dependency WinMD filename.
Both XAML passes recognize dependency model names as their original Kotlin names.
The existing compiler support identity carries the runtime registrars, while AppX
resource variants carry the compiled XAML/XBF payload.

Model-only Kotlin libraries use an isolated semantic compilation to export their
public XAML schema, including inferred property types. Their normal JAR/KLIB
contains generated accessors and a registrar published through the same library
identity. Unsupported implementation members are omitted from this schema;
XAML page schemas retain strict diagnostics. Windows SDK metadata is compiler
input for collection and nullable value type signatures, and does not require
generating SDK bindings in the model library. Ordinary classes implementing
runtime-mapped interfaces such as `INotifyPropertyChanged` use the existing CCW
adapters; only explicit authoring or an unmapped ABI shape requires a component.

Resource-only XAML libraries use the same resource variants without exporting
authored types or SDK projections. An empty semantic schema records their
identity; no binding converter or template connector is emitted. Consumer PRI
staging merges the XBF files at their original package-relative dictionary paths.
Compiled converters in a dictionary's templates use that owning dictionary
directly, following `CSharpPagePass2.SetConverterLookupRoot`. Other roots use
their own `Resources` accessor. Both paths check the local dictionary before
falling back to `Application.Current.Resources`.
The Gallery's `resources` module owns its shared grid and text styles, while its
`models` module owns the plain Kotlin Recipe model used by ItemsRepeater.

When an `x:Name` conflicts with an inherited Kotlin property, FIR reports an error
including the XAML path, line, column, and conflicting property. Rename the element
explicitly in XAML and Kotlin. Generated accessors retain the literal XAML name;
no automatic prefix or alias is introduced on JVM or Native.
