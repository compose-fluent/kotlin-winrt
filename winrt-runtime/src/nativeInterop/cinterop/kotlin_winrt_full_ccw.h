/* The full Kotlin host's IUnknown entries have one layout for the entire
 * module. Like C++/WinRT produce_base, publish linked functions in every
 * vtable. Only lifetime transitions and dynamic interface queries enter Kotlin. */
typedef struct {
    uint64_t iid[2];
    uintptr_t offset;
} kotlin_winrt_full_ccw_entry;

/* ManagedComQueryInterfaceTable and the first four words of each interface record. */
typedef struct {
    int32_t count;
    uint8_t reject_unlisted;
    uintptr_t *forward;
    const kotlin_winrt_full_ccw_entry *entries;
    uintptr_t object_base;
} kotlin_winrt_full_ccw_table;

typedef struct {
    uintptr_t *vtable;
    uintptr_t binding;
    uint64_t *counter;
    const kotlin_winrt_full_ccw_table *table;
} kotlin_winrt_full_ccw_record;

typedef int32_t (*kotlin_winrt_full_query_fn)(void *, const void *, void **);
typedef uint32_t (*kotlin_winrt_full_count_fn)(void *);
static kotlin_winrt_full_query_fn full_query_fallback;
static kotlin_winrt_full_count_fn full_add_fallback;
static kotlin_winrt_full_count_fn full_release_fallback;

/* The low word is the signed COM count. The high word allows borrow-ready
 * objects to count one lower; transitions that change the managed root or
 * enter a terminal state always go through the installed Kotlin callback. */
static inline uint32_t full_ccw_try_change(uint64_t *counter, int delta) {
    if (!counter) return 0;
    const int minimum = delta > 0 ? 2 : 3;
    uint64_t current = __atomic_load_n(counter, __ATOMIC_RELAXED);
    while ((int32_t)current >= minimum - 1 && (int64_t)current >= minimum) {
        if (delta > 0 && (int32_t)current == INT32_MAX) break;
        uint64_t next = current + delta;
        if (__atomic_compare_exchange_n(counter, &current, next, 0, __ATOMIC_SEQ_CST, __ATOMIC_RELAXED))
            return (uint32_t)next;
    }
    return 0;
}

static uint32_t full_ccw_add_ref(kotlin_winrt_full_ccw_record *self) {
    uint32_t count = self ? full_ccw_try_change(self->counter, 1) : 0;
    return count ? count : full_add_fallback(self);
}

static uint32_t full_ccw_release(kotlin_winrt_full_ccw_record *self) {
    uint32_t count = self ? full_ccw_try_change(self->counter, -1) : 0;
    return count ? count : full_release_fallback(self);
}

/* Return the selected interface with one owned reference. */
static inline int full_ccw_return_entry(kotlin_winrt_full_ccw_record *self,
        const kotlin_winrt_full_ccw_entry *entry, void **out) {
    if (!full_ccw_try_change(self->counter, 1)) return 0;
    *out = (void *)(__atomic_load_n(&self->table, __ATOMIC_ACQUIRE)->object_base + entry->offset);
    return 1;
}

static int32_t full_ccw_query(kotlin_winrt_full_ccw_record *self, const void *iid, void **out) {
    const kotlin_winrt_full_ccw_table *table = self ? __atomic_load_n(&self->table, __ATOMIC_ACQUIRE) : NULL;
    if (table && iid && out) {
        for (int32_t i = 0; i < table->count; ++i) {
            const kotlin_winrt_full_ccw_entry *entry = &table->entries[i];
            if (__builtin_memcmp(iid, entry->iid, sizeof(entry->iid)) != 0) continue;
            return full_ccw_return_entry(self, entry, out) ? 0 : full_query_fallback(self, iid, out);
        }
        if (table->reject_unlisted) {
            *out = NULL;
            return (int32_t)0x80004002u;
        }
        if (table->forward) {
            const uintptr_t *vtable = (const uintptr_t *)*table->forward;
            if (vtable && vtable[0]) return ((kotlin_winrt_full_query_fn)vtable[0])(table->forward, iid, out);
        }
    }
    return full_query_fallback(self, iid, out);
}

typedef int32_t (*kotlin_winrt_full_value_fn)(void *, void **);
static kotlin_winrt_full_value_fn full_delegate_value_fallback;

