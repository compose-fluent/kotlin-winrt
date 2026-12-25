/* Private Win64 bitcode, included once by winrtCom.def. Variadic double
 * arguments are duplicated into GPRs on this ABI. Bit-casting the first
 * three words therefore covers integer, pointer, float and double inputs
 * without FP conversion. Later arguments occupy identical stack slots. */
#include <stdarg.h>
typedef int32_t (*kw_method)(void *, ...);
typedef kotlin_winrt_query_result kw_result;
static inline double kw_bits(uint64_t bits) {
    double value;
    memcpy(&value, &bits, sizeof value);
    return value;
}

static __attribute__((noinline)) kw_result kw_unbox(kw_result box) {
    if ((int32_t)box[1] < 0 || !box[0]) return box;
    void *self = (void *)box[0];
    void **table = *(void ***)self;
    kw_result value = kotlin_winrt_reference_scalar_result(box[0], (uintptr_t)table[6]);
    if ((int32_t)value[1] < 0) return (kw_result){box[0], value[1]};
    ((kotlin_winrt_ref_count_function)table[2])(self);
    return (kw_result){value[0], value[1] | (UINT64_C(1) << 32)};
}

static inline uint64_t kw_record(uint64_t address, kw_result r) {
    uint32_t hr = r[1];
    memcpy((void *)address, &hr, 4);
    memcpy((void *)(address + 8), &r, 8);
    return address;
}

#define KW_PARAMS_0
#define KW_ARGS_0
#define KW_PARAMS_1 KW_PARAMS_0, uint64_t a0
#define KW_ARGS_1 KW_ARGS_0, kw_bits(a0)
#define KW_PARAMS_2 KW_PARAMS_1, uint64_t a1
#define KW_ARGS_2 KW_ARGS_1, kw_bits(a1)
#define KW_PARAMS_3 KW_PARAMS_2, uint64_t a2
#define KW_ARGS_3 KW_ARGS_2, kw_bits(a2)
#define KW_PARAMS_4 KW_PARAMS_3, uint64_t a3
#define KW_ARGS_4 KW_ARGS_3, a3
#define KW_PARAMS_5 KW_PARAMS_4, uint64_t a4
#define KW_ARGS_5 KW_ARGS_4, a4
#define KW_PARAMS_6 KW_PARAMS_5, uint64_t a5
#define KW_ARGS_6 KW_ARGS_5, a5
#define KW_PARAMS_7 KW_PARAMS_6, uint64_t a6
#define KW_ARGS_7 KW_ARGS_6, a6
#define KW_PARAMS_8 KW_PARAMS_7, uint64_t a7
#define KW_ARGS_8 KW_ARGS_7, a7
#define KW_PARAMS_9 KW_PARAMS_8, uint64_t a8
#define KW_ARGS_9 KW_ARGS_8, a8
#define KW_PARAMS_10 KW_PARAMS_9, uint64_t a9
#define KW_ARGS_10 KW_ARGS_9, a9
#define KW_PARAMS_11 KW_PARAMS_10, uint64_t a10
#define KW_ARGS_11 KW_ARGS_10, a10
#define KW_PARAMS_12 KW_PARAMS_11, uint64_t a11
#define KW_ARGS_12 KW_ARGS_11, a11
#define KW_PARAMS_13 KW_PARAMS_12, uint64_t a12
#define KW_ARGS_13 KW_ARGS_12, a12
#define KW_PARAMS_14 KW_PARAMS_13, uint64_t a13
#define KW_ARGS_14 KW_ARGS_13, a13
#define KW_PARAMS_15 KW_PARAMS_14, uint64_t a14
#define KW_ARGS_15 KW_ARGS_14, a14
#define KW_PARAMS_16 KW_PARAMS_15, uint64_t a15
#define KW_ARGS_16 KW_ARGS_15, a15
#define KW_PARAMS_17 KW_PARAMS_16, uint64_t a16
#define KW_ARGS_17 KW_ARGS_16, a16
#define KW_PARAMS_18 KW_PARAMS_17, uint64_t a17
#define KW_ARGS_18 KW_ARGS_17, a17
#define KW_PARAMS_19 KW_PARAMS_18, uint64_t a18
#define KW_ARGS_19 KW_ARGS_18, a18
#define KW_PARAMS_20 KW_PARAMS_19, uint64_t a19
#define KW_ARGS_20 KW_ARGS_19, a19

