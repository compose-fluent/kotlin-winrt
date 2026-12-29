#ifndef KW_MAP_LOOKUP_H
#define KW_MAP_LOOKUP_H

#define KW_MAP_PREFER_HAS_KEY 1
#define KW_MAP_RELEASE_EXPECTED 2
#define KW_MAP_CHECK_NON_NULL 4
#define KW_MAP_STATUS_FOUND 1
#define KW_MAP_STATUS_ATTEMPTED 2
#define KW_MAP_STATUS_MATCHED_EXPECTED 4
#define KW_MAP_STATUS_ADAPT_HAS_KEY 8

static volatile int64_t kw_rcw_invalidation_epoch;

static inline uint64_t kw_map_status(uint32_t status, HRESULT hr) {
    return ((uint64_t)status << 32) | (uint32_t)hr;
}

// Only pointer-shaped keys and values. Both COM calls can reenter Kotlin.
// Never overwrite a failure output with the disambiguating HasKey result.
static inline uint64_t kw_lookup(void *obj, int has, int lookup, void *key,
        void **out, uint32_t flags, uint64_t expected) {
    typedef HRESULT (__stdcall *method)(void *, void *, void *);
    typedef ULONG (__stdcall *release)(void *);
    if (!obj || !out || has < 0 || lookup < 0) return (uint32_t)E_POINTER;
    void **vt = *(void ***)obj;
    if (!vt || !vt[lookup]) return (uint32_t)E_POINTER;
    *out = NULL;
    int64_t epoch = (flags & KW_MAP_RELEASE_EXPECTED) ? kw_rcw_invalidation_epoch : 0;
    BYTE present = 0;
    if (flags & KW_MAP_PREFER_HAS_KEY) {
        if (!vt[has]) return (uint32_t)E_POINTER;
        HRESULT check = ((method)vt[has])(obj, key, &present);
        if (FAILED(check) || !present) return (uint32_t)check;
    }
    HRESULT hr = ((method)vt[lookup])(obj, key, out);
    if (FAILED(hr)) {
        if (!(flags & KW_MAP_PREFER_HAS_KEY) && vt[has] &&
                (hr == E_FAIL || hr == HRESULT_FROM_WIN32(ERROR_FILE_NOT_FOUND)) &&
                SUCCEEDED(((method)vt[has])(obj, key, &present)) && !present)
            return kw_map_status(KW_MAP_STATUS_ATTEMPTED | KW_MAP_STATUS_ADAPT_HAS_KEY, (HRESULT)0x8000000B);
        return kw_map_status(KW_MAP_STATUS_ATTEMPTED, hr);
    }
    void *value = *out;
    uint32_t status = KW_MAP_STATUS_FOUND | KW_MAP_STATUS_ATTEMPTED;
    if (flags & KW_MAP_CHECK_NON_NULL) {
        if (!value) return 0;
    } else if ((flags & KW_MAP_RELEASE_EXPECTED) && value &&
            (uintptr_t)value == expected && epoch == kw_rcw_invalidation_epoch) {
        status |= KW_MAP_STATUS_MATCHED_EXPECTED;
    } else {
        return kw_map_status(status, hr);
    }
    *out = NULL;
    ((release)(*(void ***)value)[2])(value);
    return kw_map_status(status, hr);
}
#endif
