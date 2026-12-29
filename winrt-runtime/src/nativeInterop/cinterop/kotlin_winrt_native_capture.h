/* C++/WinRT implements_delegate owns its value capture with a native count.
 * Keep the existing Kotlin CCW ABI layout so a cold observer can adopt it.
 * No per-instance Kotlin reference exists before that observation. */
#include <stdlib.h>
#include <string.h>

struct kotlin_winrt_capture_instance;
typedef struct kotlin_winrt_capture_type {
    uint64_t references;
    int64_t descriptor;
    int32_t interface_count;
    int32_t entry_count;
    int64_t primary_offset;
    const uint64_t *entries;
    int32_t (*promote)(int64_t);
    int32_t (*create_weak)(int64_t, int64_t);
    void (*retire_event)(int64_t);
    const kotlin_winrt_weak_type *weak_type;
    void (*dispose_descriptor)(int64_t);
    uintptr_t query_fallback;
    uintptr_t add_fallback;
    uintptr_t release_fallback;
    uintptr_t *vtables;
    uint8_t *native_interfaces;
    int32_t native_count;
    int32_t weak_source_index;
    int64_t inspectable_offset;
    uintptr_t *native_records; /* prepared [word offset, vtable] pairs */
    size_t idle_capacity;
} kotlin_winrt_capture_type;

typedef struct kotlin_winrt_capture_instance {
    kotlin_winrt_capture_type *type;
    uintptr_t records[];
} kotlin_winrt_capture_instance;

/* Owned by one Kotlin thread's cleaner. Only that thread mutates the slot;
 * the cleaner runs after its owner is unreachable, never from an OS TLS hook.
 * An idle block keeps its type owner, preventing pointer reuse across epochs. */
typedef struct {
    kotlin_winrt_capture_instance *idle;
} kotlin_winrt_capture_slot;

static size_t capture_instance_bytes(int32_t interface_count) {
    return sizeof(kotlin_winrt_capture_instance) +
        ((size_t)interface_count * 4 + 6) * sizeof(uintptr_t);
}

/* Idle ordinary CCWs own no target, weak observer or type reference. Reserve
 * their pointer slots in the prepared type, within the existing 4 KiB bound.
 * Scalar captures have a separate owner and reserve no slots here. */
static size_t managed_idle_capacity(int32_t count) {
    size_t block_bytes = capture_instance_bytes(count) + sizeof(uint64_t);
    size_t capacity = 4096 / (block_bytes + sizeof(void *));
    return capacity < 8 ? capacity : 8;
}

static kotlin_winrt_capture_instance **managed_idle_slots(kotlin_winrt_capture_type *type) {
    return (kotlin_winrt_capture_instance **)(type + 1);
}

static kotlin_winrt_capture_instance *capture_instance(const uintptr_t *self) {
    const uintptr_t *table = (const uintptr_t *)self[3];
    return (kotlin_winrt_capture_instance *)(table[3] - sizeof(void *));
}

static uint32_t capture_add_ref(uintptr_t *self);
static uint32_t capture_release(uintptr_t *self);
static int32_t capture_query_interface(uintptr_t *self, const uint64_t *iid, void **out);

int64_t kotlin_winrt_capture_entry(int32_t index) {
    if (index == 0) return (int64_t)(uintptr_t)&capture_query_interface;
    if (index == 1) return (int64_t)(uintptr_t)&capture_add_ref;
    if (index == 2) return (int64_t)(uintptr_t)&capture_release;
    return 0;
}

int32_t kotlin_winrt_capture_is_instance(int64_t address) {
    if (!address) return 0;
    const uintptr_t *vtable = *(const uintptr_t **)(uintptr_t)address;
    return vtable && vtable[0] == (uintptr_t)&capture_query_interface &&
        vtable[1] == (uintptr_t)&capture_add_ref && vtable[2] == (uintptr_t)&capture_release;
}

/* Managed CCWs publish every interface. Only scalar captures supply a third
 * config word marking the subset callable before a host adopts them. */
static int64_t capture_type_create(int64_t descriptor, int32_t count, int32_t entry_count,
        int64_t config_address, int64_t entries_address, int64_t primary_offset,
        int64_t promote, int64_t dispose_descriptor,
        uintptr_t query_entry, uintptr_t add_entry, uintptr_t release_entry, bool complete_layout) {
    const uintptr_t *config = (const uintptr_t *)(uintptr_t)config_address;
    const size_t stride = complete_layout ? 2 : 3;
    size_t slots = 0;
    int32_t native_count = 0;
    for (int32_t i = 0; i < count; ++i) {
        slots += config[i * stride + 1];
        if (!complete_layout && config[i * stride + 2]) ++native_count;
    }
    size_t idle_capacity = complete_layout ? managed_idle_capacity(count) : 0;
    size_t bytes = sizeof(kotlin_winrt_capture_type) + (idle_capacity + count + slots) * sizeof(uintptr_t);
    if (!complete_layout) bytes += (size_t)native_count * 2 * sizeof(uintptr_t) + (size_t)count;
    kotlin_winrt_capture_type *type = (kotlin_winrt_capture_type *)malloc(bytes);
    if (!type) return 0;
    type->references = 1; /* managed template owner */
    type->descriptor = descriptor;
    type->interface_count = count;
    type->entry_count = entry_count;
    type->primary_offset = primary_offset;
    type->entries = (const uint64_t *)(uintptr_t)entries_address;
    type->promote = (int32_t (*)(int64_t))(uintptr_t)promote;
    type->create_weak = NULL;
    type->weak_type = NULL;
    type->dispose_descriptor = (void (*)(int64_t))(uintptr_t)dispose_descriptor;
    const uintptr_t *first = (const uintptr_t *)config[0];
    type->query_fallback = first[0];
    type->add_fallback = first[1];
    type->release_fallback = first[2];
    type->idle_capacity = idle_capacity;
    memset(managed_idle_slots(type), 0, idle_capacity * sizeof(void *));
    type->vtables = (uintptr_t *)(type + 1) + idle_capacity;
    uintptr_t *cursor = type->vtables + count;
    type->native_count = native_count;
    type->native_records = complete_layout ? NULL : cursor + slots;
    type->native_interfaces = complete_layout ? NULL : (uint8_t *)(type->native_records + (size_t)native_count * 2);
    uintptr_t *native_record = type->native_records;
    for (int32_t i = 0; i < count; ++i) {
        size_t length = config[i * stride + 1];
        memcpy(cursor, (const void *)config[i * stride], length * sizeof(uintptr_t));
        cursor[0] = query_entry;
        cursor[1] = add_entry;
        cursor[2] = release_entry;
        type->vtables[i] = (uintptr_t)cursor;
        if (!complete_layout) {
            type->native_interfaces[i] = (uint8_t)config[i * stride + 2];
            if (type->native_interfaces[i]) {
                native_record[0] = (uintptr_t)i * 4;
                native_record[1] = (uintptr_t)cursor;
                native_record += 2;
            }
        }
        cursor += length;
    }
    return (int64_t)(uintptr_t)type;
}

