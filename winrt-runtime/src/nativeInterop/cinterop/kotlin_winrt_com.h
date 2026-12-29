#ifndef KOTLIN_WINRT_COM_H
#define KOTLIN_WINRT_COM_H

#include <fibersapi.h>
#include <objbase.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <winstring.h>
#include "property_value_pic.h"
#include "kotlin_winrt_value_box.h"

static inline int32_t kotlin_winrt_activate_int32(uint64_t address, uint64_t low, uint64_t high,
        int32_t create, int32_t base, int32_t slot, uint64_t storage) {
    return kw_activate_read(address, low, high, create, base, slot, storage);
}

static inline void kotlin_winrt_co_task_mem_free(uint64_t address) {
    CoTaskMemFree((void *)(uintptr_t)address);
}

static inline uint64_t kotlin_winrt_module_handle_from_address(uint32_t flags, uint64_t address) {
    HMODULE module = NULL;
    if (!GetModuleHandleExW((DWORD)flags, (LPCWSTR)(uintptr_t)address, &module)) return 0;
    return (uint64_t)(uintptr_t)module;
}

static inline int32_t kotlin_winrt_property_read(uint64_t receiver, int32_t slot, int32_t kind, uint64_t storage) {
    return kw_property_read(receiver, slot, kind, storage);
}

/* The Win64 recipe result is native scratch storage, mirroring CsWinRT's
 * unmanaged out locals. Its FLS destructor may run after Kotlin thread teardown.
 * Release it entirely in C: a Kotlin
 * staticCFunction would try to initialize the runtime again during thread exit. */
static void __stdcall kotlin_winrt_free_scalar_result_record(void *storage) {
    free(storage);
}

static inline uint32_t kotlin_winrt_create_scalar_result_fls_index(void) {
    return FlsAlloc(kotlin_winrt_free_scalar_result_record);
}

typedef uint32_t (__stdcall *kotlin_winrt_ref_count_function)(void*);

/* Returns the 32-bit refcount in the low dword, or a high-dword code (1/2/3)
 * when the COM object, its vtable, or the requested slot is null. */
static inline uint64_t kotlin_winrt_unknown_ref_count(uint64_t address, int32_t slot) {
    if (!address) return UINT64_C(1) << 32;
    void **vtable = *(void ***)(uintptr_t)address;
    if (!vtable) return UINT64_C(2) << 32;
    kotlin_winrt_ref_count_function fn = (kotlin_winrt_ref_count_function)vtable[slot];
    if (!fn) return UINT64_C(3) << 32;
    return (uint64_t)fn((void *)(uintptr_t)address);
}

/* The inline Kotlin caller checks the address. A ULONG result always fits in
 * the nonnegative half, leaving negative values for malformed interfaces. */
static inline int64_t kotlin_winrt_release_fast(uint64_t address) {
    void **vtable = *(void ***)(uintptr_t)address;
    if (!vtable) return -1;
    kotlin_winrt_ref_count_function release = (kotlin_winrt_ref_count_function)vtable[2];
    if (!release) return -2;
    return (uint32_t)release((void *)(uintptr_t)address);
}

/* Each Release may call back into Kotlin and start a tracking walk or another
 * finalizer wait. Check both acquire loads before consuming the next pointer.
 * A callback marker or malformed vtable returns to the ordered Kotlin drain. */
static inline int32_t kotlin_winrt_release_agile_run(uint64_t storage, int32_t index,
        int32_t end, uint64_t flags) {
    const uint64_t *words = (const uint64_t *)(uintptr_t)storage;
    const int64_t *handoff = (const int64_t *)(uintptr_t)flags;
    for (; index < end; ++index) {
        void *object = (void *)(uintptr_t)words[index];
        if (!object || __atomic_load_n(handoff, __ATOMIC_ACQUIRE) ||
                __atomic_load_n(handoff + 1, __ATOMIC_ACQUIRE)) break;
        void **vtable = *(void ***)object;
        if (!vtable || !vtable[2]) break;
        ((kotlin_winrt_ref_count_function)vtable[2])(object);
    }
    return index;
}
typedef int32_t (__stdcall *kotlin_winrt_query_interface_function)(void*, const void*, void**);
typedef int32_t (__stdcall *kotlin_winrt_reference_value_function)(void*, void*);

/* A one-HSTRING HRESULT call can give a retaining callee an owned string directly.
 * WindowsCreateString accepts length-delimited UTF-16. WindowsDuplicateString in
 * the callee can retain this allocation, and both HRESULT paths release our copy. */
static int32_t __stdcall kotlin_winrt_call_owned_string_input(void *object, uintptr_t slot,
        const WCHAR *text, uint32_t length) {
    HSTRING value = NULL;
    HRESULT hr = WindowsCreateString(text, length, &value);
    if (FAILED(hr)) return hr;
    typedef int32_t (__stdcall *method)(void *, HSTRING);
    void **vtable = *(void ***)object;
    hr = ((method)vtable[slot])(object, value);
    WindowsDeleteString(value);
    return hr;
}

/* Direct vector calls use the same counted input as the generated call recipe. */
static inline int32_t kotlin_winrt_append_string(
        uint64_t address, int32_t slot, uint64_t characters, uint32_t length) {
    return kotlin_winrt_call_owned_string_input((void*)(uintptr_t)address, slot,
            (const WCHAR*)(uintptr_t)characters, length);
}

static inline int64_t kotlin_winrt_owned_string_input_entry(void) {
    return (int64_t)(uintptr_t)&kotlin_winrt_call_owned_string_input;
}

#include "map_lookup.h"

static inline uint64_t kotlin_winrt_map_try_lookup(
    uint64_t address, int32_t has_key_slot, int32_t lookup_slot, uint64_t key, uint64_t result_out, uint32_t flags) {
    return kw_lookup((void*)address, has_key_slot, lookup_slot, (void*)key, (void**)result_out, flags, 0);
}

/* Win64 returns a 128-bit vector in XMM0. This is the same transport as the
 * runtime's wide scalar result recipe, retaining every HRESULT/pointer bit.
 * Both GUID and output live on the C stack, like CsWinRT QueryInterfaceUnsafe.
 * Keep an ordinary cinterop transition: QueryInterface may reenter Kotlin. */
typedef uint64_t kotlin_winrt_query_result __attribute__((vector_size(16)));

/* Borrowed only until the next property read on this thread. */
static __thread int32_t kw_native_i32_inline[16];

/* Keep a real bitcode symbol for the GCUnsafeCall leaf. */
__attribute__((used)) int32_t kotlin_winrt_read_i32_at(uint64_t address, int32_t index) {
    return ((const int32_t *)(uintptr_t)address)[index];
}

