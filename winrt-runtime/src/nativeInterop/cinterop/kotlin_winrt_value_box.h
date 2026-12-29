#ifndef KOTLIN_WINRT_VALUE_BOX_H
#define KOTLIN_WINRT_VALUE_BOX_H
#ifdef _MSC_VER
#pragma warning(push)
#pragma warning(disable: 4152) /* Win64 COM vtables contain heterogeneous function pointers. */
#endif
#include <objbase.h>
#include <winstring.h>
#include <stdint.h>
#include <stddef.h>
#include <string.h>

#ifndef KW_BOX_API
#define KW_BOX_API static inline
#endif

/* IDs supplied by the runtime in GetIids order, followed by hidden interfaces. */
enum { VB_PROPERTY, VB_REF, VB_STRING, VB_CUSTOM, VB_SOURCE, VB_MARSHAL,
       VB_AGILE, VB_INSPECTABLE, VB_UNKNOWN, VB_TRACKER, VB_EXTENSION, VB_WEAK, VB_COUNT };
typedef struct kw_value_box kw_value_box;
typedef int32_t (*vb_callback)(int64_t, int64_t, int32_t, int64_t, int64_t, int64_t);
typedef struct kw_value_box_type {
    volatile LONG64 references;
    GUID ids[VB_COUNT];
    uint32_t payload_size;
    uint32_t hstring_mask;
    int32_t property_type, property_getter_slot;
    uint8_t include_property_value, is_numeric_scalar, custom;
    HSTRING runtime_class_name;
    vb_callback cold;
    SRWLOCK lock;
    kw_value_box *idle[16], *live;
    int32_t idle_count;
} kw_value_box_type;

typedef struct vb_weak {
    void *const *table;
    volatile LONG64 refs;
    SRWLOCK lock;
    kw_value_box *target;
    GUID unknown, weak, agile;
} vb_weak;

struct kw_value_box {
    void *const *ref_vtable, *const *prop_vtable;
    kw_value_box_type *type;
    volatile LONG64 ref_count;
    IUnknown *volatile ftm;
    vb_weak *volatile weak_control;
    __declspec(align(8)) uint8_t payload[32];
    void *const *source, *const *stringable, *const *custom, *const *tracker;
    kw_value_box *next, **link;
};

static int vb_equal(const GUID *a, const GUID *b) {
    return memcmp(a, b, sizeof(GUID)) == 0;
}

/* The two low bits pin independent inline boxes. A setter can retain its
   previous value until it has taken the next one. The descriptor owner and
   the overflow list each hold VB_TYPE_PIN. */
enum { VB_TYPE_PIN = 4 };
static void *const *vb_table(int index);
static void vb_init_box(kw_value_box *b, kw_value_box_type *t) {
    b->type = t;
    b->ref_vtable = vb_table(0);
    b->prop_vtable = vb_table(1);
    b->source = vb_table(2);
    b->stringable = vb_table(3);
    b->custom = vb_table(4);
    b->tracker = vb_table(5);
}

KW_BOX_API int64_t kw_value_box_type_create(int64_t ids, int64_t name, int32_t size,
        int32_t property, int32_t slot, int32_t flags, int64_t callback) {
    if (!ids || !callback || size < 1 || size > 32) return 0;
    uint32_t mask = ((uint32_t)flags >> 3) & 0xFu;
    if (mask >> (size / 8)) return 0;
    kw_value_box_type *t = HeapAlloc(GetProcessHeap(), HEAP_ZERO_MEMORY, sizeof(*t) + 2 * sizeof(kw_value_box));
    if (!t) return 0;
    if (name && FAILED(WindowsDuplicateString((HSTRING)name, &t->runtime_class_name))) {
        HeapFree(GetProcessHeap(), 0, t);
        return 0;
    }
    t->references = VB_TYPE_PIN;
    kw_value_box *slots = (kw_value_box *)(t + 1);
    vb_init_box(slots, t);
    vb_init_box(slots + 1, t);
    memcpy(t->ids, (void *)ids, sizeof(t->ids));
    t->payload_size = (uint32_t)size;
    t->hstring_mask = mask;
    t->property_type = property;
    t->property_getter_slot = slot;
    t->include_property_value = flags & 1;
    t->is_numeric_scalar = (flags >> 1) & 1;
    t->custom = (flags >> 2) & 1;
    t->cold = (vb_callback)callback;
    return (int64_t)t;
}