int64_t kotlin_winrt_capture_type_create(int64_t descriptor, int32_t count, int32_t entry_count,
        int64_t config_address, int64_t entries_address, int64_t primary_offset,
        int64_t promote, int64_t dispose_descriptor) {
    return capture_type_create(descriptor, count, entry_count, config_address, entries_address,
        primary_offset, promote, dispose_descriptor, (uintptr_t)&capture_query_interface,
        (uintptr_t)&capture_add_ref, (uintptr_t)&capture_release, false);
}

void kotlin_winrt_capture_dispose_retired_type(int64_t address) {
    kotlin_winrt_capture_type *type = (kotlin_winrt_capture_type *)(uintptr_t)address;
    for (size_t i = 0; i < type->idle_capacity; ++i) free(managed_idle_slots(type)[i]);
    type->dispose_descriptor(type->descriptor);
    free(type);
}

void kotlin_winrt_capture_type_release(int64_t address) {
    kotlin_winrt_capture_type *type = (kotlin_winrt_capture_type *)(uintptr_t)address;
    if (__atomic_sub_fetch(&type->references, 1, __ATOMIC_ACQ_REL) == 0)
        kotlin_winrt_capture_dispose_retired_type(address);
}

static inline void capture_initialize_record(uintptr_t *record, uintptr_t vtable, uintptr_t *counter) {
    record[0] = vtable;
    record[1] = 0;
    record[2] = (uintptr_t)counter;
    record[3] = (uintptr_t)(counter + 2);
}

/* The caller may release its last COM reference on any Windows fiber. Recycle
 * only raw storage in a fiber that already allocates WinRT ownership records.
 * Each checkout initializes the current type, vtables, counter and payload.
 * No descriptor or target must survive until the fiber's native destructor. */
typedef struct kotlin_winrt_capture_free_blocks {
    size_t block_bytes;
    size_t count;
    void *idle[8];
} kotlin_winrt_capture_free_blocks;

static __attribute__((noinline)) void capture_free_external_blocks(kotlin_winrt_capture_free_blocks *blocks) {
    for (size_t i = 0; i < blocks->count; ++i) free(blocks->idle[i]);
    free(blocks);
}

static inline kotlin_winrt_action_reservation *capture_current_reservation(void) {
    DWORD key = __atomic_load_n(&kotlin_winrt_action_reservation_key, __ATOMIC_ACQUIRE);
    return key == FLS_OUT_OF_INDEXES ? NULL : FlsGetValue(key);
}

static void *capture_take_external_storage(size_t bytes) {
    kotlin_winrt_action_reservation *reservation = capture_current_reservation();
    if (reservation && bytes <= 4096 - sizeof(kotlin_winrt_capture_free_blocks)) {
        kotlin_winrt_capture_free_blocks *blocks = reservation->capture_blocks;
        if (!blocks) {
            blocks = calloc(1, sizeof(*blocks));
            reservation->capture_blocks = blocks;
        }
        if (blocks && blocks->count && blocks->block_bytes == bytes) return blocks->idle[--blocks->count];
    }
    return malloc(bytes);
}

/* Real ABI Release may run on a thread that never entered Kotlin. An absent
 * reservation falls directly back to free, without creating fiber state. */
static __attribute__((noinline)) void capture_retire_external_storage(kotlin_winrt_capture_instance *instance) {
    kotlin_winrt_action_reservation *reservation = capture_current_reservation();
    kotlin_winrt_capture_free_blocks *blocks = reservation ? reservation->capture_blocks : NULL;
    size_t bytes = capture_instance_bytes(instance->type->interface_count);
    if (blocks && blocks->count < 8 && (blocks->count == 0 || blocks->block_bytes == bytes) &&
            (blocks->count + 1) * bytes <= 4096 - sizeof(*blocks)) {
        instance->records[(size_t)instance->type->interface_count * 4 + 1] = 0;
        instance->type = NULL;
        blocks->block_bytes = bytes;
        blocks->idle[blocks->count++] = instance;
    } else {
        free(instance);
    }
}

static int64_t capture_create_instance(int64_t type_address, int64_t bits,
        kotlin_winrt_capture_instance *instance, uint64_t initial_count) {
    kotlin_winrt_capture_type *type = (kotlin_winrt_capture_type *)(uintptr_t)type_address;
    size_t record_words = (size_t)type->interface_count * 4;
    if (!instance) return 0;
    __atomic_add_fetch(&type->references, 1, __ATOMIC_RELAXED);
    instance->type = type;
    uintptr_t *base = instance->records;
    uintptr_t *counter = base + record_words;
    uintptr_t *table = counter + 2;
    counter[0] = initial_count;
    counter[1] = (uintptr_t)bits;
    table[0] = (uint32_t)type->entry_count | UINT64_C(0x100000000);
    table[1] = 0;
    table[2] = (uintptr_t)type->entries;
    table[3] = (uintptr_t)base;
    if (!type->native_records) {
        for (int32_t i = 0; i < type->interface_count; ++i)
            capture_initialize_record(base + (size_t)i * 4, type->vtables[i], counter);
    } else {
        base[1] = 0; /* commit marker if a scalar capture's primary is not at base */
        for (int32_t i = 0; i < type->native_count; ++i) {
            const uintptr_t *prepared = type->native_records + i * 2;
            capture_initialize_record(base + prepared[0], prepared[1], counter);
        }
    }
    return (int64_t)(uintptr_t)base + type->primary_offset;
}

__attribute__((used))
int64_t kotlin_winrt_capture_create(int64_t type_address, int64_t bits) {
    /* Hidden baseline + transferred native owner. */
    kotlin_winrt_capture_type *type = (kotlin_winrt_capture_type *)(uintptr_t)type_address;
    return capture_create_instance(type_address, bits, capture_take_external_storage(capture_instance_bytes(type->interface_count)), 2);
}

int64_t kotlin_winrt_capture_slot_create(void) {
    kotlin_winrt_capture_slot *slot = (kotlin_winrt_capture_slot *)malloc(sizeof(*slot));
    if (!slot) return 0;
    slot->idle = NULL;
    return (int64_t)(uintptr_t)slot;
}

/* This ordinary foreign boundary may call Kotlin to dispose a retired type. */
void kotlin_winrt_capture_slot_dispose(int64_t slot_address) {
    kotlin_winrt_capture_slot *slot = (kotlin_winrt_capture_slot *)(uintptr_t)slot_address;
    kotlin_winrt_capture_instance *idle = slot->idle;
    free(slot);
    if (idle) {
        kotlin_winrt_capture_type *type = idle->type;
        free(idle);
        kotlin_winrt_capture_type_release((int64_t)(uintptr_t)type);
    }
}