int32_t kotlin_winrt_managed_owner_is_instance(int64_t address);
int32_t kotlin_winrt_managed_owner_is_event(int64_t address);
int64_t kotlin_winrt_capture_binding(int64_t address);
int32_t kotlin_winrt_is_unwrappable_managed_owner(int64_t address);
static inline kotlin_winrt_query_result kotlin_winrt_property_read_wide(
        uint64_t receiver, int32_t slot, int32_t expected) {
    uint64_t out[2] = {0, 0};
    int32_t code = kw_property_read(receiver, slot, expected, (uint64_t)(uintptr_t)out);
    // Only getters unwrap managed values. Negative slots consume existing pointers
    // and may have been requested with managed unwrapping disabled.
    if (slot >= 0 && !expected && !code && out[0] &&
            kotlin_winrt_is_unwrappable_managed_owner(out[0])) code = 0x40000405;
    if (code == 1028 && out[0] && (uint32_t)out[1] <= 16) {
        void *owned = (void *)(uintptr_t)out[0];
        memcpy(kw_native_i32_inline, owned, (uint32_t)out[1] * sizeof(int32_t));
        CoTaskMemFree(owned);
        out[0] = (uint64_t)(uintptr_t)kw_native_i32_inline;
        code = 0x40000404;
    }
    // Force a pointer-width reload after the getter's 8-byte store. A widened
    // 16-byte load here stalls store forwarding on the empty-PIC path.
    return (kotlin_winrt_query_result){
        *(volatile uint64_t *)&out[0],
        ((uint64_t)(uint32_t)out[1] << 32) | (uint32_t)code
    };
}

/* WindowsCreateString copies the counted input. Only the owned handle escapes. */
static inline kotlin_winrt_query_result kotlin_winrt_owned_string_result(
        uint64_t create, uint64_t characters, uint32_t length) {
    typedef HRESULT (WINAPI *create_fn)(const WCHAR *, UINT32, HSTRING *);
    HSTRING value = NULL;
    HRESULT hr = create
        ? ((create_fn)(uintptr_t)create)((const WCHAR *)(uintptr_t)characters, length, &value)
        : E_NOTIMPL;
    return (kotlin_winrt_query_result){ (uint64_t)(uintptr_t)value, (uint32_t)hr };
}

/* The caller holds a live interface for this potentially reentrant COM call. */
static inline kotlin_winrt_query_result kotlin_winrt_pointer_result(uint64_t address, int32_t slot) {
    typedef int32_t (__stdcall *get_pointer_fn)(void*, void**);
    void* object = (void*)(uintptr_t)address;
    void* value = NULL;
    void** vtable = *(void***)object;
    int32_t hr = ((get_pointer_fn)vtable[slot])(object, &value);
    return (kotlin_winrt_query_result){ (uint64_t)(uintptr_t)value, (uint32_t)hr };
}

/* Win64 integer/address arguments use RDX. A narrow result writes only
 * the low bytes of the zeroed word addressed by R8. */
static inline kotlin_winrt_query_result kotlin_winrt_wide_result_word(
    uint64_t address, int32_t slot, uint64_t arg) {
    typedef int32_t (__stdcall *wide_word_fn)(void*, uint64_t, uint64_t*);
    void* object = (void*)(uintptr_t)address;
    void** vtable = *(void***)object;
    uint64_t value = 0;
    int32_t hr = ((wide_word_fn)vtable[slot])(object, arg, &value);
    return (kotlin_winrt_query_result){ value, (uint32_t)hr };
}

/* GetAt writes a pointer or a closed scalar of at most eight bytes on Win64. */
static inline kotlin_winrt_query_result kotlin_winrt_indexed_word_result(
    uint64_t address, int32_t slot, uint32_t index) {
    typedef int32_t (__stdcall *get_at_fn)(void*, uint32_t, void*);
    void* object = (void*)(uintptr_t)address;
    void** vtable = *(void***)object;
    uint64_t value = 0;
    int32_t hr = ((get_at_fn)vtable[slot])(object, index, &value);
    return (kotlin_winrt_query_result){ value, (uint32_t)hr };
}

static inline kotlin_winrt_query_result kotlin_winrt_indexed_pointer_result(
    uint64_t address, int32_t slot, uint32_t index) {
    return kotlin_winrt_indexed_word_result(address, slot, index);
}

/* Return the complete out pair in registers. Each reentrant invocation owns its stack slots. */
static inline kotlin_winrt_query_result kotlin_winrt_array_result(uint64_t address, int32_t slot) {
    typedef int32_t (__stdcall *get_array_fn)(void*, uint32_t*, void**);
    void* object = (void*)(uintptr_t)address;
    void** vtable = *(void***)object;
    uint32_t count = 0;
    void* data = NULL;
    int32_t hr = ((get_array_fn)vtable[slot])(object, &count, &data);
    return (kotlin_winrt_query_result){ (uint64_t)(uintptr_t)data, ((uint64_t)count << 32) | (uint32_t)hr };
}

/* Published text and its SDK header remain immutable for the lifetime of the
 * image. A concurrent or reentrant caller can always use its own stack slot. */
static inline int32_t kotlin_winrt_collection_char_reference(
    uint16_t code_unit, void *fallback_memory, void *header_memory, void *key_memory) {
    const WCHAR unit = (WCHAR)code_unit;
    WCHAR *fallback = (WCHAR *)fallback_memory;
    HSTRING_HEADER *header = (HSTRING_HEADER *)header_memory;
    HSTRING *key = (HSTRING *)key_memory;
    struct char_slot {
        uint32_t state;
        WCHAR text[2];
        HSTRING_HEADER header;
        HSTRING value;
    };
    static struct char_slot slots[64];
    struct char_slot *slot = &slots[unit % 64];
    const uint32_t ready = (uint32_t)unit + 2;
    uint32_t state = __atomic_load_n(&slot->state, __ATOMIC_ACQUIRE);
    if (state == ready) {
        *key = slot->value;
        return S_OK;
    }
    if (state == 0 && __atomic_compare_exchange_n(&slot->state, &state, 1, 0,
            __ATOMIC_ACQ_REL, __ATOMIC_RELAXED)) {
        slot->text[0] = unit;
        HRESULT hr = WindowsCreateStringReference(slot->text, 1, &slot->header, key);
        if (SUCCEEDED(hr)) slot->value = *key;
        __atomic_store_n(&slot->state, SUCCEEDED(hr) ? ready : 0, __ATOMIC_RELEASE);
        return hr;
    }
    fallback[0] = unit;
    fallback[1] = 0;
    return WindowsCreateStringReference(fallback, 1, header, key);
}

/* Borrow a terminated span for the duration of the call. Only inputs that
 * do not fit in the caller's buffer own a Windows string. */
#define KOTLIN_WINRT_STRING_BUFFER_UNITS 256
static inline HRESULT kotlin_winrt_prepare_collection_string(
    uint64_t characters, uint32_t length, WCHAR *buffer, void *header_memory, void *key_memory) {
    /* Do not pull HSTRING_HEADER and its anonymous union into generated bindings. */
    HSTRING_HEADER *header = (HSTRING_HEADER *)header_memory;
    HSTRING *key = (HSTRING *)key_memory;
    const WCHAR* source = (const WCHAR*)(uintptr_t)characters;
    if (length >= KOTLIN_WINRT_STRING_BUFFER_UNITS) return WindowsCreateString(source, length, key);
    if (length == 1) return kotlin_winrt_collection_char_reference(source[0], buffer, header, key);
    if (length == 0) {
        *key = 0;
        return S_OK;
    }
    memcpy(buffer, source, length * sizeof(buffer[0]));
    buffer[length] = 0;
    return WindowsCreateStringReference(buffer, length, header, key);
}

