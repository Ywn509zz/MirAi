/*
    MirAi : correctif Bluetooth pour les AirPods, repris de LibrePods (GPL-3.0).
    Accroché dans le processus Bluetooth par Vector (API native) : il autorise le canal L2CAP
    d'Apple (mode « basique » refusé par la pile d'Android) et, si demandé, annonce le téléphone
    comme un appareil Apple (Device ID 0x004C) pour le passage automatique entre iPhone et Android.

    LibrePods - AirPods liberated from Apple’s ecosystem
    Copyright (C) 2025 LibrePods contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/

#include <android/log.h>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>
#include <elf.h>
#include <atomic>
#include <sys/system_properties.h>

#include "l2c_fcr_hook.h"

extern "C" {
#include "xz.h"
}

#define LOG_TAG "MiraiBt"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static HookFunType hook_func = nullptr;

static uint8_t (*original_l2c_fcr_chk_chan_modes)(void *) = nullptr;

static tBTA_STATUS (*original_BTA_DmSetLocalDiRecord)(tSDP_DI_RECORD *, uint32_t *) = nullptr;

static std::atomic<bool> enableSdpHook(true);

// Appelée à chaque ouverture de canal L2CAP : pas de journal ici (trop fréquent).
uint8_t fake_l2c_fcr_chk_chan_modes(void *p_ccb) {
    if (original_l2c_fcr_chk_chan_modes)
        original_l2c_fcr_chk_chan_modes(p_ccb);
    return 1;
}

tBTA_STATUS fake_BTA_DmSetLocalDiRecord(tSDP_DI_RECORD *p_device_info, uint32_t *p_handle) {
    if (!original_BTA_DmSetLocalDiRecord) return BTA_FAILURE;
    if (p_device_info && enableSdpHook.load(std::memory_order_relaxed)) {
        LOGI("Device ID : annoncé comme Apple (0x004C)");
        p_device_info->vendor = 0x004C;
        p_device_info->vendor_id_source = 0x0001;
    }
    return original_BTA_DmSetLocalDiRecord(p_device_info, p_handle);
}

static bool decompressXZ(const uint8_t *input, size_t input_size, std::vector<uint8_t> &output) {

    LOGI("decompressXZ called with input_size: %zu", input_size);

    xz_crc32_init();
#ifdef XZ_USE_CRC64
    xz_crc64_init();
#endif

    struct xz_dec *dec = xz_dec_init(XZ_DYNALLOC, 64U << 20);
    if (!dec) {
        LOGE("decompressXZ: xz_dec_init failed");
        return false;
    }
    LOGI("decompressXZ: xz_dec_init succeeded");

    struct xz_buf buf{};
    buf.in = input;
    buf.in_pos = 0;
    buf.in_size = input_size;

    output.resize(input_size * 8);

    buf.out = output.data();
    buf.out_pos = 0;
    buf.out_size = output.size();

    LOGI("decompressXZ: entering decompression loop");
    while (true) {
        LOGI("decompressXZ: xz_dec_run iteration, buf.in_pos: %zu, buf.out_pos: %zu", buf.in_pos,
             buf.out_pos);
        enum xz_ret ret = xz_dec_run(dec, &buf);

        LOGI("decompressXZ: xz_dec_run returned %d", ret);

        if (ret == XZ_STREAM_END)
            break;

        if (ret != XZ_OK) {
            LOGE("decompressXZ: xz_dec_run error");
            xz_dec_end(dec);
            return false;
        }

        if (buf.out_pos == buf.out_size) {
            size_t old = output.size();
            LOGI("decompressXZ: resizing output to %zu", old * 2);
            output.resize(old * 2);
            buf.out = output.data();
            buf.out_size = output.size();
        }
    }

    output.resize(buf.out_pos);
    xz_dec_end(dec);
    LOGI("decompressXZ: decompression successful, output size: %zu", output.size());
    return true;
}

/*
 * Chemin et adresse de chargement d'une bibliothèque, en un seul passage dans /proc/self/maps.
 * Comme avant : la base vient de la première ligne qui la mentionne (le segment de début),
 * le chemin de la première de ces lignes qui contient un « / ».
 */
static bool findModule(const char *name, std::string &path, uintptr_t &base) {
    LOGI("findModule called with name: %s", name);

    FILE *fp = fopen("/proc/self/maps", "r");
    if (!fp) {
        LOGE("findModule: fopen failed");
        return false;
    }

    char line[1024];
    bool havePath = false, haveBase = false;

    while ((!havePath || !haveBase) && fgets(line, sizeof(line), fp)) {
        if (!strstr(line, name)) continue;
        if (!haveBase) {
            base = strtoull(line, nullptr, 16);
            haveBase = true;
        }
        if (!havePath) {
            if (char *p = strchr(line, '/')) {
                path = p;
                // ligne coupée par fgets (sans fin de ligne) : pas d'exception, on garde tout
                if (auto nl = path.find('\n'); nl != std::string::npos) path.erase(nl);
                havePath = true;
            }
        }
    }

    fclose(fp);
    if (havePath)
        LOGI("findModule: %s at 0x%lx", path.c_str(), (unsigned long) base);
    else
        LOGI("findModule: failed to find path for %s", name);
    return havePath;
}