__attribute__((used))
int64_t kotlin_winrt_capture_acquire_slot(int64_t slot_address, int64_t type_address, int64_t bits) {
    kotlin_winrt_capture_slot *slot = (kotlin_winrt_capture_slot *)(uintptr_t)slot_address;
    kotlin_winrt_capture_type *type = (kotlin_winrt_capture_type *)(uintptr_t)type_address;
    kotlin_winrt_capture_instance *idle = slot->idle;
    if (!idle || idle->type != type) {
        /* A miss leaves the old slot intact, including on allocation failure. */
        return kotlin_winrt_capture_create(type_address, bits);
    }
    slot->idle = NULL;
    uintptr_t *counter = idle->records + (size_t)type->interface_count * 4;
    /* Only raw final Release can park a block. Its immutable records and zero
     * publication marker remain valid; no managed state or other owner exists. */
    counter[0] = 2;
    counter[1] = (uintptr_t)bits;
    return (int64_t)(uintptr_t)idle->records + type->primary_offset;
}

/* Called only by final native Release or the committed adopted allocation. */
void kotlin_winrt_capture_destroy(int64_t base_address) {
    kotlin_winrt_capture_instance *instance =
        (kotlin_winrt_capture_instance *)((uintptr_t)base_address - sizeof(void *));
    kotlin_winrt_capture_type *type = instance->type;
    free(instance);
    kotlin_winrt_capture_type_release((int64_t)(uintptr_t)type);
}

int64_t kotlin_winrt_capture_base(int64_t address) {
    return (int64_t)(uintptr_t)capture_instance((uintptr_t *)(uintptr_t)address)->records;
}

int64_t kotlin_winrt_capture_descriptor(int64_t address) {
    return capture_instance((uintptr_t *)(uintptr_t)address)->type->descriptor;
}

int64_t kotlin_winrt_capture_binding(int64_t address) {
    kotlin_winrt_capture_instance *instance = capture_instance((uintptr_t *)(uintptr_t)address);
    return (int64_t)__atomic_load_n(&instance->records[1], __ATOMIC_ACQUIRE);
}

void kotlin_winrt_capture_publish(int64_t address, int64_t binding) {
    kotlin_winrt_capture_instance *instance = capture_instance((uintptr_t *)(uintptr_t)address);
    kotlin_winrt_capture_type *type = instance->type;
    uintptr_t *base = instance->records;
    uintptr_t *counter = base + (size_t)type->interface_count * 4;
    uintptr_t *table = counter + 2;
    /* The promoter holds a native owner and the descriptor lock. Never rewrite
     * a record already exposed to native callers. Initialize every cold record
     * before ANY binding becomes visible to another thread. */
    if (type->native_interfaces) {
        for (int32_t i = 0; i < type->interface_count; ++i) {
            if (type->native_interfaces[i]) continue;
            uintptr_t *record = base + i * 4;
            record[0] = type->vtables[i];
            record[2] = (uintptr_t)counter;
            record[3] = (uintptr_t)table;
        }
    }
    /* The first record is the serialized promoter's commit marker, last. */
    for (int32_t i = type->interface_count - 1; i >= 0; --i)
        __atomic_store_n(&instance->records[i * 4 + 1], (uintptr_t)binding, __ATOMIC_RELEASE);
}

static uint32_t capture_add_ref(uintptr_t *self) {
    uint64_t *counter = (uint64_t *)self[2];
    uint64_t current = __atomic_load_n(counter, __ATOMIC_RELAXED);
    for (;;) {
        if (current < 2 || current >= INT32_MAX)
            return ((uint32_t (*)(uintptr_t *))capture_instance(self)->type->add_fallback)(self);
        if (__atomic_compare_exchange_n(counter, &current, current + 1, 0,
                __ATOMIC_RELAXED, __ATOMIC_RELAXED)) return (uint32_t)current;
    }
}

/* Odd: consumed owner, visible count in upper bits. Zero: unchanged owner.
 * Nonzero aligned pointer: retired type, with descriptor disposal deferred.
 * Both ABI Release and compiler-local release use this one count program. */
static inline int64_t capture_release_native(uintptr_t *self, kotlin_winrt_capture_slot *slot) {
    uint64_t *counter = (uint64_t *)self[2];
    uint64_t current = __atomic_load_n(counter, __ATOMIC_RELAXED);
    for (;;) {
        if (current >= 3 && current <= INT32_MAX) {
            if (__atomic_compare_exchange_n(counter, &current, current - 1, 0,
                    __ATOMIC_RELEASE, __ATOMIC_RELAXED)) return (int64_t)(((current - 2) << 1) | 1);
            continue;
        }
        if (current != 2) return 0;
        kotlin_winrt_capture_instance *instance = capture_instance(self);
        if (__atomic_load_n(&instance->records[1], __ATOMIC_ACQUIRE) != 0) return 0;
        if (!__atomic_compare_exchange_n(counter, &current, 0, 0,
                __ATOMIC_ACQ_REL, __ATOMIC_RELAXED)) continue;
        if (slot && capture_instance_bytes(instance->type->interface_count) <= 4096) {
            kotlin_winrt_capture_instance *previous = slot->idle;
            slot->idle = instance;
            /* No type decrement for the parked block: its owner now belongs
             * to the slot. Replacing at most one block yields at most one
             * retired type to dispose outside the callback-free leaf. */
            if (!previous) return 1;
            instance = previous;
        }
        kotlin_winrt_capture_type *type = instance->type;
        if (slot) free(instance);
        else capture_retire_external_storage(instance);
        if (__atomic_sub_fetch(&type->references, 1, __ATOMIC_ACQ_REL) == 0)
            return (int64_t)(uintptr_t)type;
        return 1;
    }
}

static uint32_t capture_release(uintptr_t *self) {
    int64_t outcome = capture_release_native(self, NULL);
    if (outcome & 1) return (uint32_t)((uint64_t)outcome >> 1);
    if (outcome) {
        kotlin_winrt_capture_dispose_retired_type(outcome);
        return 0;
    }
    /* The native program left this owner unchanged. Only this GC-safe ABI
     * entry may call Kotlin; it may free self and type, so do not reread them. */
    return ((uint32_t (*)(uintptr_t *))capture_instance(self)->type->release_fallback)(self);
}

static int32_t capture_query_interface(uintptr_t *self, const uint64_t *iid, void **out) {
    if (!out) return (int32_t)UINT32_C(0x80004003);
    *out = NULL;
    if (!self || !iid) return (int32_t)UINT32_C(0x80004003);
    kotlin_winrt_capture_instance *instance = capture_instance(self);
    kotlin_winrt_capture_type *type = instance->type;
    if (__atomic_load_n(&instance->records[1], __ATOMIC_ACQUIRE) != 0)
        return ((int32_t (*)(uintptr_t *, const uint64_t *, void **))type->query_fallback)(self, iid, out);
    for (int32_t i = 0; i < type->entry_count; ++i) {
        const uint64_t *entry = type->entries + i * 3;
        if (entry[0] != iid[0] || entry[1] != iid[1]) continue;
        uintptr_t *target = (uintptr_t *)((uintptr_t)instance->records + entry[2]);
        if (!type->native_interfaces[entry[2] / (4 * sizeof(uintptr_t))] &&
                __atomic_load_n(&instance->records[1], __ATOMIC_ACQUIRE) == 0) {
            int32_t hr = type->promote((int64_t)(uintptr_t)self);
            if (hr < 0) return hr;
            return ((int32_t (*)(uintptr_t *, const uint64_t *, void **))type->query_fallback)(self, iid, out);
        }
        if (!capture_add_ref(target)) return (int32_t)UINT32_C(0x80004003);
        *out = target;
        return 0;
    }
    return (int32_t)UINT32_C(0x80004002);
}