/* The receiver is leased and the entry checked by the caller. A failure
 * takes precedence over any Boolean written by the callback. */
static inline int32_t kotlin_winrt_hstring_map_has_key(
    uint64_t address, uint64_t entry, uint64_t characters, uint32_t length) {
    typedef int32_t (__stdcall *has_key_fn)(void*, HSTRING, uint8_t*);
    WCHAR buffer[KOTLIN_WINRT_STRING_BUFFER_UNITS];
    HSTRING_HEADER header;
    HSTRING key = 0;
    HRESULT hr = kotlin_winrt_prepare_collection_string(characters, length, buffer, &header, &key);
    if (FAILED(hr)) return hr;
    uint8_t found = 0;
    hr = ((has_key_fn)(uintptr_t)entry)((void*)(uintptr_t)address, key, &found);
    if (length >= KOTLIN_WINRT_STRING_BUFFER_UNITS) WindowsDeleteString(key);
    return FAILED(hr) ? hr : found;
}

/* Use a one-based index so 0 is a miss and negative values preserve
 * failures. A hit at UINT32_MAX must still reach Kotlin's range check. */
static inline int64_t kotlin_winrt_hstring_vector_index_of(
    uint64_t address, uint64_t entry, uint64_t characters, uint32_t length) {
    typedef int32_t (__stdcall *index_of_fn)(void*, HSTRING, uint32_t*, uint8_t*);
    WCHAR buffer[KOTLIN_WINRT_STRING_BUFFER_UNITS];
    HSTRING_HEADER header;
    HSTRING input = 0;
    HRESULT hr = kotlin_winrt_prepare_collection_string(characters, length, buffer, &header, &input);
    if (FAILED(hr)) return hr;
    uint32_t index = 0;
    uint8_t found = 0;
    hr = ((index_of_fn)(uintptr_t)entry)((void*)(uintptr_t)address, input, &index, &found);
    if (length >= KOTLIN_WINRT_STRING_BUFFER_UNITS) WindowsDeleteString(input);
    if (FAILED(hr)) return hr;
    return found ? (int64_t)index + 1 : 0;
}

static inline kotlin_winrt_query_result kotlin_winrt_literal_map_try_lookup(
    uint64_t address, int32_t has_key_slot, int32_t lookup_slot, uint64_t key,
    uint32_t flags, uint64_t expected) {
    void* value = 0;
    uint64_t status = kw_lookup((void*)address, has_key_slot, lookup_slot, (HSTRING)key, &value, flags, expected);
    return (kotlin_winrt_query_result){ (uint64_t)(uintptr_t)value, status };
}

static inline kotlin_winrt_query_result kotlin_winrt_hstring_map_try_lookup(
    uint64_t address, int32_t has_key_slot, int32_t lookup_slot, uint64_t characters, uint32_t length,
    uint32_t flags, uint64_t expected) {
    WCHAR buffer[KOTLIN_WINRT_STRING_BUFFER_UNITS];
    HSTRING_HEADER header;
    HSTRING key = 0;
    HRESULT hr = kotlin_winrt_prepare_collection_string(characters, length, buffer, &header, &key);
    if (FAILED(hr)) return (kotlin_winrt_query_result){ 0, (uint32_t)hr };
    kotlin_winrt_query_result result = kotlin_winrt_literal_map_try_lookup(
        address, has_key_slot, lookup_slot, (uint64_t)key, flags, expected);
    if (length >= KOTLIN_WINRT_STRING_BUFFER_UNITS) WindowsDeleteString(key);
    return result;
}
#undef KOTLIN_WINRT_STRING_BUFFER_UNITS

/* CsWinRT UnboxToManaged<T> places T on the caller's stack. A generated
 * primitive read writes at most eight bytes. Keep the aligned result local
 * across reentrant get_Value and return every result/HRESULT bit together. */
static inline kotlin_winrt_query_result kotlin_winrt_reference_scalar_result(uint64_t address, uint64_t entry) {
    uint64_t value = 0;
    int32_t hr = ((kotlin_winrt_reference_value_function)(uintptr_t)entry)(
        (void*)(uintptr_t)address, &value);
    return (kotlin_winrt_query_result){ value, (uint32_t)hr };
}

/* A fresh Fast ABI base pointer is borrowed from the leased receiver. Keep
 * the two calls in a single ordinary (reentrant) transition. A missing
 * base is distinct from the getter itself returning E_POINTER. */
static inline kotlin_winrt_query_result kotlin_winrt_borrowed_base_int32(
    uint64_t address, uint64_t entry, int32_t slot) {
    typedef void* (__stdcall *base_fn)(void*);
    void* base = ((base_fn)(uintptr_t)entry)((void*)(uintptr_t)address);
    if (!base) return (kotlin_winrt_query_result){ 0, UINT64_C(1) << 32 };
    void** vtable = *(void***)base;
    return kotlin_winrt_reference_scalar_result((uintptr_t)base, (uintptr_t)vtable[slot]);
}

/* A generated no-input getter fixes the Win64 call shape. The interface and
 * the eight-byte output remain live across a reentrant COM call. */
static inline kotlin_winrt_query_result kotlin_winrt_wide_result_no_args(uint64_t address, int32_t slot) {
    void** vtable = *(void***)(uintptr_t)address;
    return kotlin_winrt_reference_scalar_result(address, (uint64_t)(uintptr_t)vtable[slot]);
}

/* Match the reference-scalar thunk. On either failure Kotlin must capture
 * the original error information before releasing the box in lane zero. */
static inline kotlin_winrt_query_result kotlin_winrt_reference_result_no_args(uint64_t address, int32_t slot) {
    kotlin_winrt_query_result box = kotlin_winrt_wide_result_no_args(address, slot);
    if ((int32_t)box[1] < 0 || !box[0]) return box;
    kotlin_winrt_query_result value = kotlin_winrt_wide_result_no_args(box[0], 6);
    if ((int32_t)value[1] < 0) return (kotlin_winrt_query_result){ box[0], value[1] };
    void *object = (void *)(uintptr_t)box[0];
    ((kotlin_winrt_ref_count_function)(*(void ***)object)[2])(object);
    value[1] |= UINT64_C(1) << 32;
    return value;
}

/* IPropertyValue.Type and its scalar getter may both reenter Kotlin. Call them
 * within one ordinary interop transition, using independent stack out slots.
 * Zero slot bytes select the Kotlin reader for an array, an owning value, or a
 * registered codec. In that case lane zero carries the original PropertyType. */