static void vb_unpin(kw_value_box_type *t, LONG64 pin) {
    if (InterlockedExchangeAdd64(&t->references, -pin) != pin) return;
    t->cold((int64_t)t, 0, -1, 0, 0, 0);
    while (t->idle_count) HeapFree(GetProcessHeap(), 0, t->idle[--t->idle_count]);
    WindowsDeleteString(t->runtime_class_name);
    HeapFree(GetProcessHeap(), 0, t);
}

KW_BOX_API void kw_value_box_type_release(int64_t address) {
    vb_unpin((kw_value_box_type *)address, VB_TYPE_PIN);
}

/* Diagnostic probes may receive already released addresses. Never dereference the candidate. */
KW_BOX_API int32_t kw_value_box_probe(int64_t address, int64_t candidate) {
    kw_value_box_type *t = (kw_value_box_type *)address;
    kw_value_box *slots = (kw_value_box *)(t + 1);
    for (int i = 0; i < 2; ++i) {
        if ((int64_t)&slots[i] == candidate || (int64_t)&slots[i].prop_vtable == candidate)
            return (int32_t)slots[i].ref_count;
    }
    int32_t result = 0;
    AcquireSRWLockShared(&t->lock);
    for (kw_value_box *b = t->live; b; b = b->next) {
        if ((int64_t)b == candidate || (int64_t)&b->prop_vtable == candidate) {
            result = (int32_t)b->ref_count;
            break;
        }
    }
    ReleaseSRWLockShared(&t->lock);
    return result;
}

static ULONG vb_add(kw_value_box *b) { return (ULONG)InterlockedIncrement64(&b->ref_count); }
static ULONG vb_weak_add(vb_weak *w) { return (ULONG)InterlockedIncrement64(&w->refs); }
static ULONG vb_weak_drop(vb_weak *w) {
    LONG64 n = InterlockedDecrement64(&w->refs);
    if (!n) HeapFree(GetProcessHeap(), 0, w);
    return (ULONG)n;
}

static void vb_clear_strings(void *payload, uint32_t mask) {
    HSTRING *slots = (HSTRING *)payload;
    for (; mask; mask >>= 1, ++slots) {
        if (mask & 1) {
            WindowsDeleteString(*slots);
            *slots = NULL;
        }
    }
}

static ULONG vb_drop(kw_value_box *b) {
    LONG64 n = InterlockedDecrement64(&b->ref_count);
    if (n) return (ULONG)n;
    kw_value_box_type *t = b->type;
    vb_weak *w = b->weak_control;
    if (w) {
        AcquireSRWLockExclusive(&w->lock);
        w->target = NULL;
        ReleaseSRWLockExclusive(&w->lock);
        vb_weak_drop(w);
        b->weak_control = NULL;
    }
    IUnknown *ftm = b->ftm;
    if (ftm) {
        ftm->lpVtbl->Release(ftm);
        b->ftm = NULL;
    }
    if (t->hstring_mask) vb_clear_strings(b->payload, t->hstring_mask);
    /* Publish the slot only after weak detachment and payload cleanup.
       The last unpin can free both b and t. */
    kw_value_box *slots = (kw_value_box *)(t + 1);
    if (b == slots || b == slots + 1) {
        vb_unpin(t, b == slots ? 1 : 2);
        return 0;
    }
    AcquireSRWLockExclusive(&t->lock);
    *b->link = b->next;
    if (b->next) b->next->link = b->link;
    int last = !t->live;
    if (t->idle_count < 16) {
        t->idle[t->idle_count++] = b;
        b = NULL;
    }
    ReleaseSRWLockExclusive(&t->lock);
    if (b) HeapFree(GetProcessHeap(), 0, b);
    /* A new first checkout can already hold a separate pin. Never run
       the descriptor cleanup callback while holding the pool lock. */
    if (last) kw_value_box_type_release((int64_t)t);
    return 0;
}

