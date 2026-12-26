#include <winrt/Windows.Foundation.h>

// box_value(int32_t) can delegate to WinTypes. Force the primary interface
// and its immutable vtable into this test image.
struct IntBox : winrt::implements<IntBox, winrt::Windows::Foundation::IReference<int32_t>> {
    winrt::hstring GetRuntimeClassName() const {
        return L"Windows.Foundation.IReference`1<Int32>";
    }
    int32_t Value() const noexcept { return 789; }
};

extern "C" __declspec(dllexport) void* make_int_box() {
    return winrt::detach_abi(winrt::make<IntBox>());
}

#include <inspectable.h>
#include <winrt/Windows.Foundation.Collections.h>
#include <atomic>

namespace {
    std::atomic<long> live{}, names{}, queries{};

    // Alias and primary deliberately share one PE vtable. Each alias retains its outer.
    template<int Kind>
    struct Probe final : IInspectable {
        ULONG refs = 1;
        Probe* outer;
        bool proxy;

        Probe(Probe* owner, bool remote) : outer(owner), proxy(remote) {
            if (outer) outer->AddRef();
            ++live;
        }
        ULONG STDMETHODCALLTYPE AddRef() override { return ++refs; }
        ULONG STDMETHODCALLTYPE Release() override {
            if (--refs) return refs;
            if (outer) outer->Release();
            --live;
            delete this;
            return 0;
        }
        HRESULT STDMETHODCALLTYPE QueryInterface(REFIID iid, void** result) override {
            *result = nullptr;
            Probe* target = this;
            if (iid == __uuidof(IUnknown)) {
                if (outer) target = outer;
            } else if (iid == __uuidof(IClientSecurity) && proxy) {
                // Only the IUnknown prefix is used by the exclusion probe.
            } else if (Kind == 1 && winrt::guid(iid) == winrt::guid_of<winrt::Windows::Foundation::IReference<winrt::Windows::Foundation::Point>>()) {
                ++queries;
            } else if (Kind == 2 && winrt::guid(iid) == winrt::guid_of<
                winrt::Windows::Foundation::Collections::IKeyValuePair<winrt::hstring, winrt::Windows::Foundation::IInspectable>>()) {
                ++queries;
            } else if (iid != __uuidof(IInspectable)) return E_NOINTERFACE;
            target->AddRef();
            *result = target;
            return S_OK;
        }
        HRESULT STDMETHODCALLTYPE GetIids(ULONG*, IID**) override { return E_NOTIMPL; }
        HRESULT STDMETHODCALLTYPE GetTrustLevel(TrustLevel*) override { return E_NOTIMPL; }
        HRESULT STDMETHODCALLTYPE GetRuntimeClassName(HSTRING* result) override {
            ++names;
            *result = static_cast<HSTRING>(winrt::detach_abi(winrt::hstring(
                Kind == 2 ? L"Windows.Foundation.Collections.IKeyValuePair`2<String, Object>" :
                Kind == 1 ?
                L"Windows.Foundation.IReference`1<Windows.Foundation.Point>" : L"test.DynamicPic")));
            return S_OK;
        }
        virtual HRESULT STDMETHODCALLTYPE Value(float* value) {
            value[0] = 3; value[1] = 5;
            return S_OK;
        }
    };
}

extern "C" __declspec(dllexport) int64_t dynamic_probe(int op, int64_t outer) {
    switch (op) {
    case 0: return reinterpret_cast<int64_t>(new Probe<0>(reinterpret_cast<Probe<0>*>(outer), false));
    case 1: return reinterpret_cast<int64_t>(new Probe<1>(nullptr, false));
    case 2: return reinterpret_cast<int64_t>(new Probe<0>(nullptr, true));
    case 3: return names.load();
    case 4: return queries.load();
    case 6: return reinterpret_cast<int64_t>(new Probe<2>(nullptr, false));
    default: return live.load();
    }
}

// A primary IReferenceArray-shaped table for explicit null vs allocated-empty
// results. The test publishes this table directly and only invokes slots 2 and 6.
struct ArrayFixture {
    int32_t count;
    explicit ArrayFixture(int32_t n) : count(n) {}
    virtual void unused0() {}
    virtual void unused1() {}
    virtual ULONG STDMETHODCALLTYPE Release() { delete this; return 0; }
    virtual void unused3() {}
    virtual void unused4() {}
    virtual void unused5() {}
    virtual HRESULT STDMETHODCALLTYPE Value(uint32_t* size, int32_t** data) {
        *size = count < 0 ? 0 : count;
        *data = nullptr;
        if (count < 0) return S_OK;
        *data = static_cast<int32_t*>(CoTaskMemAlloc(sizeof(int32_t) * (count ? count : 1)));
        if (!*data) return E_OUTOFMEMORY;
        for (int32_t i = 0; i < count; ++i) (*data)[i] = i + 1729;
        return S_OK;
    }
};

extern "C" __declspec(dllexport) void* make_array_fixture(int32_t count) {
    return new ArrayFixture(count);
}
