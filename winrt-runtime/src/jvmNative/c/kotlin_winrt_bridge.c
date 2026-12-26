#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <stdint.h>
#include <winstring.h>
#include <roerrorapi.h>
#include <oleauto.h>

#define API(type) __declspec(dllexport) type __stdcall
typedef uint64_t word;
#define KW_BOX_API __declspec(dllexport)
#include "../../nativeInterop/cinterop/kotlin_winrt_value_box.h"
#include "../../nativeInterop/cinterop/property_value_pic.h"

API(int32_t) kw_activate_int32(uint64_t address, uint64_t low, uint64_t high,
        int32_t create, int32_t base, int32_t slot, uint64_t storage) {
    return kw_activate_read(address, low, high, create, base, slot, storage);
}

API(int32_t) kw_read_property(word receiver, int32_t slot, int32_t kind, word storage) {
    return kw_property_read(receiver, slot, kind, storage);
}
typedef struct { word low, high; } iid_bits;
static const iid_bits unknown = {0, 0x46000000000000c0ULL};
static const iid_bits inspectable = {0x4c6ab12daf86e2e0ULL, 0x901e1065aad75a9cULL};

static void *entry(word obj, int slot) {
    if (!obj || slot < 0) return NULL;
    void **table = *(void ***)(uintptr_t)obj;
    return table ? table[slot] : NULL;
}

typedef HRESULT (__stdcall *getter)(word, void *);
typedef HRESULT (__stdcall *query_fn)(word, const iid_bits *, word *);
typedef ULONG (__stdcall *release_fn)(word);

static HRESULT get(word obj, int slot, void *out) {
    getter fn = (getter)entry(obj, slot);
    return fn && out ? fn(obj, out) : E_POINTER;
}

static HRESULT query(word obj, iid_bits iid, word *out) {
    query_fn fn = (query_fn)entry(obj, 0);
    *out = 0;
    return fn ? fn(obj, &iid, out) : E_POINTER;
}

static void drop(word obj) {
    release_fn fn = (release_fn)entry(obj, 2);
    if (fn) fn(obj);
}

// Release can reenter managed code and originate a different WinRT error.
static void cleanup(HRESULT hr, word first, word second) {
    IRestrictedErrorInfo *error = NULL;
    IErrorInfo *classic = NULL;
    if (FAILED(hr)) {
        // GetRestrictedErrorInfo may consume a classic COM error without
        // returning a restricted interface. Hold that original reference too.
        if (GetErrorInfo(0, &classic) == S_OK) SetErrorInfo(0, classic);
        GetRestrictedErrorInfo(&error);
    }
    drop(first);
    drop(second);
    if (FAILED(hr)) {
        if (error) SetRestrictedErrorInfo(error);
        else SetErrorInfo(0, classic);
    }
    if (error) error->lpVtbl->Release(error);
    if (classic) classic->lpVtbl->Release(classic);
}

static int64_t pack(HRESULT hr, uint32_t result) {
    return (int64_t)(((word)(uint32_t)hr << 32) | result);
}

API(uint32_t) kw_bridge_abi_version(void) { return 4u; }

#include "../../nativeInterop/cinterop/type_name_match.h"
typedef struct { HSTRING name; int32_t kind; } kw_type_name;
_Static_assert(sizeof(kw_type_name) == 16, "Win64 TypeName ABI");

API(int32_t) kw_put_type_name(word obj, int32_t slot, word type_name_ptr) {
    typedef HRESULT (__stdcall *put_type_fn)(word, kw_type_name);
    put_type_fn fn = (put_type_fn)entry(obj, slot);
    if (!fn || !type_name_ptr) return E_POINTER;
    kw_type_name value = *(const kw_type_name *)(uintptr_t)type_name_ptr;
    return fn(obj, value);
}

API(void) kw_read_matching_type_name(word obj, int32_t slot, word first, uint32_t first_len,
        word second, uint32_t second_len, word *out) {
    kw_type_name result = { NULL, 0 };
    HRESULT hr = get(obj, slot, &result);
    uint32_t key = SUCCEEDED(hr) && result.name
        ? kw_match_type_name(&result.name, first, first_len, second, second_len) : 0;
    out[0] = (word)(uintptr_t)result.name;
    out[1] = (uint32_t)hr | ((word)key << 32);
}