#define KW_METHOD ((kw_method)(*(void ***)self)[slot])
#define KW_SIGNATURE(n) void *self, uint64_t slot KW_PARAMS_##n
#define KW_SCALAR(n) \
static int32_t kw_hr_##n(KW_SIGNATURE(n)) { return KW_METHOD(self KW_ARGS_##n); } \
static kw_result kw_wide_##n(KW_SIGNATURE(n)) { \
    uint64_t out = 0; \
    int32_t hr = KW_METHOD(self KW_ARGS_##n, &out); \
    return (kw_result){out, (uint32_t)hr}; \
} \
static uint64_t kw_pack_##n(KW_SIGNATURE(n)) { \
    kw_result r = kw_wide_##n(self, slot KW_WORDS_##n); \
    return (r[1] << 32) | (uint32_t)r[0]; \
} \
static uint64_t kw_record_##n(KW_SIGNATURE(n), uint64_t record) { \
    return kw_record(record, kw_wide_##n(self, slot KW_WORDS_##n)); \
} \
static kw_result kw_ref_##n(KW_SIGNATURE(n)) { \
    return kw_unbox(kw_wide_##n(self, slot KW_WORDS_##n)); \
}
#define KW_WORDS_0
#define KW_WORDS_1 KW_WORDS_0, a0
#define KW_WORDS_2 KW_WORDS_1, a1
#define KW_WORDS_3 KW_WORDS_2, a2
#define KW_WORDS_4 KW_WORDS_3, a3
#define KW_WORDS_5 KW_WORDS_4, a4
#define KW_WORDS_6 KW_WORDS_5, a5
#define KW_WORDS_7 KW_WORDS_6, a6
#define KW_WORDS_8 KW_WORDS_7, a7
#define KW_WORDS_9 KW_WORDS_8, a8
#define KW_WORDS_10 KW_WORDS_9, a9
#define KW_WORDS_11 KW_WORDS_10, a10
#define KW_WORDS_12 KW_WORDS_11, a11
#define KW_WORDS_13 KW_WORDS_12, a12
#define KW_WORDS_14 KW_WORDS_13, a13
#define KW_WORDS_15 KW_WORDS_14, a14
#define KW_WORDS_16 KW_WORDS_15, a15
#define KW_WORDS_17 KW_WORDS_16, a16
#define KW_WORDS_18 KW_WORDS_17, a17
#define KW_WORDS_19 KW_WORDS_18, a18
#define KW_WORDS_20 KW_WORDS_19, a19
#define KW_ARITIES(X) X(0) X(1) X(2) X(3) X(4) X(5) X(6) X(7) X(8) X(9) X(10) X(11) X(12) X(13) X(14) X(15) X(16) X(17) X(18) X(19) X(20)
KW_ARITIES(KW_SCALAR)

/* The caller pins a terminated buffer for lengths >= 64, except for
 * the single-HSTRING HRESULT entry which accepts unterminated spans. */
typedef struct {
    uint32_t flags, length;
    uint64_t reserved;
    const WCHAR *text;
} kw_string;
_Static_assert(sizeof(kw_string) == sizeof(HSTRING_HEADER), "Win64 HSTRING header");

static inline uint64_t kw_borrow(kw_string *h, WCHAR *copy, uint32_t capacity,
                                 const WCHAR *text, uint32_t length) {
    if (!length) return 0;
    if (length < capacity) {
        memcpy(copy, text, length * sizeof(WCHAR));
        copy[length] = 0;
        text = copy;
    }
    *h = (kw_string){1, length, 0, text};
    return (uintptr_t)h;
}