static inline kotlin_winrt_query_result kotlin_winrt_property_type_and_scalar(
        uint64_t address, uint64_t low_slots, uint64_t high_slots) {
    kotlin_winrt_query_result type = kotlin_winrt_wide_result_no_args(address, 6);
    uint32_t code = (uint32_t)type[0];
    if ((int32_t)type[1] < 0 || code >= 16) return type;
    uint64_t slots = code < 8 ? low_slots : high_slots;
    uint8_t slot = (uint8_t)(slots >> (8 * (code & 7)));
    if (!slot) return type;
    kotlin_winrt_query_result value = kotlin_winrt_wide_result_no_args(address, slot);
    value[1] |= (uint64_t)code << 32;
    return value;
}

static inline int32_t kotlin_winrt_invoke_no_args(uint64_t address, int32_t slot) {
    typedef HRESULT (WINAPI *invoke_fn)(void *);
    void *object = (void *)(uintptr_t)address;
    return ((invoke_fn)(*(void ***)object)[slot])(object);
}

static inline int32_t kotlin_winrt_invoke_i32(uint64_t address, int32_t slot, int32_t value) {
    typedef HRESULT (WINAPI *invoke_fn)(void *, int32_t);
    void *object = (void *)(uintptr_t)address;
    return ((invoke_fn)(*(void ***)object)[slot])(object, value);
}

static inline int32_t kotlin_winrt_invoke_ptr(uint64_t address, int32_t slot, uint64_t arg0) {
    typedef HRESULT (WINAPI *invoke_fn)(void *, void *);
    void *object = (void *)(uintptr_t)address;
    return ((invoke_fn)(*(void ***)object)[slot])(object, (void *)(uintptr_t)arg0);
}

static inline int32_t kotlin_winrt_invoke_ptr_i32(uint64_t address, int32_t slot, uint64_t arg0, int32_t arg1) {
    typedef HRESULT (WINAPI *invoke_fn)(void *, void *, int32_t);
    void *object = (void *)(uintptr_t)address;
    return ((invoke_fn)(*(void ***)object)[slot])(object, (void *)(uintptr_t)arg0, arg1);
}

/* The packed getter writes at most a DWORD. A full-width DWORD read also
 * preserves zero extension when a Boolean or a 16-bit getter writes less. */
static inline uint64_t kotlin_winrt_packed_result_no_args(uint64_t address, int32_t slot) {
    void* object = (void*)(uintptr_t)address;
    void** vtable = *(void***)object;
    uint32_t value = 0;
    int32_t hr = ((kotlin_winrt_reference_value_function)vtable[slot])(object, &value);
    return ((uint64_t)(uint32_t)hr << 32) | value;
}

/* The caller transfers one reference. On failure leave it owned so Kotlin
 * can translate the original thread error information before releasing it. */
static inline kotlin_winrt_query_result kotlin_winrt_owned_reference_scalar_result(
    uint64_t address, uint64_t getter, uint64_t release) {
    kotlin_winrt_query_result result = kotlin_winrt_reference_scalar_result(address, getter);
    if ((int32_t)result[1] >= 0) {
        ((kotlin_winrt_ref_count_function)(uintptr_t)release)((void*)(uintptr_t)address);
    }
    return result;
}

/* CsWinRT CreateObject uses a stack HSTRING output. The caller retains a valid
 * IInspectable and consumes a successful output. GetRuntimeClassName may reenter
 * Kotlin, so this remains an ordinary cinterop call, never a GCUnsafeCall leaf. */
static inline kotlin_winrt_query_result kotlin_winrt_runtime_class_name_result(uint64_t address) {
    void* object = (void*)(uintptr_t)address;
    void* result = 0;
    void** vtable = *(void***)object;
    int32_t hr = ((kotlin_winrt_reference_value_function)vtable[4])(object, &result);
    return (kotlin_winrt_query_result){ (uint64_t)(uintptr_t)result, (uint32_t)hr };
}

/* C++/WinRT get_class_name takes ownership of the ABI output HSTRING. Keep one
 * bounded name beside its decoded text, without pinning or deriving
 * the address of a Kotlin String on every lookup. The Kotlin owner also owns
 * this record's cleanup; independent FLS storage would have a different lifetime
 * when fibers switch or a Kotlin thread detaches. */
typedef struct {
    HSTRING name;
    const WCHAR* characters;
    uint32_t length;
} kotlin_winrt_class_name_cache;

static inline uint64_t kotlin_winrt_class_name_cache_create(void) {
    return (uint64_t)(uintptr_t)calloc(1, sizeof(kotlin_winrt_class_name_cache));
}

static inline void kotlin_winrt_class_name_cache_clear(uint64_t address) {
    kotlin_winrt_class_name_cache* cache = (kotlin_winrt_class_name_cache*)(uintptr_t)address;
    if (!cache) return;
    WindowsDeleteString(cache->name);
    cache->name = 0;
    cache->characters = 0;
    cache->length = 0;
}

static inline void kotlin_winrt_class_name_cache_destroy(uint64_t address) {
    kotlin_winrt_class_name_cache_clear(address);
    free((void*)(uintptr_t)address);
}

/* Bit 32: use the owner's current decoded text. Bit 33: decode the CACHE-OWNED
 * handle and replace its text; the caller must not release that handle. Inspect
 * the cache only AFTER the reentrant COM call. A successful bounded miss moves
 * the owned ABI output into the cache, like C++/WinRT take_ownership_from_abi;
 * no duplicate/release pair is needed. Other outputs remain caller-owned. */
static inline kotlin_winrt_query_result kotlin_winrt_cached_runtime_class_name_result(
    uint64_t address, uint64_t cache_address) {
    kotlin_winrt_query_result result = kotlin_winrt_runtime_class_name_result(address);
    if ((int32_t)result[1] < 0 || !result[0] || !cache_address) return result;
    HSTRING name = (HSTRING)(uintptr_t)result[0];
    uint32_t length = 0;
    const WCHAR* characters = WindowsGetStringRawBuffer(name, &length);
    if (!length || length > 256) return result;
    kotlin_winrt_class_name_cache* cache = (kotlin_winrt_class_name_cache*)(uintptr_t)cache_address;
    if (cache->name && cache->length == length &&
        memcmp(cache->characters, characters, length * sizeof(WCHAR)) == 0) {
        WindowsDeleteString(name);
        return (kotlin_winrt_query_result){ 0, result[1] | UINT64_C(0x100000000) };
    }
    WindowsDeleteString(cache->name);
    cache->name = name;
    cache->characters = characters;
    cache->length = length;
    return (kotlin_winrt_query_result){ result[0], result[1] | UINT64_C(0x200000000) };
}

static inline kotlin_winrt_query_result kotlin_winrt_interface_result_with_iid(
    uint64_t address, uint32_t slot, const void *iid) {
    void* object = (void*)(uintptr_t)address;
    if (!object) return (kotlin_winrt_query_result){ 0, UINT32_C(0x80004003) };
    void* result = 0;
    void** vtable = *(void***)object;
    int32_t hr = ((kotlin_winrt_query_interface_function)vtable[slot])(object, iid, &result);
    return (kotlin_winrt_query_result){ (uint64_t)(uintptr_t)result, (uint32_t)hr };
}

