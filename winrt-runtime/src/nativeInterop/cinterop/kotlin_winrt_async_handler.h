#pragma once
#include "com_agility.h"
#include <oleauto.h>

/* payload is owned except for DONE. Keep HRESULT separate from the status
 * so a failed getter that wrote Completed cannot trigger GetResults. */
typedef struct { uint64_t payload; int32_t hr, status; } kw_async_result;
typedef HRESULT (STDMETHODCALLTYPE *kw_async_get)(void *, void *);
typedef HRESULT (STDMETHODCALLTYPE *kw_async_arg)(void *, uint32_t, void *);
typedef HRESULT (STDMETHODCALLTYPE *kw_async_void)(void *);

static inline void kw_async_drop_failed(IUnknown *aux) {
    if (!aux) return;
    IErrorInfo *saved = NULL;
    GetErrorInfo(0, &saved);
    aux->lpVtbl->Release(aux);
    SetErrorInfo(0, saved);
    if (saved) saved->lpVtbl->Release(saved);
}

static inline kw_async_result kw_async_call(uint64_t receiver, int32_t slot, uint32_t arg,
        int32_t has_arg, int32_t scalar, int32_t allow_complete) {
    static const GUID info_iid = { 0x36, 0, 0, { 0xc0, 0, 0, 0, 0, 0, 0, 0x46 } };
    void *self = (void *)(uintptr_t)receiver;
    void *method = (*(void ***)self)[slot];
    IUnknown *op = NULL;
    HRESULT hr = has_arg ? ((kw_async_arg)method)(self, arg, &op) : ((kw_async_get)method)(self, &op);
    if (FAILED(hr) || !op) return (kw_async_result){ (uintptr_t)op, hr, -6 };

    uint64_t failed = 0;
    int32_t agile = kw_probe_agility((uintptr_t)op, &failed);
    if (agile < 0) {
        kw_async_drop_failed((IUnknown *)(uintptr_t)failed);
        return (kw_async_result){ (uintptr_t)op, agile, -5 };
    }
    if (!agile || !allow_complete)
        return (kw_async_result){ (uintptr_t)op, 0, agile ? -2 : -1 };

    IUnknown *info = NULL;
    hr = op->lpVtbl->QueryInterface(op, &info_iid, (void **)&info);
    int32_t status = 0;
    if (SUCCEEDED(hr)) hr = info ? ((kw_async_get)(*(void ***)info)[7])(info, &status) : E_POINTER;
    if (FAILED(hr)) {
        kw_async_drop_failed(info);
        return (kw_async_result){ (uintptr_t)op, hr, -5 };
    }
    info->lpVtbl->Release(info);
    if (status != 1) return (kw_async_result){ (uintptr_t)op, 0, status < 0 ? 4 : status };

    uint64_t bits = 0;
    method = (*(void ***)op)[8];
    hr = scalar ? ((kw_async_get)method)(op, &bits) : ((kw_async_void)method)(op);
    if (FAILED(hr)) return (kw_async_result){ (uintptr_t)op, hr, -4 };
    op->lpVtbl->Release(op);
    return (kw_async_result){ bits, 0, -3 };
}

typedef void (STDMETHODCALLTYPE *kw_async_callback)(int64_t, int32_t, int32_t, uint64_t, int32_t);
typedef struct kw_handler kw_handler;
typedef struct {
    HRESULT (STDMETHODCALLTYPE *query)(kw_handler *, const GUID *, void **);
    ULONG (STDMETHODCALLTYPE *add)(kw_handler *);
    ULONG (STDMETHODCALLTYPE *drop)(kw_handler *);
    HRESULT (STDMETHODCALLTYPE *invoke)(kw_handler *, void *, int32_t);
} kw_handler_table;

struct kw_handler {
    const kw_handler_table *table;
    volatile LONG64 refs;
    uint64_t iid[2];
    volatile LONG64 id;
    /* Different JVM class loaders can share this DLL. */
    kw_async_callback callback;
    int32_t mode; /* 0 action, 1 scalar, 2 Kotlin reader */
};
static kw_handler *volatile kw_fast_idle = NULL;
static SRWLOCK kw_idle_gate = SRWLOCK_INIT;
static kw_handler *kw_idle[32];
static unsigned kw_idle_count;

