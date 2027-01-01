#include <stddef.h>
#include <stdint.h>

// Public Android arm64 linker types used by dl_iterate_phdr.
struct ProgramHeader {
    uint32_t type, flags;
    uint64_t offset, vaddr, paddr, file_size, memory_size, alignment;
};
struct LibraryInfo {
    uintptr_t base;
    const char *name;
    const struct ProgramHeader *headers;
    uint16_t count;
};
extern int dl_iterate_phdr(int (*callback)(struct LibraryInfo *, size_t, void *), void *data);
extern int __android_log_write(int priority, const char *tag, const char *message);
extern int mlock(const void *address, size_t length);
extern int munlock(const void *address, size_t length);
extern int getpagesize(void);

typedef int (*Hook)(void *, void *, void **);
struct NativeApi { uint32_t version; Hook hook; int (*unhook)(void *); };
typedef void (*LibraryLoaded)(const char *, void *);

static Hook install_hook;
static int install_started;
void *original_predicate __attribute__((visibility("hidden")));
extern void gesture_predicate(void) __attribute__((visibility("hidden")));

// These launcher builds share the predicate instructions and field layout.
static const uint32_t predicate_code[] = {
    0xa9bf79fd, 0xaa0f03fd, 0xd10021ef, 0xf9400fa0, 0xb8417001, 0x8b1c8021,
    0xf9400ba0, 0xf840b002, 0xf81f83a2, 0xb840f020, 0x8b1c8000, 0xaa0003e1,
    0x9400000a, 0xf85f83a1, 0x8a000022, 0xb5000062, 0x9100c2c0, 0x14000002,
    0x910082c0, 0xaa1d03ef, 0xa8c179fd, 0xd65f03c0
};
struct LauncherLayout {
    uintptr_t predicate_offset;
    uintptr_t double_click_pool_offset;
    uint32_t option_class_id;
};

static const struct LauncherLayout launcher_layouts[] = {
    {0x1462104, 343520, 3874}, // 8.01.02.8602
    {0x1461f24, 343520, 3874}, // 8.01.02.8607
    {0x14ac764, 349424, 3928}, // 8.01.02.9209
    {0x142ed08, 349544, 3929}, // 8.01.02.9226
    {0x140eec4, 349672, 3929}, // 8.01.02.9239
    {0x141a4d4, 349656, 3929}, // 8.01.02.9248
    {0x141a0cc, 349616, 3929}, // 8.01.02.9258 and 8.01.02.9259
    {0x15b2834, 363960, 3964}, // 8.01.02.9261
    {0x141a3fc, 349656, 3929}, // 8.01.02.9263
    {0x150b4e4, 374984, 3973}, // 8.01.03.308
    {0x150a960, 374872, 3973}, // 8.01.03.311
    {0x168f544, 387264, 4006}, // 8.01.03.330
    {0x168d2e4, 387208, 4007}, // 8.01.03.338
    {0x168d480, 387248, 4007}, // 8.01.03.343
    {0x16b3610, 405440, 4040}, // 8.01.03.1029
    {0x16b1a3c, 405440, 4040}, // 8.01.03.1032
    {0x16b18a0, 405456, 4040}, // 8.01.03.1036
    {0x1762a1c, 411480, 4068}, // 8.01.03.1383
    {0x14a21b0, 383056, 3892}, // 8.01.03.1675
};

static const struct LauncherLayout *active_layout;

struct PredicateMatch {
    const uint32_t *entry;
    const struct LauncherLayout *layout;
};

static int equals(const char *left, const char *right) {
    while (*left == *right && *right != '\0') {
        ++left;
        ++right;
    }
    return *left == *right;
}

static int is_dart_image(const char *path) {
    if (path == NULL) return 0;
    const char *name = path;
    for (; *path != '\0'; ++path) if (*path == '/') name = path + 1;
    return equals(name, "libapp.so");
}

static uint32_t load_word(uintptr_t address) {
    uint32_t value;
    __builtin_memcpy(&value, (const void *)address, sizeof(value));
    return value;
}

static uintptr_t load_pointer(uintptr_t address) {
    uintptr_t value;
    __builtin_memcpy(&value, (const void *)address, sizeof(value));
    return value;
}

static uintptr_t object_field(uintptr_t object, unsigned offset, uintptr_t heap) {
    return (heap << 32) + load_word(object + offset);
}

static uint32_t class_id(uintptr_t object) {
    return load_word(object - 1) >> 12;
}