static inline kotlin_winrt_query_result kotlin_winrt_interface_result_at_slot(
    uint64_t address, uint32_t slot, uint64_t iid_low, uint64_t iid_high) {
    const uint64_t iid[2] = { iid_low, iid_high };
    return kotlin_winrt_interface_result_with_iid(address, slot, iid);
}

static inline kotlin_winrt_query_result kotlin_winrt_query_interface_result(
    uint64_t address, uint64_t iid_low, uint64_t iid_high) {
    return kotlin_winrt_interface_result_at_slot(address, 0, iid_low, iid_high);
}

/* NativeReferenceEquals in CsWinRT queries IUnknown for canonical identity.
 * The caller keeps its input object alive: the temporary QI reference can be
 * released before returning the identity word. Failed QI transfers no reference.
 * Both calls may reenter Kotlin, so retain an ordinary cinterop transition. */
static inline kotlin_winrt_query_result kotlin_winrt_release_identity_result(kotlin_winrt_query_result result) {
    if ((int32_t)result[1] >= 0 && result[0]) {
        void* identity = (void*)(uintptr_t)result[0];
        void** vtable = *(void***)identity;
        ((kotlin_winrt_ref_count_function)vtable[2])(identity);
    }
    return result;
}

/* Only for non-aggregated receivers without a tracker lease. Keep a failed
 * out pointer for Kotlin cleanup and preserve the COM error across Release. */
static inline kotlin_winrt_query_result kotlin_winrt_get_weak_reference(uint64_t address) {
    kotlin_winrt_query_result source = kotlin_winrt_query_interface_result(address, 0x38, UINT64_C(0x46000000000000c0));
    if (source[1] != S_OK || !source[0]) return (kotlin_winrt_query_result){0, 0};
    kotlin_winrt_query_result weak = kotlin_winrt_pointer_result(source[0], 3);
    IErrorInfo *error = NULL;
    if ((int32_t)weak[1] < 0) GetErrorInfo(0, &error);
    kotlin_winrt_release_identity_result(source);
    if ((int32_t)weak[1] < 0) {
        SetErrorInfo(0, error);
        if (error) error->lpVtbl->Release(error);
    }
    return weak;
}

void kotlin_winrt_disconnect_managed_weak_source(int64_t address);
int32_t kotlin_winrt_compact_weak_resolve_live(int64_t receiver, int64_t iid_addr, int64_t out_addr);

static inline kotlin_winrt_query_result kotlin_winrt_get_weak_reference_cached(
        uint64_t address, uint64_t expected_weak) {
    kotlin_winrt_query_result weak = kotlin_winrt_get_weak_reference(address);
    if ((int32_t)weak[1] >= 0 && weak[0] && weak[0] == expected_weak) {
        IUnknown *matched = (IUnknown *)(uintptr_t)weak[0];
        matched->lpVtbl->Release(matched);
        return (kotlin_winrt_query_result){0, UINT64_C(1) << 32};
    }
    return weak;
}

/* A nullable result test consumes the successful getter reference in this same
 * reentrant COM transition. On failure leave its out intact for error capture. */
static inline kotlin_winrt_query_result kotlin_winrt_consume_pointer_result(uint64_t address, int32_t slot) {
    return kotlin_winrt_release_identity_result(kotlin_winrt_pointer_result(address, slot));
}

static inline kotlin_winrt_query_result kotlin_winrt_query_com_identity(
    uint64_t address, uint64_t iid_low, uint64_t iid_high) {
    return kotlin_winrt_release_identity_result(kotlin_winrt_query_interface_result(address, iid_low, iid_high));
}

/* IReferenceArray<T>::Value transfers the scalar buffer independently of the
 * queried interface. Preserve the interface across Kotlin error translation
 * if the getter fails (including E_NOINTERFACE from the getter itself). */
static inline kotlin_winrt_query_result kotlin_winrt_queried_scalar_array(
    uint64_t address, uint64_t iid_low, uint64_t iid_high) {
    kotlin_winrt_query_result queried = kotlin_winrt_query_interface_result(address, iid_low, iid_high);
    int32_t hr = (int32_t)queried[1];
    if (hr == E_NOINTERFACE || !queried[0]) return (kotlin_winrt_query_result){ 0, 0 };
    if (hr < 0) return (kotlin_winrt_query_result){ 0, (uint32_t)hr };
    kotlin_winrt_query_result result = kotlin_winrt_array_result(queried[0], 6);
    if ((int32_t)result[1] < 0) return (kotlin_winrt_query_result){ queried[0], (uint32_t)result[1] };
    IUnknown* array = (IUnknown*)(uintptr_t)queried[0];
    array->lpVtbl->Release(array);
    return result;
}

/* The prepared scalar array codec has no owned elements. The managed reader
 * has finished with the transferred slab and the caller's input reference. */
static inline void kotlin_winrt_release_scalar_array_result(uint64_t data, uint64_t source) {
    CoTaskMemFree((void*)(uintptr_t)data);
    IUnknown* object = (IUnknown*)(uintptr_t)source;
    object->lpVtbl->Release(object);
}

static inline kotlin_winrt_query_result kotlin_winrt_query_iunknown_identity(uint64_t address) {
    /* Canonical COM identity is always IID_IUnknown, including for tear-offs. */
    static const GUID iid = { 0, 0, 0, { 0xc0, 0, 0, 0, 0, 0, 0, 0x46 } };
    return kotlin_winrt_release_identity_result(kotlin_winrt_interface_result_with_iid(address, 0, &iid));
}

/* Success: default interface and either zero, bit 32 (identity fallback), or
 * an aligned tracker tagged with bit 1. Failure: owned instance and HRESULT
 * in the high word, bit 0 set, bit 1 for QI and bit 2 for a distinct output.
 * Only a broken QI writing a second owned pointer on failure needs a spill. */
static inline kotlin_winrt_query_result kotlin_winrt_activate_qi_and_identity_wide(
    uint64_t factory, uint64_t low, uint64_t high, uint64_t tracker_low, uint64_t tracker_high,
    int32_t verify_identity, void (*spill)(uint64_t)) {
    kotlin_winrt_query_result instance = kotlin_winrt_pointer_result(factory, 6);
    HRESULT hr = (HRESULT)instance[1];
    if (FAILED(hr) || !instance[0]) {
        if (SUCCEEDED(hr)) hr = E_POINTER;
        return (kotlin_winrt_query_result){ instance[0], ((uint64_t)(uint32_t)hr << 32) | 1 };
    }
    kotlin_winrt_query_result result = kotlin_winrt_query_interface_result(instance[0], low, high);
    hr = (HRESULT)result[1];
    if (FAILED(hr) || !result[0]) {
        if (SUCCEEDED(hr)) hr = E_POINTER;
        uint64_t status = ((uint64_t)(uint32_t)hr << 32) | 3;
        if (result[0] && result[0] != instance[0]) {
            spill(result[0]);
            status |= 4;
        }
        return (kotlin_winrt_query_result){ instance[0], status };
    }
    kotlin_winrt_query_result tracker = kotlin_winrt_query_interface_result(result[0], tracker_low, tracker_high);
    uint64_t status = 0;
    if (SUCCEEDED((HRESULT)tracker[1]) && tracker[0]) {
        /* Tracker adoption promotes the owner, so no sentinel can survive. */
        status = tracker[0] | 2;
    } else if (verify_identity) {
        kotlin_winrt_query_result identity = kotlin_winrt_query_iunknown_identity(result[0]);
        hr = (HRESULT)identity[1];
        if (hr != E_NOINTERFACE && identity[0] && (FAILED(hr) || identity[0] != result[0]))
            status = UINT64_C(1) << 32;
    }
    kotlin_winrt_unknown_ref_count(instance[0], 2);
    return (kotlin_winrt_query_result){ result[0], status };
}