static int32_t kw_single(void *self, uint64_t slot, uint64_t address, uint64_t length) {
    if ((uint32_t)length >= 256)
        return kotlin_winrt_call_owned_string_input(self, slot, (const WCHAR *)address, length);
    WCHAR copy[256];
    kw_string h;
    return KW_METHOD(self, kw_borrow(&h, copy, 256, (const WCHAR *)address, length));
}

#define KW_ARRAY_0
#define KW_ARRAY_1 KW_ARRAY_0, kw_bits(a[0])
#define KW_ARRAY_2 KW_ARRAY_1, kw_bits(a[1])
#define KW_ARRAY_3 KW_ARRAY_2, kw_bits(a[2])
#define KW_ARRAY_4 KW_ARRAY_3, a[3]
#define KW_ARRAY_5 KW_ARRAY_4, a[4]
#define KW_ARRAY_6 KW_ARRAY_5, a[5]
#define KW_ARRAY_7 KW_ARRAY_6, a[6]
#define KW_ARRAY_8 KW_ARRAY_7, a[7]
#define KW_ARRAY_9 KW_ARRAY_8, a[8]
#define KW_ARRAY_10 KW_ARRAY_9, a[9]
#define KW_ARRAY_11 KW_ARRAY_10, a[10]
#define KW_ARRAY_12 KW_ARRAY_11, a[11]
#define KW_ARRAY_13 KW_ARRAY_12, a[12]
#define KW_ARRAY_14 KW_ARRAY_13, a[13]
#define KW_ARRAY_15 KW_ARRAY_14, a[14]
#define KW_ARRAY_16 KW_ARRAY_15, a[15]
#define KW_ARRAY_17 KW_ARRAY_16, a[16]
#define KW_ARRAY_18 KW_ARRAY_17, a[17]
#define KW_ARRAY_19 KW_ARRAY_18, a[18]
#define KW_ARRAY_20 KW_ARRAY_19, a[19]
#define KW_ARRAY_21 KW_ARRAY_20, a[20]

/* One shared decoder. The count and string mask are constants carried by
 * each static entry. Win64 va_list addresses homogeneous eight-byte slots. */
static __attribute__((noinline)) kw_result kw_strings(void *self, uint64_t slot,
        uint32_t shape, int transport, va_list words) {
    uint64_t a[21], out = 0;
    kw_string headers[4];
    WCHAR copies[4][64];
    unsigned count = shape >> 20, strings = 0;
    for (unsigned i = 0; i < count; ++i) {
        uint64_t word = va_arg(words, uint64_t);
        if (shape & (1u << i)) {
            word = kw_borrow(&headers[strings], copies[strings], 64,
                             (const WCHAR *)word, va_arg(words, uint64_t));
            ++strings;
        }
        a[i] = word;
    }
    if (transport) a[count++] = (uintptr_t)&out;
    int32_t hr;
    switch (count) {
    case 1: hr = KW_METHOD(self KW_ARRAY_1); break;
    case 2: hr = KW_METHOD(self KW_ARRAY_2); break;
    case 3: hr = KW_METHOD(self KW_ARRAY_3); break;
    case 4: hr = KW_METHOD(self KW_ARRAY_4); break;
    case 5: hr = KW_METHOD(self KW_ARRAY_5); break;
    case 6: hr = KW_METHOD(self KW_ARRAY_6); break;
    case 7: hr = KW_METHOD(self KW_ARRAY_7); break;
    case 8: hr = KW_METHOD(self KW_ARRAY_8); break;
    case 9: hr = KW_METHOD(self KW_ARRAY_9); break;
    case 10: hr = KW_METHOD(self KW_ARRAY_10); break;
    case 11: hr = KW_METHOD(self KW_ARRAY_11); break;
    case 12: hr = KW_METHOD(self KW_ARRAY_12); break;
    case 13: hr = KW_METHOD(self KW_ARRAY_13); break;
    case 14: hr = KW_METHOD(self KW_ARRAY_14); break;
    case 15: hr = KW_METHOD(self KW_ARRAY_15); break;
    case 16: hr = KW_METHOD(self KW_ARRAY_16); break;
    case 17: hr = KW_METHOD(self KW_ARRAY_17); break;
    case 18: hr = KW_METHOD(self KW_ARRAY_18); break;
    case 19: hr = KW_METHOD(self KW_ARRAY_19); break;
    case 20: hr = KW_METHOD(self KW_ARRAY_20); break;
    case 21: hr = KW_METHOD(self KW_ARRAY_21); break;
    default: __builtin_unreachable();
    }
    kw_result r = {out, (uint32_t)hr};
    if (transport == 2) r[0] = kw_record(va_arg(words, uint64_t), r);
    return r;
}