static int32_t full_ccw_delegate_value(kotlin_winrt_full_ccw_record *self, void **out) {
    const kotlin_winrt_full_ccw_table *table = self ? __atomic_load_n(&self->table, __ATOMIC_ACQUIRE) : NULL;
    /* ManagedCcwShape always places the primary IUnknown entry first. */
    if (table && out && full_ccw_return_entry(self, table->entries, out)) return 0;
    return __atomic_load_n(&full_delegate_value_fallback, __ATOMIC_ACQUIRE)(self, out);
}

int64_t kotlin_winrt_full_ccw_delegate_value_entry(int64_t fallback) {
    __atomic_store_n(&full_delegate_value_fallback, (kotlin_winrt_full_value_fn)(uintptr_t)fallback, __ATOMIC_RELEASE);
    return (int64_t)(uintptr_t)&full_ccw_delegate_value;
}

static int32_t full_ccw_base_trust(void *self, int32_t *out) {
    *out = 0;
    return 0;
}

int64_t kotlin_winrt_full_ccw_base_trust_entry(void) {
    return (int64_t)(uintptr_t)&full_ccw_base_trust;
}

/* IPropertyValue spans 39 relative slots. Any full CCW with the same pointer
 * ABI can use these entries. Its receiver selects the concrete implementation. */
typedef int32_t (*full_ccw_pointer_dispatch_fn)(int32_t, void *, void *, void *);
static full_ccw_pointer_dispatch_fn full_ccw_pointer_dispatch;
#define FULL_CCW_POINTER_SLOTS(F) \
    F(0) F(1) F(2) F(3) F(4) F(5) F(6) F(7) F(8) F(9) \
    F(10) F(11) F(12) F(13) F(14) F(15) F(16) F(17) F(18) F(19) \
    F(20) F(21) F(22) F(23) F(24) F(25) F(26) F(27) F(28) F(29) \
    F(30) F(31) F(32) F(33) F(34) F(35) F(36) F(37) F(38)
#define FULL_CCW_POINTER_METHODS(i) \
    static int32_t full_ccw_one_##i(void *self, void *first) { \
        return __atomic_load_n(&full_ccw_pointer_dispatch, __ATOMIC_ACQUIRE)(i, self, first, NULL); \
    } \
    static int32_t full_ccw_two_##i(void *self, void *first, void *second) { \
        return __atomic_load_n(&full_ccw_pointer_dispatch, __ATOMIC_ACQUIRE)(i, self, first, second); \
    }
FULL_CCW_POINTER_SLOTS(FULL_CCW_POINTER_METHODS)
#define FULL_CCW_POINTER_PAIR(i) { (uintptr_t)&full_ccw_one_##i, (uintptr_t)&full_ccw_two_##i },
static const uintptr_t full_ccw_pointer_entries[][2] = { FULL_CCW_POINTER_SLOTS(FULL_CCW_POINTER_PAIR) };
#undef FULL_CCW_POINTER_PAIR
#undef FULL_CCW_POINTER_METHODS
#undef FULL_CCW_POINTER_SLOTS

int64_t kotlin_winrt_full_ccw_pointer_entry(int32_t index, int32_t arity, int64_t dispatch) {
    if ((uint32_t)index >= sizeof(full_ccw_pointer_entries) / sizeof(full_ccw_pointer_entries[0]) ||
        (arity != 1 && arity != 2)) return 0;
    __atomic_store_n(&full_ccw_pointer_dispatch, (full_ccw_pointer_dispatch_fn)(uintptr_t)dispatch, __ATOMIC_RELEASE);
    return (int64_t)full_ccw_pointer_entries[index][arity - 1];
}

static const uintptr_t full_ccw_prefix[] = {
    (uintptr_t)&full_ccw_query, (uintptr_t)&full_ccw_add_ref, (uintptr_t)&full_ccw_release
};

/* Kotlin singleton initialization installs all three fallbacks once, before
 * publishing any of this module's full CCW vtables to another thread. */
int64_t kotlin_winrt_full_ccw_iunknown_entries(int64_t query, int64_t add, int64_t release) {
    full_query_fallback = (kotlin_winrt_full_query_fn)(uintptr_t)query;
    full_add_fallback = (kotlin_winrt_full_count_fn)(uintptr_t)add;
    full_release_fallback = (kotlin_winrt_full_count_fn)(uintptr_t)release;
    return (int64_t)(uintptr_t)full_ccw_prefix;
}
