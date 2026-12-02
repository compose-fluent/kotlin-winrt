#ifndef KOTLIN_WINRT_POINTER_CLEANER_H
#define KOTLIN_WINRT_POINTER_CLEANER_H

#include <stdbool.h>

/* Private Kotlin/Native 2.4 and 2.5 ABI. Included after the standard Cleaner layout in
 * winrtCom.def. Native payloads must never contain an unregistered managed pointer.
 * A promoted state is an ordinary retained ExternalRCRef, owned by this record.
 * CMS/PMCS collect non-heap thread roots synchronously in STW. The action is only
 * visible on its invoking thread; never reclaim it while executeAndRelease can
 * still hold it. Retire it until the next non-nested invocation on the same fiber.
 */
typedef struct kotlin_winrt_pointer_action {
    uintptr_t type_info_or_meta;
    void *owned;
    /* Promotion can retain state only while the cleaner is live. After its
     * invocation consumes that state, retirement owns this word until free. */
    union {
        void *state;
        struct kotlin_winrt_pointer_action *next_retired;
    };
} kotlin_winrt_pointer_action;

/* Each live record has a stable address, including across Kotlin GC and
 * late promotion. VirtualAlloc aligns a MinGW x64 page to at least 4096.
 * A retiring record recovers its page without a back-pointer in every action. */
#define KOTLIN_WINRT_ACTION_PAGE_BYTES 4096u
typedef struct kotlin_winrt_action_page kotlin_winrt_action_page;
typedef struct __attribute__((aligned(64))) {
    SRWLOCK lock;
    kotlin_winrt_action_page *available;
} kotlin_winrt_action_pool;
typedef struct {
    kotlin_winrt_action_pool *pool;
    kotlin_winrt_action_page *previous;
    kotlin_winrt_action_page *next;
    kotlin_winrt_pointer_action *first_free;
    unsigned issued;
    unsigned live;
} kotlin_winrt_action_page_header;
enum { kotlin_winrt_actions_per_page =
    (KOTLIN_WINRT_ACTION_PAGE_BYTES - sizeof(kotlin_winrt_action_page_header)) / sizeof(kotlin_winrt_pointer_action) };
struct kotlin_winrt_action_page {
    kotlin_winrt_action_page_header header;
    kotlin_winrt_pointer_action actions[kotlin_winrt_actions_per_page];
};
enum { kotlin_winrt_action_pool_count = 16 };
static kotlin_winrt_action_pool kotlin_winrt_action_pools[kotlin_winrt_action_pool_count];
static volatile LONG kotlin_winrt_next_action_pool;

static void kotlin_winrt_link_action_page(kotlin_winrt_action_page *page) {
    page->header.previous = NULL;
    page->header.next = page->header.pool->available;
    if (page->header.next) page->header.next->header.previous = page;
    page->header.pool->available = page;
}

static void kotlin_winrt_unlink_action_page(kotlin_winrt_action_page *page) {
    if (page->header.previous) page->header.previous->header.next = page->header.next;
    else page->header.pool->available = page->header.next;
    if (page->header.next) page->header.next->header.previous = page->header.previous;
}

struct kotlin_winrt_capture_free_blocks;
static void capture_free_external_blocks(struct kotlin_winrt_capture_free_blocks *blocks);

typedef struct {
    kotlin_winrt_action_pool *pool;
    kotlin_winrt_pointer_action *ready;
    struct kotlin_winrt_capture_free_blocks *capture_blocks;
} kotlin_winrt_action_reservation;

static DWORD kotlin_winrt_action_reservation_key = FLS_OUT_OF_INDEXES;