static HRESULT vb_query(kw_value_box *b, const GUID *iid, void **out) {
    if (!out) return E_POINTER;
    *out = NULL;
    if (!iid) return E_POINTER;
    kw_value_box_type *t = b->type;
    const GUID *ids = t->ids;
    if (vb_equal(iid, ids + VB_UNKNOWN) || vb_equal(iid, ids + VB_INSPECTABLE) ||
        vb_equal(iid, ids + VB_REF) || vb_equal(iid, ids + VB_AGILE) ||
        vb_equal(iid, ids + VB_EXTENSION)) *out = b;
    else if (t->include_property_value && vb_equal(iid, ids + VB_PROPERTY)) *out = &b->prop_vtable;
    else if (vb_equal(iid, ids + VB_SOURCE)) *out = &b->source;
    else if (vb_equal(iid, ids + VB_STRING)) *out = &b->stringable;
    else if (t->custom && vb_equal(iid, ids + VB_CUSTOM)) *out = &b->custom;
    else if (vb_equal(iid, ids + VB_TRACKER)) *out = &b->tracker;
    else if (vb_equal(iid, ids + VB_MARSHAL)) {
        IUnknown *ftm = InterlockedCompareExchangePointer((void *volatile *)&b->ftm, NULL, NULL);
        if (!ftm) {
            IUnknown *created = NULL;
            HRESULT hr = CoCreateFreeThreadedMarshaler((IUnknown *)b, &created);
            if (FAILED(hr)) return hr;
            ftm = InterlockedCompareExchangePointer((void *volatile *)&b->ftm, created, NULL);
            if (ftm) created->lpVtbl->Release(created);
            else ftm = created;
        }
        return ftm->lpVtbl->QueryInterface(ftm, iid, out);
    } else return E_NOINTERFACE;
    vb_add(b);
    return S_OK;
}

static HRESULT vb_weak_query(vb_weak *w, const GUID *iid, void **out) {
    if (!out) return E_POINTER;
    *out = NULL;
    if (!iid) return E_POINTER;
    if (!vb_equal(iid, &w->unknown) && !vb_equal(iid, &w->weak) && !vb_equal(iid, &w->agile))
        return E_NOINTERFACE;
    vb_weak_add(w);
    *out = w;
    return S_OK;
}

static HRESULT vb_resolve(vb_weak *w, const GUID *iid, void **out) {
    if (!out) return E_POINTER;
    *out = NULL;
    /* Pin a nonzero count while final release is excluded from recycling the address. */
    AcquireSRWLockShared(&w->lock);
    kw_value_box *b = w->target;
    if (b) {
        LONG64 n;
        do { n = b->ref_count; }
        while (n && InterlockedCompareExchange64(&b->ref_count, n + 1, n) != n);
        if (!n) b = NULL;
    }
    ReleaseSRWLockShared(&w->lock);
    if (!b) return S_OK;
    HRESULT hr = vb_query(b, iid, out);
    vb_drop(b);
    return hr;
}

#define VB_OWNER(p, field) ((kw_value_box *)((uint8_t *)(p) - offsetof(kw_value_box, field)))
static HRESULT vb_get_weak(void *self, void **out) {
    static void *const table[] = { vb_weak_query, vb_weak_add, vb_weak_drop, vb_resolve };
    if (!out) return E_POINTER;
    *out = NULL;
    kw_value_box *b = VB_OWNER(self, source);
    vb_weak *w = InterlockedCompareExchangePointer((void *volatile *)&b->weak_control, NULL, NULL);
    if (!w) {
        vb_weak *created = HeapAlloc(GetProcessHeap(), HEAP_ZERO_MEMORY, sizeof(*created));
        if (!created) return E_OUTOFMEMORY;
        created->refs = 1;
        created->table = table;
        created->target = b;
        created->unknown = b->type->ids[VB_UNKNOWN];
        created->weak = b->type->ids[VB_WEAK];
        created->agile = b->type->ids[VB_AGILE];
        w = InterlockedCompareExchangePointer((void *volatile *)&b->weak_control, created, NULL);
        if (w) vb_weak_drop(created);
        else w = created;
    }
    vb_weak_add(w);
    *out = w;
    return S_OK;
}

static HRESULT vb_iids(kw_value_box *b, ULONG *count, GUID **out) {
    if (!count || !out) return E_POINTER;
    *count = 0;
    GUID *result = CoTaskMemAlloc((VB_UNKNOWN + 1) * sizeof(GUID));
    *out = result;
    if (!result) return E_OUTOFMEMORY;
    for (int i = 0; i <= VB_UNKNOWN; ++i) {
        if ((i == VB_PROPERTY && !b->type->include_property_value) ||
            (i == VB_CUSTOM && !b->type->custom)) continue;
        result[(*count)++] = b->type->ids[i];
    }
    return S_OK;
}
static HRESULT vb_name(kw_value_box *b, HSTRING *out) {
    if (!out) return E_POINTER;
    *out = NULL;
    HSTRING name = b->type->runtime_class_name;
    return name ? WindowsDuplicateString(name, out) : S_OK;
}
static HRESULT vb_trust(void *self, int32_t *out) {
    (void)self;
    if (!out) return E_POINTER;
    *out = 0;
    return S_OK;
}
static HRESULT vb_value(kw_value_box *b, void *out) {
    if (!out) return E_POINTER;
    memcpy(out, b->payload, b->type->payload_size);
    uint32_t mask = b->type->hstring_mask;
    if (mask) {
        const HSTRING *src = (const HSTRING *)b->payload;
        HSTRING *dst = (HSTRING *)out;
        /* Never leave borrowed handles in a failed out parameter. */
        for (unsigned i = 0; i < 4; ++i) {
            if (!(mask & (1u << i))) continue;
            HSTRING copy = NULL;
            HRESULT hr = WindowsDuplicateString(src[i], &copy);
            if (FAILED(hr)) {
                vb_clear_strings(out, mask & ((1u << i) - 1));
                memset(out, 0, b->type->payload_size);
                return hr;
            }
            dst[i] = copy;
        }
    }
    return S_OK;
}

