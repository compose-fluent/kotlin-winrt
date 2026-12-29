#pragma once
#include <objbase.h>
#include <stdint.h>
#include <string.h>

/* The WinRT owner needs a single agility decision. All three COM methods
 * may reenter Kotlin, so keep them in an ordinary cinterop call. A failing
 * GetUnmarshalClass returns its owned IMarshal for the caller's error boundary. */
static inline int32_t kw_probe_agility(uint64_t address, uint64_t *failed_marshal) {
    static const GUID agile = { 0x94ea2b94, 0xe9cc, 0x49e0, { 0xc0, 0xff, 0xee, 0x64, 0xca, 0x8f, 0x5b, 0x90 } };
    static const GUID marshal_iid = { 3, 0, 0, { 0xc0, 0, 0, 0, 0, 0, 0, 0x46 } };
    static const GUID unknown_iid = { 0, 0, 0, { 0xc0, 0, 0, 0, 0, 0, 0, 0x46 } };
    static const GUID ftm = { 0x33a, 0, 0, { 0xc0, 0, 0, 0, 0, 0, 0, 0x46 } };
    IUnknown *object = (IUnknown *)(uintptr_t)address;
    if (!object->lpVtbl || !object->lpVtbl->QueryInterface) return 1;
    IUnknown *found = NULL;
    if (SUCCEEDED(object->lpVtbl->QueryInterface(object, &agile, (void **)&found)) && found) {
        found->lpVtbl->Release(found);
        return 1;
    }
    IMarshal *marshal = NULL;
    if (FAILED(object->lpVtbl->QueryInterface(object, &marshal_iid, (void **)&marshal)) || !marshal) {
        return 0;
    }
    CLSID clsid = { 0 };
    HRESULT hr = marshal->lpVtbl->GetUnmarshalClass(marshal, &unknown_iid, NULL, MSHCTX_INPROC, NULL, MSHLFLAGS_NORMAL, &clsid);
    if (FAILED(hr)) { *failed_marshal = (uintptr_t)marshal; return hr; }
    marshal->lpVtbl->Release(marshal);
    return memcmp(&clsid, &ftm, sizeof(clsid)) == 0;
}
