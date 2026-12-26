#pragma once
#include <string.h>

/* Four independent lanes compute the same UTF-16 polynomial as String.hashCode(). */
static inline uint32_t kw_type_name_hash(const WCHAR* text, uint32_t length) {
    uint32_t a = 0, b = 0, c = 0, d = 0;
    while (length >= 4) {
        const uint32_t stride = 31u * 31u * 31u * 31u;
        a = a * stride + text[0];
        b = b * stride + text[1];
        c = c * stride + text[2];
        d = d * stride + text[3];
        text += 4;
        length -= 4;
    }
    uint32_t hash = ((a * 31u + b) * 31u + c) * 31u + d;
    while (length--) hash = hash * 31u + *text++;
    return hash;
}

// A zero handle distinguishes a consumed hint from an owned hash result.
static inline uint32_t kw_match_type_name(HSTRING *owned, uint64_t first, uint32_t first_length,
        uint64_t second, uint32_t second_length) {
    HSTRING name = *owned;
    uint32_t length;
    const WCHAR* characters = WindowsGetStringRawBuffer(name, &length);
    size_t bytes = (size_t)length * sizeof(WCHAR);
    uint32_t match = 0;
    if (first && length == first_length && !memcmp(characters, (const void*)(uintptr_t)first, bytes)) match = 1;
    else if (second && length == second_length && !memcmp(characters, (const void*)(uintptr_t)second, bytes)) match = 2;
    if (!match) return kw_type_name_hash(characters, length);
    WindowsDeleteString(name);
    *owned = NULL;
    return match;
}