#define KW_DECODE(n, m, t) \
    va_list words; va_start(words, slot); \
    kw_result r = kw_strings(self, slot, ((n) << 20) | (m), t, words); \
    va_end(words)
#define KW_VAR void *self, uint64_t slot, ...
#define KW_STRING(n, m) \
static int32_t kw_hr_##n##_##m(KW_VAR) { KW_DECODE(n,m,0); return r[1]; } \
static uint64_t kw_pack_##n##_##m(KW_VAR) { KW_DECODE(n,m,1); return (r[1] << 32) | (uint32_t)r[0]; } \
static uint64_t kw_record_##n##_##m(KW_VAR) { KW_DECODE(n,m,2); return r[0]; } \
static kw_result kw_wide_##n##_##m(KW_VAR) { KW_DECODE(n,m,3); return r; } \
static kw_result kw_ref_##n##_##m(KW_VAR) { KW_DECODE(n,m,3); return kw_unbox(r); }

#define KW_SHAPES(X) X(1,1) \
    X(2,1) X(2,2) X(2,3) \
    X(3,1) X(3,2) X(3,3) X(3,4) X(3,5) X(3,6) X(3,7) \
    X(4,1) X(4,2) X(4,3) X(4,4) X(4,5) X(4,6) X(4,7) X(4,8) X(4,9) X(4,10) X(4,11) X(4,12) X(4,13) X(4,14) X(4,15) \
    KW_SINGLE_5(X) \
    KW_SINGLE_6(X) \
    KW_SINGLE_7(X) \
    KW_SINGLE_8(X) \
    KW_SINGLE_9(X) \
    KW_SINGLE_10(X) \
    KW_SINGLE_11(X) \
    KW_SINGLE_12(X) \
    KW_SINGLE_13(X) \
    KW_SINGLE_14(X) \
    KW_SINGLE_15(X) \
    KW_SINGLE_16(X) \
    KW_SINGLE_17(X) \
    KW_SINGLE_18(X) \
    KW_SINGLE_19(X) \
    KW_SINGLE_20(X)
