#pragma once
#include <libloaderapi.h>
#include <intrin.h>
#ifndef PSAPI_VERSION
#define PSAPI_VERSION 2
#endif
#include <psapi.h>

// Index implies both the property type and its IPropertyValue getter. Publish
// canonical IPropertyValue and exact secondary reference tables separately.
// Win64 x86 loads are acquire ordered. Use compiler acquire semantics as well.
#if defined(__clang__) || defined(__GNUC__)
#define KW_LOAD(p) __atomic_load_n(&(p), __ATOMIC_ACQUIRE)
#else
#define KW_LOAD(p) (p) /* MSVC x64 /volatile:ms */
#endif
static inline int32_t kw_property_read(uint64_t receiver, int32_t slot, int32_t expected, uint64_t storage) {
    static void *volatile tables[24];
    static void *volatile ref_tables[24];
    static void *volatile module;
    static void *volatile image_end;
    uint64_t *out = (uint64_t *)(uintptr_t)storage;
    void *object = (void *)(uintptr_t)receiver;
    typedef HRESULT (__stdcall *read_fn)(void *, void *);
    typedef HRESULT (__stdcall *array_fn)(void *, uint32_t *, void **);
    typedef ULONG (__stdcall *release_fn)(void *);
    out[0] = out[1] = 0;
    if (slot >= 6) {
        HRESULT hr = ((read_fn)(*(void ***)object)[slot])(object, out);
        if (FAILED(hr) || !out[0]) return hr < 0 ? hr : 0;
        object = (void *)(uintptr_t)out[0];
    }
    void **table = *(void ***)object;
    if (slot == -2 || slot == -3 || slot == -4) {
        HMODULE host = NULL;
        HMODULE system = (HMODULE)KW_LOAD(module);
        if (!system) {
            system = GetModuleHandleW(L"WinTypes.dll");
            if (!system) return 0;
            MODULEINFO image;
            if (K32GetModuleInformation(GetCurrentProcess(), system, &image, sizeof(image))) {
                InterlockedCompareExchangePointer(&image_end,
                    (void *)((uintptr_t)system + image.SizeOfImage), NULL);
            }
            InterlockedCompareExchangePointer(&module, system, NULL);
        }
        if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS |
                GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT, (LPCWSTR)table, &host) || host != system) return 0;
        if (slot == -3) return 1;
        if (!((expected >= 1 && expected <= 12) || (expected >= 1025 && expected <= 1036))) return 0;
        int index = expected > 1024 ? expected - 1013 : expected - 1;
        if (slot == -4) InterlockedCompareExchangePointer(&ref_tables[index], table, NULL);
        else InterlockedCompareExchangePointer(&tables[index], table, NULL);
        return 0;
    }
    // Only the original pointer can match a secondary interface.
    void *canonical = NULL;
    uint32_t cold = 0;
    int first = expected == 0 ? 0 : expected > 1024 ? expected - 1013 : expected - 1;
    int limit = expected == 0 ? 24 : first + 1;
    if ((unsigned)first >= 24 || !table) return 0;
    for (;;) {
        for (int i = first; i < limit; ++i) {
            int reference = KW_LOAD(tables[i]) != table;
            if (reference) {
                if (canonical) continue;
                void *ref = KW_LOAD(ref_tables[i]);
                if (ref != table) {
                    if (!ref) cold |= 1u << i;
                    continue;
                }
            }
            // Let the slow reader learn a cold secondary even if the canonical
            // table was warmed first. Never probe reference tables after QI.
            if (canonical && (cold & (1u << i))) break;
            void *reader = canonical ? canonical : object;
            uint64_t value = 0;
            HRESULT hr = i < 12 ? ((read_fn)table[reference ? 6 : 8 + i])(reader, &value)
                : ((array_fn)table[reference ? 6 : 14 + i])(reader, (uint32_t *)(out + 1), (void **)&value);
            if (canonical) ((release_fn)table[2])(canonical);
            if (FAILED(hr)) { out[0] = (uintptr_t)object; return hr; }
            ((release_fn)(*(void ***)object)[2])(object);
            out[0] = value;
            return i < 12 ? i + 1 : i + 1013;
        }
        if (canonical) {
            ((release_fn)table[2])(canonical);
            return 0;
        }
        if (slot == -5) return 0; // Direct-only probe.
        if ((uintptr_t)table >= (uintptr_t)KW_LOAD(image_end) ||
            (uintptr_t)table < (uintptr_t)KW_LOAD(module)) return 0;
        typedef HRESULT (__stdcall *query_fn)(void *, const void *, void **);
        static const uint64_t unknown[2] = {0, 0x46000000000000c0ULL};
        HRESULT hr = ((query_fn)table[0])(object, unknown, &canonical);
        if (FAILED(hr) || !canonical || canonical == object) {
            if (canonical) ((release_fn)(*(void ***)canonical)[2])(canonical);
            return 0;
        }
        table = *(void ***)canonical;
    }
}
#undef KW_LOAD

// On failure leave every acquired reference in the zeroed frame. The caller
// translates the thread error before any Release can reenter the runtime.
static inline int32_t kw_activate_read(uint64_t address, uint64_t low, uint64_t high,
        int32_t create, int32_t base, int32_t slot, uint64_t storage) {
    typedef HRESULT (__stdcall *factory_fn)(void *, void **);
    typedef HRESULT (__stdcall *compose_fn)(void *, void *, void **, void **);
    typedef HRESULT (__stdcall *qi_fn)(void *, const void *, void **);
    typedef void *(__stdcall *base_fn)(void *);
    typedef HRESULT (__stdcall *scalar_fn)(void *, int32_t *);
    typedef ULONG (__stdcall *drop_fn)(void *);
    void *factory = (void *)(uintptr_t)address;
    void **v = *(void ***)factory;
    void **out = (void **)(uintptr_t)storage;
    uint64_t iid[2] = {low, high};
    HRESULT hr = create < 0 ? ((factory_fn)v[6])(factory, out + 1)
        : ((compose_fn)v[create])(factory, NULL, out + 2, out + 1);
    if (FAILED(hr)) return hr;
    if (!out[1]) return E_POINTER;
    hr = ((qi_fn)(*(void ***)out[1])[0])(out[1], iid, out + 3);
    if (FAILED(hr)) return hr;
    void *target = out[3];
    if (!target) return E_POINTER;
    if (base >= 6) target = ((base_fn)(*(void ***)target)[base])(target);
    if (!target) return E_POINTER;
    hr = ((scalar_fn)(*(void ***)target)[slot])(target, (int32_t *)out);
    if (SUCCEEDED(hr)) {
        for (int i = 3; i > 0; --i) if (out[i]) ((drop_fn)(*(void ***)out[i])[2])(out[i]);
    }
    return hr;
}