static kotlin_winrt_pointer_action *kotlin_winrt_refill_action_reservation(kotlin_winrt_action_reservation *reservation) {
    kotlin_winrt_action_pool *pool = reservation->pool;
    AcquireSRWLockExclusive(&pool->lock);
    kotlin_winrt_action_page *page = pool->available;
    if (!page) {
        ReleaseSRWLockExclusive(&pool->lock);
        page = VirtualAlloc(NULL, KOTLIN_WINRT_ACTION_PAGE_BYTES, MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE);
        if (!page) abort();
        page->header.pool = pool;
        AcquireSRWLockExclusive(&pool->lock);
        kotlin_winrt_link_action_page(page);
    }
    unsigned available = kotlin_winrt_actions_per_page - page->header.live;
    unsigned count = available < 16 ? available : 16;
    kotlin_winrt_pointer_action *head = NULL;
    for (unsigned i = 0; i < count; ++i) {
        kotlin_winrt_pointer_action *action = page->header.first_free;
        if (action) page->header.first_free = action->next_retired;
        else action = &page->actions[page->header.issued++];
        action->next_retired = head;
        head = action;
    }
    page->header.live += count;
    if (page->header.live == kotlin_winrt_actions_per_page) kotlin_winrt_unlink_action_page(page);
    ReleaseSRWLockExclusive(&pool->lock);
    return head;
}

static kotlin_winrt_pointer_action *kotlin_winrt_allocate_pointer_action(void) {
    kotlin_winrt_action_reservation *reservation = FlsGetValue(__atomic_load_n(&kotlin_winrt_action_reservation_key, __ATOMIC_ACQUIRE));
    if (!reservation) {
        reservation = calloc(1, sizeof(*reservation));
        if (!reservation) abort();
        unsigned index = (unsigned)InterlockedIncrement(&kotlin_winrt_next_action_pool) % kotlin_winrt_action_pool_count;
        reservation->pool = &kotlin_winrt_action_pools[index];
        if (!FlsSetValue(kotlin_winrt_action_reservation_key, reservation)) abort();
    }
    kotlin_winrt_pointer_action *action = reservation->ready;
    if (!action) action = kotlin_winrt_refill_action_reservation(reservation);
    reservation->ready = action->next_retired;
    return action;
}

static void kotlin_winrt_free_pointer_action(kotlin_winrt_pointer_action *action) {
    kotlin_winrt_action_page *page = (void *)((uintptr_t)action & ~(uintptr_t)(KOTLIN_WINRT_ACTION_PAGE_BYTES - 1u));
    kotlin_winrt_action_pool *pool = page->header.pool;
    AcquireSRWLockExclusive(&pool->lock);
    if (page->header.live-- == kotlin_winrt_actions_per_page) kotlin_winrt_link_action_page(page);
    if (page->header.live == 0) {
        kotlin_winrt_unlink_action_page(page);
        ReleaseSRWLockExclusive(&pool->lock);
        if (!VirtualFree(page, 0, MEM_RELEASE)) abort();
        return;
    }
    action->next_retired = page->header.first_free;
    page->header.first_free = action;
    ReleaseSRWLockExclusive(&pool->lock);
}

typedef struct {
    kotlin_winrt_pointer_action *pending;
    unsigned depth;
} kotlin_winrt_retired_pointer_actions;

static DWORD kotlin_winrt_pointer_actions_key = FLS_OUT_OF_INDEXES;

static void kotlin_winrt_free_retired_pointer_actions(kotlin_winrt_retired_pointer_actions *state) {
    kotlin_winrt_pointer_action *record = state->pending;
    state->pending = NULL;
    while (record) {
        kotlin_winrt_pointer_action *next = record->next_retired;
        if (record->owned) abort();
        kotlin_winrt_free_pointer_action(record);
        record = next;
    }
}

/* Thread teardown can follow Kotlin runtime/TLS teardown. Do not enter Kotlin
 * or read compiler TLS here; only free the native records supplied by FLS. */
static void __stdcall kotlin_winrt_pointer_actions_thread_exit(void *value) {
    kotlin_winrt_retired_pointer_actions *state = value;
    if (state->depth != 0) abort();
    kotlin_winrt_free_retired_pointer_actions(state);
    free(state);
}

/* Unissued slots from at most one page remain reserved for this producer.
 * Fiber teardown can run after Kotlin and compiler TLS have been destroyed. */
static void __stdcall kotlin_winrt_release_action_reservation(void *value) {
    kotlin_winrt_action_reservation *reservation = value;
    kotlin_winrt_pointer_action *action = reservation->ready;
    while (action) {
        kotlin_winrt_pointer_action *next = action->next_retired;
        kotlin_winrt_free_pointer_action(action);
        action = next;
    }
    if (reservation->capture_blocks) capture_free_external_blocks(reservation->capture_blocks);
    free(reservation);
}

