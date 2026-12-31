#!/usr/bin/env python3
"""Робить порожні бібліотеки-заглушки libc/libm/libdl/liblog для Android.

Вони потрібні лише для того, щоб зібрати бібліотеку шифрування без Android NDK
(NDK завантажується з dl.google.com, який тут закритий). У заглушках є лише
імена функцій, які справжній Android дає програмам (списки *.map.txt узяті з
AOSP bionic). Під час запуску на телефоні працюють справжні бібліотеки Android.

python3 make_stubs.py <arch: arm64|arm|x86_64> <api> <outdir>
"""
import os, re, subprocess, sys

LETTERS = {"N": 24, "O": 26, "P": 28, "Q": 29, "R": 30, "S": 31, "T": 33, "U": 34, "V": 35, "W": 36}
TRIPLE = {"arm64": "aarch64-linux-android", "arm": "armv7a-linux-androideabi", "x86_64": "x86_64-linux-android"}
ARCHES = {"arm", "arm64", "x86", "x86_64", "riscv64"}
EXCLUDE = {"apex", "systemapi", "platform-only", "llndk"}

def api_of(v):
    return LETTERS.get(v) or int(v)

def parse(path, arch, api):
    funcs, vars_ = [], []
    sec_ok = True
    for raw in open(path):
        line = raw.strip()
        m = re.match(r"^(\w+)\s*\{\s*(#(.*))?$", line)
        if m:
            name, tags = m.group(1), (m.group(3) or "").split()
            sec_ok = not any(t in EXCLUDE for t in tags) and "PRIVATE" not in name and "PLATFORM" not in name
            for t in tags:
                if t.startswith("introduced="):
                    if api_of(t.split("=")[1]) > api:
                        sec_ok = False
            continue
        if not sec_ok or not line or line.startswith(("global:", "local:", "}", "#", "*")):
            continue
        m = re.match(r"^([\w.]+);\s*(#(.*))?$", line)
        if not m:
            continue
        sym, tags = m.group(1), (m.group(3) or "").split()
        arch_tags = [t for t in tags if t in ARCHES]
        if arch_tags and arch not in arch_tags:
            continue
        if any(t in EXCLUDE for t in tags) and not any(t.startswith("introduced") for t in tags):
            continue
        ok = True
        for t in tags:
            if t.startswith("introduced=") or t.startswith(f"introduced-{arch}="):
                if api_of(t.split("=")[1]) > api:
                    ok = False
            if t.startswith("introduced-") and not t.startswith(f"introduced-{arch}="):
                pass
        if not ok:
            continue
        (vars_ if "var" in tags else funcs).append(sym)
    return sorted(set(funcs)), sorted(set(vars_))

def build(name, funcs, vars_, arch, api, out):
    src = os.path.join(out, name + ".c")
    with open(src, "w") as f:
        for s in funcs:
            f.write(f"void {s}(void) {{}}\n")
        for s in vars_:
            f.write(f"char {s}[8];\n")
    so = os.path.join(out, name + ".so")
    subprocess.check_call(["clang", f"--target={TRIPLE[arch]}{api}", "-shared", "-nostdlib", "-fuse-ld=lld",
                           "-fno-builtin", "-w", f"-Wl,-soname,{name}.so", "-o", so, src])

def main():
    arch, api, out = sys.argv[1], int(sys.argv[2]), sys.argv[3]
    here = os.path.dirname(os.path.abspath(__file__))
    os.makedirs(out, exist_ok=True)
    for lib in ("libc", "libm", "libdl"):
        f, v = parse(os.path.join(here, lib + ".map.txt"), arch, api)
        build(lib, f, v, arch, api, out)
    build("liblog", ["__android_log_write", "__android_log_print", "__android_log_vprint", "__android_log_assert",
                     "__android_log_buf_write", "__android_log_is_loggable"], [], arch, api, out)
    # libunwind: Rust std просить його, але з panic=abort розмотування стека не буває.
    # Тут функції, що чесно кажуть «стека немає», і __dso_handle.
    usrc = os.path.join(out, "unwind.c")
    with open(usrc, "w") as f:
        f.write("""
typedef int _Unwind_Reason_Code; struct _Unwind_Context; struct _Unwind_Exception;
void *__dso_handle __attribute__((visibility("hidden"))) = &__dso_handle;
_Unwind_Reason_Code _Unwind_Backtrace(void *fn, void *arg) { (void)fn; (void)arg; return 5; }
unsigned long _Unwind_GetIP(struct _Unwind_Context *c) { (void)c; return 0; }
unsigned long _Unwind_GetIPInfo(struct _Unwind_Context *c, int *b) { (void)c; if (b) *b = 0; return 0; }
unsigned long _Unwind_GetCFA(struct _Unwind_Context *c) { (void)c; return 0; }
unsigned long _Unwind_GetGR(struct _Unwind_Context *c, int i) { (void)c; (void)i; return 0; }
void _Unwind_SetGR(struct _Unwind_Context *c, int i, unsigned long v) { (void)c; (void)i; (void)v; }
void _Unwind_SetIP(struct _Unwind_Context *c, unsigned long v) { (void)c; (void)v; }
unsigned long _Unwind_GetRegionStart(struct _Unwind_Context *c) { (void)c; return 0; }
unsigned long _Unwind_GetLanguageSpecificData(struct _Unwind_Context *c) { (void)c; return 0; }
unsigned long _Unwind_GetDataRelBase(struct _Unwind_Context *c) { (void)c; return 0; }
unsigned long _Unwind_GetTextRelBase(struct _Unwind_Context *c) { (void)c; return 0; }
void *_Unwind_FindEnclosingFunction(void *pc) { (void)pc; return 0; }
_Unwind_Reason_Code _Unwind_RaiseException(struct _Unwind_Exception *e) { (void)e; __builtin_trap(); }
void _Unwind_Resume(struct _Unwind_Exception *e) { (void)e; __builtin_trap(); }
void _Unwind_DeleteException(struct _Unwind_Exception *e) { (void)e; }
#if defined(__arm__)
int _Unwind_VRS_Get(struct _Unwind_Context *c, int a, unsigned b, int d, void *v) { (void)c; (void)a; (void)b; (void)d; if (v) *(unsigned*)v = 0; return 0; }
int _Unwind_VRS_Set(struct _Unwind_Context *c, int a, unsigned b, int d, void *v) { (void)c; (void)a; (void)b; (void)d; (void)v; return 0; }
_Unwind_Reason_Code __gnu_unwind_frame(struct _Unwind_Exception *e, struct _Unwind_Context *c) { (void)e; (void)c; return 9; }
_Unwind_Reason_Code __aeabi_unwind_cpp_pr0(int s, struct _Unwind_Exception *e, struct _Unwind_Context *c) { (void)s; (void)e; (void)c; return 9; }
_Unwind_Reason_Code __aeabi_unwind_cpp_pr1(int s, struct _Unwind_Exception *e, struct _Unwind_Context *c) { (void)s; (void)e; (void)c; return 9; }
#endif
""")
    obj = os.path.join(out, "unwind.o")
    subprocess.check_call(["clang", f"--target={TRIPLE[arch]}{api}", "-c", "-O2", "-fPIC", "-ffreestanding", "-w", "-o", obj, usrc])
    subprocess.check_call(["llvm-ar", "rcs", os.path.join(out, "libunwind.a"), obj])
    subprocess.check_call(["llvm-ar", "rcs", os.path.join(out, "libgcc.a"), obj])

if __name__ == "__main__":
    main()