API(int64_t) kw_get_packed32(word obj, int32_t slot) {
    uint32_t value = 0;
    HRESULT hr = get(obj, slot, &value);
    return pack(hr, value);
}

API(int32_t) kw_invoke_void(word obj, int32_t slot) {
    typedef HRESULT (__stdcall *invoke)(word);
    invoke fn = (invoke)entry(obj, slot);
    return fn ? fn(obj) : E_POINTER;
}

#define INVOKE(name, type) \
API(int32_t) name(word obj, int32_t slot, type arg) { \
    typedef HRESULT (__stdcall *invoke)(word, type); \
    invoke fn = (invoke)entry(obj, slot); \
    return fn ? fn(obj, arg) : E_POINTER; \
}
INVOKE(kw_invoke_i32, int32_t)
INVOKE(kw_invoke_i64, int64_t)
INVOKE(kw_invoke_ptr, word)

API(int32_t) kw_get_word64(word obj, int32_t slot, int64_t *out) {
    if (!out) return E_POINTER;
    *out = 0;
    return get(obj, slot, out);
}

API(int32_t) kw_get_indexed_word64(word obj, int32_t slot, uint32_t index, int64_t *out) {
    typedef HRESULT (__stdcall *indexed)(word, uint32_t, void *);
    indexed fn = (indexed)entry(obj, slot);
    if (!out) return E_POINTER;
    *out = 0;
    return fn ? fn(obj, index, out) : E_POINTER;
}

API(int32_t) kw_get_array_result(word obj, int32_t slot, int64_t *out) {
    typedef HRESULT (__stdcall *array_fn)(word, uint32_t *, void **);
    array_fn fn = (array_fn)entry(obj, slot);
    uint32_t count = 0;
    void *data = NULL;
    if (!out) return E_POINTER;
    HRESULT hr = fn ? fn(obj, &count, &data) : E_POINTER;
    out[0] = count;
    out[1] = (int64_t)(uintptr_t)data;
    return hr;
}

API(int64_t) kw_try_qi_get_packed32(word obj, word low, word high, int32_t slot) {
    iid_bits iid = {low, high};
    word ref;
    uint32_t value = 0;
    HRESULT hr = query(obj, iid, &ref);
    if (FAILED(hr) || !ref) return pack(hr, 0);
    hr = get(ref, slot, &value);
    cleanup(hr, ref, 0);
    return pack(hr, value);
}

// Higher-level projection APIs must distinguish E_NOINTERFACE returned by
// the getter from E_NOINTERFACE returned by QI. Never retry a stateful getter.
API(int64_t) kw_optional_packed32(word obj, word low, word high, int32_t slot) {
    iid_bits iid = {low, high};
    word ref;
    uint32_t value = 0;
    HRESULT hr = query(obj, iid, &ref);
    if (hr != S_OK || !ref) return pack(S_FALSE, 0);
    hr = get(ref, slot, &value);
    cleanup(hr, ref, 0);
    return pack(FAILED(hr) ? hr : S_OK, value);
}

static HRESULT queried(word obj, iid_bits iid, int slot, int64_t *out, int array, int *present) {
    word ref;
    if (!out) return E_POINTER;
    out[0] = 0;
    if (array) out[1] = 0;
    HRESULT hr = query(obj, iid, &ref);
    if (present) *present = hr != E_NOINTERFACE && ref != 0;
    if (FAILED(hr)) return hr;
    if (!ref) return E_NOINTERFACE;
    hr = array ? kw_get_array_result(ref, slot, out) : kw_get_word64(ref, slot, out);
    cleanup(hr, ref, 0);
    return hr;
}

API(int32_t) kw_try_qi_get_word64(word obj, word low, word high, int32_t slot, int64_t *out) {
    iid_bits iid = {low, high};
    return queried(obj, iid, slot, out, 0, NULL);
}

API(int32_t) kw_try_qi_get_array(word obj, word low, word high, int32_t slot, int64_t *out) {
    iid_bits iid = {low, high};
    return queried(obj, iid, slot, out, 1, NULL);
}

API(int64_t) kw_read_queried(word obj, word low, word high, int32_t slot, int32_t array, int64_t *out) {
    iid_bits iid = {low, high};
    int present = 0;
    HRESULT hr = queried(obj, iid, slot, out, array, &present);
    return ((int64_t)present << 32) | (uint32_t)hr;
}