#define VB_UNKNOWN_METHODS(field) \
    static HRESULT field##_qi(void *s, const GUID *i, void **o) { return vb_query(VB_OWNER(s, field), i, o); } \
    static ULONG field##_add(void *s) { return vb_add(VB_OWNER(s, field)); } \
    static ULONG field##_drop(void *s) { return vb_drop(VB_OWNER(s, field)); }
#define VB_INSPECT_METHODS(field) \
    VB_UNKNOWN_METHODS(field) \
    static HRESULT field##_ids(void *s, ULONG *n, GUID **o) { return vb_iids(VB_OWNER(s, field), n, o); } \
    static HRESULT field##_name(void *s, HSTRING *o) { return vb_name(VB_OWNER(s, field), o); }
#define VB_PREFIX(field) field##_qi, field##_add, field##_drop
#define VB_INSPECT(field) VB_PREFIX(field), field##_ids, field##_name, vb_trust
VB_INSPECT_METHODS(prop_vtable)
VB_INSPECT_METHODS(stringable)
VB_INSPECT_METHODS(custom)
VB_UNKNOWN_METHODS(source)
VB_UNKNOWN_METHODS(tracker)

static HRESULT vb_cold(kw_value_box *b, int slot, void *a, void *c, void *d) {
    return b->type->cold((int64_t)b->type, (int64_t)b->payload, slot, (int64_t)a, (int64_t)c, (int64_t)d);
}
static HRESULT vb_string(void *s, void *out) {
    return out ? vb_cold(VB_OWNER(s, stringable), 0, out, NULL, NULL) : E_POINTER;
}
static HRESULT vb_property(void *s, void *name, void *out) {
    return vb_cold(VB_OWNER(s, custom), 1, name, out, NULL);
}
static HRESULT vb_indexed(void *s, void *name, void *index, void *out) {
    return vb_cold(VB_OWNER(s, custom), 2, name, index, out);
}
static HRESULT vb_repr(void *s, void *out) {
    return vb_cold(VB_OWNER(s, custom), 3, out, NULL, NULL);
}
static HRESULT vb_class(void *s, void *out) {
    return vb_cold(VB_OWNER(s, custom), 4, out, NULL, NULL);
}
static HRESULT vb_peg(void *s) { (void)s; return S_OK; }

static HRESULT vb_type(void *s, int32_t *out) {
    if (!out) return E_POINTER;
    *out = VB_OWNER(s, prop_vtable)->type->property_type;
    return S_OK;
}
static HRESULT vb_numeric(void *s, uint8_t *out) {
    if (!out) return E_POINTER;
    *out = VB_OWNER(s, prop_vtable)->type->is_numeric_scalar;
    return S_OK;
}
#define VB_GET(slot) static HRESULT vb_get##slot(void *s, void *out) { \
    if (!out) return E_POINTER; \
    kw_value_box *b = VB_OWNER(s, prop_vtable); \
    if (b->type->property_getter_slot == slot) return vb_value(b, out); \
    return vb_cold(b, slot, out, NULL, NULL); \
}
VB_GET(8) VB_GET(9) VB_GET(10) VB_GET(11) VB_GET(12) VB_GET(13)
VB_GET(14) VB_GET(15) VB_GET(16) VB_GET(17) VB_GET(18) VB_GET(19)
VB_GET(20) VB_GET(21) VB_GET(22) VB_GET(23) VB_GET(24) VB_GET(25)
static HRESULT vb_array(void *s, void *count, void *data) {
    (void)s;
    return count && data ? (HRESULT)0x80028CA0 : E_POINTER;
}