/* Generated local ownership can finish callback-free work while Runnable.
 * 0: unchanged owner, use ordinary Release; 1: consumed; otherwise: a retired
 * type whose StableRef MUST be disposed later through the ordinary C boundary.
 * No path here calls Kotlin, waits for a managed transition, or reads a block
 * after transferring its last ownership. Type metadata is pointer-aligned. */
__attribute__((used))
int64_t kotlin_winrt_capture_try_release_native(int64_t address) {
    if (!kotlin_winrt_capture_is_instance(address)) return 0;
    int64_t outcome = capture_release_native((uintptr_t *)(uintptr_t)address, NULL);
    return (outcome & 1) ? 1 : outcome;
}

__attribute__((used))
int64_t kotlin_winrt_capture_try_release_slot(int64_t address, int64_t slot_address) {
    if (!kotlin_winrt_capture_is_instance(address)) return 0;
    int64_t outcome = capture_release_native((uintptr_t *)(uintptr_t)address,
        (kotlin_winrt_capture_slot *)(uintptr_t)slot_address);
    return (outcome & 1) ? 1 : outcome;
}

/* C++/WinRT root_implements keeps the count inline and creates its weak control
 * state on demand. A GC-managed target additionally needs one ExternalRCRef:
 * weak at baseline-only count 1, retained once while any native owner exists.
 * Operations that change managed roots or call a host use ordinary cinterop.
 * Allocation and already-rooted local count updates touch only native storage.
 * Retaining a zero-count handle requires a separately proven live target. The
 * managed cache caller supplies that root; an ABI caller owns a COM reference.
 * A distinct IUnknown prefix keeps scalar capture dispatch unchanged. */
extern void Kotlin_native_internal_ref_retainExternalRCRef(void *);
extern void Kotlin_native_internal_ref_releaseExternalRCRef(void *);
extern void Kotlin_native_internal_ref_disposeExternalRCRef(void *);

static uint32_t managed_owner_add_ref(uintptr_t *self);
static uint32_t managed_owner_release(uintptr_t *self);
static int32_t managed_owner_query_interface(uintptr_t *self, const uint64_t *iid, void **out);
static int32_t __stdcall managed_owner_get_weak(uintptr_t *self, kotlin_winrt_weak_object **out);

/* The Win64 GUID words of IInspectable, as passed to QueryInterface and Resolve. */
static const uint64_t managed_inspectable_iid[2] = {UINT64_C(0x4c6ab12daf86e2e0), UINT64_C(0x901e1065aad75a9c)};

static int64_t managed_owner_table_offset(const kotlin_winrt_capture_type *type, const uint64_t words[2]) {
    for (int32_t i = 0; i < type->entry_count; ++i) {
        const uint64_t *entry = type->entries + i * 3;
        if (entry[0] == words[0] && entry[1] == words[1]) return (int64_t)entry[2];
    }
    return -1;
}

int32_t kotlin_winrt_managed_owner_is_instance(int64_t address) {
    if (!address) return 0;
    const uintptr_t *vtable = *(const uintptr_t **)(uintptr_t)address;
    return vtable && vtable[0] == (uintptr_t)&managed_owner_query_interface &&
        vtable[1] == (uintptr_t)&managed_owner_add_ref && vtable[2] == (uintptr_t)&managed_owner_release;
}

/* Classify once before reading a private record. Ordinary foreign objects pay
 * only native pointer comparisons, not one thread-state transition per layout.
 * All three IUnknown entries must match; a shared QI entry alone is not proof.
 * This leaf must never call COM/Kotlin, allocate, or manipulate managed roots. */
int32_t kotlin_winrt_native_owner_kind(int64_t address) {
    if (kotlin_winrt_capture_is_instance(address)) return 1;
    if (kotlin_winrt_managed_owner_is_instance(address)) return 2;
    const uintptr_t *vtable = address ? *(const uintptr_t **)(uintptr_t)address : NULL;
    if (vtable && vtable[0] == full_ccw_prefix[0] && vtable[1] == full_ccw_prefix[1] &&
            vtable[2] == full_ccw_prefix[2]) return 3;
    return 0;
}

int64_t kotlin_winrt_managed_owner_type_create(int64_t descriptor, int32_t count, int32_t entry_count,
        int64_t config_address, int64_t entries_address, int64_t primary_offset,
        int64_t promote, int64_t dispose_descriptor, int32_t weak_source_index, int64_t weak_type, int64_t create_weak,
        int64_t retire_event) {
    int64_t address = capture_type_create(descriptor, count, entry_count, config_address, entries_address,
        primary_offset, promote, dispose_descriptor, (uintptr_t)&managed_owner_query_interface,
        (uintptr_t)&managed_owner_add_ref, (uintptr_t)&managed_owner_release, true);
    if (address) {
        kotlin_winrt_capture_type *type = (kotlin_winrt_capture_type *)(uintptr_t)address;
        type->inspectable_offset = managed_owner_table_offset(type, managed_inspectable_iid);
        type->weak_source_index = weak_source_index;
        type->retire_event = (void (*)(int64_t))(uintptr_t)retire_event;
        if (weak_source_index >= 0) {
            type->weak_type = (const kotlin_winrt_weak_type *)(uintptr_t)weak_type;
            type->create_weak = (int32_t (*)(int64_t, int64_t))(uintptr_t)create_weak;
            ((uintptr_t *)type->vtables[weak_source_index])[3] = (uintptr_t)&managed_owner_get_weak;
        }
    }
    return address;
}

/* Low bits of the aligned weak-record pointer. A transferred event has no
 * managed baseline or cached weak record. Its last COM owner retires the state. */
#define MANAGED_OWNER_RETIRED UINT64_C(1)
#define MANAGED_OWNER_REGISTERED UINT64_C(2)
#define MANAGED_OWNER_EVENT UINT64_C(4)
#define MANAGED_OWNER_BORROW_READY (UINT64_C(1) << 62)
#define MANAGED_OWNER_COUNT_MASK UINT64_C(0x7fffffff)
#define MANAGED_OWNER_BORROW_CAPABLE UINT64_C(8)
#define MANAGED_OWNER_FLAGS (MANAGED_OWNER_BORROW_CAPABLE | MANAGED_OWNER_RETIRED | MANAGED_OWNER_REGISTERED | MANAGED_OWNER_EVENT)

