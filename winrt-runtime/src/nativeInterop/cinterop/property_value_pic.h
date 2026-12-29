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

static void *volatile kw_pic_tables[24];
static void *volatile kw_pic_ref_tables[24];
// Append only. A null key terminates the dense prefix. A reader racing
// publication can see a reserved key with code zero and safely miss.
// Negative codes select get_Value. Reserve room for all 48 system keys.
static struct { void *volatile key; volatile LONG code; } kw_pic_learned[64 + 48];
static void *volatile kw_pic_module;
static void *volatile kw_pic_image_end;

static __declspec(noinline) int32_t kw_property_lookup(void *object, int32_t slot, int32_t expected, uint64_t *out) {
    typedef HRESULT (__stdcall *read_fn)(void *, void *);
    typedef HRESULT (__stdcall *array_fn)(void *, uint32_t *, void **);
    typedef ULONG (__stdcall *release_fn)(void *);
    void **table = *(void ***)object;
    if (slot == -1 || slot == -5) out[0] = (uintptr_t)object;
    if (!table) return 0;
    if (slot == -2 || slot == -3 || slot == -4 || slot == -6) {
        if (slot != -3 && !((expected >= 1 && expected <= 12) ||
                (expected >= 1025 && expected <= 1036))) return 0;
        int index = expected > 1024 ? expected - 1013 : expected - 1;
        int limit = slot == -6 ? 64 : 112;
        LONG code = slot == -2 ? expected : -expected;
        HMODULE host = NULL;
        if (slot == -6) {
            if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS |
                    GET_MODULE_HANDLE_EX_FLAG_PIN, (LPCWSTR)table, &host)) return 0;
        } else {
            if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS |
                    GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT, (LPCWSTR)table, &host)) return 0;
            HMODULE system = (HMODULE)KW_LOAD(kw_pic_module);
            if (!system) {
                system = GetModuleHandleW(L"WinTypes.dll");
                if (!system) return slot == -3 ? 2 : 0;
                MODULEINFO image;
                if (K32GetModuleInformation(GetCurrentProcess(), system, &image, sizeof(image))) {
                    InterlockedCompareExchangePointer(&kw_pic_image_end,
                        (void *)((uintptr_t)system + image.SizeOfImage), NULL);
                }
                InterlockedCompareExchangePointer(&kw_pic_module, system, NULL);
            }
            if (slot == -3) return host == system ? 1 : 2;
            if (host != system) return 0;
            void *prior = InterlockedCompareExchangePointer(
                slot == -4 ? &kw_pic_ref_tables[index] : &kw_pic_tables[index], table, NULL);
            if (prior && prior != table) return 0;
        }
        for (int i = 0; i < limit; ++i) {
            void *prior = InterlockedCompareExchangePointer(&kw_pic_learned[i].key, table, NULL);
            if (!prior || prior == table) {
                InterlockedCompareExchange(&kw_pic_learned[i].code, code, 0);
                break;
            }
        }
        return 0;
    }
    void *canonical = NULL;
    for (;;) {
        for (int i = 0; i < 112; ++i) {
            void *key = KW_LOAD(kw_pic_learned[i].key);
            if (!key) break;
            if (key != table) continue;
            int match = KW_LOAD(kw_pic_learned[i].code);
            int code = match < 0 ? -match : match;
            if (!code || (expected && expected != code)) break;
            int index = code > 1024 ? code - 1013 : code - 1;
            // Never read a secondary after QI. Leave cold secondaries to the learner.
            if (canonical && (match < 0 || !KW_LOAD(kw_pic_ref_tables[index]))) break;
            int getter = match < 0 ? 6 : index < 12 ? 8 + index : 14 + index;
            void *reader = canonical ? canonical : object;
            uint64_t value = 0;
            HRESULT hr = index < 12 ? ((read_fn)table[getter])(reader, &value)
                : ((array_fn)table[getter])(reader, (uint32_t *)(out + 1), (void **)&value);
            if (canonical) ((release_fn)table[2])(canonical);
            if (FAILED(hr)) { out[0] = (uintptr_t)object; return hr; }
            ((release_fn)(*(void ***)object)[2])(object);
            out[0] = value;
            return code;
        }
        if (canonical) {
            ((release_fn)table[2])(canonical);
            return 0;
        }
        if (slot == -5) return 0; // Direct-only probe.
        if ((uintptr_t)table >= (uintptr_t)KW_LOAD(kw_pic_image_end) ||
            (uintptr_t)table < (uintptr_t)KW_LOAD(kw_pic_module)) return 0;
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

// Keep lookup and publication off the empty getter path so the getter inlines
// into the wide cinterop stub without a second Win64 call frame.
static inline int32_t kw_property_read(uint64_t receiver, int32_t slot, int32_t expected, uint64_t storage) {
    uint64_t *out = (uint64_t *)(uintptr_t)storage;
    void *object = (void *)(uintptr_t)receiver;
    typedef HRESULT (__stdcall *read_fn)(void *, void *);
    out[0] = out[1] = 0;
    if (slot >= 6) {
        HRESULT hr = ((read_fn)(*(void ***)object)[slot])(object, out);
        if (FAILED(hr) || !out[0]) return hr < 0 ? hr : 0;
        if (!KW_LOAD(kw_pic_learned[0].key)) return 0;
        object = (void *)(uintptr_t)out[0];
    }
    return kw_property_lookup(object, slot, expected, out);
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