__attribute__((used))
bool kotlin_winrt_initialize_pointer_finalizers(void) {
    kotlin_winrt_pointer_actions_key = FlsAlloc(kotlin_winrt_pointer_actions_thread_exit);
    if (kotlin_winrt_pointer_actions_key == FLS_OUT_OF_INDEXES) return false;
    DWORD reservation_key = FlsAlloc(kotlin_winrt_release_action_reservation);
    if (reservation_key != FLS_OUT_OF_INDEXES) {
        __atomic_store_n(&kotlin_winrt_action_reservation_key, reservation_key, __ATOMIC_RELEASE);
        return true;
    }
    FlsFree(kotlin_winrt_pointer_actions_key);
    return false;
}

__attribute__((used))
void *kotlin_winrt_pointer_finalizer_type(void *prototype) {
    uintptr_t header = *(uintptr_t *)prototype & ~(uintptr_t)3;
    const kotlin_winrt_cleaner_type_prefix *type;
    __builtin_memcpy(&type, (const void *)header, sizeof(type));
    return type->instance_size == sizeof(uintptr_t) && type->object_offsets_count == 0 ? (void *)type : NULL;
}

__attribute__((used))
void *kotlin_winrt_create_pointer_cleaner(void *cleaner_type, void *action_type, void *owned, void **result) {
    kotlin_winrt_pointer_action *action = kotlin_winrt_allocate_pointer_action();
    action->type_info_or_meta = (uintptr_t)action_type | 1;
    action->owned = owned;
    action->state = NULL;
    kotlin_winrt_cleaner_record *cleaner = AllocInstance(cleaner_type, result);
    /* Permanent external handle: the action itself needs no external GC root. */
    cleaner->action = (void *)((uintptr_t)action | 1);
    return cleaner;
}

__attribute__((used))
void *kotlin_winrt_pointer_cleaner_record(kotlin_winrt_cleaner_record *cleaner) {
    return (void *)((uintptr_t)cleaner->action & ~(uintptr_t)1);
}

__attribute__((used))
bool kotlin_winrt_promote_pointer_cleaner(kotlin_winrt_pointer_action *action, void *state) {
    void *expected = NULL;
    return __atomic_compare_exchange_n(&action->state, &expected, state, 0, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE);
}

__attribute__((used))
bool kotlin_winrt_claim_pointer_cleaner(kotlin_winrt_pointer_action *action) {
    /* After promotion the managed dispose-once word owns the release. A closer
     * that already read this record may finish before the support clears it. */
    if (__atomic_load_n(&action->state, __ATOMIC_ACQUIRE)) return true;
    return __atomic_exchange_n(&action->owned, NULL, __ATOMIC_ACQ_REL) != NULL;
}

__attribute__((used))
kotlin_winrt_retired_pointer_actions *kotlin_winrt_begin_pointer_finalizer(void) {
    // Windows owns this state until fiber teardown. A nested COM call can run
    // another fiber on the same thread before this invocation returns.
    kotlin_winrt_retired_pointer_actions *state = FlsGetValue(kotlin_winrt_pointer_actions_key);
    if (!state) {
        state = malloc(sizeof(kotlin_winrt_retired_pointer_actions));
        if (!state) abort();
        state->pending = NULL;
        state->depth = 0;
        if (!FlsSetValue(kotlin_winrt_pointer_actions_key, state)) abort();
    }
    if (state->depth++ == 0) kotlin_winrt_free_retired_pointer_actions(state);
    return state;
}

__attribute__((used))
void *kotlin_winrt_take_pointer_finalizer_state(kotlin_winrt_pointer_action *action) {
    void *state = __atomic_exchange_n(&action->state, NULL, __ATOMIC_ACQ_REL);
    if (state) action->owned = NULL;
    return state;
}

__attribute__((used))
void *kotlin_winrt_take_pointer_finalizer_pointer(kotlin_winrt_pointer_action *action) {
    return __atomic_exchange_n(&action->owned, NULL, __ATOMIC_ACQ_REL);
}

__attribute__((used))
void kotlin_winrt_retire_pointer_finalizer(
    kotlin_winrt_pointer_action *action, kotlin_winrt_retired_pointer_actions *state) {
    if (!state || state->depth == 0 || action->owned || action->state) abort();
    action->next_retired = state->pending;
    state->pending = action;
    --state->depth;
}
#endif