static void *const *vb_table(int index) {
    static void *const primary[] = { vb_query, vb_add, vb_drop, vb_iids, vb_name, vb_trust, vb_value };
    static void *const prop[] = {
        VB_INSPECT(prop_vtable), vb_type, vb_numeric,
        vb_get8, vb_get9, vb_get10, vb_get11, vb_get12, vb_get13, vb_get14, vb_get15, vb_get16,
        vb_get17, vb_get18, vb_get19, vb_get20, vb_get21, vb_get22, vb_get23, vb_get24, vb_get25,
        vb_array, vb_array, vb_array, vb_array, vb_array, vb_array, vb_array, vb_array, vb_array,
        vb_array, vb_array, vb_array, vb_array, vb_array, vb_array, vb_array, vb_array, vb_array, vb_array
    };
    static void *const weak[] = { VB_PREFIX(source), vb_get_weak };
    static void *const str[] = { VB_INSPECT(stringable), vb_string };
    static void *const provider[] = { VB_INSPECT(custom), vb_property, vb_indexed, vb_repr, vb_class };
    static void *const tracking[] = { VB_PREFIX(tracker), tracker_add, tracker_drop, vb_peg, vb_peg };
    static void *const *const tables[] = { primary, prop, weak, str, provider, tracking };
    return tables[index];
}

KW_BOX_API int64_t kw_value_box_table(int32_t index) {
    return index >= 0 && index < 6 ? (int64_t)vb_table(index) : 0;
}

/* Only read private fields after matching the complete immutable vtable address. */
KW_BOX_API int64_t kw_value_box_payload(int64_t candidate, int64_t type) {
    void *p = (void *)candidate;
    void *const *table = *(void *const **)p;
    kw_value_box *b;
    if (table == vb_table(0)) b = p;
    else if (table == vb_table(1)) b = VB_OWNER(p, prop_vtable);
    else if (table == vb_table(2)) b = VB_OWNER(p, source);
    else if (table == vb_table(3)) b = VB_OWNER(p, stringable);
    else if (table == vb_table(4)) b = VB_OWNER(p, custom);
    else if (table == vb_table(5)) b = VB_OWNER(p, tracker);
    else return 0;
    if (!type) return (int64_t)b->type;
    return (int64_t)b->type == type ? (int64_t)b->payload : 0;
}

/* Bounded, nonblocking leaf. A lost race goes to the regular pool. */
static inline kw_value_box *vb_try_inline(kw_value_box_type *t) {
    LONG64 pins = t->references;
    if ((pins & 3) == 3) return NULL;
    int index = (int)(pins & 1);
    LONG64 updated = pins | (1LL << index);
    if (InterlockedCompareExchange64(&t->references, updated, pins) != pins) return NULL;
    kw_value_box *b = (kw_value_box *)(t + 1) + index;
    b->ref_count = 1;
    return b;
}

static kw_value_box *vb_checkout(kw_value_box_type *t) {
    kw_value_box *slot = vb_try_inline(t);
    if (slot) return slot;
    AcquireSRWLockExclusive(&t->lock);
    kw_value_box *b;
    if (t->idle_count) b = t->idle[--t->idle_count];
    else {
        b = HeapAlloc(GetProcessHeap(), HEAP_ZERO_MEMORY, sizeof(*b));
        if (!b) {
            ReleaseSRWLockExclusive(&t->lock);
            return NULL;
        }
        vb_init_box(b, t);
    }
    /* The nonempty live list owns one type reference. Both transitions
       happen under the pool lock, independent of the descriptor owner. */
    if (!t->live) InterlockedExchangeAdd64(&t->references, VB_TYPE_PIN);
    b->ref_count = 1;
    b->link = &t->live;
    b->next = t->live;
    if (b->next) b->next->link = &b->next;
    t->live = b;
    ReleaseSRWLockExclusive(&t->lock);
    return b;
}

KW_BOX_API int64_t kw_value_box_create_scalar(int64_t type, int64_t bits) {
    if (!type || ((kw_value_box_type *)type)->payload_size > 8 || ((kw_value_box_type *)type)->hstring_mask) return 0;
    kw_value_box *b = vb_checkout((kw_value_box_type *)type);
    if (b) memcpy(b->payload, &bits, sizeof(bits));
    return (int64_t)b;
}
/* A nonzero result transfers all masked handles. On failure the caller still owns them. */
KW_BOX_API int64_t kw_value_box_create_bytes(int64_t type, int64_t payload) {
    if (!type || !payload) return 0;
    kw_value_box *b = vb_checkout((kw_value_box_type *)type);
    if (b) memcpy(b->payload, (void *)payload, b->type->payload_size);
    return (int64_t)b;
}
#ifdef _MSC_VER
#pragma warning(pop)
#endif
#endif