API(int32_t) kw_query_identity(word obj, int64_t *out) {
    word identity;
    if (!out) return E_POINTER;
    HRESULT hr = query(obj, unknown, &identity);
    *out = (int64_t)obj;
    if (hr == E_NOINTERFACE || !identity) return S_OK;
    if (FAILED(hr)) return hr;
    *out = (int64_t)identity;
    drop(identity);
    return S_OK;
}

#include "../../nativeInterop/cinterop/com_agility.h"

API(int32_t) kw_query_identity_and_agility(word obj, int64_t *out) {
    HRESULT hr = kw_query_identity(obj, out);
    if (FAILED(hr)) { if (out) *out = 0; return hr; }
    word failed = 0;
    int32_t code = kw_probe_agility(obj, &failed);
    if (code < 0) *out = (int64_t)failed;
    return code;
}

API(int32_t) kw_query_identity_and_class_name(word obj, int64_t *out) {
    if (!out) return E_POINTER;
    out[1] = 0;
    HRESULT hr = kw_query_identity(obj, out);
    if (FAILED(hr)) { out[0] = 0; return hr; }
    if ((word)out[0] != obj) return S_OK;
    return get(obj, 4, out + 1);
}

API(int32_t) kw_activate_and_qi_default(word factory, word low, word high,
        word trackerLow, word trackerHigh, int32_t probe, int64_t *out) {
    iid_bits iid = {low, high}, trackerIid = {trackerLow, trackerHigh};
    word instance = 0, result = 0, tracker = 0;
    if (!out) return E_POINTER;
    out[0] = out[1] = 0;
    HRESULT hr = get(factory, 6, &instance);
    if (FAILED(hr)) { cleanup(hr, instance, 0); return hr; }
    if (!instance) return E_POINTER;
    if (low == inspectable.low && high == inspectable.high) {
        result = instance;
    } else {
        hr = query(instance, iid, &result);
        if (FAILED(hr) || !result) {
            if (SUCCEEDED(hr)) hr = E_POINTER;
            cleanup(hr, result == instance ? 0 : result, instance);
            return hr;
        }
        drop(instance); // Successful QI owns a separate reference even on equality.
    }
    if (probe && FAILED(query(result, trackerIid, &tracker))) tracker = 0;
    out[0] = (int64_t)result;
    out[1] = (int64_t)tracker;
    return hr;
}

typedef struct {
    HSTRING_HEADER header;
    WCHAR chars[256];
    HSTRING handle;
} string_arg;

static HRESULT make_string(string_arg *arg, const uint16_t *chars, int32_t len) {
    arg->handle = NULL;
    if (len < 0 || (len && !chars)) return E_INVALIDARG;
    if (!len) return S_OK;
    if (len >= 256) return WindowsCreateString(chars, (UINT32)len, &arg->handle);
    memcpy(arg->chars, chars, (size_t)len * sizeof(WCHAR));
    arg->chars[len] = 0;
    return WindowsCreateStringReference(arg->chars, (UINT32)len, &arg->header, &arg->handle);
}

typedef HRESULT (__stdcall *map_fn)(word, HSTRING, void *);

API(int64_t) kw_map_try_lookup_hstring(word obj, int32_t has, int32_t lookup,
        word hstring, int64_t *out) {
    BYTE found = 0;
    map_fn fn = (map_fn)entry(obj, has);
    if (!fn || !out) return (uint32_t)E_POINTER;
    *out = 0;
    HRESULT hr = fn(obj, (HSTRING)(uintptr_t)hstring, &found);
    int attempted = SUCCEEDED(hr) && found;
    if (attempted) {
        fn = (map_fn)entry(obj, lookup);
        hr = fn ? fn(obj, (HSTRING)(uintptr_t)hstring, out) : E_POINTER;
    }
    return ((int64_t)attempted << 32) | (uint32_t)hr;
}

// Negative HRESULT on failure, otherwise 0/1.
API(int32_t) kw_map_has_key_hstring(word obj, int32_t slot, word hstring) {
    BYTE found = 0;
    map_fn fn = (map_fn)entry(obj, slot);
    if (!fn) return E_POINTER;
    HRESULT hr = fn(obj, (HSTRING)(uintptr_t)hstring, &found);
    return FAILED(hr) ? hr : (found != 0);
}