/* An owned IInspectable is held across both reentrant calls. Release the
 * temporary IUnknown before class discovery. Bit 34 returns a distinct key
 * (or identity failure) to Kotlin before touching the name cache. */
static inline kotlin_winrt_query_result kotlin_winrt_identity_and_cached_class_name(uint64_t address, uint64_t cache) {
    kotlin_winrt_query_result identity = kotlin_winrt_query_iunknown_identity(address);
    int32_t hr = (int32_t)identity[1];
    if (identity[0] && hr != E_NOINTERFACE && (hr < 0 || identity[0] != address)) {
        identity[1] |= UINT64_C(4) << 32;
        return identity;
    }
    return kotlin_winrt_cached_runtime_class_name_result(address, cache);
}

/* Optional QI, as used by CsWinRT 3's object-reference initialization. The caller
 * owns a successful result. Failed HRESULTs do not transfer ownership.
 * The call can enter Kotlin: this must remain an ordinary cinterop boundary. */
static inline uint64_t kotlin_winrt_try_query_interface(uint64_t address, uint64_t iid_low, uint64_t iid_high) {
    kotlin_winrt_query_result result = kotlin_winrt_query_interface_result(address, iid_low, iid_high);
    return (int32_t)result[1] < 0 ? 0 : result[0];
}

typedef struct { HSTRING name; int32_t kind; } kotlin_winrt_type_name;

/* The generated WinRT ABI takes TypeName by value. Its HSTRING borrows the
 * caller's NUL-terminated UTF-16 storage for this synchronous invocation. */
static inline int32_t kotlin_winrt_put_type_name_abi(uint64_t address, int32_t slot, uint64_t type_name_ptr) {
    typedef int32_t (__stdcall *put_type_fn)(void*, kotlin_winrt_type_name);
    kotlin_winrt_type_name value = *(const kotlin_winrt_type_name *)(uintptr_t)type_name_ptr;
    void* object = (void*)(uintptr_t)address;
    return ((put_type_fn)(*(void***)object)[slot])(object, value);
}

/* Windows.UI.Xaml.Interop.TypeName is an HSTRING followed by TypeKind.
 * Pass the complete, aligned struct to the getter, including on failure. */
static inline kotlin_winrt_query_result kotlin_winrt_type_name_result(uint64_t address, uint32_t slot) {
    kotlin_winrt_type_name result = { NULL, 0 };
    void *object = (void *)(uintptr_t)address;
    void **vtable = *(void ***)object;
    int32_t hr = ((kotlin_winrt_reference_value_function)vtable[slot])(object, &result);
    uint64_t status_and_kind = (uint32_t)hr | ((uint64_t)(uint32_t)result.kind << 32);
    return (kotlin_winrt_query_result){ (uint64_t)(uintptr_t)result.name, status_and_kind };
}

#include "type_name_match.h"

static inline uint32_t kotlin_winrt_type_name_hash(const WCHAR *text, uint32_t length) {
    return kw_type_name_hash(text, length);
}

/* On a match, consume the HSTRING and return the hint index. Otherwise return
 * the owned handle and its hash so Kotlin can probe the full name table. */
static inline kotlin_winrt_query_result kotlin_winrt_matching_type_name_fast(
        uint64_t address, uint32_t slot, uint64_t first, uint32_t first_length, uint64_t second, uint32_t second_length) {
    kotlin_winrt_query_result result = kotlin_winrt_type_name_result(address, slot);
    uint32_t status = (uint32_t)result[1];
    HSTRING name = (HSTRING)(uintptr_t)result[0];
    if ((int32_t)status < 0 || !name) return (kotlin_winrt_query_result){ result[0], status };
    // Same Win64 HSTRING layout as withHStringChars, including reference strings.
    uint32_t length;
    const WCHAR *text;
    memcpy(&length, (const uint8_t *)name + 4, sizeof(length));
    memcpy(&text, (const uint8_t *)name + 16, sizeof(text));
    if (!text) text = WindowsGetStringRawBuffer(name, &length);
    size_t bytes = (size_t)length * sizeof(WCHAR);
    uint32_t key;
    if (first && length == first_length && !memcmp(text, (const void *)(uintptr_t)first, bytes)) key = 1;
    else if (second && length == second_length && !memcmp(text, (const void *)(uintptr_t)second, bytes)) key = 2;
    else return (kotlin_winrt_query_result){result[0], status | ((uint64_t)kw_type_name_hash(text, length) << 32)};
    WindowsDeleteString(name);
    name = NULL;
    return (kotlin_winrt_query_result){ (uint64_t)(uintptr_t)name, status | ((uint64_t)key << 32) };
}

/* CsWinRT 3 ComObjectHelpers.IsFreeThreadedUnsafe releases the queried interface.
 * Keep both calls inside one ordinary cinterop boundary and allocate no wrapper. */
static inline int32_t kotlin_winrt_supports_interface(uint64_t address, uint64_t iid_low, uint64_t iid_high) {
    void* result = (void*)(uintptr_t)kotlin_winrt_try_query_interface(address, iid_low, iid_high);
    if (!result) return 0;
    void** result_vtable = *(void***)result;
    ((kotlin_winrt_ref_count_function)result_vtable[2])(result);
    return 1;
}

#include "com_agility.h"
#include "kotlin_winrt_async_handler.h"
static inline kotlin_winrt_query_result kw_async_call_and_try_complete(uint64_t receiver, int32_t slot,
        uint32_t arg, int32_t has_arg, int32_t scalar, int32_t allow) {
    kw_async_result result = kw_async_call(receiver, slot, arg, has_arg, scalar, allow);
    return (kotlin_winrt_query_result){ result.payload, (uint32_t)result.hr | ((uint64_t)result.status << 32) };
}
static inline int32_t kw_async_put_completed(uint64_t op, uint64_t lo, uint64_t hi, int64_t id, uint64_t callback, int32_t mode) {
    return kw_async_register(op, lo, hi, id, callback, mode);
}

/* AddRef and the agility probe can both reenter Kotlin. Keep one ordinary
 * cinterop transition and preserve the marshal error until Kotlin captures it. */