typedef struct {
    kotlin_winrt_weak_object weak;
    SRWLOCK gate;
    /* The ready IInspectable ABI pointer, or a tagged source for unknown-only
     * layouts. Zero disconnects both representations under the same gate. */
    uintptr_t source_interface;
} compact_source_weak_reference;

static uint64_t *managed_owner_state(uintptr_t *self) {
    return (uint64_t *)self[3] + 4;
}

/* All readers leave the gate before calling COM or Kotlin. Disconnect while
 * the source still owns this observer and before its records can be retired. */
static void disconnect_compact_weak_source(uint64_t state) {
    if (!(state & MANAGED_OWNER_REGISTERED) || !(state & ~MANAGED_OWNER_FLAGS)) return;
    compact_source_weak_reference *record = (compact_source_weak_reference *)(uintptr_t)(state & ~MANAGED_OWNER_FLAGS);
    AcquireSRWLockExclusive(&record->gate);
    record->source_interface = 0;
    ReleaseSRWLockExclusive(&record->gate);
}

__attribute__((used))
int64_t kotlin_winrt_allocate_managed_owner(int64_t type_address, int64_t target_handle, uint64_t count, int32_t registered) {
    kotlin_winrt_capture_type *type = (kotlin_winrt_capture_type *)(uintptr_t)type_address;
    uint64_t state = (count & MANAGED_OWNER_BORROW_READY) ? MANAGED_OWNER_BORROW_CAPABLE : 0;
    if (registered) state |= MANAGED_OWNER_REGISTERED;
    kotlin_winrt_capture_instance **slots = managed_idle_slots(type);
    for (size_t i = 0; i < type->idle_capacity; ++i) {
        if (!__atomic_load_n(&slots[i], __ATOMIC_RELAXED)) continue;
        kotlin_winrt_capture_instance *idle = __atomic_exchange_n(&slots[i], NULL, __ATOMIC_ACQUIRE);
        if (!idle) continue;
        __atomic_add_fetch(&type->references, 1, __ATOMIC_RELAXED);
        uintptr_t *counter = idle->records + (size_t)type->interface_count * 4;
        counter[0] = count;
        counter[1] = (uintptr_t)target_handle;
        counter[6] = state;
        return (int64_t)(uintptr_t)idle->records + type->primary_offset;
    }
    int64_t address = capture_create_instance(type_address, target_handle,
        malloc(capture_instance_bytes(type->interface_count) + sizeof(uint64_t)), count);
    if (address) *managed_owner_state((uintptr_t *)(uintptr_t)address) = state;
    return address; /* Consumes the target handle only on success. */
}

/* The typed owner takes the first and only native reference. Before
 * publication there is no baseline, weak observer or competing owner. */
__attribute__((used))
int64_t kotlin_winrt_allocate_transferred_managed_owner(int64_t type_address, int64_t retained_target_handle, int32_t event) {
    int64_t address = kotlin_winrt_allocate_managed_owner(type_address, retained_target_handle, 2, 0);
    if (address) *managed_owner_state((uintptr_t *)(uintptr_t)address) =
        MANAGED_OWNER_RETIRED | (event ? MANAGED_OWNER_EVENT : 0);
    return address;
}

int64_t kotlin_winrt_managed_owner_create(int64_t type_address, int64_t target_handle) {
    return kotlin_winrt_allocate_managed_owner(type_address, target_handle, 1, 0);
}

int64_t kotlin_winrt_managed_owner_create_with_reference(int64_t type_address, int64_t retained_target_handle) {
    /* The first typed wrapper already owns one reference in addition to the baseline. */
    return kotlin_winrt_allocate_managed_owner(type_address, retained_target_handle, 2, 0);
}

int64_t kotlin_winrt_managed_owner_target(int64_t address) {
    const uintptr_t *self = (const uintptr_t *)(uintptr_t)address;
    return (int64_t)((const uintptr_t *)self[2])[1];
}

int64_t kotlin_winrt_try_managed_owner_target(int64_t address) {
    if (!kotlin_winrt_managed_owner_is_instance(address)) return 0;
    return kotlin_winrt_managed_owner_target(address);
}

int32_t kotlin_winrt_managed_owner_is_event(int64_t address) {
    return (__atomic_load_n(managed_owner_state((uintptr_t *)(uintptr_t)address), __ATOMIC_RELAXED) & MANAGED_OWNER_EVENT) != 0;
}

/* Native-storage-only leaf: true when address is an unpromoted, non-event compact managed owner. */
__attribute__((used)) int32_t kotlin_winrt_is_unwrappable_managed_owner(int64_t address) {
    return kotlin_winrt_managed_owner_is_instance(address) &&
        !kotlin_winrt_capture_binding(address) &&
        !kotlin_winrt_managed_owner_is_event(address);
}

int32_t kotlin_winrt_managed_owner_baseline_released(int64_t address) {
    /* Called while holding the descriptor lock and a temporary native owner. */
    return (int32_t)(__atomic_load_n(managed_owner_state((uintptr_t *)(uintptr_t)address), __ATOMIC_RELAXED) & MANAGED_OWNER_RETIRED);
}

static int32_t __stdcall managed_owner_get_weak(uintptr_t *self, kotlin_winrt_weak_object **out) {
    if (!out) return (int32_t)UINT32_C(0x80004003);
    *out = NULL;
    if (!self) return (int32_t)UINT32_C(0x80004003);
    uint64_t *slot = managed_owner_state(self);
    uint64_t state = __atomic_load_n(slot, __ATOMIC_ACQUIRE);
    int64_t cached = (int64_t)(state & ~MANAGED_OWNER_FLAGS);
    if (cached && kotlin_winrt_try_acquire_idle_weak_object(cached)) {
        *out = (kotlin_winrt_weak_object *)(uintptr_t)cached;
        return 0;
    }
    kotlin_winrt_capture_type *type = capture_instance(self)->type;
    if (!cached && !(state & MANAGED_OWNER_RETIRED)) {
        /* The cache keeps the initial weak object alive as long as the source
         * can lend its target handle. Only a successful installation transfers
         * disposal of the existing handle to the weak object. */
        void *target = (void *)(uintptr_t)kotlin_winrt_managed_owner_target((int64_t)(uintptr_t)self);
        bool registered = (state & MANAGED_OWNER_REGISTERED) != 0;
        kotlin_winrt_weak_object *first = weak_object_create(registered ? &compact_weak_type : type->weak_type,
            target, KOTLIN_WINRT_WEAK_CACHE_OWNER + 1,
            registered ? sizeof(compact_source_weak_reference) : sizeof(kotlin_winrt_weak_object));
        if (first) {
            if (registered) {
                compact_source_weak_reference *record = (compact_source_weak_reference *)first;
                InitializeSRWLock(&record->gate);
                record->source_interface = type->inspectable_offset >= 0
                    ? (uintptr_t)capture_instance(self)->records + type->inspectable_offset
                    : (uintptr_t)self | 1;
            }
            uint64_t published = (uint64_t)(uintptr_t)first | state;
            if (((uintptr_t)first & MANAGED_OWNER_FLAGS) == 0 &&
                __atomic_compare_exchange_n(slot, &state, published, false,
                    __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE)) {
                *out = first;
                return 0;
            }
            free(first);
        }
    }
    return type->create_weak((int64_t)(uintptr_t)self, (int64_t)(uintptr_t)out);
}