// S_FALSE denotes a miss. Preserve all 32 index bits for Kotlin's range check.
API(int64_t) kw_vector_index_of_hstring(word obj, int32_t slot, word hstring) {
    typedef HRESULT (__stdcall *index_fn)(word, HSTRING, uint32_t *, BYTE *);
    BYTE found = 0;
    uint32_t index = 0;
    index_fn fn = (index_fn)entry(obj, slot);
    if (!fn) return pack(E_POINTER, 0);
    HRESULT hr = fn(obj, (HSTRING)(uintptr_t)hstring, &index, &found);
    return pack(FAILED(hr) ? hr : (found ? S_OK : S_FALSE), index);
}

API(int64_t) kw_map_try_lookup_utf16(word obj, int32_t has, int32_t lookup,
        const uint16_t *chars, int32_t len, int64_t *out) {
    string_arg key;
    BYTE found = 0;
    map_fn fn = (map_fn)entry(obj, has);
    if (!fn || !out) return (uint32_t)E_POINTER;
    *out = 0;
    HRESULT hr = make_string(&key, chars, len);
    if (FAILED(hr)) return (uint32_t)hr;
    hr = fn(obj, key.handle, &found);
    int attempted = SUCCEEDED(hr) && found;
    if (attempted) {
        fn = (map_fn)entry(obj, lookup);
        hr = fn ? fn(obj, key.handle, out) : E_POINTER;
    }
    if (len >= 256) WindowsDeleteString(key.handle);
    return ((int64_t)attempted << 32) | (uint32_t)hr;
}

// Negative HRESULT on failure, otherwise 0/1.
API(int32_t) kw_map_has_key_utf16(word obj, int32_t slot, const uint16_t *chars, int32_t len) {
    string_arg key;
    BYTE found = 0;
    map_fn fn = (map_fn)entry(obj, slot);
    if (!fn) return E_POINTER;
    HRESULT hr = make_string(&key, chars, len);
    if (FAILED(hr)) return hr;
    hr = fn(obj, key.handle, &found);
    if (len >= 256) WindowsDeleteString(key.handle);
    return FAILED(hr) ? hr : (found != 0);
}

// S_FALSE denotes a miss. Preserve all 32 index bits for Kotlin's range check.
API(int64_t) kw_vector_index_of_utf16(word obj, int32_t slot, const uint16_t *chars, int32_t len) {
    typedef HRESULT (__stdcall *index_fn)(word, HSTRING, uint32_t *, BYTE *);
    string_arg key;
    BYTE found = 0;
    uint32_t index = 0;
    index_fn fn = (index_fn)entry(obj, slot);
    if (!fn) return pack(E_POINTER, 0);
    HRESULT hr = make_string(&key, chars, len);
    if (FAILED(hr)) return pack(hr, 0);
    hr = fn(obj, key.handle, &index, &found);
    if (len >= 256) WindowsDeleteString(key.handle);
    return pack(FAILED(hr) ? hr : (found ? S_OK : S_FALSE), index);
}

API(void) kw_release_batch(const int64_t *ptrs, int32_t count) {
    if (!ptrs) return;
    for (int32_t i = 0; i < count; ++i) drop((word)ptrs[i]);
}

API(int32_t) kw_get_weak_reference(word obj, int64_t *out_weak) {
    const iid_bits source_iid = {0x38, 0x46000000000000c0ULL};
    word source, weak = 0;
    if (!out_weak) return E_POINTER;
    *out_weak = 0;
    HRESULT hr = query(obj, source_iid, &source);
    if (hr == E_NOINTERFACE) {
        drop(source);
        return S_OK;
    }
    if (SUCCEEDED(hr)) hr = get(source, 3, &weak);
    cleanup(hr, source, FAILED(hr) ? weak : 0);
    if (SUCCEEDED(hr)) *out_weak = (int64_t)weak;
    return hr;
}

// Shared code, loader-local callback addresses. Tables are immutable after publication.
typedef struct { iid_bits iid; word offset; } ccw_entry;
typedef struct {
    query_fn query;
    release_fn add, release;
    getter value;
} ccw_fallbacks;
typedef struct {
    int32_t count;
    BYTE reject_unlisted;
    word forward;
    const ccw_entry *entries;
    word base;
    const ccw_fallbacks *fallbacks;
} ccw_table;
typedef struct {
    word vtable, binding;
    volatile LONG64 *counter;
    ccw_table *table;
} ccw_record;