#define KW_SINGLE_5(X) X(5,1) X(5,2) X(5,4) X(5,8) X(5,16)
#define KW_SINGLE_6(X) X(6,1) X(6,2) X(6,4) X(6,8) X(6,16) X(6,32)
#define KW_SINGLE_7(X) X(7,1) X(7,2) X(7,4) X(7,8) X(7,16) X(7,32) X(7,64)
#define KW_SINGLE_8(X) X(8,1) X(8,2) X(8,4) X(8,8) X(8,16) X(8,32) X(8,64) X(8,128)
#define KW_SINGLE_9(X) X(9,1) X(9,2) X(9,4) X(9,8) X(9,16) X(9,32) X(9,64) X(9,128) X(9,256)
#define KW_SINGLE_10(X) X(10,1) X(10,2) X(10,4) X(10,8) X(10,16) X(10,32) X(10,64) X(10,128) X(10,256) X(10,512)
#define KW_SINGLE_11(X) X(11,1) X(11,2) X(11,4) X(11,8) X(11,16) X(11,32) X(11,64) X(11,128) X(11,256) X(11,512) X(11,1024)
#define KW_SINGLE_12(X) X(12,1) X(12,2) X(12,4) X(12,8) X(12,16) X(12,32) X(12,64) X(12,128) X(12,256) X(12,512) X(12,1024) X(12,2048)
#define KW_SINGLE_13(X) X(13,1) X(13,2) X(13,4) X(13,8) X(13,16) X(13,32) X(13,64) X(13,128) X(13,256) X(13,512) X(13,1024) X(13,2048) X(13,4096)
#define KW_SINGLE_14(X) X(14,1) X(14,2) X(14,4) X(14,8) X(14,16) X(14,32) X(14,64) X(14,128) X(14,256) X(14,512) X(14,1024) X(14,2048) X(14,4096) X(14,8192)
#define KW_SINGLE_15(X) X(15,1) X(15,2) X(15,4) X(15,8) X(15,16) X(15,32) X(15,64) X(15,128) X(15,256) X(15,512) X(15,1024) X(15,2048) X(15,4096) X(15,8192) X(15,16384)
#define KW_SINGLE_16(X) X(16,1) X(16,2) X(16,4) X(16,8) X(16,16) X(16,32) X(16,64) X(16,128) X(16,256) X(16,512) X(16,1024) X(16,2048) X(16,4096) X(16,8192) X(16,16384) X(16,32768)
#define KW_SINGLE_17(X) X(17,1) X(17,2) X(17,4) X(17,8) X(17,16) X(17,32) X(17,64) X(17,128) X(17,256) X(17,512) X(17,1024) X(17,2048) X(17,4096) X(17,8192) X(17,16384) X(17,32768) X(17,65536)
#define KW_SINGLE_18(X) X(18,1) X(18,2) X(18,4) X(18,8) X(18,16) X(18,32) X(18,64) X(18,128) X(18,256) X(18,512) X(18,1024) X(18,2048) X(18,4096) X(18,8192) X(18,16384) X(18,32768) X(18,65536) X(18,131072)
#define KW_SINGLE_19(X) X(19,1) X(19,2) X(19,4) X(19,8) X(19,16) X(19,32) X(19,64) X(19,128) X(19,256) X(19,512) X(19,1024) X(19,2048) X(19,4096) X(19,8192) X(19,16384) X(19,32768) X(19,65536) X(19,131072) X(19,262144)
#define KW_SINGLE_20(X) X(20,1) X(20,2) X(20,4) X(20,8) X(20,16) X(20,32) X(20,64) X(20,128) X(20,256) X(20,512) X(20,1024) X(20,2048) X(20,4096) X(20,8192) X(20,16384) X(20,32768) X(20,65536) X(20,131072) X(20,262144) X(20,524288)
KW_SHAPES(KW_STRING)
#define KW_ROW(n) {(uintptr_t)kw_hr_##n, (uintptr_t)kw_pack_##n, (uintptr_t)kw_record_##n, \
                   (uintptr_t)kw_wide_##n, (uintptr_t)kw_ref_##n},
#define KW_STRING_ROW(n,m) KW_ROW(n##_##m)

__attribute__((used))
int64_t kotlin_winrt_recipe_entry(int32_t transport, int32_t n, uint32_t mask) {
    static const uintptr_t scalar[][5] = { KW_ARITIES(KW_ROW) };
    static const uintptr_t strings[][5] = { KW_SHAPES(KW_STRING_ROW) };
    if (!mask) return scalar[n][transport];
    if (n == 1 && !transport) return (uintptr_t)kw_single;
    if (n <= 4) return strings[(1u << n) - 2 - n + mask][transport];
    if (mask & (mask - 1)) return 0;
    return strings[26 + n * (n - 1) / 2 - 10 + __builtin_ctz(mask)][transport];
}