static void managed_owner_destroy_storage(int64_t base_address, bool unadopted) {
    uintptr_t *base = (uintptr_t *)(uintptr_t)base_address;
    kotlin_winrt_capture_instance *instance = (kotlin_winrt_capture_instance *)(base - 1);
    /* An adopted host may already have invalidated its interface records. */
    uintptr_t *counter = base + (size_t)instance->type->interface_count * 4;
    uint64_t state = __atomic_load_n(counter + 6, __ATOMIC_RELAXED);
    int64_t weak = (int64_t)(state & ~MANAGED_OWNER_FLAGS);
    if (weak) {
        if (!(state & MANAGED_OWNER_RETIRED)) disconnect_compact_weak_source(state);
        kotlin_winrt_release_weak_cache_owner(weak);
    }
    else Kotlin_native_internal_ref_disposeExternalRCRef((void *)counter[1]);
    /* Only unadopted records retain their immutable interface layout. Clear
     * every former owner word before publishing the storage to another thread. */
    kotlin_winrt_capture_type *type = instance->type;
    if (unadopted) {
        kotlin_winrt_capture_instance **slots = managed_idle_slots(type);
        for (size_t i = 0; i < type->idle_capacity; ++i) {
            if (__atomic_load_n(&slots[i], __ATOMIC_RELAXED)) continue;
            kotlin_winrt_capture_instance *empty = NULL;
            counter[0] = counter[1] = counter[6] = 0;
            if (__atomic_compare_exchange_n(&slots[i], &empty, instance, false,
                    __ATOMIC_RELEASE, __ATOMIC_RELAXED)) {
                kotlin_winrt_capture_type_release((int64_t)(uintptr_t)type);
                return;
            }
        }
    }
    kotlin_winrt_capture_destroy(base_address);
}

void kotlin_winrt_managed_owner_destroy_storage(int64_t base_address) {
    managed_owner_destroy_storage(base_address, false);
}

static void managed_owner_destroy(uintptr_t *self) {
    kotlin_winrt_capture_instance *instance = capture_instance(self);
    managed_owner_destroy_storage((int64_t)(uintptr_t)instance->records, true);
}

static inline bool managed_owner_has_native_root(uint64_t count) {
    return count >= 2 && count < INT32_MAX;
}

static inline bool managed_owner_increment_native_root(uint64_t *counter, uint64_t count) {
    return __atomic_compare_exchange_n(counter, &count, count + 1, false,
        __ATOMIC_RELAXED, __ATOMIC_RELAXED);
}

/* ExternalRCRefImpl::retainRef allows zero-to-one while the Kotlin object is
 * separately rooted. The caller holds that root until publication. Serialize
 * the update with native Release and leave a newly adopted host in charge. */
static inline bool managed_owner_pin_baseline(kotlin_winrt_capture_instance *instance,
        uint64_t *counter, uint64_t current, uint64_t increment) {
    if (!__atomic_compare_exchange_n(counter, &current, UINT64_MAX, false,
            __ATOMIC_ACQ_REL, __ATOMIC_RELAXED)) return false;
    if (__atomic_load_n(&instance->records[1], __ATOMIC_ACQUIRE)) {
        __atomic_store_n(counter, current, __ATOMIC_RELEASE);
        return false;
    }
    Kotlin_native_internal_ref_retainExternalRCRef((void *)counter[1]);
    __atomic_store_n(counter, (current & MANAGED_OWNER_COUNT_MASK) + increment, __ATOMIC_RELEASE);
    return true;
}

static inline bool managed_owner_can_increment(uint64_t current) {
    return (int32_t)current >= 1 && (int64_t)current >= 2 && (int32_t)current < INT32_MAX;
}

static inline bool managed_owner_try_strong(kotlin_winrt_capture_instance *instance,
        uint64_t *counter, uint64_t current) {
    if (managed_owner_has_native_root(current)) return managed_owner_increment_native_root(counter, current);
    if (current != 1 && !managed_owner_can_increment(current)) return false;
    return managed_owner_pin_baseline(instance, counter, current, 1);
}

/* The descriptor lock keeps the baseline live. Attempt its acquisition once. */
__attribute__((used)) int32_t kotlin_winrt_try_retain_managed_owner(int64_t address) {
    uintptr_t *self = (uintptr_t *)(uintptr_t)address;
    kotlin_winrt_capture_instance *instance = capture_instance(self);
    if (__atomic_load_n(&instance->records[1], __ATOMIC_ACQUIRE)) return 0;
    uint64_t *counter = (uint64_t *)self[2];
    return managed_owner_try_strong(instance, counter, __atomic_load_n(counter, __ATOMIC_ACQUIRE));
}

static uint32_t managed_owner_acquire_strong(uintptr_t *self) {
    uint64_t *counter = (uint64_t *)self[2];
    kotlin_winrt_capture_instance *instance = capture_instance(self);
    for (;;) {
        uint64_t current = __atomic_load_n(counter, __ATOMIC_ACQUIRE);
        if (__atomic_load_n(&instance->records[1], __ATOMIC_ACQUIRE))
            return ((uint32_t (*)(uintptr_t *))instance->type->add_fallback)(self);
        if (current == UINT64_MAX) continue;
        if (current != 1 && !managed_owner_can_increment(current)) return 0;
        if (managed_owner_try_strong(instance, counter, current))
            return (uint32_t)(current & MANAGED_OWNER_COUNT_MASK);
    }
}

static inline bool managed_owner_try_add(uint64_t *counter, uint64_t current) {
    return managed_owner_can_increment(current) && managed_owner_increment_native_root(counter, current);
}

static uint32_t managed_owner_add_ref(uintptr_t *self) {
    uint64_t *counter = (uint64_t *)self[2];
    uint64_t current = __atomic_load_n(counter, __ATOMIC_ACQUIRE);
    if (managed_owner_try_add(counter, current)) return (uint32_t)(current & MANAGED_OWNER_COUNT_MASK);
    return managed_owner_acquire_strong(self);
}

int32_t kotlin_winrt_managed_owner_acquire(int64_t address) {
    return (int32_t)managed_owner_acquire_strong((uintptr_t *)(uintptr_t)address);
}

__attribute__((used)) int64_t kotlin_winrt_managed_owner_read_acquire(int64_t counter) {
    return __atomic_load_n((uint64_t *)(uintptr_t)counter, __ATOMIC_ACQUIRE);
}

/* A reader still owns the baseline and the caller still roots the argument.
 * An adopted host handles its own transitions, including tracker control. */