static int dart_string_is(uintptr_t object, uintptr_t reference,
                          const char *text, unsigned length) {
    if (!(object & 1) || !(reference & 1) || class_id(object) != class_id(reference)
            || load_word(object + 7) != 2 * length) return 0;
    const char *characters = (const char *)(object + 15);
    for (unsigned i = 0; i < length; ++i) if (characters[i] != text[i]) return 0;
    return 1;
}

__attribute__((visibility("hidden")))
int allow_voice_double_tap(uintptr_t option, uintptr_t closure, uintptr_t heap, uintptr_t pool) {
    const struct LauncherLayout *layout = __atomic_load_n(&active_layout, __ATOMIC_ACQUIRE);
    if (layout == NULL || !(option & 1) || !(closure & 1)
            || class_id(option) != layout->option_class_id) return 0;
    if (load_pointer(option + 11) != 2) return 0;
    uintptr_t context = object_field(closure, 23, heap);
    if (!(context & 1)) return 0;
    uintptr_t reference = load_pointer(pool + layout->double_click_pool_offset);
    if (!dart_string_is(reference, reference, "NavDoubleClick", 14)) return 0;
    uintptr_t trigger = object_field(context, 15, heap);
    uintptr_t entity = object_field(option, 7, heap);
    return dart_string_is(trigger, reference, "NavDoubleClick", 14)
        && dart_string_is(entity, reference, "VoiceAssistantVoiceInput", 24);
}

static int find_predicate(struct LibraryInfo *image, size_t size, void *result) {
    if (size < offsetof(struct LibraryInfo, count) + sizeof(image->count)
            || !is_dart_image(image->name)) return 0;
    struct PredicateMatch *match = result;
    for (unsigned i = 0; i < image->count; ++i) {
        const struct ProgramHeader *segment = image->headers + i;
        if (segment->type != 1 || (segment->flags & 5) != 5
                || segment->memory_size < sizeof(predicate_code)) continue;
        for (unsigned j = 0; j < sizeof(launcher_layouts) / sizeof(launcher_layouts[0]); ++j) {
            const struct LauncherLayout *layout = launcher_layouts + j;
            uintptr_t offset = layout->predicate_offset;
            if (offset < segment->vaddr
                    || offset - segment->vaddr > segment->memory_size - sizeof(predicate_code)) continue;
            const uint32_t *entry = (const uint32_t *)(image->base + offset);
            unsigned k = 0;
            while (k < sizeof(predicate_code) / sizeof(predicate_code[0])
                    && entry[k] == predicate_code[k]) ++k;
            if (k != sizeof(predicate_code) / sizeof(predicate_code[0])) continue;
            match->entry = entry;
            match->layout = layout;
            return 1;
        }
    }
    return 1;
}

static void install_if_mapped(void) {
    if (__atomic_load_n(&install_started, __ATOMIC_ACQUIRE)) return;
    struct PredicateMatch match = {0};
    int found = dl_iterate_phdr(find_predicate, &match);
    if (!found) return;
    if (__atomic_exchange_n(&install_started, 1, __ATOMIC_ACQ_REL)) return;
    const char *tag = "NavXiaoAiRestore";
    const uint32_t *target = match.entry;
    if (target == NULL) {
        __android_log_write(5, tag, "Launcher Dart image does not match the verified build");
        return;
    }
    // Retain the patched page when the launcher trims clean executable pages.
    const size_t page_size = getpagesize();
    const uintptr_t page = (uintptr_t)target & ~(page_size - 1);
    const size_t span = ((uintptr_t)target - page + 32 > page_size) ? 2 * page_size : page_size;
    if (mlock((const void *)page, span) != 0) {
        __android_log_write(5, tag, "Launcher hook page could not be locked");
        return;
    }
    __atomic_store_n(&active_layout, match.layout, __ATOMIC_RELEASE);
    if (install_hook((void *)target, (void *)gesture_predicate, &original_predicate) != 0
            || original_predicate == NULL) {
        munlock((const void *)page, span);
        __android_log_write(5, tag, "Launcher settings hook could not be installed");
        return;
    }
    __android_log_write(4, tag, "Launcher native double tap settings option installed");
}

static void library_loaded(const char *name, void *handle) {
    (void)handle;
    if (is_dart_image(name)) install_if_mapped();
}

__attribute__((visibility("default")))
LibraryLoaded native_init(const struct NativeApi *api) {
    if (api == NULL || api->hook == NULL) return NULL;
    install_hook = api->hook;
    __android_log_write(4, "NavXiaoAiRestore", "Launcher native settings payload initialized");
    install_if_mapped();
    return library_loaded;
}