/*
 * ELF 64 bits lu en mémoire, avec ses tables vérifiées contre la taille du tampon :
 * un fichier inattendu (32 bits, tronqué, format changé) donne « pas de hook » au lieu
 * d'une lecture hors du tampon dans le processus Bluetooth.
 */
struct ElfView {
    const uint8_t *data = nullptr;
    size_t size = 0;
    const Elf64_Shdr *sh = nullptr;
    size_t shnum = 0;
    const char *shstr = nullptr;
    size_t shstrSize = 0;
};

static bool inBounds(const ElfView &e, const Elf64_Shdr &s) {
    return s.sh_offset <= e.size && s.sh_size <= e.size - s.sh_offset;
}

/* Chaîne terminée par un zéro à l'intérieur de sa table, sinon nullptr. */
static const char *stringAt(const char *table, size_t tableSize, uint64_t offset) {
    if (offset >= tableSize) return nullptr;
    if (!memchr(table + offset, '\0', tableSize - offset)) return nullptr;
    return table + offset;
}

static bool openElf(const uint8_t *data, size_t size, ElfView &e) {
    if (size < sizeof(Elf64_Ehdr)) return false;
    auto *eh = reinterpret_cast<const Elf64_Ehdr *>(data);
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0 || eh->e_ident[EI_CLASS] != ELFCLASS64)
        return false;
    if (eh->e_shoff > size || eh->e_shnum > (size - eh->e_shoff) / sizeof(Elf64_Shdr))
        return false;
    if (eh->e_shstrndx >= eh->e_shnum)
        return false;

    e.data = data;
    e.size = size;
    e.sh = reinterpret_cast<const Elf64_Shdr *>(data + eh->e_shoff);
    e.shnum = eh->e_shnum;

    const Elf64_Shdr &names = e.sh[eh->e_shstrndx];
    if (!inBounds(e, names)) return false;
    e.shstr = reinterpret_cast<const char *>(data + names.sh_offset);
    e.shstrSize = names.sh_size;
    return true;
}

/* Première section portant ce nom et entièrement contenue dans le tampon. */
static const Elf64_Shdr *findSection(const ElfView &e, const char *name) {
    for (size_t i = 0; i < e.shnum; ++i) {
        const char *secname = stringAt(e.shstr, e.shstrSize, e.sh[i].sh_name);
        if (secname && !strcmp(secname, name))
            return inBounds(e, e.sh[i]) ? &e.sh[i] : nullptr;
    }
    return nullptr;
}

/* Adresse (relative) de la première fonction dont le nom contient symbol_substring. */
static uint64_t findSymbol(const ElfView &e, const char *symSection, const char *strSection,
                           const char *symbol_substring) {

    LOGI("findSymbol called with %s in %s", symbol_substring, symSection);

    const Elf64_Shdr *symtab = findSection(e, symSection);
    const Elf64_Shdr *strtab = findSection(e, strSection);

    if (!symtab || !strtab) {
        LOGE("findSymbol: %s or %s not found", symSection, strSection);
        return 0;
    }

    auto *symbols = reinterpret_cast<const Elf64_Sym *>(e.data + symtab->sh_offset);
    const char *strings = reinterpret_cast<const char *>(e.data + strtab->sh_offset);

    size_t count = symtab->sh_size / sizeof(Elf64_Sym);

    LOGI("findSymbol: scanning %zu symbols", count);

    for (size_t i = 0; i < count; ++i) {
        const char *name = stringAt(strings, strtab->sh_size, symbols[i].st_name);

        if (name && strstr(name, symbol_substring) &&
            ELF64_ST_TYPE(symbols[i].st_info) == STT_FUNC) {

            LOGI("findSymbol: matched %s @ 0x%lx", name, (unsigned long) symbols[i].st_value);

            return symbols[i].st_value;
        }
    }

    LOGI("findSymbol: no match for %s", symbol_substring);
    return 0;
}

static bool readWholeFile(int fd, std::vector<uint8_t> &out) {
    size_t done = 0;
    while (done < out.size()) {
        ssize_t n = read(fd, out.data() + done, out.size() - done);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return false;
        done += (size_t) n;
    }
    return true;
}