static inline kotlin_winrt_query_result kotlin_winrt_retain_delegate(uint64_t address) {
    IUnknown *object = (IUnknown *)(uintptr_t)address;
    if (!object || !object->lpVtbl || !object->lpVtbl->AddRef)
        return (kotlin_winrt_query_result){ 0, (uint32_t)E_POINTER };
    object->lpVtbl->AddRef(object);
    uint64_t failed = 0;
    int32_t code = kw_probe_agility(address, &failed);
    return (kotlin_winrt_query_result){ failed, (uint32_t)code };
}

static inline kotlin_winrt_query_result kotlin_winrt_classify_agility(uint64_t address) {
    uint64_t failed = 0;
    int32_t code = kw_probe_agility(address, &failed);
    return (kotlin_winrt_query_result){ failed, (uint32_t)code };
}

/* Success carries the borrowed identity key and 0/1 agility. On marshal failure
 * keep the interface alive for Kotlin to capture error info before Release. */
static inline kotlin_winrt_query_result kotlin_winrt_probe_identity_and_agility(uint64_t address) {
    kotlin_winrt_query_result identity = kotlin_winrt_query_iunknown_identity(address);
    int32_t hr = (int32_t)identity[1];
    if (hr == E_NOINTERFACE || !identity[0]) identity[0] = address;
    else if (FAILED(hr)) return (kotlin_winrt_query_result){ 0, (uint32_t)hr };
    uint64_t failed = 0;
    int32_t code = kw_probe_agility(address, &failed);
    return (kotlin_winrt_query_result){ code < 0 ? failed : identity[0], (uint32_t)code };
}

/* CsWinRT WindowsRuntimeValueTypeMarshaller.UnboxToManaged queries, reads, and
 * releases the temporary IReference before checking the value HRESULT. Keep the
 * three calls under one ordinary cinterop transition: all can reenter Kotlin.
 * The caller supplies ABI storage with the adapter's size and alignment.
 * Low 32 bits are HRESULT; bit 32 distinguishes an optional QI miss from a
 * result/error to consume (including get_Value returning E_NOINTERFACE). */
static inline uint64_t kotlin_winrt_read_queried_reference_value(
    uint64_t address, uint64_t iid_low, uint64_t iid_high, uint64_t value_out) {
    kotlin_winrt_query_result queried = kotlin_winrt_query_interface_result(address, iid_low, iid_high);
    int32_t hr = (int32_t)queried[1];
    void* reference = (void*)(uintptr_t)queried[0];
    if ((uint32_t)hr == UINT32_C(0x80004002) || !reference) return (uint32_t)hr;
    if (hr >= 0) {
        void** vtable = *(void***)reference;
        hr = ((kotlin_winrt_reference_value_function)vtable[6])(reference, (void*)(uintptr_t)value_out);
        ((kotlin_winrt_ref_count_function)vtable[2])(reference);
    }
    return UINT64_C(0x100000000) | (uint32_t)hr;
}

/* The closed scalar fits in one aligned word. Query/get/release, including
 * their failure and reentrancy behavior, are shared with arbitrary values. */
static inline kotlin_winrt_query_result kotlin_winrt_read_queried_reference_scalar(
    uint64_t address, uint64_t iid_low, uint64_t iid_high) {
    uint64_t value = 0;
    uint64_t status = kotlin_winrt_read_queried_reference_value(address, iid_low, iid_high, (uint64_t)(uintptr_t)&value);
    return (kotlin_winrt_query_result){ value, status };
}

/* An erased result owns its inspectable in addition to the temporary queried
 * interface. Release the original on a successful read while still in native
 * state. Kotlin handles getter errors before releasing and keeps QI misses for
 * its remaining projection rules. No COM pointer survives in the scalar bits. */
static inline kotlin_winrt_query_result kotlin_winrt_consume_queried_reference_scalar(
    uint64_t address, uint64_t iid_low, uint64_t iid_high) {
    kotlin_winrt_query_result result = kotlin_winrt_read_queried_reference_scalar(address, iid_low, iid_high);
    if ((result[1] >> 32) && (int32_t)result[1] >= 0) {
        IUnknown *source = (IUnknown *)(uintptr_t)address;
        source->lpVtbl->Release(source);
    }
    return result;
}

/* The getter writes exactly one DWORD. Preserve the full interface pointer
 * on failure so Kotlin can translate the thread error before Release. */
static inline kotlin_winrt_query_result kotlin_winrt_owned_int32_at_slot(uint64_t queried, int32_t slot) {
    void* object = (void*)(uintptr_t)queried;
    void** vtable = *(void***)object;
    kotlin_winrt_ref_count_function release = (kotlin_winrt_ref_count_function)vtable[2];
    uint64_t packed = kotlin_winrt_packed_result_no_args(queried, slot);
    uint32_t hr = (uint32_t)(packed >> 32);
    if ((int32_t)hr < 0) return (kotlin_winrt_query_result){ queried, hr };
    release(object);
    return (kotlin_winrt_query_result){ (uint32_t)packed, hr };
}

/* Optional QI accepts only S_OK and a non-null interface. A getter failure
 * carries its owned interface through Kotlin error translation, even for E_NOINTERFACE. */
static inline kotlin_winrt_query_result kotlin_winrt_optional_queried_int32(
    uint64_t address, uint64_t iid_low, uint64_t iid_high, int32_t slot) {
    kotlin_winrt_query_result queried = kotlin_winrt_query_interface_result(address, iid_low, iid_high);
    if ((int32_t)queried[1] != 0 || !queried[0]) return (kotlin_winrt_query_result){ 0, UINT64_C(1) << 32 };
    return kotlin_winrt_owned_int32_at_slot(queried[0], slot);
}

/* The optional query leaves the upper DWORD clear on a getter result and sets
 * it to 1 on a missing interface. Mark an executed GetResults separately so
 * Kotlin can give cancellation precedence only for that call. */
#define KOTLIN_WINRT_ASYNC_RESULTS_CALLED 2
static inline kotlin_winrt_query_result kotlin_winrt_try_complete_async(
        uint64_t address, uint64_t iid_low, uint64_t iid_high,
        int32_t status_slot, int32_t completed, int32_t results_slot, int32_t scalar) {
    kotlin_winrt_query_result status =
        kotlin_winrt_optional_queried_int32(address, iid_low, iid_high, status_slot);
    if ((status[1] >> 32) || (int32_t)status[1] < 0 || (int32_t)status[0] != completed) return status;

    /* The status query released IAsyncInfo. Only a closed scalar operation
     * can use the eight-byte out slot. Kotlin still owns the original result. */
    void *object = (void *)(uintptr_t)address;
    void **vtable = *(void ***)object;
    if (!vtable || !vtable[results_slot]) return status;
    kotlin_winrt_query_result result;
    if (scalar) {
        result = kotlin_winrt_reference_scalar_result(address, (uint64_t)(uintptr_t)vtable[results_slot]);
    } else {
        typedef int32_t (__stdcall *results_fn)(void *);
        int32_t hr = ((results_fn)vtable[results_slot])(object);
        result = (kotlin_winrt_query_result){0, (uint32_t)hr};
    }
    result[1] |= (uint64_t)KOTLIN_WINRT_ASYNC_RESULTS_CALLED << 32;
    return result;
}

