// ART 符号解析：先 dlsym，失败再手动走 ELF .dynsym。
//
// LSPlant 需要 libart.so 里的一批隐藏符号（PrettyMethod / ArtMethod::RegisterNative /
// Runtime::instance_ …）。Android 10+ 这些是 GLOBAL DEFAULT，正常 dlsym 就能拿到；
// 拿不到时退回读内存里的 ELF 动态段，按名字线性扫 .dynsym。
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <link.h>
#include <cstring>
#include <cstdio>
#include <string>
#include <vector>

namespace {
constexpr char kTag[] = "KdKitZygisk";

void *gArtHandle = nullptr;
uintptr_t gArtBase = 0;

// 从 /proc/self/maps 找 libart.so 的加载基址（offset==0 的那一段）。
uintptr_t findLibartBase() {
    FILE *f = fopen("/proc/self/maps", "re");
    if (!f) return 0;
    char line[512];
    uintptr_t base = 0;
    while (fgets(line, sizeof(line), f)) {
        if (!strstr(line, "libart.so")) continue;
        unsigned long start = 0, off = 0;
        if (sscanf(line, "%lx-%*lx %*s %lx", &start, &off) == 2 && off == 0) {
            base = start;
            break;
        }
    }
    fclose(f);
    return base;
}

// 在内存镜像里按名字扫 .dynsym。返回符号地址（已加基址）。
void *scanDynsym(uintptr_t base, const char *name) {
    if (!base) return nullptr;
    auto *eh = reinterpret_cast<Elf64_Ehdr *>(base);
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0) return nullptr;
    auto *ph = reinterpret_cast<Elf64_Phdr *>(base + eh->e_phoff);
    uintptr_t dyn = 0, dynsz = 0;
    for (int i = 0; i < eh->e_phnum; ++i) {
        if (ph[i].p_type == PT_DYNAMIC) {
            dyn = base + ph[i].p_vaddr;
            dynsz = ph[i].p_memsz;
        }
    }
    if (!dyn) return nullptr;
    uintptr_t symtab = 0, strtab = 0, hash = 0, gnuHash = 0;
    for (auto *d = reinterpret_cast<Elf64_Dyn *>(dyn); d->d_tag != DT_NULL; ++d) {
        switch (d->d_tag) {
            case DT_SYMTAB: symtab = base + d->d_un.d_ptr; break;
            case DT_STRTAB: strtab = base + d->d_un.d_ptr; break;
            case DT_HASH: hash = base + d->d_un.d_ptr; break;
            case DT_GNU_HASH: gnuHash = base + d->d_un.d_ptr; break;
        }
    }
    if (!symtab || !strtab) return nullptr;
    // 符号条数：DT_HASH 的第 2 个字就是 nchain。
    uint32_t count = 0;
    if (hash) {
        count = reinterpret_cast<uint32_t *>(hash)[1];
    } else if (gnuHash) {
        // GNU_HASH 没有直接的总数，按 bucket/chain 反推最大值。
        auto *gh = reinterpret_cast<uint32_t *>(gnuHash);
        uint32_t nbuckets = gh[0], symoff = gh[1], bloomSize = gh[2];
        auto *buckets = gh + 4 + bloomSize * 2;
        auto *chain = buckets + nbuckets;
        uint32_t maxSym = 0;
        for (uint32_t i = 0; i < nbuckets; ++i) {
            if (buckets[i] > maxSym) maxSym = buckets[i];
        }
        if (maxSym < symoff) return nullptr;
        uint32_t idx = maxSym;
        while (true) {
            uint32_t h = chain[idx - symoff];
            if (h & 1u) break;
            ++idx;
            if (idx > 400000) break;
        }
        count = idx + 1;
    }
    if (!count || count > 400000) return nullptr;
    auto *syms = reinterpret_cast<Elf64_Sym *>(symtab);
    const char *strs = reinterpret_cast<const char *>(strtab);
    for (uint32_t i = 0; i < count; ++i) {
        if (syms[i].st_name == 0) continue;
        if (strcmp(strs + syms[i].st_name, name) != 0) continue;
        if (syms[i].st_value == 0) continue;
        return reinterpret_cast<void *>(base + syms[i].st_value);
    }
    return nullptr;
}
} // namespace

// 给 LSPlant 用的解析器：先 dlsym，再手动扫。
void *kdkit_art_symbol_resolver(const char *name, size_t len, bool prefix) {
    std::string n(name, len);
    if (!gArtHandle) {
        gArtHandle = dlopen("libart.so", RTLD_NOW | RTLD_NOLOAD);
        if (!gArtHandle) gArtHandle = dlopen("libart.so", RTLD_NOW);
        gArtBase = findLibartBase();
        __android_log_print(ANDROID_LOG_INFO, kTag, "libart handle=%p base=0x%lx",
                            gArtHandle, (unsigned long) gArtBase);
    }
    if (!prefix && gArtHandle) {
        if (void *p = dlsym(gArtHandle, n.c_str())) return p;
    }
    if (!prefix) {
        if (void *p = scanDynsym(gArtBase, n.c_str())) return p;
    } else {
        // 前缀解析：扫 .dynstr，找第一个以该前缀开头的名字。
        if (gArtBase) {
            auto *eh = reinterpret_cast<Elf64_Ehdr *>(gArtBase);
            if (memcmp(eh->e_ident, ELFMAG, SELFMAG) == 0) {
                auto *ph = reinterpret_cast<Elf64_Phdr *>(gArtBase + eh->e_phoff);
                uintptr_t dyn = 0;
                for (int i = 0; i < eh->e_phnum; ++i) {
                    if (ph[i].p_type == PT_DYNAMIC) dyn = gArtBase + ph[i].p_vaddr;
                }
                uintptr_t strtab = 0;
                size_t strsz = 0;
                if (dyn) {
                    for (auto *d = reinterpret_cast<Elf64_Dyn *>(dyn); d->d_tag != DT_NULL; ++d) {
                        if (d->d_tag == DT_STRTAB) strtab = gArtBase + d->d_un.d_ptr;
                        if (d->d_tag == DT_STRSZ) strsz = d->d_un.d_val;
                    }
                }
                if (strtab && strsz) {
                    const char *s = reinterpret_cast<const char *>(strtab);
                    size_t off = 0;
                    while (off + n.size() < strsz) {
                        const char *cur = s + off;
                        size_t l = strlen(cur);
                        if (l >= n.size() && n.compare(0, n.size(), cur, n.size()) == 0) {
                            return scanDynsym(gArtBase, cur);
                        }
                        off += l + 1;
                    }
                }
            }
        }
    }
    __android_log_print(ANDROID_LOG_WARN, kTag, "art symbol miss: %s%s", prefix ? "prefix:" : "", n.c_str());
    return nullptr;
}
