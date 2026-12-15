using Benchmarks;

namespace KotlinWinRT.Benchmarks.CsWinRT;

internal static class ReferenceScenarios
{
    private static object? objectResultSink;
    internal static void ClearResultSink() => Volatile.Write(ref objectResultSink, null);

    internal const int ExpectedScenarioCount = 97 + 16; // Reference + supplemental workloads.

    internal static IReadOnlyList<BenchmarkScenarioDefinition> Definitions { get; } =
        QueryInterfaceDefinitions()
            .Concat(EventDefinitions())
            .Concat(GuidDefinitions())
            .Concat(ReflectionDefinitions())
            .Concat(AsyncDefinitions())
            .Concat(NonAgileObjectDefinitions())
            .ToArray();

    private static IEnumerable<BenchmarkScenarioDefinition> QueryInterfaceDefinitions()
    {
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.QueryDefaultInterface", Setup, value => value.QueryDefaultInterface(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.QueryNonDefaultInterface", Setup, value => value.QueryNonDefaultInterface(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.QueryFastAbiDefaultInterface", Setup, value => value.QueryFastAbiDefaultInterface(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.QueryFastAbiNonDefaultInterface", Setup, value => value.QueryFastAbiNonDefaultInterface(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.QueryFastAbiDerivedDefaultInterface", Setup, value => value.QueryFastAbiDerivedDefaultInterface(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.QueryFastAbiComposedNonDefaultInterface", Setup, value => value.QueryFastAbiComposedNonDefaultInterface(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.QueryFastAbiComposedBaseDefaultInterface", Setup, value => value.QueryFastAbiComposedBaseDefaultInterface(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.QueryFastAbiComposedBaseNonDefaultInterface", Setup, value => value.QueryFastAbiComposedBaseNonDefaultInterface(), value => value);
        yield return Value<QueryInterfacePerf, bool>("QueryInterfacePerf.QueryNonDefaultInterface2", Setup, value => value.QueryNonDefaultInterface2(), value => value ? 1 : 0);
        yield return Void<QueryInterfacePerf>("QueryInterfacePerf.QueryDefaultInterfaceSetProperty", Setup, value => value.QueryDefaultInterfaceSetProperty());
        yield return Void<QueryInterfacePerf>("QueryInterfacePerf.QueryNonDefaultInterfaceSetProperty", Setup, value => value.QueryNonDefaultInterfaceSetProperty());
        yield return Value<QueryInterfacePerf, bool>("QueryInterfacePerf.QuerySDKDefaultInterface", Setup, value => value.QuerySDKDefaultInterface(), value => value ? 1 : 0);
        yield return Value<QueryInterfacePerf, bool>("QueryInterfacePerf.QuerySDKNonDefaultInterface", Setup, value => value.QuerySDKNonDefaultInterface(), value => value ? 1 : 0);
        yield return Object<QueryInterfacePerf>("QueryInterfacePerf.DefaultObjectParameters", Setup, value => value.DefaultObjectParameters());
        yield return Object<QueryInterfacePerf>("QueryInterfacePerf.DefaultStringParameters", Setup, value => value.DefaultStringParameters());
        yield return Object<QueryInterfacePerf>("QueryInterfacePerf.DynamicCast", Setup, value => value.DynamicCast());
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.ConstructAndQueryDefaultInterfaceFirstCall", Setup, value => value.ConstructAndQueryDefaultInterfaceFirstCall(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.ConstructAndQueryNonDefaultInterfaceFirstCall", Setup, value => value.ConstructAndQueryNonDefaultInterfaceFirstCall(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.ConstructAndQueryFastAbiDefaultInterfaceFirstCall", Setup, value => value.ConstructAndQueryFastAbiDefaultInterfaceFirstCall(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.ConstructAndQueryFastAbiNonDefaultInterfaceFirstCall", Setup, value => value.ConstructAndQueryFastAbiNonDefaultInterfaceFirstCall(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.ConstructAndQueryFastAbiDerivedDefaultInterfaceFirstCall", Setup, value => value.ConstructAndQueryFastAbiDerivedDefaultInterfaceFirstCall(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.ConstructAndQueryFastAbiDerivedNonDefaultInterfaceFirstCall", Setup, value => value.ConstructAndQueryFastAbiDerivedNonDefaultInterfaceFirstCall(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.ConstructAndQueryFastAbiDerivedBaseDefaultInterfaceFirstCall", Setup, value => value.ConstructAndQueryFastAbiDerivedBaseDefaultInterfaceFirstCall(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.ConstructAndQueryFastAbiDerivedBaseNonDefaultInterfaceFirstCall", Setup, value => value.ConstructAndQueryFastAbiDerivedBaseNonDefaultInterfaceFirstCall(), value => value);
        yield return Value<QueryInterfacePerf, int>("QueryInterfacePerf.StaticPropertyCall", Setup, value => value.StaticPropertyCall(), value => value);
        yield return Void<QueryInterfacePerf>("QueryInterfacePerf.QueryInterfaceOnManagedObject", Setup, value => value.QueryInterfaceOnManagedObject());
        yield return Void<QueryInterfacePerf>("QueryInterfacePerf.QueryNativeInterfaceOnComposedObject", Setup, value => value.QueryNativeInterfaceOnComposedObject());
        yield return Value<ExistingObjectIdentityPerf, int>(
            "ProjectionStressPerf.ReadAlternatingExistingObjects",
            value => value.Setup(), value => value.ReadAlternating(), value => value,
            expectedSingleChecksum: 2);

        static void Setup(QueryInterfacePerf value) => value.Setup();
    }

    private sealed class ExistingObjectIdentityPerf
    {
        private BenchmarkComponent.ClassWithMultipleInterfaces firstSource = null!;
        private BenchmarkComponent.ClassWithMultipleInterfaces secondSource = null!;
        private object expectedFirst = null!;
        private object expectedSecond = null!;

        public ExistingObjectIdentityPerf() { }

        public void Setup()
        {
            firstSource = new();
            secondSource = new();
            firstSource.DefaultObjectProperty = new BenchmarkComponent.ClassWithMultipleInterfaces();
            secondSource.DefaultObjectProperty = new BenchmarkComponent.ClassWithMultipleInterfaces();
            expectedFirst = firstSource.DefaultObjectProperty;
            expectedSecond = secondSource.DefaultObjectProperty;
            if (expectedFirst is null || expectedSecond is null || ReferenceEquals(expectedFirst, expectedSecond))
                throw new InvalidOperationException("Alternating object identities must be distinct and non-null.");
        }

        public int ReadAlternating()
        {
            object first = firstSource.DefaultObjectProperty;
            object second = secondSource.DefaultObjectProperty;
            return (ReferenceEquals(first, expectedFirst) ? 1 : 0)
                + (ReferenceEquals(second, expectedSecond) ? 1 : 0);
        }
    }

    private static IEnumerable<BenchmarkScenarioDefinition> EventDefinitions()
    {
        yield return Value<EventPerf, int>("ProjectionEventPerf.RegisterAndRaiseIntAndDouble", null,
            _ => RegisterAndRaiseIntAndDouble(), value => value, expectedSingleChecksum: 17);
        yield return Value<EventPerf, int>("ProjectionEventPerf.RaiseThreeIntHandlers", null,
            _ => RaiseThreeIntHandlers(), value => value, expectedSingleChecksum: 273);
        yield return Object<EventPerf>("EventPerf.IntEventOverhead", Setup, value => value.IntEventOverhead());
        yield return Object<EventPerf>("EventPerf.AddIntEventToNewEventSource", Setup, value => value.AddIntEventToNewEventSource());
        yield return Object<EventPerf>("EventPerf.AddMultipleEventsToNewEventSource", Setup, value => value.AddMultipleEventsToNewEventSource());
        yield return Object<EventPerf>("EventPerf.AddAndInvokeIntEventOnNewEventSource", Setup, value => value.AddAndInvokeIntEventOnNewEventSource());
        yield return Object<EventPerf>("EventPerf.AddAndInvokeMultipleIntEventsToSameEventSource", Setup, value => value.AddAndInvokeMultipleIntEventsToSameEventSource());
        yield return Value<EventPerf, int>("EventPerf.InvokeIntEvent", Setup, value => value.InvokeIntEvent(), value => value);
        yield return Value<EventPerf, int>("EventPerf.InvokeIntEventWithSenderCheck", Setup, value => value.InvokeIntEventWithSenderCheck(), value => value);
        yield return Object<EventPerf>("EventPerf.AddAndRemoveIntEventOnNewEventSource", Setup, value => value.AddAndRemoveIntEventOnNewEventSource());
        yield return Object<EventPerf>("EventPerf.NativeIntEventOverhead", Setup, value => value.NativeIntEventOverhead());
        yield return Object<EventPerf>("EventPerf.AddNativeIntEventToNewEventSource", Setup, value => value.AddNativeIntEventToNewEventSource());
        yield return Object<EventPerf>("EventPerf.AddMultipleNativeEventsToNewEventSource", Setup, value => value.AddMultipleNativeEventsToNewEventSource());
        yield return Object<EventPerf>("EventPerf.AddAndInvokeNativeIntEventOnNewEventSource", Setup, value => value.AddAndInvokeNativeIntEventOnNewEventSource());
        yield return Void<EventPerf>("EventPerf.InvokeNativeIntEvent", Setup, value => value.InvokeNativeIntEvent());
        yield return Object<EventPerf>("EventPerf.AddAndRemoveNativeIntEventOnNewEventSource", Setup, value => value.AddAndRemoveNativeIntEventOnNewEventSource());

        static void Setup(EventPerf value) => value.Setup();
    }

    private static int RegisterAndRaiseIntAndDouble()
    {
        var source = new BenchmarkComponent.ClassWithMarshalingRoutines { IntProperty = 1 };
        int observed = 0;
        source.IntPropertyChanged += (_, value) => observed += value;
        source.DoublePropertyChanged += (_, value) => observed += 16 * (int)value;
        source.RaiseIntChanged();
        source.RaiseDoubleChanged();
        return observed;
    }

    private static int RaiseThreeIntHandlers()
    {
        var source = new BenchmarkComponent.ClassWithMarshalingRoutines { IntProperty = 1 };
        int observed = 0;
        source.IntPropertyChanged += (_, value) => observed += value;
        source.IntPropertyChanged += (_, value) => observed += 16 * value;
        source.IntPropertyChanged += (_, value) => observed += 256 * value;
        source.RaiseIntChanged();
        return observed;
    }

    private static volatile uint guidChecksumSalt = 0;

    private static long GuidData1(Guid value) =>
        System.Runtime.CompilerServices.Unsafe.As<Guid, uint>(ref value) ^ guidChecksumSalt;

    private static IEnumerable<BenchmarkScenarioDefinition> GuidDefinitions()
    {
        yield return Value<GuidPerf, Guid>("ProjectionGuidPerf.ReadClassIidData1", null,
            _ => WinRT.GuidGenerator.GetIID(typeof(BenchmarkComponent.IClassWithMarshalingRoutines)), GuidData1,
            expectedSingleChecksum: 0x2b0a2c7e);
        yield return Value<GuidPerf, Guid>("ProjectionGuidPerf.ReadStringDictionaryIidData1", null,
            _ => WinRT.GuidGenerator.CreateIID(typeof(IDictionary<string, BenchmarkComponent.ClassWithMarshalingRoutines>)), GuidData1,
            expectedSingleChecksum: 0x2ef50ef9);
        yield return Object<GuidPerf>("GuidPerf.GetClassGuid", null, value => value.GetClassGuid());
        yield return Object<GuidPerf>("GuidPerf.GetDelegateGuid", null, value => value.GetDelegateGuid());
        yield return Object<GuidPerf>("GuidPerf.CreateListGuid", null, value => value.CreateListGuid());
        yield return Object<GuidPerf>("GuidPerf.CreateDictionaryWithStringKeyGuid", null, value => value.CreateDictionaryWithStringKeyGuid());
        yield return Object<GuidPerf>("GuidPerf.CreateDictionaryWithBoolKeyGuid", null, value => value.CreateDictionaryWithBoolKeyGuid());
        yield return Object<GuidPerf>("GuidPerf.CreateReadOnlyEnumListGuid", null, value => value.CreateReadOnlyEnumListGuid());
        yield return Object<GuidPerf>("GuidPerf.CreateReadOnlyFlagEnumListGuid", null, value => value.CreateReadOnlyFlagEnumListGuid());
        yield return Object<GuidPerf>("GuidPerf.CreateReadOnlyStructListGuid", null, value => value.CreateReadOnlyStructListGuid());
        yield return Object<GuidPerf>("GuidPerf.CreateReadOnlyInterfaceListGuid", null, value => value.CreateReadOnlyInterfaceListGuid());
        yield return Object<GuidPerf>("GuidPerf.CreateReadOnlyClassListGuid", null, value => value.CreateReadOnlyClassListGuid());
        yield return Object<GuidPerf>("GuidPerf.CreateReadOnlyDelegateListGuid", null, value => value.CreateReadOnlyDelegateListGuid());
    }

    private static IEnumerable<BenchmarkScenarioDefinition> ReflectionDefinitions()
    {
        yield return Object<ReflectionPerf>("ReflectionPerf.ExecuteMarshalingForNewKeyValuePair", Setup, value => value.ExecuteMarshalingForNewKeyValuePair());
        yield return Object<ReflectionPerf>("ReflectionPerf.ExecuteMarshalingForNewArray", Setup, value => value.ExecuteMarshalingForNewArray());
        yield return Object<ReflectionPerf>("ReflectionPerf.ExecuteMarshalingForNewNullable", Setup, value => value.ExecuteMarshalingForNewNullable());
        yield return Object<ReflectionPerf>("ReflectionPerf.ExecuteMarshalingForExistingKeyvaluePair", Setup, value => value.ExecuteMarshalingForExistingKeyvaluePair());
        yield return Object<ReflectionPerf>("ReflectionPerf.ExecuteMarshalingForExistingArray", Setup, value => value.ExecuteMarshalingForExistingArray());
        yield return Object<ReflectionPerf>("ReflectionPerf.ExecuteMarshalingForExistingNullable", Setup, value => value.ExecuteMarshalingForExistingNullable());
        yield return Object<ReflectionPerf>("ReflectionPerf.ExecuteMarshalingForString", Setup, value => value.ExecuteMarshalingForString());
        yield return Object<ReflectionPerf>("ReflectionPerf.ExecuteMarshalingForCustomObject", Setup, value => value.ExecuteMarshalingForCustomObject());
        yield return Value<ReflectionPerf, int>("ReflectionPerf.ExecuteMarshalingForDelegate", Setup, value => value.ExecuteMarshalingForDelegate(), value => value);
        yield return Void<ReflectionPerf>("ReflectionPerf.IntEventSource", Setup, value => value.IntEventSource());
        yield return Value<ReflectionPerf, int>("ReflectionPerf.ExistingDictionaryLookup", Setup, value => value.ExistingDictionaryLookup(), value => value);
        yield return Object<ReflectionPerf>("ReflectionPerf.ExistingDictionaryLookupCached", Setup, value => value.ExistingDictionaryLookupCached());
        yield return Object<ReflectionPerf>("ReflectionPerf.ExistingDictionaryLookup2", Setup, value => value.ExistingDictionaryLookup2());
        yield return Object<ExistingDictionaryPerf>("ProjectionValuePerf.TryGetExistingDictionaryValue", null,
            value => value.Dictionary.TryGetValue("a", out var result) ? result : null);
        yield return Value<BenchmarkComponent.ClassWithMarshalingRoutines, int>(
            "ProjectionValuePerf.CountExistingDictionaryHits100", null, CountExistingDictionaryHits100,
            value => value, expectedSingleChecksum: 100);
        yield return Value<BenchmarkComponent.ClassWithMarshalingRoutines, int>(
            "ProjectionValuePerf.RetainExistingDictionaryValues1000", null, RetainExistingDictionaryValues1000,
            value => value, expectedSingleChecksum: 1000);
        yield return Object<ReflectionPerf>("ReflectionPerf.ExistingDictionaryLookup3", Setup, value => value.ExistingDictionaryLookup3());
        yield return Value<ReflectionPerf, int>("ReflectionPerf.GetNullableInt", Setup, value => value.GetNullableInt(), value => value);
        yield return Void<ReflectionPerf>("ReflectionPerf.SetNullableInt", Setup, value => value.SetNullableInt());
        yield return Object<ReflectionPerf>("ReflectionPerf.GetNullableBittableStruct", Setup, value => value.GetNullableBittableStruct());
        yield return Void<ReflectionPerf>("ReflectionPerf.SetNullableBittableStruct", Setup, value => value.SetNullableBittableStruct());
        yield return Object<ReflectionPerf>("ReflectionPerf.GetNullableTimeSpan", Setup, value => value.GetNullableTimeSpan());
        yield return Void<ReflectionPerf>("ReflectionPerf.SetNullableTimeSpan", Setup, value => value.SetNullableTimeSpan());
        yield return Object<ReflectionPerf>("ReflectionPerf.GetNullableNonBittableStruct", Setup, value => value.GetNullableNonBittableStruct());
        yield return Void<ReflectionPerf>("ReflectionPerf.SetNullableNonBittableStruct", Setup, value => value.SetNullableNonBittableStruct());
        yield return Void<ReflectionPerf>("ReflectionPerf.SetNullableDelegate", Setup, value => value.SetNullableDelegate());
        yield return Void<ReflectionPerf>("ReflectionPerf.SetNullableIntDelegate", Setup, value => value.SetNullableIntDelegate());
        yield return Object<ReflectionPerf>("ReflectionPerf.GetNullableIntDelegate", Setup, value => value.GetNullableIntDelegate());
        yield return Object<ReflectionPerf>("ReflectionPerf.GetNewIntDelegate", Setup, value => value.GetNewIntDelegate());
        yield return Object<ReflectionPerf>("ReflectionPerf.GetExistingIntDelegate", Setup, value => value.GetExistingIntDelegate());
        yield return Value<ReflectionPerf, string>("ReflectionPerf.CreateAndIterateList", Setup, value => value.CreateAndIterateList(), value => value.Length);
        yield return Object<ReflectionPerf>("ReflectionPerf.GetUri", Setup, value => value.GetUri());
        yield return Void<ReflectionPerf>("ReflectionPerf.SetUri", Setup, value => value.SetUri());
        yield return Object<ReflectionPerf>("ReflectionPerf.GetExistingUri", Setup, value => value.GetExistingUri());
        yield return Object<ReflectionPerf>("ReflectionPerf.GetWinRTType", Setup, value => value.GetWinRTType());
        yield return Void<ReflectionPerf>("ReflectionPerf.SetWinRTType", Setup, value => value.SetWinRTType());
        yield return Void<ReflectionPerf>("ReflectionPerf.SetPrimitiveType", Setup, value => value.SetPrimitiveType());
        yield return Void<ReflectionPerf>("ReflectionPerf.SetNonWinRTType", Setup, value => value.SetNonWinRTType());
        yield return Object<ReflectionPerf>("ReflectionPerf.GetExistingWinRTType", Setup, value => value.GetExistingWinRTType());
        yield return Void<ReflectionPerf>("ReflectionPerf.GetWeakReferenceOfManagedObject", Setup, value => value.GetWeakReferenceOfManagedObject());
        yield return Object<ReflectionPerf>("ReflectionPerf.GetAndResolveWeakReferenceOfManagedObject", Setup, value => value.GetAndResolveWeakReferenceOfManagedObject());
        yield return Object<ReflectionPerf>("ReflectionPerf.GetWeakReferenceOfNativeObject", Setup, value => value.GetWeakReferenceOfNativeObject());
        yield return Void<ReflectionPerf>("ProjectionStressPerf.SetMixedNullableValues", Setup, value =>
        {
            value.SetNullableInt();
            value.SetNullableBittableStruct();
            value.SetNullableTimeSpan();
        });
        yield return Value<DelegateInputPerf, int>("ProjectionDelegatePerf.PassFreshCapture", null,
            value => value.FreshCapture(), value => value, expectedSingleChecksum: 1);
        yield return Value<DelegateInputPerf, int>("ProjectionDelegatePerf.PassHeldNative", null,
            value => value.HeldNative(), value => value, expectedSingleChecksum: 4);
        yield return Value<DelegateResultPerf, int>("ProjectionDelegatePerf.ObserveFreshResult", null,
            value => value.ObserveFresh(), value => value, expectedSingleChecksum: 1);
        yield return Value<DelegateResultPerf, int>("ProjectionDelegatePerf.InvokeFreshResult", null,
            value => value.InvokeFresh(), value => value, expectedSingleChecksum: 4);
        yield return Value<DelegateResultPerf, int>("ProjectionDelegatePerf.RetainFreshResult", null,
            value => value.RetainFresh(), value => value, value => value.VerifyRetained(), expectedSingleChecksum: 1);
        // Consume the same values as C++/WinRT, retaining the pinned reference source unchanged.
        // The TestWinRT component stores 123 and {0, 42, 1729, -1} respectively.
        yield return Value<ReflectionPerf, int>("ProjectionValuePerf.ReadExistingNullable", Setup,
            value => (int)value.ExecuteMarshalingForExistingNullable(), value => value,
            expectedSingleChecksum: 123);
        yield return Value<ReflectionPerf, int>("ProjectionValuePerf.SumExistingArray", Setup,
            value =>
            {
                var values = (int[])value.ExecuteMarshalingForExistingArray();
                int sum = 0;
                foreach (int element in values) sum += element;
                return sum;
            }, value => value, expectedSingleChecksum: 1770);

        static void Setup(ReflectionPerf value) => value.Setup();
    }

    private sealed class DelegateInputPerf
    {
        private readonly BenchmarkComponent.ClassWithMarshalingRoutines instance = new();
        private readonly BenchmarkComponent.ProvideInt held;
        private int next;

        public DelegateInputPerf() => held = instance.NewIntDelegate;

        public int FreshCapture()
        {
            next = (next + 1) & 255;
            int value = 1000 + next;
            instance.CallForInt(() => value);
            if (instance.IntProperty != value) throw new InvalidOperationException("Delegate capture was not observed.");
            return 1;
        }

        public int HeldNative()
        {
            instance.CallForInt(held);
            return instance.IntProperty;
        }
    }

    private sealed class DelegateResultPerf
    {
        private readonly BenchmarkComponent.ClassWithMarshalingRoutines instance = new();
        private BenchmarkComponent.ProvideInt? previous;

        public int ObserveFresh() => instance.NewIntDelegate is not null ? 1 : 0;
        public int InvokeFresh() => instance.NewIntDelegate();

        public int RetainFresh()
        {
            var fresh = instance.NewIntDelegate;
            bool distinct = fresh is not null && !ReferenceEquals(fresh, previous);
            previous = fresh;
            return distinct ? 1 : 0;
        }

        public void VerifyRetained()
        {
            if (previous?.Invoke() != 4) throw new InvalidOperationException("Invalid retained delegate.");
            previous = null;
        }
    }

    private static int CountExistingDictionaryHits100(BenchmarkComponent.ClassWithMarshalingRoutines instance)
    {
        var dictionary = instance.ExistingDictionary;
        int count = 0;
        for (int index = 0; index < 100; index++)
        {
            if (dictionary.TryGetValue("a", out var current) && current is not null) count++;
        }
        return count;
    }

    private static int RetainExistingDictionaryValues1000(BenchmarkComponent.ClassWithMarshalingRoutines instance)
    {
        var dictionary = instance.ExistingDictionary;
        BenchmarkComponent.WrappedClass? previous = null;
        int count = 0;
        for (int index = 0; index < 1000; index++)
        {
            dictionary.TryGetValue("a", out var current);
            if (current is not null && (index == 0 || ReferenceEquals(current, previous))) count++;
            previous = current;
        }
        return count;
    }

    private sealed class ExistingDictionaryPerf
    {
        public IDictionary<string, BenchmarkComponent.WrappedClass> Dictionary { get; } =
            new BenchmarkComponent.ClassWithMarshalingRoutines().ExistingDictionary;
    }

    private static IEnumerable<BenchmarkScenarioDefinition> AsyncDefinitions()
    {
        yield return AsyncVoid<AsyncPerf>("AsyncPerf.Complete", Setup, value => value.Complete());
        yield return AsyncVoid<AsyncPerf>("AsyncPerf.YieldComplete", Setup, value => value.YieldComplete());
        yield return AsyncValue<AsyncPerf, int>("AsyncPerf.Return", Setup, value => value.Return(), value => value);
        yield return AsyncValue<AsyncPerf, int>("AsyncPerf.YieldReturn", Setup, value => value.YieldReturn(), value => value);

        static void Setup(AsyncPerf value) => value.Setup();
    }

    private static IEnumerable<BenchmarkScenarioDefinition> NonAgileObjectDefinitions()
    {
        yield return Void<NonAgileObjectPerf>(
            "NonAgileObjectPerf.ConstructAndQueryNonAgileObject",
            value => value.Setup(),
            value => value.ConstructAndQueryNonAgileObject(),
            value => value.Cleanup());
        yield return Void<NonAgileObjectPerf>(
            "NonAgileObjectPerf.ConstructNonAgileObject",
            value => value.Setup(),
            value => value.ConstructNonAgileObject(),
            value => value.Cleanup());
    }

    private static BenchmarkScenarioDefinition Object<TBenchmark>(
        string name,
        Action<TBenchmark>? setup,
        Func<TBenchmark, object?> invoke,
        Action<TBenchmark>? cleanup = null)
        where TBenchmark : new() =>
        Value(
            name,
            setup,
            invoke,
            value =>
            {
                Volatile.Write(ref objectResultSink, value);
                return value is null ? 0 : 1;
            },
            cleanup);

    private static BenchmarkScenarioDefinition Value<TBenchmark, TResult>(
        string name,
        Action<TBenchmark>? setup,
        Func<TBenchmark, TResult> invoke,
        Func<TResult, long> checksum,
        Action<TBenchmark>? cleanup = null,
        long? expectedSingleChecksum = null)
        where TBenchmark : new() =>
        new(
            name,
            () =>
            {
                var benchmark = new TBenchmark();
                setup?.Invoke(benchmark);
                return new PreparedBenchmarkScenario(
                    name,
                    expectedSingleChecksum,
                    iterations =>
                    {
                        long result = 0;
                        for (int index = 0; index < iterations; index++)
                        {
                            result += checksum(invoke(benchmark));
                        }
                        return result;
                    },
                    cleanup is null ? null : () => cleanup(benchmark));
            });

    private static BenchmarkScenarioDefinition Void<TBenchmark>(
        string name,
        Action<TBenchmark>? setup,
        Action<TBenchmark> invoke,
        Action<TBenchmark>? cleanup = null)
        where TBenchmark : new() =>
        new(
            name,
            () =>
            {
                var benchmark = new TBenchmark();
                setup?.Invoke(benchmark);
                return new PreparedBenchmarkScenario(
                    name,
                    1,
                    iterations =>
                    {
                        for (int index = 0; index < iterations; index++)
                        {
                            invoke(benchmark);
                        }
                        return iterations;
                    },
                    cleanup is null ? null : () => cleanup(benchmark));
            });

    private static BenchmarkScenarioDefinition AsyncVoid<TBenchmark>(
        string name,
        Action<TBenchmark>? setup,
        Func<TBenchmark, Task> invoke)
        where TBenchmark : new() =>
        new(
            name,
            () =>
            {
                var benchmark = new TBenchmark();
                setup?.Invoke(benchmark);
                return new PreparedBenchmarkScenario(
                    name,
                    1,
                    iterations =>
                    {
                        for (int index = 0; index < iterations; index++)
                        {
                            invoke(benchmark).GetAwaiter().GetResult();
                        }
                        return iterations;
                    });
            });

    private static BenchmarkScenarioDefinition AsyncValue<TBenchmark, TResult>(
        string name,
        Action<TBenchmark>? setup,
        Func<TBenchmark, Task<TResult>> invoke,
        Func<TResult, long> checksum)
        where TBenchmark : new() =>
        new(
            name,
            () =>
            {
                var benchmark = new TBenchmark();
                setup?.Invoke(benchmark);
                return new PreparedBenchmarkScenario(
                    name,
                    null,
                    iterations =>
                    {
                        long result = 0;
                        for (int index = 0; index < iterations; index++)
                        {
                            result += checksum(invoke(benchmark).GetAwaiter().GetResult());
                        }
                        return result;
                    });
            });
}
