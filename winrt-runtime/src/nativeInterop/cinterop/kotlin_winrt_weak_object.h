/* Common IWeakReference header. Every weak observer owns its target handle
 * independently of the lifetime of the original COM source. */
typedef struct kotlin_winrt_weak_object kotlin_winrt_weak_object;
typedef struct {
    int32_t (__stdcall *query)(kotlin_winrt_weak_object *, const void *, void **);
    uint32_t (__stdcall *add_ref)(kotlin_winrt_weak_object *);
    uint32_t (__stdcall *release)(kotlin_winrt_weak_object *);
    int32_t (__stdcall *resolve)(kotlin_winrt_weak_object *, const void *, void **);
    uint64_t unknown_iid[2];
    uint64_t weak_iid[2];
} kotlin_winrt_weak_type;

struct kotlin_winrt_weak_object {
    const kotlin_winrt_weak_type *type;
    uint64_t references;
    void *target_handle;
};

extern void Kotlin_native_internal_ref_disposeExternalRCRef(void *);

/* The optional source-cache owner is separate from the caller-visible count. */
#define KOTLIN_WINRT_WEAK_CACHE_OWNER (UINT64_C(1) << 32)

static void weak_object_destroy(kotlin_winrt_weak_object *self) {
    Kotlin_native_internal_ref_disposeExternalRCRef(self->target_handle);
    free(self);
}

static uint32_t __stdcall weak_object_add_ref(kotlin_winrt_weak_object *self) {
    if (!self) return 0;
    uint64_t current = __atomic_load_n(&self->references, __ATOMIC_RELAXED);
    while ((uint32_t)current && (uint32_t)current < INT32_MAX) {
        if (__atomic_compare_exchange_n(&self->references, &current, current + 1, 0,
                __ATOMIC_RELAXED, __ATOMIC_RELAXED)) return (uint32_t)(current + 1);
    }
    return 0;
}

static uint32_t __stdcall weak_object_release(kotlin_winrt_weak_object *self) {
    if (!self) return 0;
    uint64_t current = __atomic_load_n(&self->references, __ATOMIC_RELAXED);
    while ((uint32_t)current) {
        if (!__atomic_compare_exchange_n(&self->references, &current, current - 1, 0,
                __ATOMIC_ACQ_REL, __ATOMIC_RELAXED)) continue;
        if (current == 1) weak_object_destroy(self);
        return (uint32_t)(current - 1);
    }
    return 0;
}

static int32_t __stdcall weak_object_query(kotlin_winrt_weak_object *self, const void *iid, void **out) {
    if (!out) return (int32_t)UINT32_C(0x80004003);
    *out = NULL;
    if (!self || !iid) return (int32_t)UINT32_C(0x80004003);
    if (memcmp(iid, self->type->unknown_iid, 16) && memcmp(iid, self->type->weak_iid, 16))
        return (int32_t)UINT32_C(0x80004002);
    if (!weak_object_add_ref(self)) return (int32_t)UINT32_C(0x80004005);
    *out = self;
    return 0;
}

static int32_t __stdcall compact_weak_resolve(kotlin_winrt_weak_object *, const void *, void **);
static kotlin_winrt_weak_type managed_weak_type, compact_weak_type;

/* Initialized once by the Kotlin WeakObjectAbi singleton before publication. */
__attribute__((used))
int64_t kotlin_winrt_initialize_weak_type(int64_t resolve, int64_t unknown_low, int64_t unknown_high,
        int64_t weak_low, int64_t weak_high) {
    managed_weak_type = (kotlin_winrt_weak_type){weak_object_query, weak_object_add_ref, weak_object_release,
        (int32_t (__stdcall *)(kotlin_winrt_weak_object *, const void *, void **))(uintptr_t)resolve,
        {(uint64_t)unknown_low, (uint64_t)unknown_high}, {(uint64_t)weak_low, (uint64_t)weak_high}};
    compact_weak_type = managed_weak_type;
    compact_weak_type.resolve = &compact_weak_resolve;
    return (int64_t)(uintptr_t)&managed_weak_type;
}

static kotlin_winrt_weak_object *weak_object_create(const kotlin_winrt_weak_type *type, void *handle,
        uint64_t references, size_t bytes) {
    kotlin_winrt_weak_object *self = (kotlin_winrt_weak_object *)malloc(bytes);
    if (!self) return NULL;
    self->type = type;
    self->references = references;
    self->target_handle = handle;
    return self;
}

__attribute__((used))
int64_t kotlin_winrt_create_weak_object(int64_t type, int64_t handle, int32_t cached) {
    return (int64_t)(uintptr_t)weak_object_create((const kotlin_winrt_weak_type *)(uintptr_t)type,
        (void *)(uintptr_t)handle, cached ? KOTLIN_WINRT_WEAK_CACHE_OWNER : 1, sizeof(kotlin_winrt_weak_object));
}

/* The source cache owns the record through this CAS. An overlapping request
 * needs its own weak object, preserving independent external identities. */
__attribute__((used))
int32_t kotlin_winrt_try_acquire_idle_weak_object(int64_t receiver) {
    kotlin_winrt_weak_object *self = (kotlin_winrt_weak_object *)(uintptr_t)receiver;
    uint64_t expected = KOTLIN_WINRT_WEAK_CACHE_OWNER;
    return __atomic_compare_exchange_n(&self->references, &expected, expected + 1, 0,
        __ATOMIC_ACQUIRE, __ATOMIC_RELAXED);
}

void kotlin_winrt_release_weak_cache_owner(int64_t receiver) {
    kotlin_winrt_weak_object *self = (kotlin_winrt_weak_object *)(uintptr_t)receiver;
    uint64_t previous = __atomic_fetch_and(&self->references, ~KOTLIN_WINRT_WEAK_CACHE_OWNER, __ATOMIC_ACQ_REL);
    if (previous == KOTLIN_WINRT_WEAK_CACHE_OWNER) weak_object_destroy(self);
}

__attribute__((used))
int64_t kotlin_winrt_weak_object_target(int64_t receiver) {
    return (int64_t)(uintptr_t)((const kotlin_winrt_weak_object *)(uintptr_t)receiver)->target_handle;
}