#define OFFSET(type, member, n) _Static_assert(offsetof(type, member) == n, #member)
OFFSET(ccw_record, vtable, 0);
OFFSET(ccw_record, binding, 8);
OFFSET(ccw_record, counter, 16);
OFFSET(ccw_record, table, 24);
OFFSET(ccw_table, count, 0);
OFFSET(ccw_table, reject_unlisted, 4);
OFFSET(ccw_table, forward, 8);
OFFSET(ccw_table, entries, 16);
OFFSET(ccw_table, base, 24);
OFFSET(ccw_table, fallbacks, 32);
OFFSET(ccw_entry, iid, 0);
OFFSET(ccw_entry, offset, 16);
OFFSET(ccw_fallbacks, query, 0);
OFFSET(ccw_fallbacks, add, 8);
OFFSET(ccw_fallbacks, release, 16);
OFFSET(ccw_fallbacks, value, 24);
_Static_assert(sizeof(ccw_record) == 32 && sizeof(ccw_table) == 40 && sizeof(ccw_entry) == 24, "CCW layout");

static const ccw_table *ccw_load(ccw_record *self) {
    return self ? (const ccw_table *)ReadPointerAcquire((void *volatile *)&self->table) : NULL;
}

static ULONG ccw_change(volatile LONG64 *counter, int delta) {
    if (!counter) return 0;
    const int minimum = delta > 0 ? 2 : 3;
    LONG64 current = ReadAcquire64(counter);
    while ((int32_t)current >= minimum - 1 && current >= minimum) {
        if (delta > 0 && (int32_t)current == INT32_MAX) break;
        LONG64 next = current + delta;
        LONG64 observed = InterlockedCompareExchange64(counter, next, current);
        if (observed == current) return (ULONG)next;
        current = observed;
    }
    return 0;
}

static ULONG __stdcall full_ccw_add_ref(ccw_record *self) {
    const ccw_table *t = ccw_load(self);
    if (!t || !t->fallbacks) return 0;
    ULONG baseline = (int64_t)self->binding < 0 ? 1UL : 0UL;
    ULONG n = ccw_change(self->counter, 1);
    return n ? n - baseline : t->fallbacks->add((word)self);
}

static ULONG __stdcall full_ccw_release(ccw_record *self) {
    const ccw_table *t = ccw_load(self);
    if (!t || !t->fallbacks) return 0;
    // Compact records have a hidden baseline. Snapshot its marker before
    // decrementing, since another owner can immediately destroy the block.
    ULONG baseline = (int64_t)self->binding < 0 ? 1UL : 0UL;
    ULONG n = ccw_change(self->counter, -1);
    return n ? n - baseline : t->fallbacks->release((word)self);
}

static HRESULT __stdcall full_ccw_query(ccw_record *self, const iid_bits *iid, word *out) {
    const ccw_table *t = ccw_load(self);
    if (!t || !t->fallbacks) return E_POINTER;
    if (iid && out && self->counter) {
        for (int32_t i = 0; i < t->count; ++i) {
            const ccw_entry *e = t->entries + i;
            if (memcmp(iid, &e->iid, sizeof(*iid))) continue;
            if (!ccw_change(self->counter, 1)) return t->fallbacks->query((word)self, iid, out);
            *out = t->base + e->offset;
            return S_OK;
        }
        if (t->reject_unlisted) {
            *out = 0;
            return E_NOINTERFACE;
        }
        query_fn forward = (query_fn)entry(t->forward, 0);
        if (forward) return forward(t->forward, iid, out);
    }
    return t->fallbacks->query((word)self, iid, out);
}

static HRESULT __stdcall full_ccw_delegate_value(ccw_record *self, word *out) {
    const ccw_table *t = ccw_load(self);
    if (!t || !t->fallbacks) return E_POINTER;
    if (out && t->count && ccw_change(self->counter, 1)) {
        *out = t->base + t->entries->offset;
        return S_OK;
    }
    return t->fallbacks->value((word)self, out);
}