__attribute__((used)) int32_t kotlin_winrt_managed_owner_end_borrowed_call(int64_t address) {
    uintptr_t *self = (uintptr_t *)(uintptr_t)address;
    uint64_t *counter = (uint64_t *)self[2];
    kotlin_winrt_capture_instance *instance = capture_instance(self);
    for (;;) {
        uint64_t current = __atomic_load_n(counter, __ATOMIC_ACQUIRE);
        if (__atomic_load_n(&instance->records[1], __ATOMIC_ACQUIRE)) return 1;
        if (current == UINT64_MAX) continue;
        if (!(current & MANAGED_OWNER_BORROW_READY) || (current & MANAGED_OWNER_COUNT_MASK) <= 1) return 0;
        if (managed_owner_pin_baseline(instance, counter, current, 0)) return 0;
    }
}

static uint32_t managed_owner_release(uintptr_t *self) {
    uint64_t *counter = (uint64_t *)self[2];
    for (;;) {
        uint64_t current = __atomic_load_n(counter, __ATOMIC_ACQUIRE);
        if ((int32_t)current >= 2 && (int64_t)current >= 3) {
            if (__atomic_compare_exchange_n(counter, &current, current - 1, 0,
                    __ATOMIC_RELEASE, __ATOMIC_RELAXED)) return (uint32_t)((current & MANAGED_OWNER_COUNT_MASK) - 2);
            continue;
        }
        kotlin_winrt_capture_instance *instance = capture_instance(self);
        if (__atomic_load_n(&instance->records[1], __ATOMIC_ACQUIRE))
            return ((uint32_t (*)(uintptr_t *))instance->type->release_fallback)(self);
        if (current == UINT64_MAX) continue;
        if (current != 2) return 0;
        if (!__atomic_compare_exchange_n(counter, &current, UINT64_MAX, 0,
                __ATOMIC_ACQ_REL, __ATOMIC_RELAXED)) continue;
        /* A promoter can add its guard, publish, and drop the guard between our
         * first marker read and this CAS (the visible count may be 2 again). */
        if (__atomic_load_n(&instance->records[1], __ATOMIC_ACQUIRE)) {
            __atomic_store_n(counter, current, __ATOMIC_RELEASE);
            return ((uint32_t (*)(uintptr_t *))instance->type->release_fallback)(self);
        }
        /* Promotion owns a temporary reference: it cannot commit with count 2
         * concurrently with this final native release. Baseline retirement can
         * run only before or after this short transition. */
        uint64_t state = __atomic_load_n(managed_owner_state(self), __ATOMIC_RELAXED);
        if (state & MANAGED_OWNER_EVENT) {
            /* No adopted host or tracker can own this final transition. Publish
             * zero before cleanup can reenter COM, keeping the callback pinned. */
            __atomic_store_n(counter, 0, __ATOMIC_RELEASE);
            instance->type->retire_event((int64_t)counter[1]);
        }
        Kotlin_native_internal_ref_releaseExternalRCRef((void *)counter[1]);
        if (state & MANAGED_OWNER_RETIRED) {
            managed_owner_destroy(self);
        } else {
            uint64_t baseline = (state & MANAGED_OWNER_BORROW_CAPABLE) ? (MANAGED_OWNER_BORROW_READY | 1) : 1;
            __atomic_store_n(counter, baseline, __ATOMIC_RELEASE);
        }
        return 0;
    }
}

void kotlin_winrt_managed_owner_release(int64_t address) {
    managed_owner_release((uintptr_t *)(uintptr_t)address);
}

/* The descriptor lock proves this baseline still exists and prevents adoption.
 * The caller must resolve a published binding and use the host's baseline API
 * instead. Never touch the block after publishing retirement to native owners. */
__attribute__((used)) int32_t kotlin_winrt_try_retire_rooted_managed_owner(int64_t address) {
    if (kotlin_winrt_capture_binding(address)) return 0;
    uintptr_t *self = (uintptr_t *)(uintptr_t)address;
    uint64_t *slot = managed_owner_state(self);
    uint64_t state = __atomic_load_n(slot, __ATOMIC_ACQUIRE);
    if (state & ~(MANAGED_OWNER_REGISTERED | MANAGED_OWNER_BORROW_CAPABLE)) return 0;
    uint64_t *counter = (uint64_t *)self[2];
    uint64_t count = __atomic_load_n(counter, __ATOMIC_ACQUIRE);
    if (!managed_owner_has_native_root(count) || !__atomic_compare_exchange_n(counter, &count, UINT64_MAX,
            false, __ATOMIC_ACQ_REL, __ATOMIC_RELAXED)) return 0;
    /* A new weak observer can publish independently of the count. Let the
     * general path disconnect it if publication won the race. */
    bool retired = __atomic_compare_exchange_n(slot, &state, state | MANAGED_OWNER_RETIRED,
        false, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE);
    __atomic_store_n(counter, count, __ATOMIC_RELEASE);
    return retired;
}

void kotlin_winrt_managed_owner_release_baseline(int64_t address) {
    uintptr_t *self = (uintptr_t *)(uintptr_t)address;
    uint64_t *counter = (uint64_t *)self[2];
    for (;;) {
        uint64_t current = __atomic_load_n(counter, __ATOMIC_ACQUIRE);
        if (current == UINT64_MAX) continue;
        if (!__atomic_compare_exchange_n(counter, &current, UINT64_MAX, 0,
                __ATOMIC_ACQ_REL, __ATOMIC_RELAXED)) continue;
        if ((current & ~MANAGED_OWNER_BORROW_READY) == 1) managed_owner_destroy(self);
        else {
            /* Scoped readers have already pinned escapes. Cover an outstanding
             * raw borrow whose caller still owns the target during retirement. */
            if (current & MANAGED_OWNER_BORROW_READY) {
                Kotlin_native_internal_ref_retainExternalRCRef((void *)counter[1]);
                current &= MANAGED_OWNER_COUNT_MASK;
            }
            uint64_t state = __atomic_fetch_or(managed_owner_state(self), MANAGED_OWNER_RETIRED, __ATOMIC_ACQ_REL);
            disconnect_compact_weak_source(state);
            __atomic_store_n(counter, current, __ATOMIC_RELEASE);
        }
        return;
    }
}

/* Clearing REGISTERED also invalidates a racing first observer's publication
 * CAS. Later observers get a plain weak handle and resolve the current CCW. */
void kotlin_winrt_disconnect_managed_weak_source(int64_t address) {
    uint64_t *slot = managed_owner_state((uintptr_t *)(uintptr_t)address);
    uint64_t state = __atomic_fetch_and(slot, ~MANAGED_OWNER_REGISTERED, __ATOMIC_ACQ_REL);
    disconnect_compact_weak_source(state);
}

/* The prepared host already roots the target. Atomically transfer the weak
 * access to it and retire the compact pin; the native block owns disposal. */