static void hookOne(void *target, void *replace, void **backup, const char *what) {
    int ret = hook_func(target, replace, backup);
    if (ret == 0)
        LOGI("hooked %s", what);
    else
        LOGE("hook %s failed: %d", what, ret);
}

static bool hookLibrary(const char *libname) {
    LOGI("hookLibrary called with libname: %s", libname);

    if (!hook_func) {
        LOGE("hook_func not initialized");
        return false;
    }

    std::string path;
    uintptr_t base = 0;
    if (!findModule(libname, path, base)) {
        LOGE("Failed to locate %s", libname);
        return false;
    }
    LOGI("hookLibrary: located path: %s", path.c_str());

    int fd = open(path.c_str(), O_RDONLY);
    if (fd < 0) {
        LOGE("hookLibrary: open failed");
        return false;
    }

    struct stat st{};
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        LOGE("hookLibrary: fstat failed");
        close(fd);
        return false;
    }
    LOGI("hookLibrary: opened file, size: %lld", (long long) st.st_size);

    std::vector<uint8_t> file((size_t) st.st_size);
    bool complete = readWholeFile(fd, file);
    close(fd);
    if (!complete) {
        LOGE("hookLibrary: read failed");
        return false;
    }

    ElfView elf;
    if (!openElf(file.data(), file.size(), elf)) {
        LOGE("hookLibrary: not a valid 64-bit ELF");
        return false;
    }

    uint64_t chk_offset = 0;
    uint64_t sdp_offset = 0;

    if (const Elf64_Shdr *debugdata = findSection(elf, ".gnu_debugdata")) {
        LOGI("hookLibrary: found .gnu_debugdata section");

        std::vector<uint8_t> compressed(file.begin() + debugdata->sh_offset,
                                        file.begin() + debugdata->sh_offset + debugdata->sh_size);

        std::vector<uint8_t> decompressed;
        ElfView debug;

        if (!decompressXZ(compressed.data(), compressed.size(), decompressed)) {
            LOGE("debugdata decompress failed");
        } else if (!openElf(decompressed.data(), decompressed.size(), debug)) {
            LOGE("debugdata is not a valid 64-bit ELF");
        } else {
            chk_offset = findSymbol(debug, ".symtab", ".strtab", "l2c_fcr_chk_chan_modes");
            sdp_offset = findSymbol(debug, ".symtab", ".strtab", "BTA_DmSetLocalDiRecord");
        }
    }

    if (!chk_offset) {
        LOGI("fallback dynsym chk");
        chk_offset = findSymbol(elf, ".dynsym", ".dynstr", "l2c_fcr_chk_chan_modes");
    }

    if (!sdp_offset) {
        LOGI("fallback dynsym sdp");
        sdp_offset = findSymbol(elf, ".dynsym", ".dynstr", "BTA_DmSetLocalDiRecord");
    }

    if (!base) {
        LOGE("hookLibrary: module base not found");
        return false;
    }

    if (chk_offset) {
        hookOne(reinterpret_cast<void *>(base + chk_offset), (void *) fake_l2c_fcr_chk_chan_modes,
                (void **) &original_l2c_fcr_chk_chan_modes, "chk");
    }

    if (sdp_offset) {
        hookOne(reinterpret_cast<void *>(base + sdp_offset), (void *) fake_BTA_DmSetLocalDiRecord,
                (void **) &original_BTA_DmSetLocalDiRecord, "sdp");
    }

    return chk_offset || sdp_offset;
}

// Appelée par Vector après chaque dlopen du processus : pas de journal pour les autres bibliothèques.
static void on_library_loaded(const char *name, void *) {
    if (!name) return;  // dlopen(NULL, …) est légal

    if (strstr(name, "libbluetooth_jni.so")) {
        LOGI("Bluetooth JNI loaded");
        hookLibrary("libbluetooth_jni.so");
    }

    if (strstr(name, "libbluetooth_qti.so")) {
        LOGI("Bluetooth QTI loaded");
        hookLibrary("libbluetooth_qti.so");
    }
}

extern "C" [[gnu::visibility("default")]]
[[gnu::used]]
NativeOnModuleLoaded native_init(const NativeAPIEntries *entries) {
    LOGI("native_init called with entries: %p", entries);
    hook_func = (HookFunType) entries->hook_func;
    // passage iPhone <-> Android : activé sauf si persist.mirai.bt_apple vaut 0
    char v[PROP_VALUE_MAX] = {0};
    __system_property_get("persist.mirai.bt_apple", v);
    enableSdpHook.store(strcmp(v, "0") != 0, std::memory_order_relaxed);
    LOGI("LibrePodsNativeHook initialized, sdp hook enabled: %d",
         enableSdpHook.load(std::memory_order_relaxed));
    return on_library_loaded;
}