static HRESULT __stdcall full_ccw_base_trust(ccw_record *self, int32_t *out) {
    const ccw_table *t = ccw_load(self);
    if (!t || !t->fallbacks || !out) return E_POINTER;
    *out = 0;
    return S_OK;
}

#define CCW_ENTRY(name) API(word) kw_full_ccw_##name##_entry(void) { return (word)&full_ccw_##name; }
CCW_ENTRY(query)
CCW_ENTRY(add_ref)
CCW_ENTRY(release)
CCW_ENTRY(delegate_value)
CCW_ENTRY(base_trust)

// One pool per prepared runtime shape. Live slots root their Java template,
// so its cleaner can only destroy the pool after the last checkout returns.
// A promoted block belongs directly to the full host (same process heap).
typedef struct {
    SRWLOCK lock;
    ccw_record *idle[16];
    int idle_count, interfaces;
    ccw_table prototype;
    word vtables[1];
} compact_type;

API(word) kw_compact_type(int interfaces, const word *vtables, int count,
        const ccw_entry *entries, const ccw_fallbacks *fallbacks) {
    if (interfaces <= 0 || !vtables || count <= 0 || !entries || !fallbacks) return 0;
    size_t size = offsetof(compact_type, vtables) + sizeof(word) * (size_t)interfaces;
    compact_type *type = HeapAlloc(GetProcessHeap(), HEAP_ZERO_MEMORY, size);
    if (!type) return 0;
    InitializeSRWLock(&type->lock);
    type->interfaces = interfaces;
    type->prototype.count = count;
    type->prototype.entries = entries;
    type->prototype.fallbacks = fallbacks;
    memcpy(type->vtables, vtables, sizeof(word) * (size_t)interfaces);
    return (word)type;
}

API(void) kw_compact_destroy(compact_type *type) {
    for (int i = 0; i < type->idle_count; ++i) HeapFree(GetProcessHeap(), 0, type->idle[i]);
    HeapFree(GetProcessHeap(), 0, type);
}

API(word) kw_compact_allocate(compact_type *type, word handle, LONG64 initial) {
    AcquireSRWLockExclusive(&type->lock);
    ccw_record *base = type->idle_count ? type->idle[--type->idle_count] : NULL;
    ReleaseSRWLockExclusive(&type->lock);
    int n = type->interfaces;
    if (!base) {
        base = HeapAlloc(GetProcessHeap(), 0, sizeof(*base) * (size_t)n + sizeof(LONG64) + sizeof(ccw_table));
        if (!base) return 0;
    }
    LONG64 *counter = (LONG64 *)(base + n);
    *counter = initial;
    ccw_table *table = (ccw_table *)(counter + 1);
    *table = type->prototype;
    table->base = (word)base;
    for (int i = 0; i < n; ++i) {
        base[i].vtable = type->vtables[i];
        base[i].binding = handle;
        base[i].counter = counter;
        base[i].table = table;
    }
    return (word)base;
}

API(void) kw_compact_recycle(compact_type *type, ccw_record *base) {
    AcquireSRWLockExclusive(&type->lock);
    if (type->idle_count < 16) {
        type->idle[type->idle_count++] = base;
        base = NULL;
    }
    ReleaseSRWLockExclusive(&type->lock);
    if (base) HeapFree(GetProcessHeap(), 0, base);
}

// A temporary result owns a reference, not exclusive access to IAsyncInfo.
// Close would invalidate other consumers. The tracker-aware owner releases it.
API(int32_t) kw_try_completed(word obj, int32_t slot, int32_t scalar, word storage) {
    static const iid_bits async_info = {0x36, 0x46000000000000c0ULL};
    word info = 0;
    word *out = (word *)(uintptr_t)storage;
    HRESULT hr = query(obj, async_info, &info);
    if (FAILED(hr) || !info) {
        cleanup(hr, info, 0);
        return hr == E_NOINTERFACE ? S_FALSE : hr;
    }
    hr = get(info, 7, out + 1);
    cleanup(hr, info, 0);
    // A failing status getter can still write Completed. Cancellation only
    // takes priority once GetResults has actually been entered.
    if (FAILED(hr)) { out[1] = 0; return hr; }
    if (out[1] != 1) return S_FALSE;
    hr = scalar ? get(obj, slot, out) : kw_invoke_void(obj, slot);
    return FAILED(hr) ? hr : S_OK;
}