void kotlin_winrt_managed_owner_publish(int64_t address, int64_t binding) {
    uintptr_t *self = (uintptr_t *)(uintptr_t)address;
    uint64_t *counter = (uint64_t *)self[2];
    for (;;) {
        uint64_t current = __atomic_load_n(counter, __ATOMIC_ACQUIRE);
        if (current == UINT64_MAX) continue;
        if (!__atomic_compare_exchange_n(counter, &current, UINT64_MAX, 0,
                __ATOMIC_ACQ_REL, __ATOMIC_RELAXED)) continue;
        uint64_t *slot = managed_owner_state(self);
        if (__atomic_load_n(slot, __ATOMIC_RELAXED) & MANAGED_OWNER_REGISTERED) {
            kotlin_winrt_disconnect_managed_weak_source(address);
        }
        kotlin_winrt_capture_publish(address, binding);
        Kotlin_native_internal_ref_releaseExternalRCRef((void *)counter[1]);
        __atomic_store_n(counter, current, __ATOMIC_RELEASE);
        return;
    }
}

int32_t kotlin_winrt_managed_owner_promote(int64_t address) {
    uintptr_t *self = (uintptr_t *)(uintptr_t)address;
    /* Also needed for borrowed managed calls: constructing a host must not race
     * the 2 -> 1 root transition. The caller proves a live target at entry. */
    if (!managed_owner_acquire_strong(self)) return (int32_t)UINT32_C(0x80004003);
    kotlin_winrt_capture_type *type = capture_instance(self)->type;
    int32_t result = type->promote(address);
    managed_owner_release(self);
    return result;
}

static int64_t managed_owner_interface_offset(const kotlin_winrt_capture_type *type, const uint64_t words[2]) {
    /* C++/WinRT root_implements handles these base interfaces directly. Custom
     * weak implementations and the remaining IIDs keep their prepared QI rows. */
    if (words[1] == UINT64_C(0x46000000000000c0)) {
        if (words[0] == 0) return type->primary_offset;
        if (words[0] == 0x38 && type->weak_source_index >= 0)
            return (int64_t)type->weak_source_index * 4 * sizeof(uintptr_t);
    }
    if (!memcmp(words, managed_inspectable_iid, sizeof(managed_inspectable_iid))) return type->inspectable_offset;
    return managed_owner_table_offset(type, words);
}

static inline uintptr_t *compact_weak_target(uintptr_t source, const void *iid) {
    uint64_t words[2];
    memcpy(words, iid, sizeof(words));
    if (!(source & 1) && !memcmp(words, managed_inspectable_iid, sizeof(words))) return (uintptr_t *)source;
    kotlin_winrt_capture_instance *instance = capture_instance((const uintptr_t *)(source & ~(uintptr_t)1));
    int64_t offset = managed_owner_interface_offset(instance->type, words);
    return offset < 0 ? NULL : (uintptr_t *)((uintptr_t)instance->records + offset);
}

/* Ordinary cinterop. Kotlin holds the live referent across a possible zero-to-one
 * root transition. The shared gate prevents disconnection while we pin it. */
int32_t kotlin_winrt_compact_weak_resolve_live(int64_t receiver, int64_t iid_addr, int64_t out_addr) {
    kotlin_winrt_weak_object *self = (kotlin_winrt_weak_object *)(uintptr_t)receiver;
    if (!self || self->type != &compact_weak_type || !iid_addr || !out_addr) return 0;
    compact_source_weak_reference *record = (compact_source_weak_reference *)self;
    AcquireSRWLockShared(&record->gate);
    uintptr_t source = record->source_interface;
    uintptr_t *target = source ? compact_weak_target(source, (const void *)(uintptr_t)iid_addr) : NULL;
    if (target) {
        kotlin_winrt_capture_instance *instance = capture_instance(target);
        uint64_t *counter = (uint64_t *)target[2];
        while (!__atomic_load_n(&instance->records[1], __ATOMIC_ACQUIRE)) {
            uint64_t current = __atomic_load_n(counter, __ATOMIC_ACQUIRE);
            // Retirement and adoption can hold the counter while waiting for
            // this gate exclusively. Drop the gate before taking the slow path.
            if (current == UINT64_MAX || (current != 1 && !managed_owner_can_increment(current))) break;
            if (managed_owner_try_strong(instance, counter, current)) {
                ReleaseSRWLockShared(&record->gate);
                *(void **)(uintptr_t)out_addr = target;
                return 1;
            }
        }
    }
    ReleaseSRWLockShared(&record->gate);
    return 0;
}

/* Like C++/WinRT weak_ref::Resolve, acquire a live strong count before
 * returning the requested interface. The baseline and immutable records are
 * protected by the shared gate. Only the rooted increment can run inside it. */
static int32_t __stdcall compact_weak_resolve(kotlin_winrt_weak_object *self, const void *iid, void **out) {
    if (!out) return (int32_t)UINT32_C(0x80004003);
    *out = NULL;
    if (!self || !iid) return (int32_t)UINT32_C(0x80004003);
    compact_source_weak_reference *record = (compact_source_weak_reference *)self;
    if (TryAcquireSRWLockShared(&record->gate)) {
        uintptr_t source = record->source_interface;
        if (source) {
            uintptr_t *target = compact_weak_target(source, iid);
            if (target) {
                uint64_t *counter = (uint64_t *)target[2];
                uint64_t current = __atomic_load_n(counter, __ATOMIC_ACQUIRE);
                // A borrow-only baseline has no outstanding caller to pin an escape.
                if ((current & MANAGED_OWNER_COUNT_MASK) >= 2 && managed_owner_try_add(counter, current))
                    *out = target;
            }
        }
        ReleaseSRWLockShared(&record->gate);
        if (*out) return 0;
    }
    return managed_weak_type.resolve(self, iid, out);
}

static int32_t managed_owner_query_interface(uintptr_t *self, const uint64_t *iid, void **out) {
    if (!out) return (int32_t)UINT32_C(0x80004003);
    *out = NULL;
    if (!self || !iid) return (int32_t)UINT32_C(0x80004003);
    kotlin_winrt_capture_instance *instance = capture_instance(self);
    kotlin_winrt_capture_type *type = instance->type;
    if (__atomic_load_n(&instance->records[1], __ATOMIC_ACQUIRE))
        return ((int32_t (*)(uintptr_t *, const uint64_t *, void **))type->query_fallback)(self, iid, out);
    uint64_t words[2];
    memcpy(words, iid, sizeof(words));
    int64_t offset = managed_owner_interface_offset(type, words);
    if (offset >= 0) {
        uintptr_t *target = (uintptr_t *)((uintptr_t)instance->records + offset);
        uint64_t *counter = (uint64_t *)target[2];
        if (!managed_owner_try_add(counter, __atomic_load_n(counter, __ATOMIC_ACQUIRE)) &&
                !managed_owner_add_ref(target)) return (int32_t)UINT32_C(0x80004003);
        *out = target;
        return 0;
    }
    return (int32_t)UINT32_C(0x80004002);
}