static ULONG STDMETHODCALLTYPE kw_handler_add(kw_handler *h) {
    return (ULONG)InterlockedIncrement64(&h->refs);
}
static HRESULT STDMETHODCALLTYPE kw_handler_query(kw_handler *h, const GUID *iid, void **out) {
    static const GUID unknown_iid = { 0, 0, 0, { 0xc0, 0, 0, 0, 0, 0, 0, 0x46 } };
    static const GUID agile = { 0x94ea2b94, 0xe9cc, 0x49e0, { 0xc0, 0xff, 0xee, 0x64, 0xca, 0x8f, 0x5b, 0x90 } };
    if (!out) return E_POINTER;
    *out = NULL;
    if (memcmp(iid, h->iid, 16) && memcmp(iid, &unknown_iid, 16) && memcmp(iid, &agile, 16))
        return E_NOINTERFACE;
    kw_handler_add(h);
    *out = h;
    return S_OK;
}
static ULONG STDMETHODCALLTYPE kw_handler_drop(kw_handler *h) {
    LONG64 count = InterlockedDecrement64(&h->refs);
    if (!count) {
        LONG64 id = InterlockedExchange64(&h->id, 0);
        if (id) h->callback(id, -1, 0, 0, 0);
        if (!InterlockedCompareExchangePointer((PVOID volatile *)&kw_fast_idle, h, NULL)) return 0;
        AcquireSRWLockExclusive(&kw_idle_gate);
        if (kw_idle_count < 32) {
            kw_idle[kw_idle_count++] = h;
            h = NULL;
        }
        ReleaseSRWLockExclusive(&kw_idle_gate);
        if (h) HeapFree(GetProcessHeap(), 0, h);
    }
    return (ULONG)count;
}
static HRESULT STDMETHODCALLTYPE kw_handler_invoke(kw_handler *h, void *sender, int32_t status) {
    if (status) {
        LONG64 id = InterlockedExchange64(&h->id, 0);
        if (id && status == 1 && sender && h->mode <= 1) {
            void *method = (*(void ***)sender)[8];
            uint64_t bits = 0;
            HRESULT hr = h->mode ? ((kw_async_get)method)(sender, &bits) : ((kw_async_void)method)(sender);
            /* The callback consumes restricted error info on this thread. */
            h->callback(id, status, hr, bits, 1);
        } else if (id) {
            h->callback(id, status, 0, 0, 0);
        }
    }
    return S_OK;
}
static inline int32_t kw_async_register(uint64_t address, uint64_t lo, uint64_t hi, int64_t id, uint64_t callback, int32_t mode) {
    static const kw_handler_table table = { kw_handler_query, kw_handler_add, kw_handler_drop, kw_handler_invoke };
    kw_handler *h = (kw_handler *)InterlockedExchangePointer((PVOID volatile *)&kw_fast_idle, NULL);
    if (!h) {
        AcquireSRWLockExclusive(&kw_idle_gate);
        if (kw_idle_count) h = kw_idle[--kw_idle_count];
        ReleaseSRWLockExclusive(&kw_idle_gate);
    }
    if (!h) h = (kw_handler *)HeapAlloc(GetProcessHeap(), 0, sizeof(*h));
    if (!h) return E_OUTOFMEMORY;
    h->table = &table;
    h->refs = 1;
    h->iid[0] = lo;
    h->iid[1] = hi;
    h->id = id;
    h->mode = mode;
    h->callback = (kw_async_callback)(uintptr_t)callback;
    void *op = (void *)(uintptr_t)address;
    HRESULT hr = ((kw_async_get)(*(void ***)op)[6])(op, h);
    if (FAILED(hr)) InterlockedExchange64(&h->id, 0);
    kw_handler_drop(h);
    return hr;
}