/* The generated getter fixes both IID and slot. Keep QI, call and successful
 * Release in one reentrant transition. A failing getter transfers the owned
 * reference back for Release after Kotlin has translated its thread error. */
static inline kotlin_winrt_query_result kotlin_winrt_queried_int32_getter(
    uint64_t address, uint64_t iid_low, uint64_t iid_high, int32_t slot) {
    kotlin_winrt_query_result queried = kotlin_winrt_query_interface_result(address, iid_low, iid_high);
    uint32_t hr = (uint32_t)queried[1];
    if (!queried[0] || hr == UINT32_C(0x80004002))
        return (kotlin_winrt_query_result){ 0, UINT32_C(0x80004002) };
    if ((int32_t)hr < 0) return (kotlin_winrt_query_result){ 0, hr };
    return kotlin_winrt_owned_int32_at_slot(queried[0], slot);
}

/* CsWinRT ContextCallback.CallInContextUnsafe: COM synchronously dispatches
 * the callback with this stack-owned ComCallData, including on reentry. */
static inline int32_t kotlin_winrt_call_context_callback(
    uint64_t address, uint64_t entry, uint64_t callback, uint64_t state, uint64_t iid_low, uint64_t iid_high) {
    typedef int32_t (__stdcall *callback_fn)(void*);
    typedef int32_t (__stdcall *dispatch_fn)(void*, callback_fn, void*, const void*, int32_t, void*);
    struct { int32_t dispid; uint32_t reserved; void* user; } data = { 0, 0, (void*)(uintptr_t)state };
    const uint64_t iid[2] = { iid_low, iid_high };
    return ((dispatch_fn)(uintptr_t)entry)((void*)(uintptr_t)address, (callback_fn)(uintptr_t)callback,
        &data, iid, 5, 0);
}

/* The COM context token is thread state, not an owned interface. Preserve every
 * ULONG_PTR and HRESULT bit, with only a native stack out parameter. */
static inline kotlin_winrt_query_result kotlin_winrt_get_context_token(uint64_t entry) {
    typedef HRESULT (WINAPI *get_token_fn)(ULONG_PTR*);
    ULONG_PTR token = 0;
    HRESULT hr = ((get_token_fn)(uintptr_t)entry)(&token);
    return (kotlin_winrt_query_result){ (uint64_t)token, (uint32_t)hr };
}

/* CoGetObjectContext returns an owned interface for the requested IID. */
static inline kotlin_winrt_query_result kotlin_winrt_get_object_context(uint64_t entry, uint64_t iid_low, uint64_t iid_high) {
    typedef HRESULT (WINAPI *get_context_fn)(REFIID, void**);
    const uint64_t words[2] = { iid_low, iid_high };
    GUID iid;
    memcpy(&iid, words, sizeof(iid));
    void *value = 0;
    HRESULT hr = ((get_context_fn)(uintptr_t)entry)(&iid, &value);
    return (kotlin_winrt_query_result){ (uint64_t)(uintptr_t)value, (uint32_t)hr };
}

/* Ole32 exports both APIs on every WinRT target. Keep the entry-taking forms
 * for precompiled callers, and let new callers use the loader-bound imports. */
static inline kotlin_winrt_query_result kotlin_winrt_current_context_token(void) {
    return kotlin_winrt_get_context_token((uint64_t)(uintptr_t)&CoGetContextToken);
}

static inline kotlin_winrt_query_result kotlin_winrt_current_object_context(uint64_t iid_low, uint64_t iid_high) {
    return kotlin_winrt_get_object_context((uint64_t)(uintptr_t)&CoGetObjectContext, iid_low, iid_high);
}

/* Lazy host creation for compiler-proven native value captures. */
int64_t kotlin_winrt_capture_entry(int32_t index);
int32_t kotlin_winrt_capture_is_instance(int64_t address);
int64_t kotlin_winrt_capture_type_create(int64_t descriptor, int32_t count, int32_t entry_count,
    int64_t config, int64_t entries, int64_t primary_offset, int64_t promote, int64_t dispose_descriptor);
void kotlin_winrt_capture_type_release(int64_t address);
void kotlin_winrt_capture_dispose_retired_type(int64_t address);
int64_t kotlin_winrt_capture_try_release_native(int64_t address);
int64_t kotlin_winrt_capture_create(int64_t type_address, int64_t bits);
int64_t kotlin_winrt_capture_slot_create(void);
void kotlin_winrt_capture_slot_dispose(int64_t slot_address);
int64_t kotlin_winrt_capture_acquire_slot(int64_t slot_address, int64_t type_address, int64_t bits);
int64_t kotlin_winrt_capture_try_release_slot(int64_t address, int64_t slot_address);
void kotlin_winrt_capture_destroy(int64_t base_address);
int64_t kotlin_winrt_capture_base(int64_t address);
int64_t kotlin_winrt_capture_descriptor(int64_t address);
void kotlin_winrt_capture_publish(int64_t address, int64_t binding);

/* A static managed CCW initially needs one target handle, not a full host. */
/* Native-storage-only leaf: 0 foreign, 1 scalar capture, 2 managed owner, 3 full host.
 * It never calls COM/Kotlin, allocates, changes roots, or reads private slots. */
int32_t kotlin_winrt_native_owner_kind(int64_t address);
int64_t kotlin_winrt_full_ccw_iunknown_entries(int64_t query, int64_t add, int64_t release);
int64_t kotlin_winrt_full_ccw_delegate_value_entry(int64_t fallback);
int64_t kotlin_winrt_full_ccw_base_trust_entry(void);
int64_t kotlin_winrt_full_ccw_pointer_entry(int32_t index, int32_t arity, int64_t dispatch);
/* Config pairs are [vtable, slot count]. Every listed interface is available
 * before adoption; a method that needs a host obtains one on dispatch. */
int64_t kotlin_winrt_managed_owner_type_create(int64_t descriptor, int32_t count, int32_t entry_count,
    int64_t config, int64_t entries, int64_t primary_offset, int64_t promote, int64_t dispose_descriptor,
    int32_t weak_source_index, int64_t weak_type, int64_t create_weak, int64_t retire_event);
int64_t kotlin_winrt_managed_owner_create(int64_t type_address, int64_t target_handle);
int64_t kotlin_winrt_managed_owner_create_with_reference(int64_t type_address, int64_t retained_target_handle);
int64_t kotlin_winrt_managed_owner_target(int64_t address);
void kotlin_winrt_release_weak_cache_owner(int64_t address);
int32_t kotlin_winrt_managed_owner_baseline_released(int64_t address);
int32_t kotlin_winrt_managed_owner_acquire(int64_t address);
void kotlin_winrt_managed_owner_release(int64_t address);
void kotlin_winrt_managed_owner_release_baseline(int64_t address);
void kotlin_winrt_managed_owner_destroy_storage(int64_t base_address);
void kotlin_winrt_managed_owner_publish(int64_t address, int64_t binding);
int32_t kotlin_winrt_managed_owner_promote(int64_t address);

#endif
